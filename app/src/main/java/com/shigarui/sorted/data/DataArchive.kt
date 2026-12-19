package com.shigarui.sorted.data

import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.SafAndroidOverrides
import com.shigarui.sorted.storage.ShizukuAccessException
import com.shigarui.sorted.storage.ShizukuBridge
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal class DataBackupError(message: String) : IOException(message)

/** Sorted ZIPs contain explicit parent entries, including empty directories, in creation order. */
internal object DataArchive {
    private const val PREFIX = "Android/data/"
    private const val MARK = "Sorted Android/data v1"
    private const val MAX_ITEMS = 250_000
    private val unsafe = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

    data class Counts(val files: Int, val folders: Int, val skipped: Int = 0, val unavailable: Set<String> = emptySet())

    private fun checkName(name: String) {
        if (name.isBlank() || name != name.trim() || name == "." || name == ".." || unsafe.containsMatchIn(name)) {
            throw DataBackupError("Unsafe or unsupported file name in Android/data.")
        }
    }

    private fun checkPath(path: String) {
        if (path.length > 4000 || path.count { it == '/' } > 128) throw DataBackupError("Folder path is too long.")
        path.split('/').forEach(::checkName)
    }

    suspend fun export(tree: DataTree, selected: Set<String>, out: OutputStream, progress: (String) -> Unit): Counts {
        if (selected.isEmpty()) throw DataBackupError("Choose at least one item.")
        selected.forEach(::checkName)
        val roots = tree.list("").filter { it.name in selected }
        if (roots.map { it.name }.toSet() != selected) {
            throw DataBackupError("A selected item is missing. Check Deep Access or choose folders again.")
        }
        var files = 0
        var folders = 0
        val buffer = ByteArray(128 * 1024)
        ZipOutputStream(out.buffered()).use { zip ->
            zip.setComment(MARK)
            zip.setLevel(1)
            suspend fun add(parent: String, item: FileEntry) {
                currentCoroutineContext().ensureActive()
                checkName(item.name)
                val path = parent + item.name
                checkPath(path)
                if (files + folders >= MAX_ITEMS) throw DataBackupError("Too many items. Back up fewer folders at once.")
                val entry = ZipEntry(PREFIX + path + if (item.isDir) "/" else "")
                if (item.modifiedMs > 0) entry.time = item.modifiedMs
                zip.putNextEntry(entry)
                if (item.isDir) {
                    zip.closeEntry()
                    folders++
                    for (child in tree.list(path)) add("$path/", child)
                } else {
                    progress("Packing · $files files")
                    tree.read(path).use { copy(it, zip, buffer, item.size) }
                    zip.closeEntry()
                    files++
                }
            }
            for (item in roots) add("", item)
        }
        return Counts(files, folders)
    }

    /** Check the entire private staged copy before creating even the first destination directory. */
    suspend fun restore(tree: DataTree, file: File, available: Long, progress: (String) -> Unit): Counts {
        val buffer = ByteArray(128 * 1024)
        var files = 0
        var folders = 0
        var skipped = 0
        val unavailable = mutableSetOf<String>()
        ZipFile(file).use { zip ->
            if (zip.comment != MARK || zip.size() !in 1..MAX_ITEMS) throw DataBackupError("Choose a Sorted Android/data ZIP.")
            val seen = HashMap<String, Boolean>()
            var remaining = available
            for (entry in zip.entries()) {
                currentCoroutineContext().ensureActive()
                val path = entry.name.removePrefix(PREFIX).removeSuffix("/")
                checkPath(path)
                val parent = path.substringBeforeLast('/', "")
                if (!entry.name.startsWith(PREFIX) || seen.put(path, entry.isDirectory) != null ||
                    (parent.isNotEmpty() && seen[parent] != true) || entry.size < 0 ||
                    (entry.isDirectory && entry.size != 0L)
                ) throw DataBackupError("Invalid Android/data ZIP structure.")
                if (entry.size > remaining) throw DataBackupError("Not enough free space to restore this backup.")
                remaining -= entry.size
                progress("Checking ZIP · ${seen.size} items")
                zip.getInputStream(entry).use { copy(it, null, buffer, entry.size, entry.crc) }
            }
            for (entry in zip.entries()) {
                currentCoroutineContext().ensureActive()
                val path = entry.name.removePrefix(PREFIX).removeSuffix("/")
                progress("Restoring · $files files · $skipped skipped")
                if (path.substringBefore('/') in unavailable) continue
                if (entry.isDirectory) {
                    if ('/' !in path && !tree.prepareRoot(path)) {
                        unavailable += path
                        continue
                    }
                    tree.directory(path)
                    folders++
                } else if (tree.exists(path)) {
                    skipped++
                } else {
                    tree.create(path) { output ->
                        zip.getInputStream(entry).use { copy(it, output, buffer, entry.size, entry.crc) }
                    }
                    files++
                }
            }
        }
        return Counts(files, folders, skipped, unavailable)
    }

