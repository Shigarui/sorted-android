package com.shigarui.sorted.storage

import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.StorageType
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class ArchiveFormat(val label: String) {
    ZIP("ZIP"), RAR("RAR"), SEVEN_Z("7z"), TAR("TAR"),
    TAR_GZ("TAR.GZ"), TAR_BZ2("TAR.BZ2"), TAR_XZ("TAR.XZ");

    companion object {
        fun detect(path: String): ArchiveFormat? {
            val lower = path.lowercase()
            return when {
                lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> TAR_GZ
                lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") -> TAR_BZ2
                lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> TAR_XZ
                lower.endsWith(".tar") -> TAR
                lower.endsWith(".zip") -> ZIP
                lower.endsWith(".rar") -> RAR
                lower.endsWith(".7z") -> SEVEN_Z
                lower.endsWith(".gz") -> TAR_GZ
                lower.endsWith(".bz2") -> TAR_BZ2
                lower.endsWith(".xz") -> TAR_XZ
                else -> null
            }
        }
    }
}

enum class CompressionLevel(val label: String, val deflateLevel: Int) {
    STORE("Store (no compression)", Deflater.NO_COMPRESSION),
    FASTEST("Fastest", Deflater.BEST_SPEED),
    NORMAL("Normal", Deflater.DEFAULT_COMPRESSION),
    BEST("Best (smallest)", Deflater.BEST_COMPRESSION);
}

data class ArchiveEntry(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val compressedSize: Long = 0L,
    val modifiedMs: Long = 0L,
)

data class ArchiveOverwriteMode(val label: String) {
    companion object {
        val ASK = ArchiveOverwriteMode("Ask before overwrite")
        val OVERWRITE = ArchiveOverwriteMode("Overwrite without asking")
        val SKIP = ArchiveOverwriteMode("Skip existing files")

        fun toConflictPolicy(mode: ArchiveOverwriteMode): ConflictPolicy = when (mode) {
            OVERWRITE -> ConflictPolicy.OVERWRITE
            SKIP -> ConflictPolicy.SKIP
            else -> ConflictPolicy.RENAME
        }
    }
}

object ArchiveFs {

    fun isBrowsableArchive(name: String): Boolean {
        val lower = name.lowercase()
        return FileKind.BROWSABLE_ARCHIVE_EXT.any { ext ->
            lower.endsWith(".$ext") || (ext.contains('.') && lower.endsWith(".$ext"))
        }
    }

    fun listArchive(archivePath: String, internalPath: String = ""): List<FileEntry> {
        val format = ArchiveFormat.detect(archivePath) ?: throw IOException("Unsupported archive format")
        val allEntries = when (format) {
            ArchiveFormat.ZIP -> listZip(archivePath)
            ArchiveFormat.RAR -> listRar(archivePath)
            ArchiveFormat.SEVEN_Z -> list7z(archivePath)
            ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ ->
                listTar(archivePath, format)
        }
        return filterForDirectory(allEntries, internalPath)
    }

