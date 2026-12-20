package com.shigarui.sorted.games

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.CRC32

/**
 * Small ROM fix-ups (ideas from GameForge, MIT, rewritten in Kotlin). Each writes a new file under a temporary
 * name, checks it, then replaces or sits next to the original; nothing is changed in place.
 */
object RomTools {
    // ---------------------------------------------------------------- N64 byte order

    enum class N64Order(val label: String) { Z64("big-endian .z64"), V64("byte-swapped .v64"), N64("little-endian .n64"), UNKNOWN("not an N64 ROM") }

    fun n64Order(first4: ByteArray): N64Order = when (first4.be32()) {
        0x80371240.toInt() -> N64Order.Z64
        0x37804012 -> N64Order.V64
        0x40123780 -> N64Order.N64
        else -> N64Order.UNKNOWN
    }

    /** Converts any N64 byte order to big-endian (.z64) in place in [data]. */
    fun toZ64(data: ByteArray): ByteArray {
        normalize(data, data.size, n64Order(data))
        return data
    }

    internal fun normalize(data: ByteArray, size: Int, order: N64Order) {
        when (order) {
            N64Order.V64 -> { var i = 0; while (i + 1 < size) { val t = data[i]; data[i] = data[i + 1]; data[i + 1] = t; i += 2 } }
            N64Order.N64 -> {
                var i = 0
                while (i + 3 < size) {
                    val a = data[i]; val b = data[i + 1]
                    data[i] = data[i + 3]; data[i + 1] = data[i + 2]; data[i + 2] = b; data[i + 3] = a
                    i += 4
                }
            }
            N64Order.Z64 -> {}
            N64Order.UNKNOWN -> throw IOException("Not an N64 ROM")
        }
    }

    // ---------------------------------------------------------------- Mega Drive SMD -> MD

    /** True for an interleaved SMD dump: 512-byte header, then 16 KB blocks. */
    fun isSmd(data: ByteArray): Boolean =
        data.size > 512 && (data.size - 512) % 16384 == 0 && (data[8].toInt() and 0xFF) == 0xAA && (data[9].toInt() and 0xFF) == 0xBB

    /** De-interleaves an SMD dump: each 16 KB block holds the odd bytes in its first half, the even bytes in its second. */
    fun smdToMd(data: ByteArray): ByteArray {
        val body = data.size - 512
        if (body <= 0 || body % 16384 != 0) throw IOException("Not an SMD dump")
        val out = ByteArray(body)
        for (dst in 0 until body step 16384) decodeBlock(data, dst + 512, out, dst)
        return out
    }

    internal fun decodeBlock(data: ByteArray, src: Int, out: ByteArray, dst: Int) {
        for (i in 0 until 8192) {
            out[dst + i * 2 + 1] = data[src + i]
            out[dst + i * 2] = data[src + 8192 + i]
        }
    }

    // ---------------------------------------------------------------- copier headers

    /** SNES and PC Engine dumps with a 512-byte copier header have a size that's 512 over a multiple of 1 KB. */
    fun hasCopierHeader(size: Long): Boolean = size > 512 && size % 1024 == 512L

    fun stripHeader(data: ByteArray, bytes: Int = 512): ByteArray = data.copyOfRange(bytes, data.size)

    // ---------------------------------------------------------------- DS trim

    /** Trimmed size of a DS ROM: the "used ROM size" in the header (+ 0x88 bytes of RSA signature when present). */
    private fun ndsTrimmedSize(input: RandomAccessFile): Long {
        val size = input.length()
        if (size < 0x200) throw IOException("Not a DS ROM")
        input.seek(0x80)
        val used = Integer.reverseBytes(input.readInt()).toLong()
        if (used !in 0x200L..size) throw IOException("DS header size looks wrong")
        input.seek(used)
        return if (used + 0x88 <= size && input.read() == 97 && input.read() == 99) used + 0x88 else used
    }

    // A multiple of both the SMD block and the N64 word. Only the final read can be short.
    private const val CHUNK = 128 * 1024

