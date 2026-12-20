package com.shigarui.sorted.games

import org.tukaani.xz.LZMAInputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Read-only reader for MAME's CHD version 5 disc images (what `chdman createcd` / `createdvd` write and what
 * RetroArch, DuckStation, PCSX2 and others load). Written from the file format as libchdr reads it.
 *
 * Reads the hunk map (the compressed one, checked against the CRC stored in the file) and decodes hunks made with
 * `cdlz` (LZMA) and `cdzl` (deflate), the two CD codecs, plus plain `lzma` and `zlib` (DVD images), stored hunks and
 * repeated hunks. Anything else (`cdfl`/`flac` audio, `huff`, `cdzs`/`zstd`, a parent file) stops with a message
 * saying which. Disc verification also decodes subcode and checks hunk CRCs. The sync bytes and the P/Q
 * parity that chdman strips from sectors are put back, so sectors read back byte for byte.
 *
 * A CD CHD is addressed in frames (2352 sector bytes); a DVD / ISO CHD in bytes. Not thread-safe.
 */
class ChdFile private constructor(
    private val raf: RandomAccessFile,
    private val fileLength: Long,
    val hunkBytes: Int,
    val logicalBytes: Long,
    /** SHA-1 of the uncompressed data as stored in the header (not verified here). */
    val rawSha1: String,
    private val codecs: List<String>,
    private val mapType: ByteArray,
    private val mapOffset: LongArray,
    private val mapLength: IntArray,
    private val checks: ShortArray?,
    val tracks: List<Track>,
    /** A GD-ROM (Dreamcast) image: tracks are laid out differently, so it can't be read as a normal disc. */
    val isGdRom: Boolean,
) : Closeable {
    /** One CD track as the CHD's metadata lists it; [startFrame] is where its first frame sits in the CHD. */
    data class Track(
        val number: Int, val type: String, val frames: Int, val pregap: Int, val pregapType: String, val startFrame: Long,
    ) {
        /** Bytes of each frame that belong to the track's file (2352 raw, 2048 cooked...). */
        val dataSize: Int
            get() = when (type) {
                "MODE1_RAW", "MODE2_RAW", "AUDIO" -> 2352
                "MODE1", "MODE2_FORM1" -> 2048
                "MODE2", "MODE2_FORM_MIX" -> 2336
                "MODE2_FORM2" -> 2324
                else -> 2352
            }
        val isData: Boolean get() = type != "AUDIO"

        /** The V prefix identifies pregap frames stored in the CHD. */
        val dataStart: Long get() = startFrame + if (pregapType.startsWith("V")) pregap else 0
    }

    private val hunkCount = mapType.size

    /** A CD image (it lists tracks); otherwise a plain 2048-byte-sector image such as a DVD. */
    val isCd: Boolean get() = tracks.isNotEmpty()

    private val cache = object : LinkedHashMap<Int, ByteArray>(16, 0.75f, true) {
        private val keep = maxOf(2, (4 shl 20) / hunkBytes)
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?) = size > keep
    }

    override fun close() = raf.close()

    fun firstDataTrack(): Track? = tracks.firstOrNull { it.isData }

    /** Throws an IOException saying why this CHD can't be read as a disc (GD-ROM, hard disk...). */
    fun requireDisc() {
        if (isGdRom) throw IOException("GD-ROM (Dreamcast) CHDs can't be read yet")
        if (!isCd && hunkBytes % 2048 != 0) throw IOException("This CHD isn't a disc image")
    }

    // --- hunks ---

    /** Shared bytes. CD subcode is skipped when only browsing or hashing game data. */
    fun hunk(n: Int): ByteArray = hunk(n, 0)

    private fun hunk(n: Int, depth: Int): ByteArray {
        if (n < 0 || n >= hunkCount) throw IOException("The CHD points at a hunk that isn't there")
        cache[n]?.let { return it }
        val out = decode(n, depth)
        if (checks != null && mapType[n].toInt() in 0..T_NONE && ChdWriter.crc16(out).toShort() != checks[n])
            throw IOException("CHD checksum mismatch in hunk $n")
        cache[n] = out
        return out
    }

    private fun decode(n: Int, depth: Int): ByteArray {
        val offset = mapOffset[n]
        val length = mapLength[n]
        return when (val t = mapType[n].toInt()) {
            0, 1, 2, 3 -> decodeCodec(codecs[t], readAt(offset, length), n)
            T_NONE -> readAt(offset, hunkBytes)
            T_SELF -> {
                if (depth > 64 || offset == n.toLong()) throw IOException("The CHD's repeated hunks loop")
                hunk(offset.toInt(), depth + 1)
            }
            T_ZERO -> ByteArray(hunkBytes)
            T_PARENT -> throw IOException("This CHD needs a parent file, which can't be read")
            else -> throw IOException("Unknown hunk type $t in the CHD")
        }
    }

    private fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset + length > fileLength) throw IOException("The CHD is cut short")
        val b = ByteArray(length)
        raf.seek(offset)
        raf.readFully(b)
        return b
    }

    private fun decodeCodec(tag: String, src: ByteArray, n: Int): ByteArray {
        val out = ByteArray(hunkBytes)
        try {
            when (tag) {
                "cdlz", "cdzl" -> decodeCd(tag == "cdlz", src, out)
                "zlib" -> inflate(src, 0, src.size, out, hunkBytes)
                "lzma" -> lzma(src, 0, src.size, out, hunkBytes)
                else -> throw IOException("This CHD uses the \"$tag\" codec (hunk $n), which Sorted can't read yet; it reads cdlz, cdzl, lzma and zlib")
            }
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            throw IOException("Hunk $n of the CHD is damaged", e)
        }
        return out
    }

    /** `cdlz` / `cdzl`: [ECC flags][length of the sector data][sector data, LZMA or deflate][subcode, deflate]. */
    private fun decodeCd(lzma: Boolean, src: ByteArray, out: ByteArray) {
        if (hunkBytes % FRAME != 0) throw IOException("This CHD's hunks don't hold whole CD frames")
        val frames = hunkBytes / FRAME
        val eccBytes = (frames + 7) / 8
        val lenBytes = if (hunkBytes < 65536) 2 else 3
        val header = eccBytes + lenBytes
        if (src.size < header) throw IOException("A CHD hunk is too short")
        var baseLen = ((src[eccBytes].toInt() and 0xFF) shl 8) or (src[eccBytes + 1].toInt() and 0xFF)
        if (lenBytes == 3) baseLen = (baseLen shl 8) or (src[eccBytes + 2].toInt() and 0xFF)
        if (src.size < header + baseLen) throw IOException("A CHD hunk is too short")
        val base = ByteArray(frames * SECTOR)
        if (lzma) lzma(src, header, baseLen, base, base.size) else inflate(src, header, baseLen, base, base.size)
        for (f in 0 until frames) {
            System.arraycopy(base, f * SECTOR, out, f * FRAME, SECTOR)
            if (src[f / 8].toInt() and (1 shl (f % 8)) != 0) {
                CdEcc.sync.copyInto(out, f * FRAME)
                CdEcc.generate(out, f * FRAME)
            }
        }
        if (checks != null) {
            val sub = ByteArray(frames * 96)
            inflate(src, header + baseLen, src.size - header - baseLen, sub, sub.size)
            if (sub.any { it != 0.toByte() }) throw IOException("CD subchannel data cannot be exported to BIN")
        }
    }

    // --- reading data ---

    /** The 2352 sector bytes of CD frame [index] (counted from the start of the CHD), or null past the end. */
    fun frame(index: Long): ByteArray? {
        val perHunk = hunkBytes / FRAME
        if (index < 0 || perHunk == 0 || index >= logicalBytes / FRAME) return null
        val h = hunk((index / perHunk).toInt())
        val at = (index % perHunk).toInt() * FRAME
        return h.copyOfRange(at, at + SECTOR)
    }

    /** [length] bytes of the image at [position] (DVD / ISO CHDs), or null if that goes past the end. */
    fun readBytes(position: Long, length: Int): ByteArray? {
        if (position < 0 || position + length > logicalBytes) return null
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val pos = position + done
            val h = hunk((pos / hunkBytes).toInt())
            val inHunk = (pos % hunkBytes).toInt()
            val n = minOf(length - done, hunkBytes - inHunk)
            System.arraycopy(h, inHunk, out, done, n)
            done += n
        }
        return out
    }

    /**
     * The bytes Redump hashes for this disc: for a CD, the first track exactly as `chdman extractcd` writes its .bin
     * (every frame of the track, [Track.dataSize] bytes each); for a DVD / ISO, the whole image.
     */
    fun redumpStream(): InputStream {
        requireDisc()
        if (!isCd) {
            val total = (logicalBytes + hunkBytes - 1) / hunkBytes
            return PieceStream(total) { i ->
                val h = hunk(i.toInt())
                val left = logicalBytes - i * hunkBytes
                if (left >= hunkBytes) h else h.copyOf(left.toInt())
            }
        }
        val t = tracks.first()
        if (t.dataSize > SECTOR) throw IOException("Track 1 of this CHD has a type Sorted can't read (${t.type})")
        return PieceStream(t.frames.toLong()) { i ->
            val f = frame(t.startFrame + i) ?: throw IOException("The CHD is cut short")
            if (t.dataSize == SECTOR) f else f.copyOf(t.dataSize)
        }
    }

    /** Hands out consecutive pieces (a frame or a hunk) as one stream. */
    private class PieceStream(private val count: Long, private val piece: (Long) -> ByteArray) : InputStream() {
        private var next = 0L
        private var cur = ByteArray(0)
        private var at = 0

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (at >= cur.size) {
                if (next >= count) return -1
                cur = piece(next++)
                at = 0
            }
            val n = minOf(len, cur.size - at)
            System.arraycopy(cur, at, b, off, n)
            at += n
            return n
        }
    }

    companion object {
        private const val SECTOR = 2352
        private const val FRAME = 2448 // sector + 96 bytes of subcode
        private const val HEADER_SIZE = 124
        private const val MAX_HUNK_BYTES = 16 shl 20
        private const val MAX_HUNKS = 6_000_000

        private const val T_NONE = 4
        private const val T_SELF = 5
        private const val T_PARENT = 6
        private const val T_RLE_SMALL = 7
        private const val T_RLE_LARGE = 8
        private const val T_SELF_0 = 9
        private const val T_SELF_1 = 10
        private const val T_PARENT_SELF = 11
        private const val T_PARENT_0 = 12
        private const val T_PARENT_1 = 13
        private const val T_ZERO = 32 // ours: a hunk of an uncompressed CHD that was never written

        private val TRACK = Regex("TRACK:(\\d+) TYPE:(\\S+) SUBTYPE:(\\S+) FRAMES:(\\d+)(?: PREGAP:(\\d+) PGTYPE:(\\S+) PGSUB:(\\S+) POSTGAP:(\\d+))?")

        /** True when the first bytes of [head] look like a CHD. */
        fun looksLikeChd(head: ByteArray) = head.size >= 8 && String(head, 0, 8, Charsets.ISO_8859_1) == "MComprHD"

        /**
         * A free fingerprint of the disc's contents from the header alone: its length and the SHA-1 of the
         * uncompressed data that the file records. Two CHDs of one disc share it however they were compressed.
         * Null when the file isn't a version 5 CHD.
         */
        fun fingerprint(f: File): String? = runCatching {
            RandomAccessFile(f, "r").use { r ->
                if (r.length() < HEADER_SIZE) return@runCatching null
                val h = ByteArray(HEADER_SIZE)
                r.readFully(h)
                if (!looksLikeChd(h) || h.be32(12) != 5) return@runCatching null
                val sha = hex(h, 64, 20)
                if (sha.all { it == '0' }) null else "${h.be64(32)}:$sha"
            }
        }.getOrNull()

        /** Opens [f]; throws an IOException saying why when it isn't a CHD this reader can use. */
        fun open(f: File): ChdFile = open(f, false)

        internal fun open(f: File, verifyHunks: Boolean): ChdFile {
            val raf = try { RandomAccessFile(f, "r") } catch (e: IOException) { throw IOException("Can't open ${f.name}", e) }
            try {
                return parse(raf, verifyHunks)
            } catch (e: Exception) {
                runCatching { raf.close() }
                throw if (e is IOException) e else IOException("${f.name} isn't a CHD Sorted can read (${e.javaClass.simpleName}: ${e.message})", e)
            }
        }

        private fun parse(raf: RandomAccessFile, verifyHunks: Boolean): ChdFile {
            val length = raf.length()
            if (length < HEADER_SIZE) throw IOException("Not a CHD file")
            val h = ByteArray(HEADER_SIZE)
            raf.seek(0)
            raf.readFully(h)
            if (!looksLikeChd(h)) throw IOException("Not a CHD file")
            val version = h.be32(12)
            if (version != 5 || h.be32(8) != HEADER_SIZE) throw IOException("Only version 5 CHD files can be read (this one is version $version)")
            val codecs = (0 until 4).map { tag(h, 16 + it * 4) }
            val logical = h.be64(32)
            val mapOffset = h.be64(40)
            val metaOffset = h.be64(48)
            val hunkBytes = h.be32(56)
            val unitBytes = h.be32(60)
            if (hunkBytes <= 0 || hunkBytes > MAX_HUNK_BYTES || unitBytes <= 0 || logical < 0) throw IOException("The CHD header is damaged")
            if (h.copyOfRange(104, 124).any { it.toInt() != 0 }) throw IOException("This CHD needs a parent file, which can't be read")
            val hunks = if (logical == 0L) 0L else 1 + (logical - 1) / hunkBytes
            if (hunks > MAX_HUNKS) throw IOException("This CHD has too many hunks to read")
            val count = hunks.toInt()

            val compressed = h.be32(16) != 0
            if (mapOffset < 124 || mapOffset > length - (if (compressed) 16L else 4L * count))
                throw IOException("Missing CHD map")
            if (compressed) {
                raf.seek(mapOffset)
                if (raf.readInt().toLong() !in 0L..minOf(33554432L, length - mapOffset - 16)) throw IOException("Invalid map size")
            }
            val type = ByteArray(count)
            val offset = LongArray(count)
            val len = IntArray(count)
            val checks = if (compressed && verifyHunks) ShortArray(count) else null
            if (compressed) readCompressedMap(raf, length, mapOffset, hunkBytes, unitBytes, type, offset, len, checks)
            else readPlainMap(raf, length, mapOffset, hunkBytes, type, offset, len)

            val meta = readMetadata(raf, length, metaOffset)
            return ChdFile(raf, length, hunkBytes, logical, hex(h, 64, 20), codecs, type, offset, len, checks, meta.first, meta.second)
        }

        /** A CHD without compression keeps a plain list of 32-bit hunk numbers (0 = never written). */
        private fun readPlainMap(raf: RandomAccessFile, fileLength: Long, at: Long, hunkBytes: Int, type: ByteArray, offset: LongArray, len: IntArray) {
            val n = type.size
            if (at <= 0 || at + n * 4L > fileLength) throw IOException("The CHD's hunk map is cut short")
            val raw = ByteArray(n * 4)
            raf.seek(at)
            raf.readFully(raw)
            for (i in 0 until n) {
                val v = raw.be32(i * 4).toLong() and 0xFFFFFFFFL
                if (v == 0L) type[i] = T_ZERO.toByte() else { type[i] = T_NONE.toByte(); offset[i] = v * hunkBytes; len[i] = hunkBytes }
            }
        }

        private fun readCompressedMap(
            raf: RandomAccessFile, fileLength: Long, at: Long, hunkBytes: Int, unitBytes: Int,
            type: ByteArray, offset: LongArray, len: IntArray, checks: ShortArray?,
        ) {
            if (at <= 0 || at + 16 > fileLength) throw IOException("The CHD's hunk map is cut short")
            val head = ByteArray(16)
            raf.seek(at)
            raf.readFully(head)
            val mapBytes = head.be32(0).toLong() and 0xFFFFFFFFL
            val firstOffset = ((head[4].toLong() and 0xFF) shl 40) or ((head[5].toLong() and 0xFF) shl 32) or (head.be32(6).toLong() and 0xFFFFFFFFL)
            val mapCrc = ((head[10].toInt() and 0xFF) shl 8) or (head[11].toInt() and 0xFF)
            val lengthBits = head[12].toInt() and 0xFF
            val selfBits = head[13].toInt() and 0xFF
            val parentBits = head[14].toInt() and 0xFF
            if (lengthBits > 32 || selfBits > 32 || parentBits > 32 || at + 16 + mapBytes > fileLength) throw IOException("The CHD's hunk map is damaged")
            val comp = ByteArray(mapBytes.toInt())
            raf.readFully(comp)
            val bits = Bits(comp)
            val huff = MapHuffman.read(bits)

            // First the type of every hunk (with repeat codes), then each hunk's length / offset.
            val n = type.size
            var repeat = 0
            var last = 0
            for (i in 0 until n) {
                if (repeat > 0) { type[i] = last.toByte(); repeat--; continue }
                when (val v = huff.decode(bits)) {
                    T_RLE_SMALL -> { type[i] = last.toByte(); repeat = 2 + huff.decode(bits) }
                    T_RLE_LARGE -> {
                        type[i] = last.toByte()
                        repeat = 2 + 16 + (huff.decode(bits) shl 4)
                        repeat += huff.decode(bits)
                    }
                    else -> { last = v; type[i] = v.toByte() }
                }
            }
            var cur = firstOffset
            var lastSelf = 0L
            var lastParent = 0L
            var crc = 0xFFFF
            for (i in 0 until n) {
                var t = type[i].toInt()
                var off = cur
                var length = 0
                var hunkCrc = 0
                when (t) {
                    0, 1, 2, 3 -> { length = bits.read(lengthBits).toInt(); cur += length; hunkCrc = bits.read(16).toInt() }
                    T_NONE -> { length = hunkBytes; cur += length; hunkCrc = bits.read(16).toInt() }
                    T_SELF -> { off = bits.read(selfBits); lastSelf = off }
                    T_PARENT -> { off = bits.read(parentBits); lastParent = off }
                    T_SELF_1 -> { lastSelf++; t = T_SELF; off = lastSelf }
                    T_SELF_0 -> { t = T_SELF; off = lastSelf }
                    T_PARENT_SELF -> { t = T_PARENT; lastParent = i.toLong() * hunkBytes / unitBytes; off = lastParent }
                    T_PARENT_1 -> { lastParent += hunkBytes / unitBytes; t = T_PARENT; off = lastParent }
                    T_PARENT_0 -> { t = T_PARENT; off = lastParent }
                    else -> throw IOException("The CHD's hunk map is damaged")
                }
                type[i] = t.toByte()
                checks?.set(i, hunkCrc.toShort())
                offset[i] = off
                len[i] = length
                // The map's own CRC covers each entry as 12 bytes: type, length (3), offset (6), hunk CRC (2).
                crc = crc16(crc, t); crc = crc16(crc, length ushr 16); crc = crc16(crc, length ushr 8); crc = crc16(crc, length)
                for (s in 40 downTo 0 step 8) crc = crc16(crc, (off ushr s).toInt())
                crc = crc16(crc, hunkCrc ushr 8); crc = crc16(crc, hunkCrc)
            }
            if (bits.overrun) throw IOException("The CHD's hunk map is cut short")
            if (crc != mapCrc) throw IOException("The CHD's hunk map is damaged (its checksum doesn't match)")
        }

        /** CRC-16/CCITT (poly 0x1021, start 0xFFFF) one byte at a time, as MAME's `crc16_creator`. */
        private fun crc16(crc: Int, byte: Int): Int {
            var c = crc xor ((byte and 0xFF) shl 8)
            repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1 }
            return c and 0xFFFF
        }

        /** Walks the metadata chain for the CD track entries (`CHT2`, older `CHTR`) and a GD-ROM marker. */
        private fun readMetadata(raf: RandomAccessFile, fileLength: Long, first: Long): Pair<List<Track>, Boolean> {
            data class Raw(val number: Int, val type: String, val frames: Int, val pregap: Int, val pgType: String)
            val raw = ArrayList<Raw>()
            var gd = false
            var at = first
            var guard = 0
            while (at != 0L && guard++ < 65536) {
                if (at < 0 || at + 16 > fileLength) break
                val h = ByteArray(16)
                raf.seek(at)
                raf.readFully(h)
                val tag = String(h, 0, 4, Charsets.ISO_8859_1)
                val size = h.be32(4) and 0xFFFFFF
                when (tag) {
                    "CHT2", "CHTR" -> if (size in 1..4096 && at + 16 + size <= fileLength) {
                        val text = ByteArray(size)
                        raf.readFully(text)
                        TRACK.find(String(text, Charsets.ISO_8859_1).trimEnd('\u0000', ' ', '\n'))?.let { m ->
                            val g = m.groupValues
                            raw += Raw(g[1].toInt(), g[2], g[4].toInt(), g[5].toIntOrNull() ?: 0, g[6].ifEmpty { "MODE1" })
                        }
                    }
                    "CHGD", "CHGT" -> gd = true
                }
                at = h.be64(8)
            }
            var start = 0L
            val tracks = raw.sortedBy { it.number }.map {
                Track(it.number, it.type, it.frames, it.pregap, it.pgType, start).also { _ -> start += (it.frames + 3L) / 4 * 4L }
            }
            return tracks to gd
        }

        private fun tag(b: ByteArray, at: Int): String = if (b.be32(at) == 0) "" else String(b, at, 4, Charsets.ISO_8859_1)

        private fun hex(b: ByteArray, at: Int, n: Int) = (at until at + n).joinToString("") { "%02x".format(b[it].toInt() and 0xFF) }

        private fun ByteArray.be64(at: Int): Long = ((be32(at).toLong() and 0xFFFFFFFFL) shl 32) or (be32(at + 4).toLong() and 0xFFFFFFFFL)

        // --- codecs ---

        /** Raw deflate (no zlib header) of exactly [outLen] bytes. */
        private fun inflate(src: ByteArray, off: Int, len: Int, out: ByteArray, outLen: Int) {
            val inf = Inflater(true)
            try {
                // Java's raw inflater wants one spare byte after the data
                inf.setInput(ByteArray(len + 1).also { System.arraycopy(src, off, it, 0, len) })
                var got = 0
                while (got < outLen) {
                    val n = inf.inflate(out, got, outLen - got)
                    if (n == 0 && (inf.finished() || inf.needsInput() || inf.needsDictionary())) break
                    got += n
                }
                if (got != outLen) throw IOException("A CHD hunk is damaged (deflate data ends early)")
            } catch (e: DataFormatException) {
                throw IOException("A CHD hunk is damaged (${e.message})", e)
            } finally {
                inf.end()
            }
        }

        /**
         * Raw LZMA (no header, size known) of exactly [outLen] bytes. chdman writes lc=3 lp=0 pb=2 (props byte 93); the
         * dictionary only has to be at least as big as the output, which is one hunk's worth.
         */
        private fun lzma(src: ByteArray, off: Int, len: Int, out: ByteArray, outLen: Int) {
            val dict = (maxOf(outLen, 4096) + 15) and 15.inv()
            LZMAInputStream(ByteArrayInputStream(src, off, len), outLen.toLong(), 93.toByte(), dict).use { s ->
                var got = 0
                while (got < outLen) {
                    val n = s.read(out, got, outLen - got)
                    if (n < 0) throw EOFException("A CHD hunk is damaged (LZMA data ends early)")
                    got += n
                }
            }
        }
    }

    /** MSB-first bit reader; reading past the end gives zeros and sets [overrun]. */
    private class Bits(private val d: ByteArray) {
        private var pos = 0L
        val overrun: Boolean get() = pos > d.size * 8L

        fun peek(n: Int): Long {
            if (n == 0) return 0
            val first = (pos ushr 3).toInt()
            var acc = 0L
            for (i in 0 until 5) acc = (acc shl 8) or (if (first + i < d.size) (d[first + i].toLong() and 0xFF) else 0L)
            val shift = 40 - (pos and 7).toInt() - n
            return (acc ushr shift) and ((1L shl n) - 1)
        }

        fun skip(n: Int) { pos += n }

        fun read(n: Int): Long = peek(n).also { pos += n }
    }

    /** The 16-symbol, 8-bit Huffman code the hunk map's types are written with (stored as code lengths, run-length packed). */
    private class MapHuffman private constructor(private val lookup: IntArray) {
        fun decode(b: Bits): Int {
            val v = lookup[b.peek(MAX_BITS).toInt()]
            if (v < 0) throw IOException("The CHD's hunk map is damaged")
            b.skip(v and 0x1F)
            return v ushr 5
        }

        companion object {
            private const val CODES = 16
            private const val MAX_BITS = 8
            private const val NUM_BITS = 4 // bits per stored code length when MAX_BITS is 8..15

            fun read(b: Bits): MapHuffman {
                val lengths = IntArray(CODES)
                var cur = 0
                while (cur < CODES) {
                    var n = b.read(NUM_BITS).toInt()
                    if (n != 1) lengths[cur++] = n
                    else {
                        n = b.read(NUM_BITS).toInt()
                        if (n == 1) lengths[cur++] = 1 // a doubled 1 is a single 1
                        else {
                            val rep = b.read(NUM_BITS).toInt() + 3
                            if (cur + rep > CODES) throw IOException("The CHD's hunk map is damaged")
                            repeat(rep) { lengths[cur++] = n }
                        }
                    }
                }
                // Canonical codes: the longest codes get the lowest numbers.
                val histo = IntArray(33)
                for (l in lengths) { if (l > MAX_BITS) throw IOException("The CHD's hunk map is damaged"); histo[l]++ }
                var start = 0
                for (len in 32 downTo 1) {
                    val next = (start + histo[len]) shr 1
                    if (len != 1 && next * 2 != start + histo[len]) throw IOException("The CHD's hunk map is damaged")
                    histo[len] = start
                    start = next
                }
                val lookup = IntArray(1 shl MAX_BITS) { -1 }
                for (sym in 0 until CODES) {
                    val l = lengths[sym]
                    if (l == 0) continue
                    val code = histo[l]++
                    val shift = MAX_BITS - l
                    val from = code shl shift
                    val to = ((code + 1) shl shift) - 1
                    if (to >= lookup.size) throw IOException("The CHD's hunk map is damaged")
                    for (i in from..to) lookup[i] = (sym shl 5) or l
                }
                return MapHuffman(lookup)
            }
        }
    }
}

