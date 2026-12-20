package com.shigarui.sorted.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.content.FileProvider
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.StorageType
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Local filesystem and SAF operations. */
object LocalStorage {

    fun defaultRoot(): String = Environment.getExternalStorageDirectory().absolutePath

    fun listLocal(dirPath: String): List<FileEntry> {
        val dir = File(dirPath)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val children = dir.listFiles() ?: return emptyList()
        return children.map { f ->
            FileEntry(
                storage = StorageType.LOCAL,
                path = f.absolutePath,
                name = f.name,
                isDir = f.isDirectory,
                size = if (f.isDirectory) 0L else f.length(),
                modifiedMs = f.lastModified(),
            )
        }
    }

    /** Every file under [dirPath] (see [RecursiveWalk] for the depth limit and the trash skip). */
    /** A folder listing for copy / move: an unreadable folder stops the transfer instead of looking empty. */
    fun listForTransfer(dirPath: String): List<FileEntry> {
        val dir = File(dirPath)
        val children = dir.listFiles() ?: throw IOException("Couldn't read the folder ${dir.name}, so nothing was copied or moved")
        return children.map { f ->
            FileEntry(StorageType.LOCAL, f.absolutePath, f.name, f.isDirectory, if (f.isDirectory) 0L else f.length(), f.lastModified())
        }
    }