    private suspend fun copy(input: InputStream, out: OutputStream?, buffer: ByteArray, size: Long, crc: Long? = null) {
        val checksum = if (crc != null) CRC32() else null
        var remaining = size
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n == -1) break
            remaining -= n
            if (remaining < 0) break
            checksum?.update(buffer, 0, n)
            out?.write(buffer, 0, n)
        }
        if (remaining != 0L || checksum?.value != crc) throw DataBackupError(
            if (crc == null) "A file changed or could not be read completely. Close other apps and retry."
            else "Damaged backup. Size or checksum did not match."
        )
    }
}

/** Only relative paths validated by DataArchive reach this adapter. */
internal class DataTree(
    private val root: File,
    private val ownPackage: String,
    private val deep: Boolean,
    private val initializeOwn: () -> Unit = {},
) {
    private fun protectedPath(path: String) = deep && path.substringBefore('/') != ownPackage
    private fun local(path: String) = File(root, path).also {
        if (Files.isSymbolicLink(it.toPath())) throw DataBackupError("Links cannot be backed up or restored.")
    }

    suspend fun list(path: String): List<FileEntry> {
        if (protectedPath(path)) {
            try {
                return ShizukuBridge.listDir(File(root, path).path)
            } catch (e: ShizukuAccessException) {
                if (path.isNotEmpty()) throw e
                return SafAndroidOverrides.syntheticEntriesUnder(root.path).ifEmpty { throw e }
            }
        }
        val children = local(path).listFiles() ?: throw DataBackupError("Cannot read a folder. Check Storage & Deep Access.")
        return children.map { FileEntry(StorageType.LOCAL, it.path, it.name, it.isDirectory, it.length(), it.lastModified()) }
    }

    suspend fun read(path: String): InputStream =
        if (protectedPath(path)) ShizukuBridge.openInputStream(File(root, path).path) else local(path).inputStream()

    suspend fun exists(path: String): Boolean =
        if (protectedPath(path)) ShizukuBridge.exists(File(root, path).path) else local(path).exists()

    /** On scoped storage a package directory made by the shell can be unreadable by its owner. */
    suspend fun prepareRoot(name: String): Boolean {
        if (name == ownPackage) initializeOwn()
        return !protectedPath(name) || exists(name)
    }

    suspend fun directory(path: String) {
        val dir = File(root, path)
        if (protectedPath(path)) {
            if (!exists(path)) ShizukuBridge.mkdir(dir.parent!!, dir.name)
            if (ShizukuBridge.isDirectory(dir.path)) return
        } else if (local(path).isDirectory || dir.mkdir()) return
        throw DataBackupError("Cannot create a folder. Check for a conflicting file or missing access.")
    }

    /** Publish each file only once complete. Never request overwrite or delete a conflicting destination. */
    suspend fun create(path: String, write: suspend (OutputStream) -> Unit) {
        val dest = File(root, path)
        val part = File(dest.parentFile, ".sorted-${UUID.randomUUID()}.part")
        if (protectedPath(path)) {
            try {
                ShizukuBridge.openOutputStream(part.path).use { write(it) }
                currentCoroutineContext().ensureActive()
                if (exists(path)) throw DataBackupError("Destination changed during restore.")
                ShizukuBridge.rename(part.path, dest.name)
            } catch (e: Throwable) {
                withContext(NonCancellable) { runCatching { ShizukuBridge.delete(part.path) } }
                throw e
            }
        } else {
            val stream = Files.newOutputStream(part.toPath(), StandardOpenOption.CREATE_NEW)
            try {
                stream.use { write(it) }
                currentCoroutineContext().ensureActive()
                Files.move(part.toPath(), local(path).toPath())
            } finally {
                part.delete()
            }
        }
    }
}
