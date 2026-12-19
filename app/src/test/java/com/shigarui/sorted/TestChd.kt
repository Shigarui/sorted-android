package com.shigarui.sorted

import com.shigarui.sorted.games.CdEcc
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.LZMAOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.Deflater

/**
 * A small CHD v5 writer for tests, laid out the way libchdr reads the format: header, hunks, compressed hunk map
 * (Huffman-coded types with repeat codes), track metadata. It writes what `chdman createcd` / `createdvd` write for the
 * codecs the reader supports, plus a few deliberately odd things (a codec the reader can't decode, a damaged map).
 */
object TestChd {
    /** What to store for one hunk. */
    sealed class Hunk {
        /** Compressed with the codec at this index of [Spec.codecs] (0..3). */
        data class Coded(val codec: Int) : Hunk()
        object Stored : Hunk()
        data class SelfOf(val hunk: Int) : Hunk()
    }

    class Track(val type: String, val frames: Int, val pregap: Int = 0, val pgType: String = "MODE1")

    class Spec(
        val codecs: List<String>,
        val hunkBytes: Int,
        val unitBytes: Int,
        /** One entry per hunk; missing ones are Coded(0). */
        val hunks: List<Hunk> = emptyList(),
        val tracks: List<Track> = emptyList(),
        /** Code lengths for the 16 map symbols; the default is a skewed code that uses every length from 1 to 8. */
        val mapLengths: List<Int> = SKEWED,
        val extraMeta: List<Pair<String, String>> = emptyList(),
        val version: Int = 5,
        val parent: Boolean = false,
        val corruptMapByte: Boolean = false,
    )

    /** Lengths for symbols 0..15 of a complete code: 0:1 bit, 1:2, 4:3, 5:4, 7:5, 8:6, 9:7, 2:8, 10:8 (the rest unused). */
    val SKEWED = listOf(1, 2, 8, 0, 3, 4, 0, 5, 6, 7, 8, 0, 0, 0, 0, 0)
    val FLAT = List(16) { 4 }

    /** Hand-derived canonical codes for [SKEWED] ("1", "01", "001"...): the longest codes are numbered first. */
    private val SKEWED_CODES = mapOf(
        0 to "1", 1 to "01", 4 to "001", 5 to "0001", 7 to "00001", 8 to "000001", 9 to "0000001", 2 to "00000000", 10 to "00000001",
    )

    fun sha1(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b)

    // ---- sectors ----

    /** A raw 2352-byte data sector (mode 1 or 2) around 2048 bytes of [data], with correct P/Q parity when [ecc]. */
    fun rawSector(mode: Int, data: ByteArray, ecc: Boolean = true, lba: Int = 0): ByteArray {
        val s = ByteArray(2352)
        for (i in 1..10) s[i] = 0xFF.toByte()
        s[12] = (lba / 4500).toByte(); s[13] = (lba / 75 % 60).toByte(); s[14] = (lba % 75).toByte(); s[15] = mode.toByte()
        if (mode == 2) { // form 1 sub-header, twice
            byteArrayOf(0, 0, 8, 0, 0, 0, 8, 0).copyInto(s, 16)
            data.copyInto(s, 24)
            byteArrayOf(1, 2, 3, 4).copyInto(s, 2072) // EDC (kept as is by chdman, so any value will do here)
        } else {
            data.copyInto(s, 16)
            byteArrayOf(1, 2, 3, 4).copyInto(s, 2064)
        }
        if (ecc) CdEcc.generate(s, 0) else for (i in 0x81C until 2352) s[i] = (i * 31).toByte() // junk the reader must leave alone
        return s
    }

    /** Plain 2048-byte sectors as raw sectors. */
    fun toRaw(plain: ByteArray, mode: Int, ecc: Boolean = true): ByteArray {
        val n = plain.size / 2048
        val out = ByteArray(n * 2352)
        for (i in 0 until n) rawSector(mode, plain.copyOfRange(i * 2048, (i + 1) * 2048), ecc, i).copyInto(out, i * 2352)
        return out
    }

    // ---- CD ----

    /**
     * Writes a CD CHD. [tracksData] holds each track's file bytes as they would be in a .bin (2352 per frame);
     * every track is padded to a multiple of 4 frames, as chdman does. Returns the logical data (frames of 2448 bytes).
     */
    fun writeCd(file: File, tracksData: List<ByteArray>, types: List<String>, spec: (List<Track>) -> Spec): ByteArray {
        val tracks = tracksData.mapIndexed { i, d -> Track(types[i], d.size / 2352) }
        val frames = ArrayList<ByteArray>()
        tracksData.forEach { d ->
            for (f in 0 until d.size / 2352) frames += d.copyOfRange(f * 2352, (f + 1) * 2352) + ByteArray(96)
            repeat((4 - d.size / 2352 % 4) % 4) { frames += ByteArray(2448) }
        }
        val logical = frames.fold(ByteArray(0)) { a, b -> a + b }
        write(file, logical, spec(tracks))
        return logical
    }