    private fun RandomAccessFile.hasSmdHeader(): Boolean {
        if (length() <= 512 || (length() - 512) % 16384 != 0L) return false
        seek(8)
        return readUnsignedShort() == 0xAABB
    }

    private fun RandomAccessFile.chunks(
        start: Long, length: Long, smd: Boolean = false, handle: (ByteArray, Int) -> Unit,
    ) {
        seek(start)
        val buf = ByteArray(CHUNK)
        val decoded = if (smd) ByteArray(CHUNK) else null
        var left = length
        while (left > 0) {
            val n = minOf(left, CHUNK.toLong()).toInt()
            readFully(buf, 0, n)
            if (decoded != null) {
                for (i in 0 until n step 16384) decodeBlock(buf, i, decoded, i)
            }
            handle(decoded ?: buf, n)
            left -= n
        }
    }

    data class TrimCandidate(val file: File, val original: Long, val trimmed: Long, val modified: Long) {
        val reduction: Long get() = original - trimmed
    }

    /** Cheap preview only. Validate the discarded bytes again when the user confirms. */
    fun previewTrim(file: File): TrimCandidate? {
        if (file.extension.lowercase() !in setOf("nds", "dsi") || !file.isFile ||
            java.nio.file.Files.isSymbolicLink(file.toPath())) return null
        return try {
            RandomAccessFile(file, "r").use { input ->
                val size = input.length()
                val header = ByteArray(0x160)
                input.readFully(header)
                if (checkNds(header).ok != true) return null
                val length = ndsTrimmedSize(input)
                if (length >= size) null else TrimCandidate(file, size, length, file.lastModified())
            }
        } catch (_: IOException) { null }
    }

    /** Never discard extended content (including DSi data) based on a header size alone. */
    private fun RandomAccessFile.checkPadding(start: Long, check: () -> Unit) {
        seek(start)
        val pad = read()
        if (pad != 0 && pad != 255) throw IOException("Trailing data is not padding")
        chunks(start, length() - start) { bytes, count ->
            check()
            for (i in 0 until count) {
                if (bytes[i] != pad.toByte()) throw IOException("Trailing data is not uniform padding")
            }
        }
    }

    fun trimReviewed(item: TrimCandidate, check: () -> Unit, preserve: (File) -> Unit): File {
        check()
        if (previewTrim(item.file) != item) throw IOException("File changed since the scan")
        return applyVerified(item.file, Fix.TRIM_NDS, preserve, item, check)
    }

    private fun writeVerified(f: File, tmp: File, fix: Fix, reviewed: TrimCandidate?, checkRunning: () -> Unit) {
        val modified = f.lastModified()
        RandomAccessFile(f, "r").use { src ->
            val originalSize = src.length()
            val smd = fix == Fix.SMD_TO_MD
            val start = if (smd || fix == Fix.STRIP_COPIER) 512L else 0L
            val length = when (fix) {
                Fix.TRIM_NDS -> ndsTrimmedSize(src).also {
                    if (it >= originalSize) throw IOException("Nothing to trim")
                }
                Fix.STRIP_COPIER -> {
                    if (!hasCopierHeader(originalSize)) throw IOException("No copier header")
                    originalSize - start
                }
                Fix.SMD_TO_MD -> {
                    if (!src.hasSmdHeader()) throw IOException("Not an SMD dump")
                    originalSize - start
                }
                Fix.N64_TO_Z64 -> originalSize
            }
            if (fix == Fix.TRIM_NDS) {
                val checked = previewTrim(f) ?: throw IOException("Unsafe DS trim")
                if ((reviewed != null && reviewed != checked) || checked.original != originalSize || checked.modified != modified || checked.trimmed != length)
                    throw IOException("File changed since the scan")
                src.checkPadding(length, checkRunning)
            }
            // Detect once from the first word. Later chunks contain arbitrary game data.
            val order = if (fix == Fix.N64_TO_Z64) {
                n64Order(ByteArray(4).also { src.readFully(it) }).also {
                    val word = if (it == N64Order.V64) 2 else 4
                    if (it == N64Order.UNKNOWN || length % word != 0L) throw IOException("Invalid N64 dump")
                }
            } else null
            fun transform(handle: (ByteArray, Int) -> Unit) {
                src.chunks(start, length, smd) { bytes, n ->
                    checkRunning()
                    if (order != null) normalize(bytes, n, order)
                    handle(bytes, n)
                }
            }
            tmp.outputStream().use { out ->
                transform { bytes, n -> out.write(bytes, 0, n) }
                out.fd.sync()
            }
            // Replay the transform and compare every byte before releasing the original.
            RandomAccessFile(tmp, "r").use { copy ->
                if (copy.length() != length) throw IOException("Unexpected output length")
                val check = ByteArray(CHUNK)
                transform { bytes, n ->
                    copy.readFully(check, 0, n)
                    if (!java.util.Arrays.equals(bytes, 0, n, check, 0, n)) throw IOException("Verification failed")
                }
            }
            if (f.length() != originalSize || f.lastModified() != modified) throw IOException("Original changed during fix-up")
        }
    }