/**
 * The CD sector error correction chdman removes from data sectors it can rebuild: the P and Q parity (ECMA-130, annex A),
 * regenerated here exactly as libchdr does. [generate] works on one raw 2352-byte sector whose sync and header are in place.
 */
internal object CdEcc {
    val sync = byteArrayOf(0, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, 0)

    /** CDZL can omit sync and parity only if decoding reproduces every original byte.
     * Work on the encoder copy. Keep the source hunk intact for CRC and stored fallback. */
    fun stripIfReproducible(raw: ByteArray, src: Int, sectors: ByteArray, dst: Int): Boolean {
        for (i in sync.indices) if (raw[src + i] != sync[i]) return false
        if (raw[src + 15].toInt() !in 1..2) return false
        generate(sectors, dst)
        for (i in P_OFFSET until 2352) {
            if (raw[src + i] != sectors[dst + i]) {
                raw.copyInto(sectors, dst + P_OFFSET, src + P_OFFSET, src + 2352)
                return false
            }
        }
        sectors.fill(0, dst, dst + sync.size)
        sectors.fill(0, dst + P_OFFSET, dst + 2352)
        return true
    }
    private const val P_OFFSET = 0x81C
    private const val P_BYTES = 86
    private const val P_COMP = 24
    private const val Q_OFFSET = P_OFFSET + 2 * P_BYTES
    private const val Q_BYTES = 52
    private const val Q_COMP = 43