    // ---- DVD / plain ----

    fun writePlain(file: File, data: ByteArray, spec: Spec) = write(file, data, spec)

    // ---- the file ----

    fun write(file: File, logical: ByteArray, spec: Spec) {
        val hunkBytes = spec.hunkBytes
        val hunkCount = (logical.size + hunkBytes - 1) / hunkBytes
        val padded = logical.copyOf(hunkCount * hunkBytes)
        val out = ByteArrayOutputStream()
        out.write(ByteArray(124)) // header, filled in at the end
        val types = IntArray(hunkCount)
        val offsets = LongArray(hunkCount)
        val lengths = IntArray(hunkCount)
        val crcs = IntArray(hunkCount)
        val selfs = IntArray(hunkCount)
        for (h in 0 until hunkCount) {
            val data = padded.copyOfRange(h * hunkBytes, (h + 1) * hunkBytes)
            crcs[h] = crc16(data)
            when (val kind = spec.hunks.getOrNull(h) ?: Hunk.Coded(0)) {
                is Hunk.SelfOf -> { types[h] = 5; selfs[h] = kind.hunk }
                Hunk.Stored -> { types[h] = 4; offsets[h] = out.size().toLong(); lengths[h] = hunkBytes; out.write(data) }
                is Hunk.Coded -> {
                    val packed = compress(spec.codecs[kind.codec], data)
                    types[h] = kind.codec; offsets[h] = out.size().toLong(); lengths[h] = packed.size
                    out.write(packed)
                }
            }
        }
        val mapAt = out.size().toLong()
        out.write(compressedMap(spec, hunkBytes, types, offsets, lengths, crcs, selfs, hunkCount))
        val metaFirst = writeMeta(out, spec)
        val bytes = out.toByteArray()

        val h = ByteArray(124)
        "MComprHD".toByteArray().copyInto(h)
        be32(124).copyInto(h, 8)
        be32(spec.version).copyInto(h, 12)
        for (i in 0 until 4) (spec.codecs.getOrNull(i) ?: "").takeIf { it.length == 4 }?.toByteArray()?.copyInto(h, 16 + 4 * i)
        be64(logical.size.toLong()).copyInto(h, 32)
        be64(mapAt).copyInto(h, 40)
        be64(metaFirst).copyInto(h, 48)
        be32(hunkBytes).copyInto(h, 56)
        be32(spec.unitBytes).copyInto(h, 60)
        sha1(logical).copyInto(h, 64) // raw SHA-1
        sha1(logical + byteArrayOf(1)).copyInto(h, 84) // overall SHA-1 (any value)
        if (spec.parent) h[110] = 7
        h.copyInto(bytes, 0)
        file.writeBytes(bytes)
    }

    /** An uncompressed CHD (no codecs): hunks stored back to back, map = hunk numbers. */
    fun writeUncompressed(file: File, logical: ByteArray, hunkBytes: Int, unitBytes: Int) {
        val hunkCount = (logical.size + hunkBytes - 1) / hunkBytes
        val padded = logical.copyOf(hunkCount * hunkBytes)
        val out = ByteArrayOutputStream()
        out.write(ByteArray(hunkBytes)) // header + padding up to one hunk, so hunk numbers start at 1
        val map = ByteArrayOutputStream()
        for (h in 0 until hunkCount) {
            val data = padded.copyOfRange(h * hunkBytes, (h + 1) * hunkBytes)
            if (data.all { it.toInt() == 0 }) map.write(be32(0)) else { map.write(be32(out.size() / hunkBytes)); out.write(data) }
        }
        val mapAt = out.size()
        out.write(map.toByteArray())
        val bytes = out.toByteArray()
        val h = ByteArray(124)
        "MComprHD".toByteArray().copyInto(h)
        be32(124).copyInto(h, 8); be32(5).copyInto(h, 12)
        be64(logical.size.toLong()).copyInto(h, 32); be64(mapAt.toLong()).copyInto(h, 40)
        be32(hunkBytes).copyInto(h, 56); be32(unitBytes).copyInto(h, 60)
        sha1(logical).copyInto(h, 64)
        h.copyInto(bytes, 0)
        file.writeBytes(bytes)
    }

