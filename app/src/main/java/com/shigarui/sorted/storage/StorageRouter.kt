package com.shigarui.sorted.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.AuditStatus
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Unified storage router for Local, Shizuku-protected (`/Android/data`, `/Android/obb`), SAF, and NAS WebDAV backends.
 * Supports listing, file management, and cross-storage Move/Copy (files AND recursive folders) with byte-accurate progress.
 */
interface StorageBackend {
    suspend fun list(storage: StorageType, path: String, includeSubfolders: Boolean = false): List<FileEntry>
    suspend fun transferFile(
        srcType: StorageType,
        srcPath: String,
        destType: StorageType,
        destDirPath: String,
        action: RuleAction,
        conflict: ConflictPolicy,
    ): TransferOutcome

    /**
     * Deletes a single file (Delete rules, archive cleanup after Extract). Folders are refused.
     * Returns where the file went in Sorted's trash, or null when it was deleted for good.
     */
    suspend fun deleteEntry(entry: FileEntry): String? = throw UnsupportedOperationException("Delete is not supported here")

    /**
     * Extracts [archive] into `destDir/<archive name>/` (Extract rules). If that folder already exists the archive
     * counts as already extracted and is skipped, unless [overwrite] is set.
     */
    suspend fun extractArchive(archive: FileEntry, destDir: String, overwrite: Boolean): TransferOutcome =
        throw UnsupportedOperationException("Extract is not supported here")
}

sealed class TransferOutcome {
    /** [kept]: source files a move left in place because they changed or appeared while it ran (see [MoveCleanup]). */
    data class Completed(val destPath: String, val itemCount: Int = 1, val kept: Int = 0, val newFolder: Boolean = false) : TransferOutcome()
    data class Skipped(val reason: String) : TransferOutcome()
}