    private val F = IntArray(256) { ((it shl 1) xor (if (it and 0x80 != 0) 0x11D else 0)) and 0xFF }
    private val B = IntArray(256).also { b -> for (i in 0 until 256) b[i xor F[i]] = i }
    internal val P = offsets(P_BYTES, P_COMP, 2, 86)
    internal val Q = offsets(Q_BYTES, Q_COMP, 86, 88)

    /** For each parity byte, the positions (after the 12 sync bytes) of the bytes it covers. */
    private fun offsets(majorCount: Int, minorCount: Int, majorMult: Int, minorInc: Int): IntArray {
        val size = majorCount * minorCount
        val out = IntArray(size)
        var n = 0
        for (major in 0 until majorCount) {
            var index = (major shr 1) * majorMult + (major and 1)
            for (minor in 0 until minorCount) {
                out[n++] = index
                index += minorInc
                if (index >= size) index -= size
            }
        }
        return out
    }

    fun generate(s: ByteArray, at: Int) {
        val mode2 = s[at + 15].toInt() == 2 // in mode 2 the 4 address bytes count as zero
        fun parity(offs: IntArray, count: Int, comp: Int, dest: Int) {
            for (i in 0 until count) {
                var v1 = 0
                var v2 = 0
                for (c in 0 until comp) {
                    val o = offs[i * comp + c]
                    val b = if (mode2 && o < 4) 0 else s[at + 12 + o].toInt() and 0xFF
                    v1 = v1 xor b
                    v2 = v2 xor b
                    v1 = F[v1]
                }
                v1 = B[F[v1] xor v2]
                v2 = v2 xor v1
                s[at + dest + i] = v1.toByte()
                s[at + dest + count + i] = v2.toByte()
            }
        }
        parity(P, P_BYTES, P_COMP, P_OFFSET) // P first: Q covers the P bytes
        parity(Q, Q_BYTES, Q_COMP, Q_OFFSET)
    }
}
