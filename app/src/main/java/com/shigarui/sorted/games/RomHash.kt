package com.shigarui.sorted.games

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile

/** Fingerprints of one ROM: the whole data, and (when the console has one) without its leading header. */
data class RomHashes(
    val size: Long,
    val crc: String,
    val md5: String,
    val sha1: String,
    /** Same, minus the first [headerBytes] bytes; null when the console has no header or the file is too small. */
    val headerless: RomHashes? = null,
    val headerBytes: Int = 0,
)

/** One readable ROM: a plain file, or the main file inside a zip/7z (the one that names the game). */
data class RomSource(val file: File, val innerName: String?, val size: Long)

object RomHash {
    /** Hashes a stream once, computing the full and the header-skipped fingerprints side by side. */
    fun hashStream(input: InputStream, headerBytes: Int, onBytes: ((Long) -> Unit)? = null): RomHashes {
        val crcA = CRC32(); val md5A = MessageDigest.getInstance("MD5"); val shaA = MessageDigest.getInstance("SHA-1")
        val crcB = CRC32(); val md5B = MessageDigest.getInstance("MD5"); val shaB = MessageDigest.getInstance("SHA-1")
        val buf = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            crcA.update(buf, 0, n); md5A.update(buf, 0, n); shaA.update(buf, 0, n)
            if (headerBytes > 0) {
                val skip = (headerBytes - total).coerceIn(0, n.toLong()).toInt()
                if (skip < n) { crcB.update(buf, skip, n - skip); md5B.update(buf, skip, n - skip); shaB.update(buf, skip, n - skip) }
            }
            total += n
            onBytes?.invoke(total)
        }
        val headerless = if (headerBytes > 0 && total > headerBytes) {
            RomHashes(total - headerBytes, crcHex(crcB.value), md5B.digest().hex(), shaB.digest().hex())
        } else null
        return RomHashes(total, crcHex(crcA.value), md5A.digest().hex(), shaA.digest().hex(), headerless, headerBytes)
    }

    fun hashFile(f: File, headerBytes: Int, onBytes: ((Long) -> Unit)? = null): RomHashes =
        f.inputStream().buffered(256 * 1024).use { hashStream(it, headerBytes, onBytes) }

    /** Picks the ROM inside an archive: the biggest file whose extension a console knows, else the biggest file. */
    fun mainEntry(names: List<Pair<String, Long>>): Pair<String, Long>? {
        val files = names.filter { !it.first.endsWith("/") }
        return files.filter { Console.byExt(it.first.substringAfterLast('.', "")) != null }.maxByOrNull { it.second }
            ?: files.maxByOrNull { it.second }
    }

    /** Opens the ROM data of a source (plain file or entry of a zip/7z). */
    fun open(src: RomSource): Pair<InputStream, AutoCloseable?> {
        if (src.innerName == null) return src.file.inputStream().buffered(256 * 1024) to null
        return when (src.file.extension.lowercase()) {
            "zip" -> {
                val zf = ZipFile(src.file)
                val e = zf.getEntry(src.innerName) ?: run { zf.close(); throw java.io.IOException("${src.innerName} not in ${src.file.name}") }
                try { zf.getInputStream(e).buffered(256 * 1024) to zf } catch (e: Exception) { zf.close(); throw e }
            }
            else -> {
                // 7z: extract the one entry to the cache, then read it
                val tmp = File.createTempFile("rom", ".tmp")
                try {
                    com.shigarui.sorted.storage.NativeArchive.extractEntry(src.file.absolutePath, src.innerName, tmp)
                    val stream = tmp.inputStream().buffered(256 * 1024)
                    stream to AutoCloseable { stream.close(); tmp.delete() }
                } catch (e: Exception) { tmp.delete(); throw e }
            }
        }
    }

    /** Describes a local game file as a [RomSource] (looking inside zip/7z). */
    fun source(f: File): RomSource? {
        val ext = f.extension.lowercase()
        if (ext == "zip") {
            val entries = runCatching { ZipFile(f).use { z -> z.entries().toList().map { it.name to it.size } } }.getOrNull() ?: return null
            val main = mainEntry(entries) ?: return null
            return RomSource(f, main.first, main.second)
        }
        if (ext == "7z") {
            val entries = runCatching { com.shigarui.sorted.storage.NativeArchive.list(f.absolutePath).map { it.path to it.size } }.getOrNull() ?: return null
            val main = mainEntry(entries) ?: return null
            return RomSource(f, main.first, main.second)
        }
        return RomSource(f, null, f.length())
    }

    /** Zip CRCs are free (stored in the archive); used to match without unpacking when the list has a plain match. */
    fun zipCrc(f: File, inner: String): Pair<Long, String>? = runCatching {
        ZipFile(f).use { z -> z.getEntry(inner)?.let { it.size to crcHex(it.crc) } }
    }.getOrNull()

    fun hashSource(src: RomSource, headerBytes: Int, onBytes: ((Long) -> Unit)? = null): RomHashes {
        val (stream, closer) = open(src)
        try { return stream.use { hashStream(it, headerBytes, onBytes) } } finally { closer?.close() }
    }

    fun crcHex(v: Long) = "%08X".format(v and 0xFFFFFFFFL)
    fun ByteArray.hex(): String = joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}