    // ---------------------------------------------------------------- header checksums

    data class Check(val console: String, val ok: Boolean?, val detail: String)

    /** SNES: 16-bit sum of all bytes (mirroring the last part up to a power of two), and its complement. */
    fun snesChecksum(rom: ByteArray): Int = snesSum(rom.size.toLong()) { start, length ->
        var sum = 0
        for (i in start.toInt() until (start + length).toInt()) sum += rom[i].toInt() and 255
        sum and 0xffff
    }

    private fun snesSum(size: Long, sum: (Long, Long) -> Int): Int {
        val base = java.lang.Long.highestOneBit(size)
        val tail = size - base
        val first = sum(0, base)
        if (tail == 0L) return first
        return (first + sum(base, tail) * (base / tail).toInt()) and 0xffff
    }

    private fun checksumResult(name: String, stored: Int, actual: Int) =
        Check(name, actual == stored, if (actual == stored) "Checksum %04X matches".format(stored)
            else "Header says %04X, ROM sums to %04X".format(stored, actual))

    fun checkSnes(rom: ByteArray): Check =
        checkSnes(rom.size.toLong(), { le16(rom, it) }) { snesChecksum(rom) }

    private fun checkSnes(size: Long, word: (Int) -> Int, checksum: () -> Int): Check {
        for (base in intArrayOf(0x7FC0, 0xFFC0, 0x40FFC0)) {
            if (size < base + 0x20) continue
            val complement = word(base + 0x1C)
            val stored = word(base + 0x1E)
            if ((complement xor stored) == 0xFFFF) return checksumResult("SNES", stored, checksum())
        }
        return Check("SNES", null, "No valid internal header found")
    }

    private fun RandomAccessFile.scanSnes(): Check {
        val offset = if (hasCopierHeader(length())) 512L else 0L
        val size = length() - offset
        return checkSnes(size, { seek(offset + it); readUnsignedByte() or (readUnsignedByte() shl 8) }) {
            snesSum(size) { start, count ->
                var sum = 0
                chunks(offset + start, count) { bytes, n ->
                    for (i in 0 until n) sum += bytes[i].toInt() and 255
                    sum = sum and 0xffff
                }
                sum
            }
        }
    }

    private fun beWord(data: ByteArray, i: Int) =
        ((data[i].toInt() and 255) shl 8) or (data[i + 1].toInt() and 255)

    /** Mega Drive checksum starts after the header, even for de-interleaved SMD blocks. */
    fun mdChecksum(rom: ByteArray): Int = mdSum(rom, 512, rom.size)

    private fun mdSum(bytes: ByteArray, start: Int, end: Int): Int {
        var sum = 0
        for (i in start until end - 1 step 2) sum = (sum + beWord(bytes, i)) and 0xffff
        return sum
    }

    fun checkMd(rom: ByteArray): Check =
        if (rom.size < 512) Check("Mega Drive", null, "Too small")
        else checksumResult("Mega Drive", beWord(rom, 0x18E), mdChecksum(rom))