    /** Chains the metadata entries after the map; returns the offset of the first (0 when there are none). */
    private fun writeMeta(out: ByteArrayOutputStream, spec: Spec): Long {
        val entries = ArrayList<Pair<String, String>>()
        spec.tracks.forEachIndexed { i, t ->
            entries += "CHT2" to "TRACK:${i + 1} TYPE:${t.type} SUBTYPE:NONE FRAMES:${t.frames} PREGAP:${t.pregap} PGTYPE:${t.pgType} PGSUB:NONE POSTGAP:0\u0000"
        }
        entries += spec.extraMeta
        if (entries.isEmpty()) return 0
        val base = out.size()
        val all = ByteArrayOutputStream()
        entries.forEachIndexed { i, (tag, text) ->
            val data = text.toByteArray(Charsets.ISO_8859_1)
            val h = ByteArray(16)
            tag.toByteArray().copyInto(h)
            be32(data.size).copyInto(h, 4)
            val next = if (i < entries.lastIndex) base + all.size() + 16 + data.size else 0
            be64(next.toLong()).copyInto(h, 8)
            all.write(h); all.write(data)
        }
        out.write(all.toByteArray())
        return base.toLong()
    }

    private fun compress(tag: String, hunk: ByteArray): ByteArray = when (tag) {
        "cdlz", "cdzl" -> cdHunk(tag == "cdlz", hunk)
        "zlib" -> deflate(hunk)
        "lzma" -> lzma(hunk)
        else -> ByteArray(40) { it.toByte() } // a codec the reader can't decode: contents don't matter
    }

    private fun cdHunk(useLzma: Boolean, hunk: ByteArray): ByteArray {
        val frames = hunk.size / 2448
        val flags = ByteArray((frames + 7) / 8)
        val base = ByteArray(frames * 2352)
        val sub = ByteArray(frames * 96)
        for (f in 0 until frames) {
            val sector = hunk.copyOfRange(f * 2448, f * 2448 + 2352)
            hunk.copyInto(sub, f * 96, f * 2448 + 2352, f * 2448 + 2448)
            // chdman strips the sync bytes and the parity when it can rebuild them
            val rebuilt = sector.copyOf()
            for (i in 0 until 12) rebuilt[i] = 0
            val sync = sector.copyOf(12).contentEquals(byteArrayOf(0, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, 0))
            val mode = sector[15].toInt()
            if (sync && (mode == 1 || mode == 2)) {
                val probe = sector.copyOf().also { CdEcc.generate(it, 0) }
                if (probe.contentEquals(sector)) {
                    flags[f / 8] = (flags[f / 8].toInt() or (1 shl (f % 8))).toByte()
                    for (i in 0x81C until 2352) rebuilt[i] = 0
                    rebuilt.copyInto(base, f * 2352)
                    continue
                }
            }
            sector.copyInto(base, f * 2352)
        }
        val packedBase = if (useLzma) lzma(base) else deflate(base)
        val packedSub = deflate(sub)
        val lenBytes = if (hunk.size < 65536) 2 else 3
        val out = ByteArrayOutputStream()
        out.write(flags)
        for (i in lenBytes - 1 downTo 0) out.write(packedBase.size shr (8 * i))
        out.write(packedBase)
        out.write(packedSub)
        return out.toByteArray()
    }

    fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(9, true)
        d.setInput(b); d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    /** Raw LZMA the way chdman stores it: lc=3 lp=0 pb=2, no header, no end marker. */
    fun lzma(b: ByteArray): ByteArray {
        val o = LZMA2Options().apply { lc = 3; lp = 0; pb = 2; setDictSize(maxOf(4096, b.size)) }
        val raw = ByteArrayOutputStream()
        LZMAOutputStream(raw, o, b.size.toLong()).use { it.write(b) }
        val all = raw.toByteArray()
        check(all[0].toInt() == 93) { "unexpected LZMA properties" }
        return all.copyOfRange(13, all.size) // drop props (1) + dictionary size (4) + length (8)
    }

