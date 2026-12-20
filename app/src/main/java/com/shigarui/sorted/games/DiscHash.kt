package com.shigarui.sorted.games

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * One disc data track (a `.iso`, the first track `.bin` of a cue sheet, or the data track inside a `.chd`) read sector
 * by sector as 2048-byte "user data", whether the image is plain 2048-byte sectors or raw 2352-byte sectors (MODE1 / MODE2).
 */
class DiscImage private constructor(private val closer: Closeable, private val user: (Long) -> ByteArray?) : Closeable {
    data class Extent(val lba: Long, val size: Long)

    /** The 2048 bytes of sector [lba], or null past the end of the image. */
    fun sector(lba: Long): ByteArray? = if (lba < 0) null else user(lba)

    /** Finds a file by path (`\` or `/`, any case, `;1` version ignored) in the ISO 9660 file system. */
    fun findFile(path: String): Extent? {
        val pvd = sector(16) ?: return null
        if (pvd[0].toInt() != 1 || String(pvd, 1, 5, Charsets.ISO_8859_1) != "CD001") return null
        var dir = Extent(le32(pvd, 156 + 2), le32(pvd, 156 + 10))
        val parts = path.split('\\', '/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        parts.forEachIndexed { i, part ->
            val last = i == parts.lastIndex
            dir = findIn(dir, part, wantDir = !last) ?: return null
        }
        return dir
    }

    private fun findIn(dir: Extent, name: String, wantDir: Boolean): Extent? {
        val sectors = ((minOf(dir.size, 4L * 1024 * 1024) + 2047) / 2048).toInt()
        for (s in 0 until sectors) {
            val b = sector(dir.lba + s) ?: return null
            var p = 0
            while (p < 2048) {
                val len = b[p].toInt() and 0xFF
                if (len == 0) break // padding to the end of the sector
                if (p + len > 2048 || len < 34) break
                val nameLen = b[p + 32].toInt() and 0xFF
                if (33 + nameLen <= len) {
                    val isDir = (b[p + 25].toInt() and 2) != 0
                    val n = String(b, p + 33, nameLen, Charsets.ISO_8859_1).substringBefore(';')
                    if (isDir == wantDir && n.equals(name, ignoreCase = true)) return Extent(le32(b, p + 2), le32(b, p + 10))
                }
                p += len
            }
        }
        return null
    }

    /** Up to [max] bytes of a file. */
    fun read(e: Extent, max: Int): ByteArray {
        val want = minOf(e.size, max.toLong()).toInt()
        val out = ByteArray(want)
        var done = 0
        var lba = e.lba
        while (done < want) {
            val b = sector(lba++) ?: throw IOException("The disc image is cut short")
            val n = minOf(2048, want - done)
            b.copyInto(out, done, 0, n)
            done += n
        }
        return out
    }

    override fun close() = closer.close()

    companion object {
        private fun le32(b: ByteArray, at: Int): Long =
            ((b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24))

        /** (sector size, where the 2048 data bytes start) from a sector's first 16 bytes; null for an unknown mode. */
        private fun layoutOf(head: ByteArray): Pair<Int, Int>? {
            val sync = head[0].toInt() == 0 && head[11].toInt() == 0 && (1..10).all { head[it] == 0xFF.toByte() }
            if (!sync) return 2048 to 0
            val offset = when (head[15].toInt()) { 1 -> 16; 2 -> 24; else -> return null }
            return 2352 to offset
        }

        /** Opens a track file, working out its sector layout from the first sector; null if it can't be read. */
        fun open(f: File): DiscImage? {
            val raf = runCatching { RandomAccessFile(f, "r") }.getOrNull() ?: return null
            try {
                if (raf.length() < 2048) { raf.close(); return null }
                val head = ByteArray(16).also { raf.readFully(it) }
                val (sectorSize, dataOffset) = layoutOf(head) ?: run { raf.close(); return null }
                return DiscImage(raf) { lba ->
                    val at = lba * sectorSize + dataOffset
                    if (at + 2048 > raf.length()) null else { raf.seek(at); ByteArray(2048).also { raf.readFully(it) } }
                }
            } catch (e: Exception) {
                runCatching { raf.close() }
                return null
            }
        }

        /** The disc inside a `.chd`; throws an IOException saying why when it can't be read (unsupported codec, GD-ROM...). */
        fun openChd(f: File): DiscImage {
            val chd = ChdFile.open(f)
            try {
                return ofChd(chd)
            } catch (e: Exception) {
                runCatching { chd.close() }
                throw e
            }
        }

        /** The data of an open CHD as sectors; closing the image closes the CHD. */
        internal fun ofChd(chd: ChdFile): DiscImage {
            chd.requireDisc()
            if (!chd.isCd) return DiscImage(chd) { lba -> chd.readBytes(lba * 2048, 2048) } // DVD / ISO: plain 2048-byte sectors
            val track = chd.firstDataTrack() ?: throw IOException("This CHD has no data track")
            val first = chd.frame(track.dataStart) ?: throw IOException("The CHD's data track is empty")
            val offset = when (track.dataSize) {
                2352 -> layoutOf(first)?.takeIf { it.first == 2352 }?.second ?: throw IOException("Track ${track.number} of this CHD isn't a data track")
                2048 -> 0
                else -> throw IOException("Track ${track.number} of this CHD has a type Sorted can't read (${track.type})")
            }
            val count = track.frames - (track.dataStart - track.startFrame)
            return DiscImage(chd) { lba -> if (lba >= count) null else chd.frame(track.dataStart + lba)?.copyOfRange(offset, offset + 2048) }
        }

        /**
         * The data track of a game file: the first track of a `.cue`, or the `.iso` / `.bin` itself. Null when the cue's
         * track can't be found. Cue sheets often disagree with the files beside them (letter case, a path from the PC
         * they were made on, a renamed track), so after the exact name it tries the same name in any case, the name
         * without its path, then a `.bin`/`.iso`/`.img` sharing the cue's own name (or the only one starting with it).
         */
        fun trackOf(f: File): File? {
            if (!f.extension.equals("cue", true)) return f
            val dir = f.parentFile ?: return null
            val all = CueSheet.listed(f)
            val listed = all.firstOrNull()
            val kids by lazy { dir.listFiles()?.filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) } ?: emptyList() }
        if (listed != null) {
            val leaf = listed.substringAfterLast('/').substringAfterLast('\\')
            val actual = kids.firstOrNull { it.name.equals(leaf, true) }
            if (actual != null) return CueSheet.resolveTrack(dir, actual.name)
        }
            if (all.size > 1) return null // several tracks: guessing could pick an audio track
            val base = f.nameWithoutExtension
            val tracks = kids.filter { it.extension.lowercase() in setOf("bin", "iso", "img") }
            return tracks.firstOrNull { it.nameWithoutExtension.equals(base, ignoreCase = true) }
                ?: tracks.filter { it.name.startsWith(base, ignoreCase = true) }.singleOrNull()
        }
    }
}