data class TransferProgress(
    val doneItems: Int,
    val totalItems: Int,
    val bytesDone: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSec: Double = 0.0,
    val currentName: String = "",
    val phase: String = "",
) {
    val fraction: Float
        get() = when {
            totalBytes > 0L -> (bytesDone.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            totalItems > 0 -> (doneItems.toFloat() / totalItems.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

    val percent: Int get() = (fraction * 100f).toInt().coerceIn(0, 100)

    val isIndeterminate: Boolean get() = totalBytes <= 0L && totalItems <= 0
}

/** Rate-limits progress callbacks (~100ms) and computes live transfer throughput. */
internal class ProgressMeter(
    private val callback: ((TransferProgress) -> Unit)?,
    /**
     * The transfer's coroutine. The copy loops are blocking I/O that never suspend, so cancelling the job alone
     * wouldn't stop them; every progress report (each chunk, before any throttling) checks it and throws
     * [kotlinx.coroutines.CancellationException] to unwind the transfer when the user pressed Cancel.
     */
    private val job: Job? = null,
) {
    private val startNs = System.nanoTime()
    private var lastEmitNs = 0L

    fun emit(
        doneItems: Int,
        totalItems: Int,
        bytesDone: Long,
        totalBytes: Long,
        currentName: String,
        phase: String = "",
        force: Boolean = false,
    ) {
        job?.ensureActive()
        val cb = callback ?: return
        val now = System.nanoTime()
        if (!force && now - lastEmitNs < 100_000_000L) return
        lastEmitNs = now
        val elapsedSec = (now - startNs) / 1_000_000_000.0
        val speed = if (elapsedSec > 0.15 && bytesDone > 0L) bytesDone / elapsedSec else 0.0
        cb(
            TransferProgress(
                doneItems = doneItems,
                totalItems = totalItems,
                bytesDone = bytesDone,
                totalBytes = totalBytes,
                bytesPerSec = speed,
                currentName = currentName,
                phase = phase,
            )
        )
    }
}

class StorageRouter(
    private val ctx: Context,
    val nas: NasClient,
    val remote: ConnectionManager,
) : StorageBackend {

    override suspend fun list(storage: StorageType, path: String, includeSubfolders: Boolean): List<FileEntry> =
        withContext(Dispatchers.IO) {
            when (storage) {
                StorageType.LOCAL -> {
                    if (ShizukuBridge.isProtectedAndroidDir(path)) {
                        if (includeSubfolders) ShizukuBridge.listRecursive(path, RecursiveWalk.MAX_DEPTH) else ShizukuBridge.listDir(path)
                    } else {
                        if (includeSubfolders) LocalStorage.listLocalRecursive(path) else LocalStorage.listLocal(path)
                    }
                }
                // These list one level per call; rules with "Include subfolders" walk the whole tree.
                StorageType.SAF ->
                    if (includeSubfolders) RecursiveWalk.files(path) { LocalStorage.listSaf(ctx, it) } else LocalStorage.listSaf(ctx, path)
                StorageType.NAS_WEBDAV ->
                    if (includeSubfolders) RecursiveWalk.files(path) { nas.list(it) } else nas.list(path)
                StorageType.REMOTE ->
                    if (includeSubfolders) RecursiveWalk.files(path) { remote.list(it) } else remote.list(path)
            }
        }

    suspend fun mkdir(storage: StorageType, parentPath: String, name: String) = withContext(Dispatchers.IO) {
        val clean = FilePaths.safeName(name)
        when (storage) {
            StorageType.LOCAL -> {
                if (ShizukuBridge.isProtectedAndroidDir(parentPath)) ShizukuBridge.mkdir(parentPath, clean)
                else LocalStorage.mkdirLocal(parentPath, clean)
            }
            StorageType.SAF -> {
                val tree = DocumentFile.fromTreeUri(ctx, Uri.parse(parentPath)) ?: throw IOException("SAF folder unavailable")
                tree.createDirectory(clean) ?: throw IOException("Could not create folder $clean")
            }
            StorageType.NAS_WEBDAV -> nas.mkdir(FilePaths.join(parentPath, clean))
            StorageType.REMOTE -> remote.mkdir(FilePaths.join(parentPath, clean))
        }
    }

    suspend fun createFile(storage: StorageType, parentPath: String, name: String) = withContext(Dispatchers.IO) {
        val clean = FilePaths.safeName(name)
        when (storage) {
            StorageType.LOCAL -> {
                if (ShizukuBridge.isProtectedAndroidDir(parentPath)) ShizukuBridge.createFile(parentPath, clean)
                else LocalStorage.createEmptyFileLocal(parentPath, clean)
            }
            StorageType.SAF -> {
                val tree = DocumentFile.fromTreeUri(ctx, Uri.parse(parentPath)) ?: throw IOException("SAF folder unavailable")
                tree.createFile(FileKind.mimeFromName(clean), clean) ?: throw IOException("Could not create $clean")
            }
            StorageType.NAS_WEBDAV -> {
                nas.upload(FilePaths.join(parentPath, clean), 0L, FileKind.mimeFromName(clean)) { "".byteInputStream() }
            }
            StorageType.REMOTE -> remote.write(FilePaths.join(parentPath, clean), 0L, "".byteInputStream())
        }
    }

    suspend fun rename(entry: FileEntry, newName: String) = withContext(Dispatchers.IO) {
        val clean = FilePaths.safeName(newName)
        when (entry.storage) {
            StorageType.LOCAL -> {
                if (ShizukuBridge.isProtectedAndroidDir(entry.path)) ShizukuBridge.rename(entry.path, clean)
                else LocalStorage.renameLocal(entry.path, clean)
            }
            StorageType.SAF -> {
                val doc = DocumentFile.fromSingleUri(ctx, Uri.parse(entry.path)) ?: throw IOException("SAF item unavailable")
                if (!doc.renameTo(clean)) throw IOException("Could not rename ${entry.name}")
            }
            StorageType.NAS_WEBDAV -> {
                val dest = FilePaths.join(FilePaths.parent(entry.path), clean)
                nas.move(entry.path, dest, overwrite = false)
            }
            StorageType.REMOTE -> remote.rename(entry.path, FilePaths.join(FilePaths.parent(entry.path), clean))
        }
    }

    /** Sorted's trash on phone storage (see [Trash]). */
    val trash = Trash(LocalStorage.defaultRoot())

    private val driveTrashes = java.util.concurrent.ConcurrentHashMap<String, Trash>()

    private fun driveTrash(root: String): Trash = driveTrashes.getOrPut(root) { Trash(root) }

    /**
     * The trash that would take [path] right now: phone storage's, or its SD card / USB drive's own when
     * Settings → "Trash on SD cards and USB drives" is on and the drive isn't read-only. Null means a delete is
     * permanent (trash off, SAF, NAS, connections, /Android/data, items already in a trash).
     */
    fun trashFor(path: String): Trash? {
        if (!App.prefs.useTrash || ShizukuBridge.isProtectedAndroidDir(path)) return null
        val vols = StorageVolumes.volumes.value
        val root = Trash.rootOf(path, trash.root, vols.map { it.path }) ?: return null
        val t = if (root == trash.root) {
            trash
        } else {
            val vol = vols.firstOrNull { it.path.trimEnd('/') == root } ?: return null
            if (vol.readOnly || !App.prefs.useDriveTrash) return null
            driveTrash(root)
        }
        return t.takeIf { it.canTrash(path) }
    }

    fun canTrash(path: String): Boolean = trashFor(path) != null

    /** Phone trash plus the trash of every writable drive that is plugged in. */
    fun allTrashes(): List<Trash> =
        listOf(trash) + StorageVolumes.volumes.value.filter { !it.readOnly }.map { driveTrash(it.path.trimEnd('/')) }

    fun listTrash(): List<Trash.Item> = allTrashes().flatMap { it.list() }.sortedByDescending { it.deletedAtMs }

    private fun trashOf(item: Trash.Item): Trash =
        allTrashes().firstOrNull { it.isInTrash(item.trashPath) } ?: throw IOException("${item.name}'s drive isn't plugged in")

    fun restoreFromTrash(item: Trash.Item): String = trashOf(item).restore(item) { com.shigarui.sorted.App.prefs.holdFromRules(it) }

    fun deleteFromTrashForever(item: Trash.Item) = trashOf(item).deleteForever(item)

    fun emptyAllTrash(): Int = allTrashes().sumOf { it.empty() }

    fun purgeExpiredTrash(): Int = allTrashes().sumOf { runCatching { it.purgeExpired() }.getOrDefault(0) }

    /** Finds the trash item that holds [trashPath] (as recorded in the Activity log), on any plugged-in volume. */
    fun findTrashItem(trashPath: String): Trash.Item? = allTrashes().firstNotNullOfOrNull { it.findByTrashPath(trashPath) }

    /** Non-null when trashing [paths] would go to an external drive whose free space is low. */
    fun lowSpaceDriveWarning(paths: Collection<String>): DriveTrashWarning? =
        DriveTrashWarning.checkBeforeTrash(paths, StorageVolumes.volumes.value, StorageVolumes::spaceOf, ::canTrash)

    /** Plugged-in external drives that have items in their trash while free space is low. */
    fun lowSpaceTrashWarnings(items: List<Trash.Item>): List<DriveTrashWarning> =
        DriveTrashWarning.checkInTrash(items, StorageVolumes.volumes.value, StorageVolumes::spaceOf)

    /**
     * Deletes [entry]. On phone storage, or on an SD card / USB drive when its trash is on (Settings), it goes to
     * that volume's trash and the trash path is returned (unless [mode] bypasses trash); everything else
     * (/Android/data, SAF, NAS, connections, items already in the trash) is deleted there and null is returned; see [RemoteProtocol.trashName].
     */
    suspend fun delete(entry: FileEntry, mode: DeleteMode = DeleteMode.DEFAULT): String? = withContext(Dispatchers.IO) {
        val t = mode.destination { if (entry.storage == StorageType.LOCAL) trashFor(entry.path) else null }
        if (t != null) {
            return@withContext t.moveToTrash(entry.path).also {
                App.fileIndex.touch(entry.path)
                val space = if (t !== trash) StorageVolumes.spaceOf(t.root) else null
                if (space?.isLow == true) AppLog.w("Trash", "Moved ${entry.name} to drive trash on low-space drive (${space.freeText})")
                else AppLog.i("Trash", "Moved ${entry.name} to the trash")
            }
        }
        when (entry.storage) {
            StorageType.LOCAL -> {
                if (ShizukuBridge.isProtectedAndroidDir(entry.path)) ShizukuBridge.delete(entry.path)
                else LocalStorage.deleteLocal(entry.path)
            }
            StorageType.SAF -> {
                val doc = DocumentFile.fromSingleUri(ctx, Uri.parse(entry.path)) ?: throw IOException("SAF item unavailable")
                if (!doc.delete()) throw IOException("Could not delete ${entry.name}")
            }
            StorageType.NAS_WEBDAV -> nas.delete(entry.path)
            StorageType.REMOTE -> remote.delete(entry.path, entry.isDir)
        }
        App.fileIndex.touch(entry.path)
        null
    }

    override suspend fun deleteEntry(entry: FileEntry): String? = withContext(Dispatchers.IO) {
        // delete() is recursive for folders on several backends, so rules may only ever delete files.
        if (entry.isDir) throw IOException("Rules never delete folders (${entry.name})")
        delete(entry)
    }

    override suspend fun extractArchive(archive: FileEntry, destDir: String, overwrite: Boolean): TransferOutcome =
        withContext(Dispatchers.IO) {
            if (archive.storage != StorageType.LOCAL || ShizukuBridge.isProtectedAndroidDir(archive.path) ||
                ShizukuBridge.isProtectedAndroidDir(destDir)
            ) {
                throw IOException("Extract rules work on phone storage only (not ${archive.storage.label} or /Android/data)")
            }
            val target = File(destDir, extractFolderName(archive.name))
            val existed = target.exists()
            if (existed && !overwrite) {
                return@withContext TransferOutcome.Skipped("Already extracted to ${target.absolutePath}")
            }
            if (java.nio.file.Files.isSymbolicLink(target.toPath())) throw IOException("Cannot extract through a link")
            target.parentFile?.mkdirs()
            val working = if (existed) target else java.nio.file.Files.createTempDirectory(target.parentFile!!.toPath(), ".sorted-").toFile()
            try {
                val count = ArchiveFs.extractAll(
                    archivePath = archive.path,
                    destDir = working.absolutePath,
                    conflict = if (overwrite) ConflictPolicy.OVERWRITE else ConflictPolicy.RENAME,
                )
                if (!existed) java.nio.file.Files.move(working.toPath(), target.toPath())
                TransferOutcome.Completed(target.absolutePath, count, newFolder = !existed)
            } catch (e: Throwable) {
                if (!existed) working.deleteRecursively()
                throw if (e is OutOfMemoryError) IOException("${archive.name} is too large to extract on this device") else e
            }
        }

    /**
     * Searches [rootPath] with Everything-style filters ([SearchQuery]). Phone storage searches subfolders (whole-phone search covers plugged-in drives too);
     * a picked SAF folder, the NAS and connections search the current folder only.
     */
    suspend fun search(storage: StorageType, requestedRoot: String, query: String): List<FileEntry> = withContext(Dispatchers.IO) {
        // "Whole phone" is the index's ALL root; until the index is ready it falls back to phone storage alone.
        val rootPath = if (requestedRoot == FileIndex.ALL && !App.fileIndex.isReady) App.fileIndex.root else requestedRoot
        val q = SearchQuery.parse(query)
        if (q.isEmpty) return@withContext emptyList()
        when (storage) {
            StorageType.LOCAL -> {
                if (ShizukuBridge.isProtectedAndroidDir(rootPath)) {
                    val pool = if (q.nameHint.isNotEmpty()) ShizukuBridge.search(rootPath, q.nameHint, 1000)
                    else ShizukuBridge.listRecursive(rootPath)
                    pool.filter(q::matches)
                } else if (App.fileIndex.isReady && App.fileIndex.covers(rootPath)) {
                    App.fileIndex.search(q, rootPath)
                } else {
                    LocalStorage.searchLocal(rootPath, q)
                }
            }
            StorageType.SAF -> LocalStorage.listSaf(ctx, rootPath).filter(q::matches)
            StorageType.NAS_WEBDAV -> nas.list(rootPath).filter(q::matches)
            StorageType.REMOTE -> remote.list(rootPath).filter(q::matches)
        }
    }

    override suspend fun transferFile(
        srcType: StorageType,
        srcPath: String,
        destType: StorageType,
        destDirPath: String,
        action: RuleAction,
        conflict: ConflictPolicy,
    ): TransferOutcome = transferWithProgress(srcType, srcPath, destType, destDirPath, action, conflict, onProgress = null)

    suspend fun transferWithProgress(
        srcType: StorageType,
        srcPath: String,
        destType: StorageType,
        destDirPath: String,
        action: RuleAction,
        conflict: ConflictPolicy,
        onProgress: ((TransferProgress) -> Unit)? = null,
    ): TransferOutcome = withContext(Dispatchers.IO) {
        val meter = ProgressMeter(onProgress, coroutineContext[Job])
        val srcProtected = srcType == StorageType.LOCAL && ShizukuBridge.isProtectedAndroidDir(srcPath)
        val dstProtected = destType == StorageType.LOCAL && ShizukuBridge.isProtectedAndroidDir(destDirPath)

        AppLog.i("Transfer", "${action.label} $srcType:$srcPath -> $destType:$destDirPath (conflict=$conflict)")

        // Never put a folder inside itself or one of its own folders: the copy lands in the source, and a move then
        // deletes the source with the copy in it. Checked here for every kind of storage; LocalStorage checks again.
        if (srcType == destType && FilePaths.isSameOrInside(FilePaths.nestingKey(destDirPath), FilePaths.nestingKey(srcPath))) {
            throw IOException("Can't put \u201c${FilePaths.name(srcPath)}\u201d inside itself. Pick a folder outside it.")
        }

        when {
            // Anything to or from a saved connection (SFTP / FTP / FTPS / WebDAV) streams through the phone
            srcType == StorageType.SAF || srcType == StorageType.REMOTE || destType == StorageType.REMOTE ->
                transferStreaming(srcType, srcPath, destType, destDirPath, action, conflict, meter)

            // Local -> Local (automatically escalates to Shizuku if either end is in Android/data or Android/obb)
            srcType == StorageType.LOCAL && destType == StorageType.LOCAL -> {
                if (srcProtected || dstProtected) {
                    val outcome = transferProtectedLocal(srcPath, destDirPath, action, conflict, meter)
                    outcome
                } else {
                    var kept = 0
                    val result = if (action == RuleAction.MOVE) {
                        LocalStorage.moveLocal(srcPath, destDirPath, conflict, { doneF, totalF, doneB, totalB, name ->
                            meter.emit(doneF, totalF, doneB, totalB, name, force = doneF >= totalF)
                        }, onKept = { kept = it })
                    } else {
                        LocalStorage.copyLocal(srcPath, destDirPath, conflict) { doneF, totalF, doneB, totalB, name ->
                            meter.emit(doneF, totalF, doneB, totalB, name, force = doneF >= totalF)
                        }
                    }
                    if (result == null) TransferOutcome.Skipped("Destination already exists")
                    else TransferOutcome.Completed(result.absolutePath, kept = kept)
                }
            }

            // Local (normal or Shizuku) -> NAS WebDAV (files AND recursive folders with byte-level streaming progress)
            srcType == StorageType.LOCAL && destType == StorageType.NAS_WEBDAV -> {
                val fileName = FilePaths.name(srcPath)
                val isDir = if (srcProtected) ShizukuBridge.isDirectory(srcPath) else File(srcPath).isDirectory
                if (!srcProtected && !File(srcPath).exists()) throw IOException("Source not found: $srcPath")
                if (srcProtected && !ShizukuBridge.exists(srcPath)) throw IOException("Source not found: $srcPath")

                val destPath = resolveNasDest(destDirPath, fileName, conflict)
                    ?: return@withContext TransferOutcome.Skipped("Destination exists on NAS")

                if (isDir) {
                    val manifest = MoveCleanup.Manifest()
                    val uploadedCount = uploadLocalFolderToNas(srcPath, destPath, srcProtected, meter, manifest)
                    val kept = if (action == RuleAction.MOVE) finishFolderMove(StorageType.LOCAL, manifest, meter, fileName) else 0
                    AppLog.i("Transfer", "Uploaded folder '$fileName' ($uploadedCount file(s)) to NAS:$destPath")
                    TransferOutcome.Completed(destPath, uploadedCount.coerceAtLeast(1), kept)
                } else {
                    val was = gStat(StorageType.LOCAL, srcPath)
                    val fileSize = if (srcProtected) ShizukuBridge.fileLength(srcPath) else File(srcPath).length()
                    meter.emit(0, 1, 0L, fileSize, fileName, force = true)
                    uploadSingleLocalFileToNas(srcPath, destPath, srcProtected) { sent ->
                        meter.emit(0, 1, sent, fileSize, fileName)
                    }
                    meter.emit(1, 1, fileSize, fileSize, fileName, force = true)
                    val kept = if (action == RuleAction.MOVE && was != null) finishFileMove(StorageType.LOCAL, MoveCleanup.Copied(srcPath, was.size, was.modifiedMs)) else 0
                    TransferOutcome.Completed(destPath, 1, kept)
                }
            }

            // NAS WebDAV -> Local (normal or Shizuku; files AND recursive folders with byte-level streaming progress)
            srcType == StorageType.NAS_WEBDAV && destType == StorageType.LOCAL -> {
                val fileName = FilePaths.name(srcPath)
                meter.emit(0, 0, 0L, 0L, fileName, phase = "Checking NAS…", force = true)
                val info = nas.stat(srcPath) ?: throw IOException("Not found on NAS: $srcPath")
                if (info.isDir) {
                    val destRoot = if (dstProtected) {
                        ShizukuBridge.resolveDestination(destDirPath, fileName, conflict)
                            ?: return@withContext TransferOutcome.Skipped("Destination already exists locally")
                    } else {
                        LocalStorage.resolveLocalDestination(File(destDirPath), fileName, conflict)?.absolutePath
                            ?: return@withContext TransferOutcome.Skipped("Destination already exists locally")
                    }
                    val manifest = MoveCleanup.Manifest()
                    val count = downloadNasFolderToLocal(srcPath, destRoot, dstProtected, meter, manifest)
                    val kept = if (action == RuleAction.MOVE) finishFolderMove(StorageType.NAS_WEBDAV, manifest, meter, fileName) else 0
                    AppLog.i("Transfer", "Downloaded folder '$fileName' ($count file(s)) from NAS to $destRoot")
                    TransferOutcome.Completed(destRoot, count.coerceAtLeast(1), kept)
                } else {
                    val totalSize = info.size.coerceAtLeast(0L)
                    var doneBytes = 0L
                    meter.emit(0, 1, 0L, totalSize, fileName, force = true)
                    val destPath = downloadSingleNasFileToLocal(srcPath, destDirPath, fileName, dstProtected, conflict, info.size) { delta ->
                        doneBytes += delta
                        meter.emit(0, 1, doneBytes, totalSize.coerceAtLeast(doneBytes), fileName)
                    } ?: return@withContext TransferOutcome.Skipped("Destination already exists locally")
                    meter.emit(1, 1, totalSize.coerceAtLeast(doneBytes), totalSize.coerceAtLeast(doneBytes), fileName, force = true)
                    val kept = if (action == RuleAction.MOVE) finishFileMove(StorageType.NAS_WEBDAV, MoveCleanup.Copied(srcPath, info.size, info.modifiedMs)) else 0
                    TransferOutcome.Completed(destPath, 1, kept)
                }
            }

            // NAS WebDAV -> NAS WebDAV (server-side WebDAV MOVE/COPY)
            srcType == StorageType.NAS_WEBDAV && destType == StorageType.NAS_WEBDAV -> {
                val fileName = FilePaths.name(srcPath)
                val destPath = resolveNasDest(destDirPath, fileName, conflict)
                    ?: return@withContext TransferOutcome.Skipped("Destination exists on NAS")
                if (FilePaths.normalizeDav(srcPath) == FilePaths.normalizeDav(destPath)) {
                    return@withContext TransferOutcome.Skipped("Source and destination are identical")
                }
                meter.emit(0, 0, 0L, 0L, fileName, phase = "Server-side ${action.label.lowercase()}…", force = true)
                val overwrite = conflict == ConflictPolicy.OVERWRITE
                if (action == RuleAction.MOVE) nas.move(srcPath, destPath, overwrite) else nas.copy(srcPath, destPath, overwrite)
                meter.emit(1, 1, 1L, 1L, fileName, force = true)
                TransferOutcome.Completed(destPath)
            }

            // Local (normal or Shizuku) -> SAF (files AND recursive folders with byte progress)
            srcType == StorageType.LOCAL && destType == StorageType.SAF -> {
                val fileName = FilePaths.name(srcPath)
                val tree = DocumentFile.fromTreeUri(ctx, Uri.parse(destDirPath)) ?: throw IOException("SAF destination unavailable")
                val isDir = if (srcProtected) ShizukuBridge.isDirectory(srcPath) else File(srcPath).isDirectory
                if (isDir) {
                    val dirDoc = resolveSafFolder(tree, fileName, conflict)
                        ?: return@withContext TransferOutcome.Skipped("A folder named $fileName is already there")
                    val manifest = MoveCleanup.Manifest()
                    val count = copyLocalFolderToSaf(srcPath, dirDoc, srcProtected, meter, manifest)
                    val kept = if (action == RuleAction.MOVE) finishFolderMove(StorageType.LOCAL, manifest, meter, fileName) else 0
                    TransferOutcome.Completed(dirDoc.uri.toString(), count.coerceAtLeast(1), kept)
                } else {
                    val was = gStat(StorageType.LOCAL, srcPath)
                    val totalSize = if (srcProtected) ShizukuBridge.fileLength(srcPath) else File(srcPath).length()
                    var doneBytes = 0L
                    meter.emit(0, 1, 0L, totalSize, fileName, force = true)
                    val uri = copySingleLocalFileToSaf(srcPath, tree, fileName, srcProtected, conflict) { delta ->
                        doneBytes += delta
                        meter.emit(0, 1, doneBytes, totalSize, fileName)
                    } ?: return@withContext TransferOutcome.Skipped("Exists in SAF destination")
                    meter.emit(1, 1, totalSize, totalSize, fileName, force = true)
                    val kept = if (action == RuleAction.MOVE && was != null) finishFileMove(StorageType.LOCAL, MoveCleanup.Copied(srcPath, was.size, was.modifiedMs)) else 0
                    TransferOutcome.Completed(uri, 1, kept)
                }
            }

            else -> throw IOException("Unsupported transfer route: $srcType -> $destType")
        }
    }

    // ------------------------------------------------------------------ streaming route (connections)

    private fun endpointName(type: StorageType) = when (type) {
        StorageType.LOCAL -> "phone"
        StorageType.SAF -> "picked folder"
        StorageType.NAS_WEBDAV -> "NAS"
        StorageType.REMOTE -> "connection"
    }

    private fun requireStreamable(type: StorageType) {
        if (type == StorageType.SAF) {
            throw IOException("Copying between a picked (SAF) folder and a connection isn't supported yet: copy it to the phone first")
        }
    }

    private suspend fun gStat(type: StorageType, path: String): FileEntry? = when (type) {
        StorageType.LOCAL -> if (ShizukuBridge.isProtectedAndroidDir(path)) {
            if (!ShizukuBridge.exists(path)) null else {
                val dir = ShizukuBridge.isDirectory(path)
                FileEntry(type, path, FilePaths.name(path), dir, if (dir) 0L else ShizukuBridge.fileLength(path))
            }
        } else {
            File(path).takeIf { it.exists() }?.let {
                FileEntry(type, it.absolutePath, it.name, it.isDirectory, if (it.isDirectory) 0L else it.length(), it.lastModified())
            }
        }
        StorageType.NAS_WEBDAV -> nas.stat(path)
        StorageType.REMOTE -> remote.stat(path)
        StorageType.SAF -> DocumentFile.fromSingleUri(ctx, Uri.parse(path))?.takeIf { it.exists() }?.let {
            FileEntry(type, path, it.name ?: throw IOException("Document name unavailable"), it.isDirectory, it.length(), it.lastModified())
        }
    }

    private suspend fun gList(type: StorageType, path: String): List<FileEntry> = when (type) {
        StorageType.LOCAL -> if (ShizukuBridge.isProtectedAndroidDir(path)) ShizukuBridge.listDir(path) else LocalStorage.listForTransfer(path)
        StorageType.NAS_WEBDAV -> nas.list(path)
        StorageType.REMOTE -> remote.list(path)
        StorageType.SAF -> emptyList()
    }

    /** Reader owns the stream and closes it on the IO dispatcher. */
    internal suspend fun readerStream(entry: FileEntry): InputStream =
        if (entry.storage == StorageType.SAF) {
            ctx.contentResolver.openInputStream(Uri.parse(entry.uriString ?: entry.path))
                ?: throw IOException("Document unavailable")
        } else gOpen(entry.storage, entry.path)

    private suspend fun gOpen(type: StorageType, path: String): InputStream = when (type) {
        StorageType.LOCAL -> if (ShizukuBridge.isProtectedAndroidDir(path)) ShizukuBridge.openInputStream(path) else FileInputStream(File(path))
        StorageType.NAS_WEBDAV -> {
            val res = nas.download(path)
            object : java.io.FilterInputStream(res.body!!.byteStream()) {
                override fun close() {
                    try { super.close() } finally { res.close() }
                }
            }
        }
        StorageType.REMOTE -> remote.openRead(path)
        StorageType.SAF -> ctx.contentResolver.openInputStream(Uri.parse(path)) ?: throw IOException("Cannot open document")
    }

    /** [open] may be called again if the NAS retries an upload, so it must return a fresh stream each time. */
    private suspend fun gWrite(type: StorageType, path: String, size: Long, open: suspend () -> InputStream, onBytes: (Long) -> Unit) {
        if (size <= 0 && type != StorageType.LOCAL) {
            val staged = File.createTempFile("transfer-", ".part", ctx.cacheDir)
            try {
                val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
                open().use { input -> staged.outputStream().use { output ->
                    LocalStorage.copyStreamWithProgress(input, output) { if (job?.isActive == false) throw kotlinx.coroutines.CancellationException() }
                } }
                writeKnown(type, path, staged.length(), { staged.inputStream() }, onBytes)
                if (staged.length() > 0 && gStat(type, path)?.size != staged.length())
                    throw IOException("Could not confirm exported size. Original kept.")
                return
            } finally { staged.delete() }
        }
        writeKnown(type, path, size, open, onBytes)
    }

    private suspend fun writeKnown(type: StorageType, path: String, size: Long, open: suspend () -> InputStream, onBytes: (Long) -> Unit) {
        when (type) {
            StorageType.LOCAL -> {
                var sent = 0L
                val copy = { input: InputStream, out: java.io.OutputStream ->
                    LocalStorage.copyStreamWithProgress(input, out) { d -> sent += d; onBytes(sent) }
                }
                if (ShizukuBridge.isProtectedAndroidDir(path)) {
                    writeProtectedThenReplace(path) { part ->
                        open().use { input -> ShizukuBridge.openOutputStream(part).commitOnSuccess { copy(input, it) } }
                    }
                } else {
                    val dst = File(path).also { it.parentFile?.mkdirs() }
                    LocalStorage.replaceOnSuccess(dst) { part ->
                        open().use { input -> part.outputStream().use { copy(input, it) } }
                    }
                }
            }
            StorageType.NAS_WEBDAV -> nas.upload(path, size, FileKind.mimeFromName(FilePaths.name(path)), onBytes, open)
            StorageType.REMOTE -> remote.writeStream(path, size, open, onBytes)
            StorageType.SAF -> throw IOException("SAF destination not supported here")
        }
        // Servers: the new file must report the expected size (phone storage is checked by the stream itself)
        if (type != StorageType.LOCAL) StreamCheck.confirmSize(FilePaths.name(path), size, runCatching { gStat(type, path) }.getOrNull())
    }

    private suspend fun gMkdir(type: StorageType, path: String) {
        when (type) {
            StorageType.LOCAL -> if (ShizukuBridge.isProtectedAndroidDir(path)) {
                if (!ShizukuBridge.exists(path)) ShizukuBridge.mkdir(FilePaths.parent(path), FilePaths.name(path))
            } else {
                val f = File(path)
                if (!f.isDirectory && !f.mkdirs()) throw IOException("Could not create folder ${f.name}")
            }
            StorageType.NAS_WEBDAV -> nas.mkdirIfMissing(path)
            StorageType.REMOTE -> remote.mkdirIfMissing(path)
            StorageType.SAF -> throw IOException("SAF destination not supported here")
        }
    }

    private suspend fun gDelete(type: StorageType, entry: FileEntry) {
        when (type) {
            StorageType.LOCAL -> if (ShizukuBridge.isProtectedAndroidDir(entry.path)) ShizukuBridge.delete(entry.path) else LocalStorage.deleteLocal(entry.path)
            StorageType.NAS_WEBDAV -> nas.delete(entry.path)
            StorageType.REMOTE -> remote.delete(entry.path, entry.isDir)
            StorageType.SAF -> if (DocumentFile.fromSingleUri(ctx, Uri.parse(entry.path))?.delete() != true) throw IOException("Could not delete document")
        }
    }

    /** How a move removes its sources on [type], one checked file and one empty folder at a time. */
    private fun cleanupOps(type: StorageType) = MoveCleanup.Ops(
        stat = { gStat(type, it) },
        deleteFile = { gDelete(type, FileEntry(type, it, FilePaths.name(it), isDir = false)) },
        isEmptyDir = { gList(type, it).isEmpty() },
        deleteEmptyDir = { gDelete(type, FileEntry(type, it, FilePaths.name(it), isDir = true)) },
    )

    /** Removes what a folder move copied; returns how many originals stayed. */
    private suspend fun finishFolderMove(type: StorageType, manifest: MoveCleanup.Manifest, meter: ProgressMeter, name: String): Int {
        meter.emit(0, 0, 0L, 0L, name, phase = "Removing originals…", force = true)
        val r = MoveCleanup.run(manifest, cleanupOps(type))
        if (r.leftBehind > 0) AppLog.i("Transfer", "Move of '$name' left ${r.kept} changed file(s) in place (folder kept: ${r.folderKept})")
        return r.leftBehind
    }

    /** Removes a moved single file only if it's still the one that was copied; returns 1 if it stayed. */
    private suspend fun finishFileMove(type: StorageType, was: MoveCleanup.Copied): Int =
        MoveCleanup.runOne(was, cleanupOps(type))

    /** Picks the destination path for [name] in [destDir] under [conflict]; null = skip. */
    private suspend fun resolveStreamDest(type: StorageType, destDir: String, name: String, conflict: ConflictPolicy): String? {
        val direct = FilePaths.join(destDir, name)
        if (gStat(type, direct) == null) return direct
        return when (conflict) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> direct
            ConflictPolicy.RENAME -> {
                // A failed listing stops the transfer; it's never treated as "nothing there" (that overwrote files)
                val names = gList(type, destDir).map { it.name }.toSet()
                keepBoth(destDir, name, names) { gStat(type, it) == null }
            }
        }
    }

    /**
     * Files and whole folders between any two of: phone (incl. Shizuku folders), NAS, saved connections.
     * Bytes stream through the phone with live progress; a move inside one connection is a server-side rename.
     */
    private suspend fun transferStreaming(
        srcType: StorageType,
        srcPath: String,
        destType: StorageType,
        destDirPath: String,
        action: RuleAction,
        conflict: ConflictPolicy,
        meter: ProgressMeter,
    ): TransferOutcome {

        requireStreamable(destType)
        if (destType == StorageType.REMOTE && RemotePaths.split(destDirPath).first.isEmpty()) {
            throw IOException("Open a connection folder in the other pane first")
        }
        meter.emit(0, 0, 0L, 0L, FilePaths.name(srcPath), phase = "Checking ${endpointName(srcType)}…", force = true)
        val src = gStat(srcType, srcPath) ?: throw IOException("Not found: ${FilePaths.name(srcPath)}")
        if (srcType == StorageType.SAF && src.isDir) throw IOException("Select individual documents")
        val name = FilePaths.safeName(src.name)
        val destPath = resolveStreamDest(destType, destDirPath, name, conflict)
            ?: return TransferOutcome.Skipped("Destination already exists")
        if (srcType == destType && RemotePaths.normalize(srcPath) == RemotePaths.normalize(destPath)) {
            return TransferOutcome.Skipped("Source and destination are identical")
        }

        // Move inside one connection: just rename on the server.
        if (action == RuleAction.MOVE && srcType == StorageType.REMOTE && destType == StorageType.REMOTE &&
            RemotePaths.split(srcPath).first == RemotePaths.split(destPath).first &&
            (conflict != ConflictPolicy.OVERWRITE || gStat(destType, destPath) == null)
        ) {
            meter.emit(0, 1, 0L, 0L, name, phase = "Moving on server…", force = true)
            remote.rename(srcPath, destPath)
            meter.emit(1, 1, 1L, 1L, name, force = true)
            return TransferOutcome.Completed(destPath, 1)
        }

        if (!src.isDir) {
            val total = src.size.coerceAtLeast(0L)
            meter.emit(0, 1, 0L, total, name, force = true)
            gWrite(destType, destPath, total, { StreamCheck.checked(gOpen(srcType, src.path), src.size, name) }) { sent ->
                meter.emit(0, 1, sent, total.coerceAtLeast(sent), name)
            }
            meter.emit(1, 1, total, total, name, force = true)
            val kept = if (action == RuleAction.MOVE) finishFileMove(srcType, MoveCleanup.Copied(src.path, src.size, src.modifiedMs)) else 0
            return TransferOutcome.Completed(destPath, 1, kept)
        }

        meter.emit(0, 0, 0L, 0L, name, phase = "Scanning folder…", force = true)
        val dirs = mutableListOf(destPath)
        val files = mutableListOf<Triple<FileEntry, String, Long>>() // (source, destination, size)
        var totalBytes = 0L
        val manifest = MoveCleanup.Manifest()
        suspend fun collect(dir: String, dest: String) {
            manifest.dir(dir)
            for (child in gList(srcType, dir)) {
                val childDest = FilePaths.join(dest, FilePaths.safeName(child.name))
                if (child.isDir) {
                    dirs += childDest
                    collect(child.path, childDest)
                } else {
                    files += Triple(child, childDest, child.size.coerceAtLeast(0L))
                    totalBytes += child.size.coerceAtLeast(0L)
                }
            }
        }
        collect(src.path, destPath)
        val totalFiles = files.size.coerceAtLeast(1)
        meter.emit(0, totalFiles, 0L, totalBytes, "Creating ${dirs.size} folder(s)…", force = true)
        for (d in dirs) gMkdir(destType, d)

        var doneFiles = 0
        var doneBytes = 0L
        for ((file, dest, size) in files) {
            meter.emit(doneFiles, totalFiles, doneBytes, totalBytes, file.name, force = true)
            gWrite(destType, dest, size, { StreamCheck.checked(gOpen(srcType, file.path), file.size, file.name) }) { sent ->
                meter.emit(doneFiles, totalFiles, doneBytes + sent, totalBytes.coerceAtLeast(doneBytes + sent), file.name)
            }
            manifest.copied(file)
            doneBytes += size
            doneFiles++
            meter.emit(doneFiles, totalFiles, doneBytes, totalBytes.coerceAtLeast(doneBytes), file.name, force = doneFiles == totalFiles)
        }
        val kept = if (action == RuleAction.MOVE) finishFolderMove(srcType, manifest, meter, name) else 0
        AppLog.i("Transfer", "Streamed folder '$name' ($doneFiles file(s)) $srcType -> $destType:$destPath")
        return TransferOutcome.Completed(destPath, doneFiles.coerceAtLeast(1), kept)
    }

    /** Copies a NAS or connection file into the app cache so it can be opened or shared with other apps. */
    suspend fun stageForOpen(entry: FileEntry): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "remote_open").apply { mkdirs() }
        // Keep the cache small: drop staged files older than a day.
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
        val tmp = File.createTempFile("open-", ".part", dir)
        try {
            gOpen(entry.storage, entry.path).use { inp -> tmp.outputStream().use { o -> inp.copyTo(o, 128 * 1024) } }
            val out = File(dir, tmp.nameWithoutExtension + "-" + FilePaths.safeName(entry.name))
            java.nio.file.Files.move(tmp.toPath(), out.toPath()).toFile()
        } finally { tmp.delete() }
    }

    /** Byte-accurate Local↔Local transfer when either source or destination is Shizuku-protected. */
    private suspend fun transferProtectedLocal(
        srcPath: String,
        destDirPath: String,
        action: RuleAction,
        conflict: ConflictPolicy,
        meter: ProgressMeter,
    ): TransferOutcome {
        val fileName = FilePaths.name(srcPath)
        val isDir = ShizukuBridge.isDirectory(srcPath)
        val destRoot = ShizukuBridge.resolveDestination(destDirPath, fileName, conflict)
            ?: return TransferOutcome.Skipped("Destination already exists")

        if (!isDir) {
            val was = gStat(StorageType.LOCAL, srcPath)
            val totalSize = ShizukuBridge.fileLength(srcPath)
            meter.emit(0, 1, 0L, totalSize, fileName, force = true)
            var doneBytes = 0L
            writeLocalReplacing(destRoot) { out ->
                StreamCheck.checked(ShizukuBridge.openInputStream(srcPath), totalSize, fileName).use { inp ->
                    LocalStorage.copyStreamWithProgress(inp, out) { delta ->
                        doneBytes += delta
                        meter.emit(0, 1, doneBytes, totalSize, fileName)
                    }
                }
            }
            meter.emit(1, 1, totalSize, totalSize, fileName, force = true)
            val kept = if (action == RuleAction.MOVE && was != null) finishFileMove(StorageType.LOCAL, MoveCleanup.Copied(srcPath, was.size, was.modifiedMs)) else 0
            return TransferOutcome.Completed(destRoot, 1, kept)
        }

        meter.emit(0, 0, 0L, 0L, fileName, phase = "Scanning folder…", force = true)
        val dirs = mutableListOf(destRoot)
        val files = mutableListOf<Triple<String, String, Long>>() // (src, dst, size)
        var totalBytes = 0L
        val manifest = MoveCleanup.Manifest()
        val scanned = HashMap<String, FileEntry>()

        suspend fun collect(sDir: String, dDir: String) {
            manifest.dir(sDir)
            for (child in ShizukuBridge.listDir(sDir)) {
                if (!child.isDir) scanned[child.path] = child
                val childDst = FilePaths.join(dDir, child.name)
                if (child.isDir) {
                    dirs += childDst
                    collect(child.path, childDst)
                } else {
                    files += Triple(child.path, childDst, child.size)
                    totalBytes += child.size
                }
            }
        }
        collect(srcPath, destRoot)

        for (d in dirs) {
            if (ShizukuBridge.exists(d)) {
                // Overwrite merges into an existing folder; a file with that name is never replaced by a folder
                if (!ShizukuBridge.isDirectory(d)) throw IOException("A file named ${FilePaths.name(d)} is in the way of the folder with that name")
            } else {
                ShizukuBridge.mkdir(FilePaths.parent(d), FilePaths.name(d))
            }
        }
        val totalFiles = files.size.coerceAtLeast(1)
        var doneFiles = 0
        var doneBytes = 0L
        meter.emit(0, totalFiles, 0L, totalBytes, fileName, force = true)

        for ((sFile, dFile, size) in files) {
            val name = FilePaths.name(sFile)
            writeLocalReplacing(dFile) { out ->
                StreamCheck.checked(ShizukuBridge.openInputStream(sFile), size, name).use { inp ->
                    LocalStorage.copyStreamWithProgress(inp, out) { delta ->
                        doneBytes += delta
                        meter.emit(doneFiles, totalFiles, doneBytes, totalBytes, name)
                    }
                }
            }
            scanned[sFile]?.let(manifest::copied)
            doneFiles++
            meter.emit(doneFiles, totalFiles, doneBytes, totalBytes, name, force = doneFiles == totalFiles)
        }
        val kept = if (action == RuleAction.MOVE) finishFolderMove(StorageType.LOCAL, manifest, meter, fileName) else 0
        return TransferOutcome.Completed(destRoot, doneFiles.coerceAtLeast(1), kept)
    }

    private suspend fun uploadSingleLocalFileToNas(
        srcPath: String,
        destNasPath: String,
        srcProtected: Boolean,
        onBytesSent: ((Long) -> Unit)? = null,
    ) {
        val fileName = FilePaths.name(srcPath)
        val mime = FileKind.mimeFromName(fileName)
        if (srcProtected) {
            val size = ShizukuBridge.fileLength(srcPath)
            nas.upload(destNasPath, size, mime, onBytesSent) { StreamCheck.checked(ShizukuBridge.openInputStream(srcPath), size, fileName) }
            StreamCheck.confirmSize(fileName, size, runCatching { nas.stat(destNasPath) }.getOrNull())
        } else {
            val srcFile = File(srcPath)
            if (!srcFile.exists()) throw IOException("Source file missing: $srcPath")
            val size = srcFile.length()
            nas.upload(destNasPath, size, mime, onBytesSent) { StreamCheck.checked(FileInputStream(srcFile), size, fileName) }
            StreamCheck.confirmSize(fileName, size, runCatching { nas.stat(destNasPath) }.getOrNull())
        }
    }

    private suspend fun uploadLocalFolderToNas(
        srcDirPath: String,
        destNasDir: String,
        srcProtected: Boolean,
        meter: ProgressMeter,
        manifest: MoveCleanup.Manifest? = null,
    ): Int {
        meter.emit(0, 0, 0L, 0L, FilePaths.name(srcDirPath), phase = "Scanning folder…", force = true)
        val foldersToCreate = mutableListOf(destNasDir)
        val filesToUpload = mutableListOf<Triple<String, String, Long>>() // (localPath, nasPath, size)
        var totalBytes = 0L
        val scanned = HashMap<String, FileEntry>()

        suspend fun collect(localDir: String, nasDir: String) {
            manifest?.dir(localDir)
            val children = if (srcProtected) ShizukuBridge.listDir(localDir) else LocalStorage.listForTransfer(localDir)
            for (child in children) {
                if (!child.isDir) scanned[child.path] = child
                val childNasPath = FilePaths.join(nasDir, child.name)
                if (child.isDir) {
                    foldersToCreate += childNasPath
                    collect(child.path, childNasPath)
                } else {
                    filesToUpload += Triple(child.path, childNasPath, child.size)
                    totalBytes += child.size
                }
            }
        }

        collect(srcDirPath, destNasDir)
        val totalFiles = filesToUpload.size.coerceAtLeast(1)
        meter.emit(0, totalFiles, 0L, totalBytes, "Creating ${foldersToCreate.size} folder(s)…", force = true)

        nas.mkdirs(destNasDir)
        for (folder in foldersToCreate) {
            nas.mkdirIfMissing(folder)
        }

        var doneFiles = 0
        var completedBytes = 0L
        for ((localFile, nasDest, fileSize) in filesToUpload) {
            val name = FilePaths.name(localFile)
            meter.emit(doneFiles, totalFiles, completedBytes, totalBytes, name, force = true)
            uploadSingleLocalFileToNas(localFile, nasDest, srcProtected) { sentForFile ->
                meter.emit(doneFiles, totalFiles, completedBytes + sentForFile, totalBytes, name)
            }
            scanned[localFile]?.let { manifest?.copied(it) }
            completedBytes += fileSize
            doneFiles++
            meter.emit(doneFiles, totalFiles, completedBytes, totalBytes, name, force = true)
        }
        return doneFiles
    }

    private suspend fun downloadSingleNasFileToLocal(
        srcNasPath: String,
        destDirPath: String,
        fileName: String,
        dstProtected: Boolean,
        conflict: ConflictPolicy,
        expected: Long,
        onChunk: ((Long) -> Unit)? = null,
    ): String? {
        if (dstProtected) {
            val dstPath = ShizukuBridge.resolveDestination(destDirPath, fileName, conflict) ?: return null
            writeProtectedThenReplace(dstPath) { partPath ->
                nas.download(srcNasPath).use { res ->
                    closeWhenCancelled(res) {
                        res.body!!.byteStream().use { input ->
                            ShizukuBridge.openOutputStream(partPath).commitOnSuccess { output ->
                                LocalStorage.copyStreamWithProgress(StreamCheck.checked(input, expected, fileName), output) { onChunk?.invoke(it) }
                            }
                        }
                    }
                }
            }
            return dstPath
        } else {
            val dstFile = LocalStorage.resolveLocalDestination(File(destDirPath), fileName, conflict) ?: return null
            LocalStorage.replaceOnSuccess(dstFile) { part ->
                nas.download(srcNasPath).use { res ->
                    closeWhenCancelled(res) {
                        res.body!!.byteStream().use { input ->
                            part.outputStream().use { output ->
                                LocalStorage.copyStreamWithProgress(StreamCheck.checked(input, expected, fileName), output) { onChunk?.invoke(it) }
                            }
                        }
                    }
                }
            }
            return dstFile.absolutePath
        }
    }

    /** [LocalStorage.replaceOnSuccess] for folders only Shizuku / the built-in shell can write (Android/data, Android/obb). */
    /**
     * Writes phone file [dstPath] through a temporary file that replaces it only once [write] finished: Android/data
     * through the helper (Shizuku, built-in ADB or a granted folder), anything else directly. An existing file is
     * kept until the new one is complete; a cancel or failure leaves it untouched.
     */
    private suspend fun writeLocalReplacing(dstPath: String, write: suspend (java.io.OutputStream) -> Unit) {
        if (ShizukuBridge.isProtectedAndroidDir(dstPath)) {
            writeProtectedThenReplace(dstPath) { part -> ShizukuBridge.openOutputStream(part).commitOnSuccess { write(it) } }
        } else {
            val dst = File(dstPath)
            if (dst.parentFile?.isDirectory != true) throw IOException("The folder for ${dst.name} isn't there")
            LocalStorage.replaceOnSuccess(dst) { part -> part.outputStream().use { write(it) } }
        }
    }

    private suspend fun writeProtectedThenReplace(dstPath: String, write: suspend (String) -> Unit) {
        if (ShizukuBridge.exists(dstPath) && ShizukuBridge.isDirectory(dstPath)) {
            throw IOException("A folder named ${FilePaths.name(dstPath)} already exists here")
        }
        // Never "delete the old file, then rename": a failed rename would lose it. PartialWrite parks it instead.
        PartialWrite.viaPartial(dstPath, shellSwapOps, write = write)
    }

    /**
     * Runs the blocking [block] that reads [res]. If the transfer is cancelled while the read is stuck waiting
     * for the NAS (stalled Wi-Fi, sleeping NAS), closing the response makes that read fail at once, so Cancel
     * doesn't have to wait for the socket timeout.
     */
    private suspend fun <T> closeWhenCancelled(res: okhttp3.Response, block: suspend () -> T): T = coroutineScope {
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { runCatching { res.close() } }
        }
        try {
            block()
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun downloadNasFolderToLocal(
        srcNasDir: String,
        destLocalRoot: String,
        dstProtected: Boolean,
        meter: ProgressMeter,
        manifest: MoveCleanup.Manifest? = null,
    ): Int {
        meter.emit(0, 0, 0L, 0L, FilePaths.name(srcNasDir), phase = "Scanning NAS folder…", force = true)
        val dirs = mutableListOf(destLocalRoot)
        val files = mutableListOf<Triple<String, String, Long>>() // (nasPath, localParentDir, size)
        var totalBytes = 0L
        val scanned = HashMap<String, FileEntry>()

        suspend fun collect(nasDir: String, localDir: String) {
            manifest?.dir(nasDir)
            for (child in nas.list(nasDir)) {
                if (!child.isDir) scanned[child.path] = child
                val safe = FilePaths.safeName(child.name)
                if (child.isDir) {
                    val subLocal = FilePaths.join(localDir, safe)
                    dirs += subLocal
                    collect(child.path, subLocal)
                } else {
                    files += Triple(child.path, localDir, child.size.coerceAtLeast(0L))
                    totalBytes += child.size.coerceAtLeast(0L)
                }
            }
        }

        collect(srcNasDir, destLocalRoot)
        for (d in dirs) {
            if (dstProtected) ShizukuBridge.mkdir(FilePaths.parent(d), FilePaths.name(d))
            else if (!File(d).isDirectory && !File(d).mkdirs()) throw IOException("Couldn't create the folder ${FilePaths.name(d)}")
        }

        val totalFiles = files.size.coerceAtLeast(1)
        var doneFiles = 0
        var doneBytes = 0L
        meter.emit(0, totalFiles, 0L, totalBytes, FilePaths.name(srcNasDir), force = true)

        for ((nasFile, localParent, size) in files) {
            val name = FilePaths.safeName(FilePaths.name(nasFile))
            meter.emit(doneFiles, totalFiles, doneBytes, totalBytes, name, force = true)
            downloadSingleNasFileToLocal(nasFile, localParent, name, dstProtected, ConflictPolicy.OVERWRITE, size) { delta ->
                doneBytes += delta
                meter.emit(doneFiles, totalFiles, doneBytes, totalBytes.coerceAtLeast(doneBytes), name)
            }
            scanned[nasFile]?.let { manifest?.copied(it) }
            doneFiles++
            meter.emit(doneFiles, totalFiles, doneBytes, totalBytes.coerceAtLeast(doneBytes), name, force = true)
        }
        return doneFiles
    }

    private suspend fun copySingleLocalFileToSaf(
        srcPath: String,
        tree: DocumentFile,
        fileName: String,
        srcProtected: Boolean,
        conflict: ConflictPolicy,
        onChunk: ((Long) -> Unit)? = null,
    ): String? {
        val siblings = tree.listFiles() // one listing for the conflict check and the leftover check
        val existing = siblings.firstOrNull { it.name == fileName }
        val targetName = when {
            existing == null -> fileName
            conflict == ConflictPolicy.SKIP -> return null
            conflict == ConflictPolicy.OVERWRITE -> {
                if (existing.isDirectory) throw IOException("A folder named $fileName already exists here")
                fileName
            }
            else -> FilePaths.nextAvailableName(fileName) { it.equals(fileName, ignoreCase = true) || tree.findFile(it) != null }
        }
        suspend fun copyInto(doc: DocumentFile) {
            val expected = if (srcProtected) ShizukuBridge.fileLength(srcPath) else File(srcPath).length()
            val inputStream = if (srcProtected) ShizukuBridge.openInputStream(srcPath) else FileInputStream(File(srcPath))
            StreamCheck.checked(inputStream, expected, fileName).use { inp ->
                ctx.contentResolver.openOutputStream(doc.uri)?.use { out ->
                    LocalStorage.copyStreamWithProgress(inp, out) { onChunk?.invoke(it) }
                } ?: throw IOException("Could not open SAF output stream")
            }
        }

        // Write a hidden .part document, then rename it over the real name (the old file is parked, not deleted,
        // until the new one is in place). A cancel or failure deletes only the .part.
        val docs = java.util.concurrent.ConcurrentHashMap<String, DocumentFile>()
        val ops = safSwapOps(tree, docs)
        val target = "/$targetName"
        val partial = PartialWrite.partialOf(target) // this copy's own temporary name; nothing else is removed
        val part = tree.createFile("application/octet-stream", FilePaths.name(partial))
            ?: throw IOException("Could not create $targetName in SAF folder")
        if (!supportsRename(part)) {
            // This provider can't rename, so a file can't be swapped in safely: never delete the old one first.
            part.delete()
            if (existing != null && targetName == fileName) {
                throw IOException("This folder's storage can't replace $fileName safely. Use Keep both, or delete the old file first.")
            }
            val created = tree.createFile(FileKind.mimeFromName(targetName), targetName)
                ?: throw IOException("Could not create $targetName in SAF folder")
            try {
                copyInto(created)
            } catch (t: Throwable) {
                PartialWrite.bestEffort("remove partial $targetName") { created.delete() }
                throw t
            }
            return created.uri.toString()
        }
        docs[partial] = part
        PartialWrite.viaPartial(target, ops, partial) { copyInto(part) }
        return (docs[target] ?: part).uri.toString()
    }

    /**
     * The folder in picked folder [tree] that a copy of folder [name] goes into, following [conflict]: Skip returns
     * null when it exists, Keep both makes "name (1)", Overwrite merges into the existing folder (files with the same
     * name are replaced, nothing else is touched). A file with that name is never replaced by a folder.
     */
    private fun resolveSafFolder(tree: DocumentFile, name: String, conflict: ConflictPolicy): DocumentFile? {
        val existing = tree.findFile(name) ?: return tree.createDirectory(name)
            ?: throw IOException("Could not create SAF folder $name")
        return when (conflict) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> existing.takeIf { it.isDirectory }
                ?: throw IOException("A file named $name is already there, so it wasn't replaced by a folder")
            ConflictPolicy.RENAME -> {
                val free = FilePaths.nextAvailableName(name) { it.equals(name, ignoreCase = true) || tree.findFile(it) != null }
                val made = tree.createDirectory(free) ?: throw IOException("Could not create SAF folder $free")
                // Some providers quietly rename again when a name is taken; that's still a new, separate folder
                made
            }
        }
    }

    /** Swap steps inside picked folder [tree] (paths are "/name"); [docs] remembers documents as they're renamed. */
    private fun safSwapOps(tree: DocumentFile, docs: MutableMap<String, DocumentFile> = java.util.concurrent.ConcurrentHashMap()): PartialWrite.Ops {
        fun doc(p: String) = docs[p] ?: tree.findFile(FilePaths.name(p))
        return PartialWrite.Ops(
            rename = { from, to ->
                val d = doc(from) ?: throw IOException("${FilePaths.name(from)} is gone")
                val want = FilePaths.name(to)
                if (!d.renameTo(want)) throw IOException("Could not rename to $want")
                // Most providers quietly pick "name (1)" when the name is taken: undo that and report it as taken.
                if (d.name != want && tree.findFile(want) != null) {
                    runCatching { d.renameTo(FilePaths.name(from)) }
                    throw IOException("$want already exists")
                }
                docs.remove(from)
                docs[to] = d
            },
            isDirOrNull = { p -> tree.findFile(FilePaths.name(p))?.isDirectory },
            remove = { p -> doc(p)?.let { d -> if (!d.delete()) throw IOException("Could not delete ${d.name}") } },
            owner = "saf:${tree.uri}",
        )
    }

    /** Swap steps for Android/data and other folders reached through the helper (Shizuku, built-in ADB, grants). */
    private val shellSwapOps = PartialWrite.Ops(
        rename = { from, to ->
            // Some backends quietly pick "name (1)" when the name is taken: refuse instead.
            if (ShizukuBridge.exists(to)) throw IOException("${FilePaths.name(to)} already exists")
            ShizukuBridge.rename(from, FilePaths.name(to))
        },
        isDirOrNull = { p -> if (!ShizukuBridge.exists(p)) null else ShizukuBridge.isDirectory(p) },
        remove = { ShizukuBridge.delete(it) },
        owner = "shell",
    )

    private fun opsForOwner(owner: String): PartialWrite.Ops? = when {
        owner == "shell" -> shellSwapOps
        owner.startsWith("saf:") -> DocumentFile.fromTreeUri(ctx, Uri.parse(owner.removePrefix("saf:")))?.let { safSwapOps(it) }
        owner.startsWith("remote:") -> remote.swapOpsFor(owner.removePrefix("remote:"))
        else -> null
    }

    /**
     * Finishes writes that were interrupted when Sorted was closed or killed mid-swap: puts parked old files back or
     * removes the leftovers they own. Storage that can't be reached yet (a server offline, the helper not running)
     * is tried again next start and before the next write there; Activity says so once.
     */
    suspend fun recoverInterruptedWrites() = withContext(Dispatchers.IO) {
        for (owner in SwapJournal.pending().map { it.owner }.distinct()) {
            val ops = opsForOwner(owner)
            if (ops != null) runCatching { PartialWrite.recoverAll(owner, ops) }
            for (e in SwapJournal.pending(owner).filter { !it.announced && it.phase == SwapJournal.Phase.PARKED }) {
                logRecovery(e, null)
                SwapJournal.markAnnounced(e.id)
            }
        }
    }

    /** One Activity line per recovery (null = still waiting for its storage). */
    fun logRecovery(e: SwapJournal.Entry, r: SwapJournal.Result?) {
        val name = FilePaths.name(e.dest)
        val (status, detail) = when (r) {
            SwapJournal.Result.CLEANED -> return
            SwapJournal.Result.RESTORED -> AuditStatus.UNDONE to "An overwrite was interrupted when Sorted closed: the old file was put back"
            SwapJournal.Result.FINISHED -> AuditStatus.DELETED to "An overwrite was interrupted after the new file was in place: removed the old copy it had set aside"
            SwapJournal.Result.AMBIGUOUS -> AuditStatus.FAILED to "An overwrite was interrupted and it isn't clear which file to keep: nothing was changed. The old file may be in ${FilePaths.name(e.backup)}"
            null -> AuditStatus.FAILED to "An overwrite was interrupted when Sorted closed: the old file is kept as ${FilePaths.name(e.backup)} and will be put back once this storage can be reached"
        }
        AppLog.i("Recovery", "$name: $detail")
        recoveryScope.launch {
            runCatching {
                com.shigarui.sorted.App.repo.logAudit(
                    com.shigarui.sorted.data.AuditLogEntity(
                        ruleId = "recovery", ruleName = "Interrupted write", sourcePath = e.backup, destPath = e.dest,
                        fileName = name, action = RuleAction.COPY.name, status = status.name, detail = detail,
                    )
                )
            }
        }
    }

    private val recoveryScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    private fun supportsRename(doc: DocumentFile): Boolean = runCatching {
        ctx.contentResolver.query(doc.uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
            c.moveToFirst() && (c.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0
        } ?: false
    }.getOrDefault(false)

    private suspend fun copyLocalFolderToSaf(
        srcDirPath: String,
        destDirDoc: DocumentFile,
        srcProtected: Boolean,
        meter: ProgressMeter,
        manifest: MoveCleanup.Manifest? = null,
    ): Int {
        meter.emit(0, 0, 0L, 0L, FilePaths.name(srcDirPath), phase = "Scanning folder…", force = true)
        var totalFiles = 0
        var totalBytes = 0L
        suspend fun scan(dir: String) {
            val children = if (srcProtected) ShizukuBridge.listDir(dir) else LocalStorage.listForTransfer(dir)
            for (c in children) {
                if (c.isDir) scan(c.path) else {
                    totalFiles++
                    totalBytes += c.size
                }
            }
        }
        scan(srcDirPath)

        var doneFiles = 0
        var doneBytes = 0L
        suspend fun walk(localDir: String, docDir: DocumentFile) {
            manifest?.dir(localDir)
            val children = if (srcProtected) ShizukuBridge.listDir(localDir) else LocalStorage.listForTransfer(localDir)
            for (child in children) {
                if (child.isDir) {
                    val existing = docDir.findFile(child.name)
                    if (existing != null && !existing.isDirectory) {
                        throw IOException("A file named ${child.name} is in the way of the folder with that name")
                    }
                    val subDoc = existing ?: docDir.createDirectory(child.name)
                        ?: throw IOException("Could not create SAF folder ${child.name}")
                    walk(child.path, subDoc)
                } else {
                    meter.emit(doneFiles, totalFiles.coerceAtLeast(1), doneBytes, totalBytes, child.name, force = true)
                    copySingleLocalFileToSaf(child.path, docDir, child.name, srcProtected, ConflictPolicy.OVERWRITE) { delta ->
                        doneBytes += delta
                        meter.emit(doneFiles, totalFiles.coerceAtLeast(1), doneBytes, totalBytes, child.name)
                    }
                    manifest?.copied(child)
                    doneFiles++
                    meter.emit(doneFiles, totalFiles.coerceAtLeast(1), doneBytes, totalBytes, child.name, force = true)
                }
            }
        }
        walk(srcDirPath, destDirDoc)
        return doneFiles
    }

    private suspend fun resolveNasDest(destDirPath: String, fileName: String, conflict: ConflictPolicy): String? {
        val normDir = FilePaths.normalizeDav(destDirPath)
        val direct = FilePaths.join(normDir, fileName)
        if (!nas.exists(direct)) return direct
        return when (conflict) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> direct
            ConflictPolicy.RENAME -> {
                val existingNames = nas.list(normDir).map { it.name }.toSet()
                keepBoth(normDir, fileName, existingNames) { !nas.exists(it) }
            }
        }
    }

    /** A "keep both" path in [dir] that the listing doesn't show and [isFree] confirms; gives up rather than reuse. */
    private suspend fun keepBoth(dir: String, name: String, listed: Set<String>, isFree: suspend (String) -> Boolean): String {
        val taken = listed.toMutableSet()
        repeat(20) {
            val path = FilePaths.join(dir, FilePaths.keepBothName(name, taken))
            if (isFree(path)) return path
            taken += FilePaths.name(path)
        }
        throw IOException("Couldn't find a free name for $name, so nothing was written")
    }
}