    private fun RandomAccessFile.scanMd(): Check {
        if (length() < 512) return Check("Mega Drive", null, "Too small")
        val smd = hasSmdHeader()
        val offset = if (smd) 512L else 0L
        var stored: Int? = null
        var sum = 0
        chunks(offset, length() - offset, smd) { bytes, n ->
            val first = stored == null
            if (first) stored = beWord(bytes, 0x18E)
            sum = (sum + mdSum(bytes, if (first) 512 else 0, n)) and 0xffff
        }
        return checksumResult("Mega Drive", checkNotNull(stored), sum)
    }

    /** DS: CRC-16 (MODBUS polynomial, init 0xFFFF) of header bytes 0x000-0x15D, stored at 0x15E. */
    fun crc16(data: ByteArray, from: Int, until: Int): Int {
        var crc = 0xFFFF
        for (i in from until until) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc and 0xFFFF
    }

    fun checkNds(rom: ByteArray): Check {
        if (rom.size < 0x160) return Check("DS", null, "Too small")
        val stored = le16(rom, 0x15E)
        val actual = crc16(rom, 0, 0x15E)
        return Check("DS", actual == stored, if (actual == stored) "Header CRC %04X matches".format(stored) else "Header says %04X, header CRCs to %04X".format(stored, actual))
    }

    /** CRC32 of the N64 boot code (0x40-0x1000) tells which CIC chip the game expects. */
    private val CIC_BY_BOOT = mapOf(0x6170A4A1L to 6101, 0x90BB6CB5L to 6102, 0x0B050EE0L to 6103, 0x98BC2C86L to 6105, 0xACC8580AL to 6106)

    fun n64Cic(z64: ByteArray): Int? {
        if (z64.size < 0x1000) return null
        val c = CRC32().apply { update(z64, 0x40, 0x1000 - 0x40) }.value
        return CIC_BY_BOOT[c]
    }

    /** The two N64 header CRCs (0x10, 0x14), as computed by the boot code over 1 MB from 0x1000. */
    fun n64Crc(z64: ByteArray, cic: Int): Pair<Int, Int> {
        if (z64.size < 0x101000) throw IOException("ROM smaller than 1 MB + boot")
        val seed = when (cic) {
            6101, 6102 -> 0xF8CA4DDC.toInt()
            6103 -> 0xA3886759.toInt()
            6105 -> 0xDF26F436.toInt()
            6106 -> 0x1FEA617A
            else -> throw IOException("Unknown CIC $cic")
        }
        var t1 = seed; var t2 = seed; var t3 = seed; var t4 = seed; var t5 = seed; var t6 = seed
        var i = 0x1000
        while (i < 0x101000) {
            val d = z64.be32(i)
            if (Integer.compareUnsigned(t6 + d, t6) < 0) t4++
            t6 += d
            t3 = t3 xor d
            val r = Integer.rotateLeft(d, d and 0x1F)
            t5 += r
            t2 = if (Integer.compareUnsigned(t2, d) > 0) t2 xor r else t2 xor (t6 xor d)
            t1 += if (cic == 6105) z64.be32(0x40 + 0x0710 + (i and 0xFF)) xor d else t5 xor d
            i += 4
        }
        return when (cic) {
            6103 -> ((t6 xor t4) + t3) to ((t5 xor t2) + t1)
            6106 -> (t6 * t4 + t3) to (t5 * t2 + t1)
            else -> (t6 xor t4 xor t3) to (t5 xor t2 xor t1)
        }
    }

    fun checkN64(rom: ByteArray): Check {
        val z = if (n64Order(rom) == N64Order.Z64) rom else toZ64(rom.copyOf())
        val cic = n64Cic(z) ?: return Check("N64", null, "Unknown boot code (CIC), can't check")
        if (z.size < 0x101000) return Check("N64", null, "Too small")
        val (c1, c2) = n64Crc(z, cic)
        val s1 = z.be32(0x10); val s2 = z.be32(0x14)
        val ok = c1 == s1 && c2 == s2
        return Check("N64", ok, if (ok) "CRCs %08X %08X match (CIC-$cic)".format(s1, s2) else "Header says %08X %08X, ROM gives %08X %08X (CIC-$cic)".format(s1, s2, c1, c2))
    }