    // ---- the map ----

    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var cur = 0
        private var n = 0
        fun bits(value: Long, count: Int) {
            for (i in count - 1 downTo 0) {
                cur = (cur shl 1) or ((value shr i) and 1).toInt()
                if (++n == 8) { out.write(cur); cur = 0; n = 0 }
            }
        }
        fun bits(s: String) = s.forEach { bits(if (it == '1') 1 else 0, 1) }
        fun finish(): ByteArray { while (n != 0) bits(0, 1); return out.toByteArray() }
    }

    private fun lengthsToCodes(lengths: List<Int>): Map<Int, String> {
        if (lengths == SKEWED) return SKEWED_CODES
        // equal lengths: code = symbol order (only the flat code is used besides the skewed one)
        check(lengths == FLAT) { "unsupported test code" }
        return (0 until 16).associateWith { Integer.toBinaryString(it).padStart(4, '0') }
    }

    private fun compressedMap(
        spec: Spec, hunkBytes: Int, types: IntArray, offsets: LongArray, lengths: IntArray, crcs: IntArray, selfs: IntArray, count: Int,
    ): ByteArray {
        val codes = lengthsToCodes(spec.mapLengths)
        val bw = BitWriter()
        // the tree: code lengths for 16 symbols, 4 bits each; a run of 3 or more equal lengths is packed as 1, length, run - 3
        run {
            var i = 0
            val l = spec.mapLengths
            while (i < l.size) {
                var run = 1
                while (i + run < l.size && l[i + run] == l[i] && run < 18) run++
                if (l[i] == 1) { repeat(run) { bw.bits(1, 4); bw.bits(1, 4) }; i += run }
                else if (run >= 3) { bw.bits(1, 4); bw.bits(l[i].toLong(), 4); bw.bits((run - 3).toLong(), 4); i += run }
                else { bw.bits(l[i].toLong(), 4); i++ }
            }
        }
        // map entries as the decoder will see them: pseudo self types where the hunk number follows the last one
        val sym = IntArray(count)
        var lastSelf = 0
        for (h in 0 until count) {
            sym[h] = types[h]
            if (types[h] == 5) {
                sym[h] = when (selfs[h]) { lastSelf -> 9; lastSelf + 1 -> 10; else -> 5 }
                lastSelf = selfs[h]
            }
        }
        // the types, with repeat codes where the code has symbols for the count
        var last = 0
        var h = 0
        fun symbol(v: Int) = bw.bits(codes.getValue(v))
        while (h < count) {
            var run = 1
            while (h + run < count && sym[h + run] == sym[h]) run++
            if (sym[h] == last && run >= 3 && (run - 3) in codes && run <= 18) {
                symbol(7); symbol(run - 3); h += run
            } else if (sym[h] == last && run >= 19 && ((run - 19) shr 4) in codes && ((run - 19) and 15) in codes) {
                symbol(8); symbol((run - 19) shr 4); symbol((run - 19) and 15); h += run
            } else {
                symbol(sym[h]); last = sym[h]; h++
            }
        }
        val maxLen = (lengths.maxOrNull() ?: 0).coerceAtLeast(1)
        val lengthBits = 32 - Integer.numberOfLeadingZeros(maxLen)
        val selfBits = 16
        var crc = 0xFFFF
        var firstOffset = -1L
        lastSelf = 0
        for (i in 0 until count) {
            val t = types[i]
            when (t) {
                0, 1, 2, 3 -> { bw.bits(lengths[i].toLong(), lengthBits); bw.bits(crcs[i].toLong(), 16); if (firstOffset < 0) firstOffset = offsets[i] }
                4 -> { bw.bits(crcs[i].toLong(), 16); if (firstOffset < 0) firstOffset = offsets[i] }
                5 -> if (sym[i] == 5) bw.bits(selfs[i].toLong(), selfBits)
            }
            val len = if (t in 0..4) lengths[i] else 0
            val off = if (t == 5) selfs[i].toLong() else offsets[i]
            val crcField = if (t in 0..4) crcs[i] else 0
            val entry = byteArrayOf(
                t.toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte(),
                (off shr 40).toByte(), (off shr 32).toByte(), (off shr 24).toByte(), (off shr 16).toByte(), (off shr 8).toByte(), off.toByte(),
                (crcField shr 8).toByte(), crcField.toByte(),
            )
            entry.forEach { crc = crc16Step(crc, it.toInt() and 0xFF) }
        }
        val body = bw.finish()
        if (firstOffset < 0) firstOffset = 0
        val head = ByteArray(16)
        be32(body.size).copyInto(head, 0)
        for (i in 0 until 6) head[4 + i] = (firstOffset shr (8 * (5 - i))).toByte()
        val mapCrc = if (spec.corruptMapByte) crc xor 1 else crc
        head[10] = (mapCrc shr 8).toByte(); head[11] = mapCrc.toByte()
        head[12] = lengthBits.toByte(); head[13] = selfBits.toByte(); head[14] = 0
        return head + body
    }

    fun crc16(b: ByteArray): Int { var c = 0xFFFF; for (x in b) c = crc16Step(c, x.toInt() and 0xFF); return c }

    private fun crc16Step(crc: Int, byte: Int): Int {
        var c = crc xor (byte shl 8)
        repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1 }
        return c and 0xFFFF
    }

    fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    fun be64(v: Long) = be32((v shr 32).toInt()) + be32(v.toInt())
}