/** Folder name an archive extracts into: `photos.zip` -> `photos`, `src.tar.gz` -> `src`, `game.part1.rar` -> `game`. */
fun extractFolderName(archiveName: String): String {
    var n = FilePaths.name(archiveName)
    val lower = n.lowercase()
    for (suffix in listOf(".tar.gz", ".tar.bz2", ".tar.xz")) {
        if (lower.endsWith(suffix)) return n.dropLast(suffix.length).ifBlank { n }
    }
    n = FilePaths.baseName(n)
    return n.replace(Regex("""\.part0*1$""", RegexOption.IGNORE_CASE), "").ifBlank { n }
}

/** The local archives among marked entries (folders, other files, remote entries and 2nd+ RAR volumes are skipped). */
fun extractableArchives(files: List<FileEntry>): List<FileEntry> =
    files.filter { it.storage == StorageType.LOCAL && !it.isDir && com.shigarui.sorted.rules.RuleMatcher.isExtractableArchive(it.name) }

/**
 * One extract job per marked archive, each into its own folder inside [destDir] (`photos.zip` -> `<destDir>/photos`),
 * the same layout as the single-archive "Extract here". Existing files are kept (rename on conflict).
 */
fun extractJobsFor(files: List<FileEntry>, destDir: String): List<ExtractJobRequest> =
    extractableArchives(files).map { ExtractJobRequest(it.path, File(destDir, extractFolderName(it.name)).path) }