    fun listLocalRecursive(dirPath: String, maxDepth: Int = RecursiveWalk.MAX_DEPTH): List<FileEntry> {
        val out = mutableListOf<FileEntry>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth) return
            val children = dir.listFiles() ?: return
            for (f in children) {
                if (f.isDirectory) {
                    if (!RecursiveWalk.skipFolder(f.name)) walk(f, depth + 1)
                } else {
                    out += FileEntry(
                        storage = StorageType.LOCAL,
                        path = f.absolutePath,
                        name = f.name,
                        isDir = false,
                        size = f.length(),
                        modifiedMs = f.lastModified(),
                    )
                }
            }
        }
        walk(File(dirPath), 0)
        return out
    }

    private val childColumns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)

    /** Read the whole listing in one provider call, including nested documents under the original grant. */
    fun listSaf(ctx: Context, treeUriString: String, localParent: String? = null): List<FileEntry> {
        val tree = Uri.parse(treeUriString)
        val parent = if (tree.pathSegments.size == 2 && tree.pathSegments[0] == "tree") DocumentsContract.getTreeDocumentId(tree)
            else DocumentsContract.getDocumentId(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val cursor = ctx.contentResolver.query(children, childColumns, null, null, null)
            ?: throw IOException("SAF folder unavailable")
        return cursor.use {
            readSafChildren(it, localParent) { id -> DocumentsContract.buildDocumentUriUsingTree(tree, id).toString() }
        }
    }

    internal fun readSafChildren(cursor: android.database.Cursor, localParent: String?, childUri: (String) -> String): List<FileEntry> {
        val id = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
        val name = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
        val type = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
        val size = cursor.getColumnIndex(Document.COLUMN_SIZE)
        val modified = cursor.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
        fun number(column: Int) = if (column < 0 || cursor.isNull(column)) 0L else cursor.getLong(column)
        return buildList {
            while (cursor.moveToNext()) {
                val n = cursor.getString(name) ?: continue
                val documentId = cursor.getString(id) ?: continue
                val mime = cursor.getString(type)
                val dir = mime == Document.MIME_TYPE_DIR
                val uri = if (localParent == null) childUri(documentId) else null
                add(FileEntry(
                    storage = if (uri == null) StorageType.LOCAL else StorageType.SAF,
                    path = uri ?: "$localParent/$n",
                    name = n,
                    isDir = dir,
                    size = if (dir) 0L else number(size),
                    modifiedMs = number(modified),
                    mimeType = if (dir) null else mime,
                    uriString = uri,
                ))
            }
        }
    }

    fun mkdirLocal(parentPath: String, name: String): File {
        val clean = FilePaths.safeName(name)
        val target = File(parentPath, clean)
        if (!target.exists() && !target.mkdirs()) {
            throw IOException("Could not create folder $clean")
        }
        return target
    }

    fun createEmptyFileLocal(parentPath: String, name: String): File {
        val clean = FilePaths.safeName(name)
        val target = File(parentPath, clean)
        if (!target.createNewFile()) throw IOException("File already exists: $clean")
        return target
    }

    fun renameLocal(path: String, newName: String): File {
        val src = File(path)
        val clean = FilePaths.safeName(newName)
        val dst = File(src.parentFile, clean)
        if (dst.exists()) throw IOException("Already exists: $clean")
        if (!src.renameTo(dst)) throw IOException("Could not rename ${src.name}")
        return dst
    }

    fun deleteLocal(path: String) {
        val target = File(path)
        if (!target.exists()) return
        val ok = if (target.isDirectory) target.deleteRecursively() else target.delete()
        if (!ok) throw IOException("Could not delete ${target.name}")
    }

    fun resolveLocalDestination(destDir: File, fileName: String, conflict: ConflictPolicy): File? {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IOException("Could not create destination folder ${destDir.absolutePath}")
        }
        val direct = File(destDir, fileName)
        if (!direct.exists()) return direct
        return when (conflict) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> direct
            ConflictPolicy.RENAME -> {
                val chosen = FilePaths.nextAvailableName(fileName) { File(destDir, it).exists() }
                File(destDir, chosen)
            }
        }
    }

    /**
     * Fills [dst] without ever exposing or damaging it halfway: [write] fills a hidden `.part` sibling, which is moved
     * over [dst] only once it completed. If [write] fails or the transfer is cancelled the `.part` file is deleted and
     * whatever was at [dst] before (an existing file being overwritten) is untouched.
     */
    suspend fun replaceOnSuccess(dst: File, write: suspend (File) -> Unit) = TargetLocks.withTarget("local:" + dst.absolutePath) {
        if (dst.isDirectory) throw IOException("A folder named ${dst.name} already exists here")
        val part = newPart(dst)
        try {
            write(part)
            Files.move(part.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            runCatching { part.delete() }
            throw t
        }
    }

    /** A temporary file next to [dst] that belongs to this write only (created here, never an existing one). */
    private fun newPart(dst: File): File {
        val part = File(dst.parentFile, FilePaths.partName(dst.name))
        if (!part.createNewFile()) throw IOException("Couldn't start writing ${dst.name} (temporary file already there)")
        return part
    }

    fun copyStreamWithProgress(input: InputStream, output: OutputStream, onChunk: (Long) -> Unit): Long {
        val buf = ByteArray(128 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) {
                output.write(buf, 0, n)
                total += n
                onChunk(n.toLong())
            }
        }
        return total
    }

    /** FAT32 drives can't hold a file of 4 GB or more; say so instead of a bare "File too large". */
    internal fun fatLimitHint(e: IOException, size: Long): IOException =
        if (size >= FAT32_MAX_FILE && (e.message?.contains("too large", ignoreCase = true) == true ||
                e.message?.contains("EFBIG", ignoreCase = true) == true)
        ) IOException("This file is 4 GB or more and the drive is probably FAT32, which can't hold it. Format the drive as exFAT, or keep this file on the phone.", e)
        else e

    private const val FAT32_MAX_FILE = 4L * 1024 * 1024 * 1024 - 1

    /** Refuses putting a folder inside itself or one of its own folders (that used to delete both copies). */
    fun checkNotIntoItself(src: File, destDir: File) {
        fun canon(f: File) = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
        if (FilePaths.isSameOrInside(canon(destDir), canon(src))) {
            throw IOException("Can't put \u201c${src.name}\u201d inside itself. Pick a folder outside it.")
        }
    }

    /**
     * Writes [dst] through a hidden `.part` file that replaces it only once [write] has finished, so cancelling, a
     * full drive or a pulled card never damages what was there before. Never swaps a folder for a file.
     */
    private fun writeStaged(dst: File, write: (File) -> Unit) = TargetLocks.withTargetBlocking("local:" + dst.absolutePath) {
        if (dst.isDirectory) throw IOException("A folder named ${dst.name} is already there, so it wasn't replaced")
        val part = newPart(dst)
        try {
            write(part)
            Files.move(part.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            runCatching { part.delete() }
            throw t
        }
    }

    /** Copies one file into [dst] (staged), checks the length and keeps the date. */
    private fun copyOneFile(src: File, dst: File, onChunk: (Long) -> Unit) {
        val expected = src.length()
        try {
            writeStaged(dst) { part ->
                val copied = src.inputStream().use { inp -> part.outputStream().use { out -> copyStreamWithProgress(inp, out, onChunk) } }
                if (copied != expected) throw IOException("${src.name} changed or was cut short while copying ($copied of $expected bytes)")
                part.setLastModified(src.lastModified())
            }
        } catch (e: IOException) {
            throw fatLimitHint(e, expected)
        }
    }

    /** A folder listing for copying: unreadable means stop, never "empty". */
    private fun strictList(dir: File): Array<File> =
        dir.listFiles() ?: throw IOException("Couldn't read the folder ${dir.name}, so nothing was copied or moved")

    /** Copies a local file or directory into [destDirPath]. Returns the created file or null if skipped. */
    fun copyLocal(
        srcPath: String,
        destDirPath: String,
        conflict: ConflictPolicy = ConflictPolicy.RENAME,
        onFileProgress: ((doneFiles: Int, totalFiles: Int, bytesDone: Long, totalBytes: Long, currentName: String) -> Unit)? = null,
    ): File? = copyLocal(srcPath, destDirPath, conflict, onFileProgress, manifest = null)

    private fun copyLocal(
        srcPath: String,
        destDirPath: String,
        conflict: ConflictPolicy,
        onFileProgress: ((doneFiles: Int, totalFiles: Int, bytesDone: Long, totalBytes: Long, currentName: String) -> Unit)?,
        manifest: MoveCleanup.Manifest?,
    ): File? {
        val src = File(srcPath)
        if (!src.exists()) throw IOException("Source does not exist: ${src.name}")
        checkNotIntoItself(src, File(destDirPath))
        val dst = resolveLocalDestination(File(destDirPath), src.name, conflict) ?: return null
        if (src.absolutePath == dst.absolutePath) return dst
        if (src.isDirectory) {
            if (dst.exists() && !dst.isDirectory) throw IOException("A file named ${dst.name} is already there, so it wasn't replaced by a folder")
            val files = mutableListOf<Pair<File, File>>()
            val dirs = mutableListOf(dst)
            var totalBytes = 0L
            val scanned = HashMap<File, Pair<Long, Long>>()
            fun collect(s: File, d: File) {
                manifest?.dir(s.absolutePath)
                strictList(s).forEach { child ->
                    if (!child.isDirectory) scanned[child] = child.length() to child.lastModified()
                    val out = File(d, child.name)
                    if (child.isDirectory) {
                        dirs += out
                        collect(child, out)
                    } else {
                        files += child to out
                        totalBytes += child.length()
                    }
                }
            }
            collect(src, dst)
            dirs.forEach { if (!it.isDirectory && !it.mkdirs()) throw IOException("Couldn't create the folder ${it.name}") }
            val totalFiles = files.size.coerceAtLeast(1)
            var doneFiles = 0
            var bytesDone = 0L
            onFileProgress?.invoke(0, totalFiles, 0L, totalBytes, src.name)
            for ((sFile, dFile) in files) {
                copyOneFile(sFile, dFile) { delta ->
                    bytesDone += delta
                    onFileProgress?.invoke(doneFiles, totalFiles, bytesDone, totalBytes, sFile.name)
                }
                scanned[sFile]?.let { (size, modified) -> manifest?.copied(sFile.absolutePath, size, modified) }
                doneFiles++
                onFileProgress?.invoke(doneFiles, totalFiles, bytesDone, totalBytes, sFile.name)
            }
        } else {
            val totalBytes = src.length()
            var bytesDone = 0L
            val scannedModified = src.lastModified()
            onFileProgress?.invoke(0, 1, 0L, totalBytes, src.name)
            copyOneFile(src, dst) { delta ->
                bytesDone += delta
                onFileProgress?.invoke(0, 1, bytesDone, totalBytes, src.name)
            }
            manifest?.copied(src.absolutePath, totalBytes, scannedModified)
            onFileProgress?.invoke(1, 1, totalBytes, totalBytes, src.name)
        }
        return dst
    }

    /** Moves a local file or directory into [destDirPath] (fast atomic rename when possible, else copy+delete). */
    fun moveLocal(
        srcPath: String,
        destDirPath: String,
        conflict: ConflictPolicy = ConflictPolicy.RENAME,
        onFileProgress: ((doneFiles: Int, totalFiles: Int, bytesDone: Long, totalBytes: Long, currentName: String) -> Unit)? = null,
        onKept: ((Int) -> Unit)? = null,
    ): File? {
        val src = File(srcPath)
        if (!src.exists()) throw IOException("Source does not exist: ${src.name}")
        val destDir = File(destDirPath)
        checkNotIntoItself(src, destDir)
        if (src.parentFile?.absolutePath == destDir.absolutePath) return src
        val dst = resolveLocalDestination(destDir, src.name, conflict) ?: return null
        if (dst.exists()) {
            // Overwrite: never delete what's there first. Files are swapped in one step; folders are merged.
            val result = when {
                src.isDirectory && dst.isDirectory -> mergeInto(src, dst, onFileProgress, onKept)
                src.isFile && dst.isFile -> replaceFile(src, dst, onFileProgress, onKept)
                dst.isDirectory -> throw IOException("A folder named ${dst.name} is already there, so it wasn't replaced by a file")
                else -> throw IOException("A file named ${dst.name} is already there, so it wasn't replaced by a folder")
            }
            val sz = if (result.isDirectory) 0L else result.length()
            onFileProgress?.invoke(1, 1, sz, sz, result.name)
            return result
        }
        if (src.renameTo(dst)) {
            val sz = if (dst.isDirectory) 0L else dst.length()
            onFileProgress?.invoke(1, 1, sz, sz, dst.name)
            return dst
        }
        // Across drives: copy everything, then remove only the originals that were copied and haven't changed since
        val manifest = MoveCleanup.Manifest()
        val copied = copyLocal(srcPath, destDirPath, conflict, onFileProgress, manifest) ?: return null
        val kept = removeMovedOriginals(manifest)
        if (kept > 0) onKept?.invoke(kept)
        return copied
    }

    /** [MoveCleanup] for plain phone storage, without coroutines; returns how many originals stayed. */
    internal fun removeMovedOriginals(manifest: MoveCleanup.Manifest): Int {
        var kept = 0
        for (c in manifest.files) {
            val f = File(c.path)
            if (!f.exists()) continue
            val now = FileEntry(StorageType.LOCAL, c.path, f.name, f.isDirectory, if (f.isDirectory) 0L else f.length(), f.lastModified())
            if (!MoveCleanup.unchanged(c, now) || !f.delete()) kept++
        }
        var folderKept = false
        for (d in MoveCleanup.deepestFirst(manifest.dirs)) {
            val dir = File(d)
            if (dir.exists() && (dir.list()?.isEmpty() != true || !dir.delete())) folderKept = true
        }
        return MoveCleanup.Result(0, kept, folderKept).leftBehind
    }

    /** Moves file [src] over file [dst]: an atomic rename on the same drive, else a staged copy, then removes [src]. */
    private fun replaceFile(src: File, dst: File, progress: ((Int, Int, Long, Long, String) -> Unit)?, kept: ((Int) -> Unit)?): File {
        val renamed = runCatching {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }.isSuccess
        if (!renamed) {
            val was = MoveCleanup.Copied(src.absolutePath, src.length(), src.lastModified())
            var sent = 0L
            copyOneFile(src, dst) { chunk -> sent += chunk; progress?.invoke(0, 1, sent, was.size, src.name) }
            val count = removeMovedOriginals(MoveCleanup.Manifest().apply { files += was })
            if (count > 0) kept?.invoke(count)
        }
        return dst
    }

    /** Moves everything in folder [src] into the existing folder [dst], replacing same-named files one by one. */
    private fun mergeInto(src: File, dst: File, progress: ((Int, Int, Long, Long, String) -> Unit)?, kept: ((Int) -> Unit)?): File {
        for (child in strictList(src)) moveLocal(child.path, dst.path, ConflictPolicy.OVERWRITE, progress, kept)
        if (src.list()?.isEmpty() == true) src.delete()
        return dst
    }

    fun zipLocal(sourcePaths: List<String>, destZipPath: String): File {
        val outFile = File(destZipPath)
        outFile.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { zos ->
            fun add(file: File, basePrefix: String) {
                val entryName = if (basePrefix.isEmpty()) file.name else "$basePrefix/${file.name}"
                if (file.isDirectory) {
                    val children = file.listFiles() ?: emptyArray()
                    if (children.isEmpty()) {
                        zos.putNextEntry(ZipEntry("$entryName/"))
                        zos.closeEntry()
                    } else {
                        children.forEach { add(it, entryName) }
                    }
                } else {
                    zos.putNextEntry(ZipEntry(entryName))
                    BufferedInputStream(FileInputStream(file)).use { it.copyTo(zos, 64 * 1024) }
                    zos.closeEntry()
                }
            }
            sourcePaths.map { File(it) }.filter { it.exists() }.forEach { add(it, "") }
        }
        return outFile
    }

    fun unzipLocal(zipPath: String, destDirPath: String): Int {
        val destDir = File(destDirPath).apply { mkdirs() }
        val canonicalDest = destDir.canonicalPath + File.separator
        var count = 0
        ZipInputStream(BufferedInputStream(FileInputStream(zipPath))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val out = File(destDir, entry.name)
                // Guard against Zip Slip path traversal
                if (!out.canonicalPath.startsWith(canonicalDest)) {
                    throw IOException("Blocked unsafe zip entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(out)).use { zis.copyTo(it, 64 * 1024) }
                    count++
                }
                zis.closeEntry()
            }
        }
        return count
    }

    fun searchLocal(rootPath: String, query: SearchQuery, maxResults: Int = 500): List<FileEntry> {
        if (query.isEmpty) return emptyList()
        val results = mutableListOf<FileEntry>()
        fun walk(dir: File, depth: Int) {
            if (depth > 8 || results.size >= maxResults) return
            val children = dir.listFiles() ?: return
            for (f in children) {
                if (results.size >= maxResults) return
                val isDir = f.isDirectory
                val entry = FileEntry(
                    storage = StorageType.LOCAL,
                    path = f.absolutePath,
                    name = f.name,
                    isDir = isDir,
                    size = if (isDir) 0L else f.length(),
                    modifiedMs = f.lastModified(),
                )
                if (query.matches(entry)) results += entry
                if (f.isDirectory && !f.name.startsWith(".")) {
                    walk(f, depth + 1)
                }
            }
        }
        walk(File(rootPath), 0)
        return results
    }

    fun computeFolderStats(path: String): Pair<Int, Long> {
        val root = File(path)
        if (!root.exists()) return 0 to 0L
        if (!root.isDirectory) return 1 to root.length()
        var files = 0
        var bytes = 0L
        fun walk(d: File, depth: Int) {
            if (depth > 10) return
            d.listFiles()?.forEach { f ->
                if (f.isDirectory) walk(f, depth + 1) else {
                    files++
                    bytes += f.length()
                }
            }
        }
        walk(root, 0)
        return files to bytes
    }

    fun needsStaging(ctx: Context, entry: FileEntry): Boolean = try {
        FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(entry.path))
        false
    } catch (_: IllegalArgumentException) { true }

    fun openLocalFile(ctx: Context, entry: FileEntry) {
        val file = File(entry.path)
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, entry.mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(Intent.createChooser(intent, "Open ${entry.name}"))
    }

    fun shareLocalFile(ctx: Context, entry: FileEntry) {
        val file = File(entry.path)
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = entry.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, entry.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(Intent.createChooser(intent, "Share ${entry.name}"))
    }
}