    fun extractSingleToCache(archivePath: String, entryPath: String, cacheDir: File, limit: Long = Long.MAX_VALUE, check: () -> Unit = {}): File {
        val format = ArchiveFormat.detect(archivePath) ?: throw IOException("Unsupported archive format")
        val outDir = File(cacheDir, "archive_open").apply { mkdirs() }
        outDir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.deleteRecursively() }
        val outFile = File(outDir, FilePaths.safeName(FilePaths.name(entryPath)))
        when (format) {
            ArchiveFormat.ZIP -> extractZipEntry(archivePath, entryPath, outFile, limit, check)
            ArchiveFormat.RAR -> extractRarEntry(archivePath, entryPath, outFile, limit, check)
            ArchiveFormat.SEVEN_Z -> extract7zEntry(archivePath, entryPath, outFile, limit, check)
            ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ ->
                extractTarEntry(archivePath, entryPath, outFile, format, limit, check)
        }
        return outFile
    }

    fun extractAll(
        archivePath: String,
        destDir: String,
        conflict: ConflictPolicy = ConflictPolicy.RENAME,
        onProgress: ((doneFiles: Int, totalFiles: Int, currentName: String) -> Unit)? = null,
        onBytes: ((bytesDone: Long, totalBytes: Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
    ): Int {
        val format = ArchiveFormat.detect(archivePath) ?: throw IOException("Unsupported archive format")
        val dest = File(destDir).apply { mkdirs() }
        val canonicalDest = dest.canonicalPath + File.separator
        val progress: ((Int, Int, String) -> Unit) = { done, total, name ->
            if (isCancelled()) throw java.util.concurrent.CancellationException("Extraction cancelled")
            onProgress?.invoke(done, total, name)
        }
        return when (format) {
            ArchiveFormat.ZIP -> extractAllZip(archivePath, dest, canonicalDest, conflict, progress, onBytes, isCancelled)
            ArchiveFormat.RAR -> extractAllRar(archivePath, dest, canonicalDest, conflict, progress, onBytes, isCancelled)
            ArchiveFormat.SEVEN_Z -> extractAll7z(archivePath, dest, canonicalDest, conflict, progress, onBytes, isCancelled)
            ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ ->
                extractAllTar(archivePath, dest, canonicalDest, conflict, progress, format, onBytes, isCancelled)
        }
    }

    fun extractSelected(
        archivePath: String,
        entries: List<String>,
        destDir: String,
        conflict: ConflictPolicy = ConflictPolicy.RENAME,
        onProgress: ((doneFiles: Int, totalFiles: Int, currentName: String) -> Unit)? = null,
    ): Int {
        val format = ArchiveFormat.detect(archivePath) ?: throw IOException("Unsupported archive format")
        val dest = File(destDir).apply { mkdirs() }
        val canonicalDest = dest.canonicalPath + File.separator
        val wanted = entries.toSet()
        val total = entries.size
        var done = 0
        when (format) {
            ArchiveFormat.ZIP -> {
                ZipInputStream(BufferedInputStream(FileInputStream(archivePath))).use { zis ->
                    while (true) {
                        val e = zis.nextEntry ?: break
                        if (e.name in wanted || wanted.any { e.name.startsWith("$it/") }) {
                            val out = File(dest, e.name)
                            zipSlipGuard(out, canonicalDest)
                            resolveConflict(out, conflict)?.let { target ->
                                if (e.isDirectory) {
                                    target.mkdirs()
                                } else {
                                    target.parentFile?.mkdirs()
                    staged(target, conflict) { part ->
                                        BufferedOutputStream(FileOutputStream(part)).use { zis.copyTo(it, 64 * 1024) }
                    }
                                    done++
                                    onProgress?.invoke(done, total, target.name)
                                }
                            }
                        }
                        zis.closeEntry()
                    }
                }
            }
            else -> {
                val candidates = when (format) {
                    ArchiveFormat.RAR -> listRar(archivePath)
                    ArchiveFormat.SEVEN_Z -> list7z(archivePath)
                    else -> listTar(archivePath, format)
                }
                for (entry in candidates.filter { item -> !item.isDir && (item.path in wanted || wanted.any { item.path.startsWith("$it/") }) }) {
                    val entryPath = entry.path
                    val outFile = File(dest, entryPath)
                    zipSlipGuard(outFile, canonicalDest)
                    resolveConflict(outFile, conflict)?.let { target ->
                        target.parentFile?.mkdirs()
                    staged(target, conflict) { part ->
                            when (format) {
                                ArchiveFormat.RAR -> extractRarEntry(archivePath, entryPath, part)
                                ArchiveFormat.SEVEN_Z -> extract7zEntry(archivePath, entryPath, part)
                                else -> extractTarEntry(archivePath, entryPath, part, format)
                            }
                    }
                        done++
                        onProgress?.invoke(done, total, target.name)
                    }
                }
            }
        }
        return done
    }

    fun createZip(
        sourcePaths: List<String>,
        destZipPath: String,
        level: CompressionLevel = CompressionLevel.NORMAL,
        password: String? = null,
        onProgress: ((doneFiles: Int, totalFiles: Int, currentName: String) -> Unit)? = null,
        onBytes: ((bytesDone: Long, totalBytes: Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
    ): File {
        val outFile = File(destZipPath)
        outFile.parentFile?.mkdirs()
        val totalFiles = countFiles(sourcePaths)
        val totalBytes = sourcePaths.sumOf { p -> File(p).walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        var done = 0
        var bytesDone = 0L
        val buf = ByteArray(64 * 1024)
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { zos ->
                zos.setLevel(level.deflateLevel)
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
                        zos.putNextEntry(ZipEntry(entryName).apply {
                            time = file.lastModified()
                        })
                        BufferedInputStream(FileInputStream(file)).use { input ->
                            while (true) {
                                if (isCancelled()) throw java.util.concurrent.CancellationException("Zip cancelled")
                                val n = input.read(buf)
                                if (n < 0) break
                                zos.write(buf, 0, n)
                                bytesDone += n
                                onBytes?.invoke(bytesDone, totalBytes)
                            }
                        }
                        zos.closeEntry()
                        done++
                        onProgress?.invoke(done, totalFiles, file.name)
                    }
                }
                sourcePaths.map { File(it) }.filter { it.exists() }.forEach { add(it, "") }
            }
        } catch (e: Throwable) {
            outFile.delete()
            throw e
        }
        AppLog.i("Archive", "Created ZIP: ${outFile.name} ($done files, level=${level.label})")
        return outFile
    }

    // ------------------------------------------------------------------ ZIP

    private fun listZip(path: String): List<ArchiveEntry> {
        val entries = mutableListOf<ArchiveEntry>()
        ZipInputStream(BufferedInputStream(FileInputStream(path))).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                entries += ArchiveEntry(
                    path = e.name.trimEnd('/'),
                    name = FilePaths.name(e.name.trimEnd('/')),
                    isDir = e.isDirectory,
                    size = e.size.coerceAtLeast(0L),
                    compressedSize = e.compressedSize.coerceAtLeast(0L),
                    modifiedMs = e.time.coerceAtLeast(0L),
                )
                zis.closeEntry()
            }
        }
        return entries
    }

    private fun limited(file: File, limit: Long, check: () -> Unit) = object : java.io.OutputStream() {
        private val out = file.outputStream()
        var remaining = limit
        override fun write(b: Int) { check(); if (--remaining < 0) throw IOException("Document too large"); out.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            check()
            remaining -= len
            if (remaining < 0) throw IOException("Document too large")
            out.write(b, off, len)
        }
        override fun close() = out.close()
    }

    private fun extractZipEntry(archivePath: String, entryPath: String, outFile: File, limit: Long = Long.MAX_VALUE, check: () -> Unit = {}) {
        ZipInputStream(BufferedInputStream(FileInputStream(archivePath))).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: throw IOException("Entry not found in archive: $entryPath")
                if (e.name.trimEnd('/') == entryPath) {
                    outFile.parentFile?.mkdirs()
                    BufferedOutputStream(limited(outFile, limit, check)).use { zis.copyTo(it, 64 * 1024) }
                    return
                }
                zis.closeEntry()
            }
        }
    }

    private inline fun staged(target: File, policy: ConflictPolicy, write: (File) -> Unit) {
        val tmp = File.createTempFile(".sorted-extract-", ".tmp", target.parentFile)
        try {
            write(tmp)
            commitEntry(tmp, target, policy)
        } finally { tmp.delete() }
    }

    internal fun commitEntry(tmp: File, target: File, policy: ConflictPolicy) {
        if (policy == ConflictPolicy.OVERWRITE)
            java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        else java.nio.file.Files.move(tmp.toPath(), target.toPath())
    }

    // Use a sibling temporary file so cancelling a large entry cannot publish a partial file.
    private fun copyEntry(input: java.io.InputStream, target: File, buffer: ByteArray,
                          policy: ConflictPolicy, cancelled: () -> Boolean, progress: (Int) -> Unit) {
        val temp = File.createTempFile(".sorted-extract-", ".tmp", target.parentFile)
        try {
            temp.outputStream().use { out ->
                while (true) {
                    if (cancelled()) throw java.util.concurrent.CancellationException("Extraction cancelled")
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    progress(n)
                }
            }
            if (cancelled()) throw java.util.concurrent.CancellationException("Extraction cancelled")
            commitEntry(temp, target, policy)
        } finally { temp.delete() }
    }

    private fun extractAllZip(
        archivePath: String,
        dest: File,
        canonicalDest: String,
        conflict: ConflictPolicy,
        onProgress: ((Int, Int, String) -> Unit)?,
        onBytes: ((Long, Long) -> Unit)?,
        isCancelled: () -> Boolean,
    ): Int {
        // Central directory metadata avoids decompressing the whole ZIP twice.
        val sizes = java.util.zip.ZipFile(archivePath).use { zip ->
            zip.entries().asSequence().filterNot { it.isDirectory }.map { it.size.coerceAtLeast(0L) }.toList()
        }
        val totalFiles = sizes.size
        val totalBytes = sizes.sum()
        var bytesDone = 0L
        val buffer = ByteArray(128 * 1024)
        var done = 0
        ZipInputStream(BufferedInputStream(FileInputStream(archivePath))).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                val out = File(dest, e.name)
                zipSlipGuard(out, canonicalDest)
                resolveConflict(out, conflict)?.let { target ->
                    if (e.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        onProgress?.invoke(done, totalFiles, target.name)
                        copyEntry(zis, target, buffer, conflict, isCancelled) { n ->
                            bytesDone += n
                            onBytes?.invoke(bytesDone, totalBytes)
                        }
                        done++
                        onProgress?.invoke(done, totalFiles, target.name)
                    }
                }
                zis.closeEntry()
            }
        }
        return done
    }

    // Native 7-Zip JNI dispatch flag (NativeArchive handles the actual calls).
    // Falls back to pure-Java (commons-compress / junrar) if native lib unavailable.
    @Volatile private var nativeFailed = false

    // ------------------------------------------------------------------ RAR

    private fun listRar(path: String): List<ArchiveEntry> {
        if (!nativeFailed) try { return NativeArchive.list(path) }
            catch (_: LinkageError) { nativeFailed = true; AppLog.w("ArchiveFs", "Native 7z unavailable, using Java fallback") }
        val entries = mutableListOf<ArchiveEntry>()
        try {
            Archive(FileInputStream(path)).use { archive ->
                for (fh in archive.fileHeaders) {
                    val name = fh.fileName.replace('\\', '/')
                    entries += ArchiveEntry(
                        path = name.trimEnd('/'),
                        name = FilePaths.name(name.trimEnd('/')),
                        isDir = fh.isDirectory,
                        size = fh.fullUnpackSize,
                        compressedSize = fh.fullPackSize,
                        modifiedMs = fh.mTime?.time ?: 0L,
                    )
                }
            }
        } catch (_: OutOfMemoryError) {
            throw IOException(
                "This RAR archive is too large to open on this device — " +
                    "try extracting on a PC instead."
            )
        }
        return entries
    }

    private fun extractRarEntry(archivePath: String, entryPath: String, outFile: File, limit: Long = Long.MAX_VALUE, check: () -> Unit = {}) {
        if (limit == Long.MAX_VALUE && !nativeFailed) try { return NativeArchive.extractEntry(archivePath, entryPath, outFile) }
            catch (_: LinkageError) { nativeFailed = true }
        try {
            Archive(FileInputStream(archivePath)).use { archive ->
                for (fh in archive.fileHeaders) {
                    val name = fh.fileName.replace('\\', '/').trimEnd('/')
                    if (name == entryPath) {
                        outFile.parentFile?.mkdirs()
                        limited(outFile, limit, check).use { archive.extractFile(fh, it) }
                        return
                    }
                }
            }
        } catch (_: OutOfMemoryError) {
            throw IOException(
                "This RAR archive is too large to extract on this device — " +
                    "try extracting on a PC instead."
            )
        }
        throw IOException("Entry not found in RAR: $entryPath")
    }

    private fun extractAllRar(
        archivePath: String,
        dest: File,
        canonicalDest: String,
        conflict: ConflictPolicy,
        onProgress: ((Int, Int, String) -> Unit)?,
        onBytes: ((Long, Long) -> Unit)?,
        isCancelled: () -> Boolean,
    ): Int {
        if (!nativeFailed) try { return NativeArchive.extractAll(archivePath, dest, canonicalDest, conflict, onProgress, onBytes, isCancelled) }
            catch (_: LinkageError) { nativeFailed = true }
        try {
            val headers = mutableListOf<FileHeader>()
            Archive(FileInputStream(archivePath)).use { archive ->
                headers.addAll(archive.fileHeaders)
            }
            val totalFiles = headers.count { !it.isDirectory }
            var done = 0
            Archive(FileInputStream(archivePath)).use { archive ->
                for (fh in archive.fileHeaders) {
                    val name = fh.fileName.replace('\\', '/')
                    val out = File(dest, name)
                    zipSlipGuard(out, canonicalDest)
                    resolveConflict(out, conflict)?.let { target ->
                        if (fh.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                    staged(target, conflict) { part ->
                                FileOutputStream(part).use { archive.extractFile(fh, it) }
                    }
                            done++
                            onProgress?.invoke(done, totalFiles, target.name)
                        }
                    }
                }
            }
            return done
        } catch (_: OutOfMemoryError) {
            throw IOException(
                "This RAR archive is too large to extract on this device — " +
                    "try extracting on a PC instead."
            )
        }
    }

    // ------------------------------------------------------------------ 7z

    private fun list7z(path: String): List<ArchiveEntry> {
        if (!nativeFailed) try { return NativeArchive.list(path) }
            catch (_: LinkageError) { nativeFailed = true; AppLog.w("ArchiveFs", "Native 7z unavailable, using Java fallback") }
        val entries = mutableListOf<ArchiveEntry>()
        try {
            SevenZFile.builder().setFile(File(path)).get().use { szf ->
                for (e in szf.entries) {
                    entries += ArchiveEntry(
                        path = e.name.trimEnd('/'),
                        name = FilePaths.name(e.name.trimEnd('/')),
                        isDir = e.isDirectory,
                        size = e.size.coerceAtLeast(0L),
                        compressedSize = 0L,
                        modifiedMs = e.lastModifiedDate?.time ?: 0L,
                    )
                }
            }
        } catch (_: OutOfMemoryError) {
            throw IOException(
                "This .7z archive is too large to open on this device — " +
                    "its compressed format needs more memory than available. " +
                    "Try extracting on a PC instead."
            )
        }
        return entries
    }

    private fun extract7zEntry(archivePath: String, entryPath: String, outFile: File, limit: Long = Long.MAX_VALUE, check: () -> Unit = {}) {
        if (limit == Long.MAX_VALUE && !nativeFailed) try { return NativeArchive.extractEntry(archivePath, entryPath, outFile) }
            catch (_: LinkageError) { nativeFailed = true }
        try {
            SevenZFile.builder().setFile(File(archivePath)).get().use { szf ->
                var entry: SevenZArchiveEntry? = szf.nextEntry
                while (entry != null) {
                    if (entry.name.trimEnd('/') == entryPath) {
                        outFile.parentFile?.mkdirs()
                        limited(outFile, limit, check).use { fos ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = szf.read(buf)
                                if (n <= 0) break
                                fos.write(buf, 0, n)
                            }
                        }
                        return
                    }
                    entry = szf.nextEntry
                }
            }
        } catch (_: OutOfMemoryError) {
            throw IOException(
                "This .7z archive is too large to extract on this device — " +
                    "its compressed format needs more memory than available. " +
                    "Try extracting on a PC instead."
            )
        }
        throw IOException("Entry not found in 7z: $entryPath")
    }

    private fun extractAll7z(
        archivePath: String,
        dest: File,
        canonicalDest: String,
        conflict: ConflictPolicy,
        onProgress: ((Int, Int, String) -> Unit)?,
        onBytes: ((Long, Long) -> Unit)?,
        isCancelled: () -> Boolean,
    ): Int {
        if (!nativeFailed) try { return NativeArchive.extractAll(archivePath, dest, canonicalDest, conflict, onProgress, onBytes, isCancelled) }
            catch (_: LinkageError) { nativeFailed = true }
        val allEntries = list7z(archivePath)
        val totalFiles = allEntries.count { !it.isDir }
        var done = 0
        try {
            SevenZFile.builder().setFile(File(archivePath)).get().use { szf ->
                var entry: SevenZArchiveEntry? = szf.nextEntry
                while (entry != null) {
                    val out = File(dest, entry.name)
                    zipSlipGuard(out, canonicalDest)
                    resolveConflict(out, conflict)?.let { target ->
                        if (entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                    staged(target, conflict) { part ->
                                FileOutputStream(part).use { fos ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        val n = szf.read(buf)
                                        if (n <= 0) break
                                        fos.write(buf, 0, n)
                                    }
                                }
                    }
                            done++
                            onProgress?.invoke(done, totalFiles, target.name)
                        }
                    }
                    entry = szf.nextEntry
                }
            }
        } catch (_: OutOfMemoryError) {
            throw IOException(
                "This .7z archive is too large to extract on this device — " +
                    "its compressed format needs more memory than available. " +
                    "Try extracting on a PC instead."
            )
        }
        return done
    }

    // ------------------------------------------------------------------ TAR (plain, .tar.gz, .tar.bz2, .tar.xz)

    private fun openTarInput(path: String, format: ArchiveFormat): TarArchiveInputStream {
        val fis = BufferedInputStream(FileInputStream(path))
        val decompressed: InputStream = when (format) {
            ArchiveFormat.TAR_GZ -> GzipCompressorInputStream(fis)
            ArchiveFormat.TAR_BZ2 -> BZip2CompressorInputStream(fis)
            ArchiveFormat.TAR_XZ -> XZCompressorInputStream(fis)
            else -> fis
        }
        return TarArchiveInputStream(decompressed)
    }

    private fun listTar(path: String, format: ArchiveFormat): List<ArchiveEntry> {
        val entries = mutableListOf<ArchiveEntry>()
        openTarInput(path, format).use { tis ->
            var e: TarArchiveEntry? = tis.nextEntry
            while (e != null) {
                entries += ArchiveEntry(
                    path = e.name.trimEnd('/'),
                    name = FilePaths.name(e.name.trimEnd('/')),
                    isDir = e.isDirectory,
                    size = e.size.coerceAtLeast(0L),
                    compressedSize = 0L,
                    modifiedMs = e.lastModifiedDate?.time ?: 0L,
                )
                e = tis.nextEntry
            }
        }
        return entries
    }

    private fun extractTarEntry(archivePath: String, entryPath: String, outFile: File, format: ArchiveFormat, limit: Long = Long.MAX_VALUE, check: () -> Unit = {}) {
        openTarInput(archivePath, format).use { tis ->
            var e: TarArchiveEntry? = tis.nextEntry
            while (e != null) {
                if (e.name.trimEnd('/') == entryPath) {
                    outFile.parentFile?.mkdirs()
                    limited(outFile, limit, check).use { fos -> tis.copyTo(fos, 64 * 1024) }
                    return
                }
                e = tis.nextEntry
            }
        }
        throw IOException("Entry not found in TAR: $entryPath")
    }

    private fun extractAllTar(
        archivePath: String,
        dest: File,
        canonicalDest: String,
        conflict: ConflictPolicy,
        onProgress: ((Int, Int, String) -> Unit)?,
        format: ArchiveFormat,
        onBytes: ((Long, Long) -> Unit)?,
        isCancelled: () -> Boolean,
    ): Int {
        val sizes = listTar(archivePath, format).filterNot { it.isDir }.map { it.size }
        val totalFiles = sizes.size
        val totalBytes = sizes.sum()
        var bytesDone = 0L
        val buffer = ByteArray(128 * 1024)
        var done = 0
        openTarInput(archivePath, format).use { tis ->
            var e: TarArchiveEntry? = tis.nextEntry
            while (e != null) {
                val out = File(dest, e.name)
                zipSlipGuard(out, canonicalDest)
                if (e.isDirectory && out.canonicalFile == dest.canonicalFile) {
                    e = tis.nextEntry
                    continue
                }
                resolveConflict(out, conflict)?.let { target ->
                    if (e.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        onProgress?.invoke(done, totalFiles, target.name)
                        copyEntry(tis, target, buffer, conflict, isCancelled) { n ->
                            bytesDone += n
                            onBytes?.invoke(bytesDone, totalBytes)
                        }
                        done++
                        onProgress?.invoke(done, totalFiles, target.name)
                    }
                }
                e = tis.nextEntry
            }
        }
        return done
    }

    // ------------------------------------------------------------------ helpers

    private fun filterForDirectory(entries: List<ArchiveEntry>, internalPath: String): List<FileEntry> {
        val prefix = if (internalPath.isEmpty()) "" else "${internalPath.trimEnd('/')}/"
        val depth = if (prefix.isEmpty()) 0 else prefix.count { it == '/' }
        val seen = mutableSetOf<String>()
        val result = mutableListOf<FileEntry>()

        for (entry in entries) {
            val entryPath = entry.path
            if (prefix.isNotEmpty() && !entryPath.startsWith(prefix) && entryPath != internalPath) continue
            if (prefix.isEmpty() && entryPath.contains('/')) {
                val topLevel = entryPath.substringBefore('/')
                if (topLevel !in seen) {
                    seen += topLevel
                    val isImplicitDir = entries.any { it.path.startsWith("$topLevel/") }
                    if (isImplicitDir) {
                        result += FileEntry(
                            storage = StorageType.LOCAL,
                            path = topLevel,
                            name = topLevel,
                            isDir = true,
                            size = 0L,
                        )
                    }
                }
                continue
            }
            if (prefix.isNotEmpty()) {
                val remainder = entryPath.removePrefix(prefix)
                if (remainder.isEmpty()) continue
                if (remainder.contains('/')) {
                    val topLevel = remainder.substringBefore('/')
                    if (topLevel !in seen) {
                        seen += topLevel
                        result += FileEntry(
                            storage = StorageType.LOCAL,
                            path = "$prefix$topLevel",
                            name = topLevel,
                            isDir = true,
                            size = 0L,
                        )
                    }
                    continue
                }
            }
            if (entryPath == internalPath) continue
            val entryName = entry.name
            if (entryName !in seen) {
                seen += entryName
                result += FileEntry(
                    storage = StorageType.LOCAL,
                    path = entryPath,
                    name = entryName,
                    isDir = entry.isDir,
                    size = entry.size,
                    modifiedMs = entry.modifiedMs,
                )
            }
        }
        return result
    }

    internal fun zipSlipGuard(out: File, canonicalDest: String) {
        if (".." in out.path.split(File.separatorChar)) throw IOException("Unsafe archive path")
        if (out.canonicalPath != canonicalDest.trimEnd(File.separatorChar) && !out.canonicalPath.startsWith(canonicalDest)) {
            throw IOException("Blocked unsafe archive entry: ${out.name}")
        }
    }

    internal fun resolveConflict(target: File, conflict: ConflictPolicy): File? {
        if (!target.exists()) return target
        return when (conflict) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.OVERWRITE -> target
            ConflictPolicy.RENAME -> {
                val parent = target.parentFile ?: return target
                File(parent, FilePaths.nextAvailableName(target.name) { File(parent, it).exists() })
            }
        }
    }

    private fun countFiles(paths: List<String>): Int {
        var count = 0
        fun walk(f: File) {
            if (f.isDirectory) f.listFiles()?.forEach { walk(it) } else count++
        }
        paths.map { File(it) }.filter { it.exists() }.forEach { walk(it) }
        return count
    }
}
