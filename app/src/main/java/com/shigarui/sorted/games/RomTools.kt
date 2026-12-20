package com.shigarui.sorted.games

import java.io.File
import java.io.IOException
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
        when (n64Order(data)) {
            N64Order.V64 -> { var i = 0; while (i + 1 < data.size) { val t = data[i]; data[i] = data[i + 1]; data[i + 1] = t; i += 2 } }
            N64Order.N64 -> {
                var i = 0
                while (i + 3 < data.size) {
                    val a = data[i]; val b = data[i + 1]
                    data[i] = data[i + 3]; data[i + 1] = data[i + 2]; data[i + 2] = b; data[i + 3] = a
                    i += 4
                }
            }
            N64Order.Z64 -> {}
            N64Order.UNKNOWN -> throw IOException("Not an N64 ROM")
        }
        return data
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
        for (block in 0 until body / 16384) {
            val src = 512 + block * 16384
            val dst = block * 16384
            for (i in 0 until 8192) {
                out[dst + i * 2 + 1] = data[src + i]
                out[dst + i * 2] = data[src + 8192 + i]
            }
        }
        return out
    }

    // ---------------------------------------------------------------- copier headers

    /** SNES and PC Engine dumps with a 512-byte copier header have a size that's 512 over a multiple of 1 KB. */
    fun hasCopierHeader(size: Long): Boolean = size > 512 && size % 1024 == 512L

    fun stripHeader(data: ByteArray, bytes: Int = 512): ByteArray = data.copyOfRange(bytes, data.size)

    // ---------------------------------------------------------------- DS trim

    /** Trimmed size of a DS ROM: the "used ROM size" in the header (+ 0x88 bytes of RSA signature when present). */
    private fun ndsTrimmedSize(input: java.io.RandomAccessFile): Long {
        val size = input.length()
        if (size < 0x200) throw IOException("Not a DS ROM")
        input.seek(0x80)
        val used = Integer.reverseBytes(input.readInt()).toLong()
        if (used !in 0x200L..size) throw IOException("DS header size looks wrong")
        input.seek(used)
        return if (used + 0x88 <= size && input.read() == 97 && input.read() == 99) used + 0x88 else used
    }

    // Compare the completed copy byte for byte before handing the original to Trash.
    private fun trimDs(f: File, tmp: File) {
        val modified = f.lastModified()
        java.io.RandomAccessFile(f, "r").use { src ->
            val originalSize = src.length()
            val length = ndsTrimmedSize(src)
            if (length >= originalSize) throw IOException("Nothing to trim")
            val buf = ByteArray(128 * 1024)
            val check = ByteArray(buf.size)
            fun chunks(handle: (Int) -> Unit) {
                src.seek(0)
                var left = length
                while (left > 0) {
                    val n = minOf(left, buf.size.toLong()).toInt()
                    src.readFully(buf, 0, n)
                    handle(n)
                    left -= n
                }
            }
            tmp.outputStream().use { out ->
                chunks { out.write(buf, 0, it) }
                out.fd.sync()
            }
            java.io.RandomAccessFile(tmp, "r").use { copy ->
                if (copy.length() != length) throw IOException("Unexpected trim length")
                chunks { n ->
                    copy.readFully(check, 0, n)
                    if (!java.util.Arrays.equals(buf, 0, n, check, 0, n)) throw IOException("Trim verification failed")
                }
            }
            if (f.length() != originalSize || f.lastModified() != modified) throw IOException("Original changed during trim")
        }
    }

    // ---------------------------------------------------------------- header checksums

    data class Check(val console: String, val ok: Boolean?, val detail: String)

    /** SNES: 16-bit sum of all bytes (mirroring the last part up to a power of two), and its complement. */
    fun snesChecksum(rom: ByteArray): Int {
        var size = 1
        while (size < rom.size) size = size shl 1
        if (size == rom.size) return rom.sumOf { it.toInt() and 0xFF } and 0xFFFF
        // Not a power of two: the part above the largest power of two is repeated to fill the gap
        val base = size shr 1
        var sum = 0L
        for (i in 0 until base) sum += rom[i].toInt() and 0xFF
        val rest = rom.size - base
        var restSum = 0L
        for (i in base until rom.size) restSum += rom[i].toInt() and 0xFF
        sum += restSum * (base / rest)
        return (sum and 0xFFFF).toInt()
    }

    /** Finds the SNES internal header (LoROM 0x7FC0, HiROM 0xFFC0, ExHiROM 0x40FFC0) where complement + checksum = 0xFFFF. */
    fun checkSnes(rom: ByteArray): Check {
        for (base in intArrayOf(0x7FC0, 0xFFC0, 0x40FFC0)) {
            if (rom.size < base + 0x20) continue
            val complement = le16(rom, base + 0x1C)
            val stored = le16(rom, base + 0x1E)
            if ((complement xor stored) != 0xFFFF) continue
            val actual = snesChecksum(rom)
            return Check("SNES", actual == stored, if (actual == stored) "Checksum %04X matches".format(stored) else "Header says %04X, ROM sums to %04X".format(stored, actual))
        }
        return Check("SNES", null, "No valid internal header found")
    }

    /** Mega Drive: 16-bit sum of the big-endian words from 0x200, stored at 0x18E. */
    fun mdChecksum(rom: ByteArray): Int {
        var sum = 0
        var i = 0x200
        while (i + 1 < rom.size) { sum = (sum + (((rom[i].toInt() and 0xFF) shl 8) or (rom[i + 1].toInt() and 0xFF))) and 0xFFFF; i += 2 }
        return sum
    }

    fun checkMd(rom: ByteArray): Check {
        if (rom.size < 0x200) return Check("Mega Drive", null, "Too small")
        val stored = ((rom[0x18E].toInt() and 0xFF) shl 8) or (rom[0x18F].toInt() and 0xFF)
        val actual = mdChecksum(rom)
        return Check("Mega Drive", actual == stored, if (actual == stored) "Checksum %04X matches".format(stored) else "Header says %04X, ROM sums to %04X".format(stored, actual))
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
        if (f.length() > 128L * 1024 * 1024) return Check(c.label, null, "Too big to check here")
        val data = f.readBytes()
        return when (c) {
            Console.N64 -> checkN64(data)
            Console.SNES -> checkSnes(if (hasCopierHeader(data.size.toLong())) stripHeader(data) else data)
            Console.MD -> checkMd(if (isSmd(data)) smdToMd(data) else data)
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
            Console.NDS -> runCatching { Console.readAt(f, 0x80, 4)?.let { val used = le32(it, 0); if (used in 0x200 until f.length() - 0x200) out += Fix.TRIM_NDS } }
            else -> {}
        }
        return out
    }

    /**
     * Applies [fix] to [f]: writes `<name>.tmp`, checks it, then replaces [f] (keeping its name, or the new
     * extension for .z64 / .md). Returns the resulting file.
     */
    fun apply(f: File, fix: Fix, disposeOriginal: (File) -> Unit = { it.delete() }): File {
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
            if (fix == Fix.TRIM_NDS) {
                trimDs(f, tmp)
            } else {
                if (f.length() > 128L * 1024 * 1024) throw IOException("${f.name} is too big for this fix-up")
                val data = f.readBytes()
                val out = when (fix) {
                    Fix.N64_TO_Z64 -> toZ64(data)
                    Fix.SMD_TO_MD -> smdToMd(data)
                    Fix.STRIP_COPIER -> {
                        if (!hasCopierHeader(data.size.toLong())) throw IOException("No copier header")
                        stripHeader(data)
                    }
                    Fix.TRIM_NDS -> error("Handled by streaming trim")
                }
                tmp.writeBytes(out)
                java.io.RandomAccessFile(tmp, "r").use { copy ->
                    if (copy.length() != out.size.toLong()) throw IOException("Check after writing failed")
                    val check = ByteArray(128 * 1024)
                    for (offset in out.indices step check.size) {
                        val n = minOf(check.size, out.size - offset)
                        copy.readFully(check, 0, n)
                        if (!java.util.Arrays.equals(out, offset, offset + n, check, 0, n)) {
                            throw IOException("Check after writing failed")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        if (target == f) {
            disposeOriginal(f)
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