    /** Runs the header check that fits [f]'s console (N64, SNES, Mega Drive, DS). */
    fun checkHeader(f: File): Check? {
        val c = Console.detect(f) ?: return null
        if (c == Console.NDS) return checkNds(Console.readAt(f, 0L, 0x160) ?: throw IOException("Cannot read DS header"))
        return when (c) {
            Console.N64 -> checkN64(Console.readAt(f, 0L, minOf(f.length(), 0x101000L).toInt())
                ?: throw IOException("Cannot read N64 header"))
            Console.SNES -> RandomAccessFile(f, "r").use { it.scanSnes() }
            Console.MD -> RandomAccessFile(f, "r").use { it.scanMd() }
            else -> null
        }
    }

    // ---------------------------------------------------------------- file-level fix-ups

    enum class Fix(val label: String) {
        N64_TO_Z64("N64 → .z64"),
        SMD_TO_MD("Mega Drive .smd → .md"),
        STRIP_COPIER("Remove SNES / PC Engine copier header"),
        TRIM_NDS("Trim DS ROM"),
    }

    /** Which fix-ups make sense for [f] (cheap: looks at name, size and the first bytes only). */
    fun applicable(f: File): List<Fix> {
        val c = Console.detect(f) ?: return emptyList()
        val out = mutableListOf<Fix>()
        when (c) {
            Console.N64 -> Console.readAt(f, 0, 4)?.let { if (n64Order(it).let { o -> o == N64Order.V64 || o == N64Order.N64 }) out += Fix.N64_TO_Z64 }
            Console.MD -> Console.readAt(f, 0, 16)?.let { h -> if (f.length() > 512 && (f.length() - 512) % 16384 == 0L && (h[8].toInt() and 0xFF) == 0xAA && (h[9].toInt() and 0xFF) == 0xBB) out += Fix.SMD_TO_MD }
            Console.SNES, Console.PCE -> if (hasCopierHeader(f.length())) out += Fix.STRIP_COPIER
            Console.NDS -> if (previewTrim(f) != null) out += Fix.TRIM_NDS
            else -> {}
        }
        return out
    }

    /**
     * Applies [fix] to [f]: writes `<name>.tmp`, checks it, then replaces [f] (keeping its name, or the new
     * extension for .z64 / .md). Returns the resulting file.
     */
    fun apply(f: File, fix: Fix, disposeOriginal: (File) -> Unit = { it.delete() }): File =
        applyVerified(f, fix, disposeOriginal, null) {}

    private fun applyVerified(f: File, fix: Fix, disposeOriginal: (File) -> Unit,
                              reviewed: TrimCandidate?, checkRunning: () -> Unit): File {
        val ext = when (fix) {
            Fix.N64_TO_Z64 -> "z64"
            Fix.SMD_TO_MD -> "md"
            else -> f.extension
        }
        val target = File(f.parentFile, f.nameWithoutExtension + "." + ext)
        if (target != f && target.exists()) throw IOException("${target.name} already exists")
        val tmp = File(f.parentFile, ".${target.name}.sorted-tmp")
        if (!tmp.createNewFile()) throw IOException("Check existing recovery file ${tmp.name}")
        try {
            writeVerified(f, tmp, fix, reviewed, checkRunning)
            checkRunning()
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        if (target == f) {
            try {
                disposeOriginal(f)
            } catch (e: Exception) {
                if (f.exists()) tmp.delete()
                throw e
            }
            if (f.exists() || !tmp.renameTo(f)) throw IOException("Could not replace ${f.name} (new copy kept as ${tmp.name})")
        } else {
            if (!tmp.renameTo(target)) { tmp.delete(); throw IOException("Could not write ${target.name}") }
            disposeOriginal(f)
        }
        return target
    }

    internal fun le16(d: ByteArray, at: Int) = (d[at].toInt() and 0xFF) or ((d[at + 1].toInt() and 0xFF) shl 8)
    internal fun le32(d: ByteArray, at: Int) = le16(d, at) or (le16(d, at + 2) shl 16)
}