/**
 * RetroAchievements hashes for disc games (the rc_hash rules, rewritten): PlayStation and PlayStation 2 hash the
 * startup program named in SYSTEM.CNF; Saturn and Sega CD hash the first 512 bytes of the disc.
 */
object DiscHash {
    data class Hashed(val console: Console, val hash: String)

    private const val MAX_EXE = 32 * 1024 * 1024

    /** Works out the console of a disc from its contents and hashes it; null when it's none of the four. */
    fun hash(disc: DiscImage): Hashed? {
        val first = disc.sector(0) ?: return null
        val id = String(first, 0, 16, Charsets.ISO_8859_1)
        if (id == "SEGADISCSYSTEM  " || id == "SEGABOOTDISC    ") return Hashed(Console.SEGACD, md5(first, 0, 512))
        if (id == "SEGA SEGASATURN ") return Hashed(Console.SATURN, md5(first, 0, 512))

        val cnf = disc.findFile("SYSTEM.CNF")
        if (cnf != null) {
            val text = String(disc.read(cnf, 2048), Charsets.ISO_8859_1)
            bootFile(text, "BOOT2")?.let { return Hashed(Console.PS2, ps2(disc, it)) }
            bootFile(text, "BOOT")?.let { return Hashed(Console.PSX, psx(disc, it)) }
        }
        if (disc.findFile("PSX.EXE") != null) return Hashed(Console.PSX, psx(disc, "PSX.EXE"))
        return null
    }

    /** The program named by `BOOT = cdrom:\SLUS_007.74;1` (or `BOOT2 = cdrom0:\...`): `SLUS_007.74`. */
    fun bootFile(systemCnf: String, key: String): String? {
        for (line in systemCnf.lineSequence()) {
            val eq = line.indexOf('=')
            if (eq < 0 || line.substring(0, eq).trim() != key) continue
            var v = line.substring(eq + 1).trim()
            Regex("^cdrom\\d*:", RegexOption.IGNORE_CASE).find(v)?.let { v = v.substring(it.value.length) }
            v = v.trimStart('\\', '/')
            v = v.takeWhile { it != ';' && !it.isWhitespace() }
            return v.ifEmpty { null }
        }
        return null
    }

    /** PlayStation: MD5 of the program's name, then its header sector and code (the size is in the header). */
    private fun psx(disc: DiscImage, exe: String): String {
        val e = disc.findFile(exe) ?: throw IOException("Can't find $exe on the disc")
        val head = disc.read(e, 2048)
        if (head.size < 2048 || String(head, 0, 8, Charsets.ISO_8859_1) != "PS-X EXE") throw IOException("$exe isn't a PlayStation program")
        val codeSize = (head[28].toLong() and 0xFF) or ((head[29].toLong() and 0xFF) shl 8) or ((head[30].toLong() and 0xFF) shl 16) or ((head[31].toLong() and 0xFF) shl 24)
        val size = minOf(codeSize + 2048, e.size, MAX_EXE.toLong()).toInt()
        val data = disc.read(e, size)
        return MessageDigest.getInstance("MD5").also { it.update(exe.toByteArray(Charsets.ISO_8859_1)); it.update(data) }.digest().hex()
    }

    /** PlayStation 2: MD5 of the program's name, then the whole program file (up to 32 MB). */
    private fun ps2(disc: DiscImage, exe: String): String {
        val e = disc.findFile(exe) ?: throw IOException("Can't find $exe on the disc")
        val data = disc.read(e, MAX_EXE)
        return MessageDigest.getInstance("MD5").also { it.update(exe.toByteArray(Charsets.ISO_8859_1)); it.update(data) }.digest().hex()
    }

    private fun md5(b: ByteArray, off: Int, len: Int) = MessageDigest.getInstance("MD5").also { it.update(b, off, len) }.digest().hex()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
