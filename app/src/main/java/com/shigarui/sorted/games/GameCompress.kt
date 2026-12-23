package com.shigarui.sorted.games

import net.sf.sevenzipjbinding.IOutCreateCallback
import net.sf.sevenzipjbinding.IOutItem7z
import net.sf.sevenzipjbinding.ISequentialInStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.impl.OutItemFactory
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import net.sf.sevenzipjbinding.impl.RandomAccessFileOutStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Date
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * One archive per game (GameForge's "compress ROMs", rewritten): `Game.sfc` -> `Game.zip` or `Game.7z`, a cue
 * sheet with its tracks in one archive. Written as `.Game.zip.sorted-tmp`, then read back and every file's CRC
 * compared with the original before it gets its real name. Originals are only removed when asked, and then go
 * to the trash.
 */
object GameCompress {
    enum class Format(val ext: String) { ZIP("zip"), SEVEN_Z("7z") }

    data class Job(val main: File, val members: List<File>, val keepExtension: Boolean = false) {
        val totalBytes: Long get() = members.sumOf { it.length() }
    }

    /** What would be compressed in [dir]: every game file not already in an archive (cues with their tracks). */
    fun plan(dir: File): List<Job> {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: return emptyList()
        val cueTracks = files.filter { it.extension.equals("cue", true) }.flatMap { CueSheet.files(it).map(String::lowercase) }.toSet()
        return files.mapNotNull { f ->
            val ext = f.extension.lowercase()
            when {
                f.name.lowercase() in cueTracks -> null
                ext == "cue" -> CueSheet.files(f).takeIf { it.isNotEmpty() }?.let { names -> Job(f, listOf(f) + names.map { File(dir, it) }) }
                ext in Console.ARCHIVE_EXTS || ext in setOf("chd", "rvz", "cso", "pbp", "wbfs", "m3u") -> null
                Console.byExt(ext)?.sortOnly == true -> null
                Console.byExt(ext) != null || ext in setOf("iso", "bin", "gdi", "cdi") -> Job(f, listOf(f))
                else -> null
            }
        }
    }

    // A .md extension also belongs to documents. Check for binary data before including a Genesis dump.
    fun cartridgeJobs(files: List<File>, format: Format): List<Job> {
        val candidates = files.filter { f ->
            val ext = f.extension.lowercase()
            val console = Console.byExt(ext)
            console != null && !console.isDisc && !console.sortOnly && console != Console.FDS && ext !in Console.DISC_EXTS &&
                !f.name.startsWith(".") && f.isFile && f.length() > 0 &&
                (ext != "md" || Console.isGenesisDump(f))
        }.map { Job(it, listOf(it)) }.sortedBy { it.main.name.lowercase() }
        val groups = candidates.groupBy { targetFor(it, format).path.lowercase() }
        return groups.values.flatMap { group ->
            group.map { job ->
                // Keep the ROM extension when two systems share the same title.
                if (group.size == 1) job else job.copy(keepExtension = true)
            }
        }.filterNot { targetFor(it, format).exists() }
    }

    fun targetFor(job: Job, format: Format): File = File(job.main.parentFile, (if (job.keepExtension) job.main.name else job.main.nameWithoutExtension) + "." + format.ext)

    /**
     * Compresses one job. [onBytes] gets bytes read so far for this job. Returns the archive. Throws if the
     * archive exists already, or if the check after writing fails (the temporary file is removed).
     */
    fun compress(job: Job, format: Format, onBytes: (Long) -> Unit = {}, cancelled: () -> Boolean = { false }): File {
        val target = targetFor(job, format)
        if (target.exists()) throw IOException("${target.name} already exists")
        val tmp = File(target.parentFile, ".${target.name}.sorted-tmp")
        if (!tmp.createNewFile()) throw IOException("A temporary archive already exists")
        try {
            val crcs = job.members.associate { it.name to crcOf(it, cancelled) }
            when (format) {
                Format.ZIP -> writeZip(job.members, tmp, onBytes, cancelled)
                Format.SEVEN_Z -> write7z(job.members, tmp, onBytes, cancelled)
            }
            if (cancelled()) throw IOException("Cancelled")
            verify(tmp, format, crcs, cancelled)
            if (cancelled()) throw IOException("Cancelled")
            java.nio.file.Files.move(tmp.toPath(), target.toPath())
            return target
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private fun crcOf(f: File, cancelled: () -> Boolean): Long {
        val c = CRC32()
        f.inputStream().buffered(256 * 1024).use { inp ->
            val buf = ByteArray(256 * 1024)
            while (true) { if (cancelled()) throw IOException("Cancelled"); val n = inp.read(buf); if (n < 0) break; c.update(buf, 0, n) }
        }
        return c.value
    }

    private fun writeZip(members: List<File>, out: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        var done = 0L
        ZipOutputStream(out.outputStream().buffered(256 * 1024)).use { zip ->
            zip.setLevel(Deflater.BEST_COMPRESSION)
            val buf = ByteArray(256 * 1024)
            for (m in members) {
                zip.putNextEntry(ZipEntry(m.name).apply { time = m.lastModified() })
                m.inputStream().use { inp ->
                    while (true) {
                        if (cancelled()) throw IOException("Cancelled")
                        val n = inp.read(buf); if (n < 0) break
                        zip.write(buf, 0, n); done += n; onBytes(done)
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private fun write7z(members: List<File>, out: File, onBytes: (Long) -> Unit, cancelled: () -> Boolean) {
        val total = members.sumOf { it.length() }
        val opened = ArrayList<RandomAccessFile>()
        RandomAccessFile(out, "rw").use { raf ->
            val archive = SevenZip.openOutArchive7z()
            try {
                archive.setLevel(7)
                archive.setSolid(true)
                archive.createArchive(RandomAccessFileOutStream(raf), members.size, object : IOutCreateCallback<IOutItem7z> {
                    override fun setOperationResult(operationResultOk: Boolean) {
                        if (!operationResultOk) throw IOException("7z write failed")
                    }
                    override fun setTotal(t: Long) {}
                    override fun setCompleted(complete: Long) { if (cancelled()) throw IOException("Cancelled"); onBytes(complete.coerceAtMost(total)) }
                    override fun getItemInformation(index: Int, outItemFactory: OutItemFactory<IOutItem7z>): IOutItem7z {
                        val m = members[index]
                        return outItemFactory.createOutItem().apply {
                            dataSize = m.length()
                            propertyPath = m.name
                            propertyLastModificationTime = Date(m.lastModified())
                        }
                    }
                    override fun getStream(index: Int): ISequentialInStream {
                        val r = RandomAccessFile(members[index], "r")
                        opened += r
                        return RandomAccessFileInStream(r)
                    }
                })
            } finally {
                archive.close()
                opened.forEach { runCatching { it.close() } }
            }
        }
    }

    /** Reads the archive back: every original name must be there with the same CRC. */
    private fun verify(archive: File, format: Format, expected: Map<String, Long>, cancelled: () -> Boolean) {
        val got = HashMap<String, Long>()
        when (format) {
            Format.ZIP -> ZipFile(archive).use { z ->
                for (e in z.entries()) {
                    // Re-read the data too: the stored CRC alone wouldn't catch a bad write
                    val c = CRC32()
                    z.getInputStream(e).use { inp -> val b = ByteArray(256 * 1024); while (true) { if (cancelled()) throw IOException("Cancelled"); val n = inp.read(b); if (n < 0) break; c.update(b, 0, n) } }
                    if (c.value != e.crc) throw IOException("${e.name} reads back wrong")
                    got[e.name] = c.value
                }
            }
            Format.SEVEN_Z -> RandomAccessFile(archive, "r").use { raf ->
                val a = SevenZip.openInArchive(null, RandomAccessFileInStream(raf))
                try {
                    for (i in 0 until a.numberOfItems) {
                        val path = a.getProperty(i, PropID.PATH) as? String ?: continue
                        val crc = (a.getProperty(i, PropID.CRC) as? Int)?.toLong()?.and(0xFFFFFFFFL) ?: continue
                        got[path] = crc
                    }
                    // Test-extract everything (7-Zip checks each CRC as it unpacks)
                    a.extract(null, true, object : net.sf.sevenzipjbinding.IArchiveExtractCallback {
                        override fun getStream(index: Int, mode: net.sf.sevenzipjbinding.ExtractAskMode) = null
                        override fun prepareOperation(mode: net.sf.sevenzipjbinding.ExtractAskMode) {}
                        override fun setOperationResult(r: net.sf.sevenzipjbinding.ExtractOperationResult) {
                            if (r != net.sf.sevenzipjbinding.ExtractOperationResult.OK) throw IOException("7z test failed: $r")
                        }
                        override fun setTotal(t: Long) {}
                        override fun setCompleted(c: Long) { if (cancelled()) throw IOException("Cancelled") }
                    })
                } finally { a.close() }
            }
        }
        for ((name, crc) in expected) {
            if (got[name] != crc) throw IOException("Check after writing failed for $name")
        }
    }
}
