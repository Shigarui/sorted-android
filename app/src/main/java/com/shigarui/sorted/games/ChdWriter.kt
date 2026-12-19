package com.shigarui.sorted.games

import org.tukaani.xz.BasicArrayCache
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.LZMAOutputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.Deflater

internal data class DiscMeta(val tag: String, val data: ByteArray) {
    constructor(tag: String, value: String) : this(tag, (value + "\u0000").toByteArray())
    companion object {
        fun overall(raw: ByteArray, meta: List<DiscMeta>): ByteArray {
            val sha = MessageDigest.getInstance("SHA-1")
            val records = meta.map { it.tag.toByteArray() + sha.digest(it.data) }
            sha.update(raw)
            records.sortedWith { a, b ->
                val i = a.indices.firstOrNull { a[it] != b[it] }
                if (i == null) 0 else (a[i].toInt() and 255) - (b[i].toInt() and 255)
            }.forEach { sha.update(it) }
            return sha.digest()
        }
    }
}

/** CHD v5, raw DEFLATE and optional raw LZMA. One worker, no deduplication table.
 * Map symbols use equal four-bit codes. A 16-bit length makes each payload byte aligned.
 */
internal object ChdWriter {
    /** Each hunk is independently seekable. Reuse the large match-finder arrays across hunks. */
    private class LzmaCandidate(size: Int) : ByteArrayOutputStream(size + 256) {
        private val arrays = BasicArrayCache()
        private val options = LZMA2Options(6).apply {
            dictSize = size
            setLcLp(3, 0)
            pb = 2
        }

        fun encode(data: ByteArray) {
            reset()
            // Boolean overload writes no .lzma header. CHD supplies the output length, so omit EOS.
            LZMAOutputStream(this, options, false, arrays).use { it.write(data) }
        }

        fun copyToBuffer(target: ByteArray, offset: Int) {
            buf.copyInto(target, offset, 0, count)
        }
    }

    private val table = IntArray(256) {
        var v = it shl 8
        repeat(8) { v = if (v and 32768 != 0) (v shl 1) xor 0x1021 else v shl 1 }
        v and 65535
    }

    private fun update(crc: Int, b: Int) = ((crc shl 8) and 65535) xor table[(crc ushr 8) xor (b and 255)]
    fun crc16(data: ByteArray): Int {
        var crc = 65535
        for (b in data) crc = update(crc, b.toInt())
        return crc
    }

    fun write(target: File, source: File, tracks: List<DiscTrack>, logical: Long, preset: DiscPreset, progress: (Long) -> Unit) {
        val cd = tracks.isNotEmpty()
        val size = if (cd) 8 * 2448 else 4096
        val count = ((logical + size - 1) / size).toInt()
        val meta = if (cd) tracks.mapIndexed { i, t -> DiscMeta("CHT2", t.metadata(i + 1)) }
            else listOf(DiscMeta("DVD ", ""))
        val raw = MessageDigest.getInstance("SHA-1")
        val lengths = ShortArray(count)
        val crcs = ShortArray(count)
        val types = ByteArray(count)
        val block = ByteArray(size)
        val packed = ByteArray(size + 256)
        val sectors = ByteArray(2352 * 8)
        val subcode = ByteArray(96 * 8)
        val lzma = if (preset == DiscPreset.MAXIMUM) LzmaCandidate(if (cd) sectors.size else size) else null
        val def = Deflater(preset.level, true)
        var rawSlots = 0
        fun deflate(data: ByteArray, offset: Int): Int {
            def.reset()
            def.setInput(data)
            def.finish()
            val n = def.deflate(packed, offset, packed.size - offset)
            check(def.finished()) { "CHD compression failed" }
            return n
        }
        var pos = 124L
        var mapCrc = 65535
        var index = 0
        fun compress(data: ByteArray, offset: Int): Int {
            val zlibSize = deflate(data, offset)
            if (lzma != null) {
                lzma.encode(data)
                if (lzma.size() < zlibSize) {
                    lzma.copyToBuffer(packed, offset)
                    types[index] = 1
                    return lzma.size()
                }
            }
            return zlibSize
        }
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(target), 262144)).use { out ->
                out.write(ByteArray(124))
                meta.forEachIndexed { i, m ->
                    pos += 16 + m.data.size
                    out.writeBytes(m.tag)
                    out.writeInt(0x01000000 or m.data.size)
                    out.writeLong(if (i == meta.lastIndex) 0L else pos)
                    out.write(m.data)
                }
                val first = pos
                fun emit() {
                    val used = minOf(size.toLong(), logical - index.toLong() * size).toInt()
                    raw.update(block, 0, used)
                    val crc = crc16(block)
                    val n = if (!cd) compress(block, 0) else {
                        var flags = 0
                        repeat(8) { i ->
                            block.copyInto(sectors, i * 2352, i * 2448, i * 2448 + 2352)
                            if (rawSlots and (1 shl i) != 0 &&
                                CdEcc.stripIfReproducible(block, i * 2448, sectors, i * 2352)) {
                                flags = flags or (1 shl i)
                            }
                        }
                        rawSlots = 0
                        val base = compress(sectors, 3)
                        packed[0] = flags.toByte()
                        packed[1] = (base ushr 8).toByte()
                        packed[2] = base.toByte()
                        // CD LZMA uses DEFLATE for the subchannel stream too.
                        3 + base + deflate(subcode, 3 + base)
                    }
                    val len = minOf(size, n)
                    out.write(if (len == size) block else packed, 0, len)
                    lengths[index] = len.toShort()
                    crcs[index] = crc.toShort()
                    if (len == size) types[index] = 4
                    mapCrc = update(mapCrc, types[index].toInt())
                    for (shift in 16 downTo 0 step 8) mapCrc = update(mapCrc, len ushr shift)
                    for (shift in 40 downTo 0 step 8) mapCrc = update(mapCrc, (pos ushr shift).toInt())
                    mapCrc = update(update(mapCrc, crc ushr 8), crc)
                    pos += len
                    index++
                    if (index % 32 == 0 || index == count) progress(minOf(logical, index.toLong() * size))
                }
                if (!cd) {
                    FileInputStream(source).buffered(262144).let { java.io.DataInputStream(it) }.use { input ->
                        repeat(count) { i ->
                            val bytes = minOf(size.toLong(), logical - i.toLong() * size).toInt()
                            if (bytes != size) block.fill(0)
                            input.readFully(block, 0, bytes)
                            emit()
                        }
                    }
                } else {
                    var slot = 0
                    for (track in tracks) {
                        FileInputStream(track.source!!).use { stream ->
                            stream.channel.position(track.offset)
                            val input = java.io.DataInputStream(stream.buffered(262144))
                            repeat(track.padded) { frame ->
                                if (frame < track.frames) {
                                    input.readFully(block, slot * 2448, track.width)
                                    if (track.kind == "AUDIO") swapAudio(block, slot * 2448)
                                    else if (preset != DiscPreset.FAST && track.width == 2352)
                                        rawSlots = rawSlots or (1 shl slot)
                                }
                                if (++slot == 8) {
                                    emit()
                                    block.fill(0)
                                    slot = 0
                                }
                            }
                        }
                    }
                    if (slot > 0) emit()
                }
                check(index == count)
                // Odd symbol counts need half a byte of padding at the END of the bit stream.
                val mapBytes = 8 + (count + 1) / 2 + count * 2 + lengths.count { it.toInt() < size } * 2
                out.writeInt(mapBytes)
                out.writeShort((first ushr 32).toInt())
                out.writeInt(first.toInt())
                out.writeShort(mapCrc)
                out.writeInt(16 shl 24)
                out.writeLong(0x4444444444444444L)
                var pending = -1
                fun nibble(v: Int) {
                    if (pending < 0) pending = v and 15
                    else { out.writeByte((pending shl 4) or (v and 15)); pending = -1 }
                }
                fun word(v: Int) {
                    nibble(v ushr 12); nibble(v ushr 8); nibble(v ushr 4); nibble(v)
                }
                for (type in types) nibble(type.toInt())
                for (i in lengths.indices) {
                    if (lengths[i].toInt() < size) word(lengths[i].toInt())
                    word(crcs[i].toInt())
                }
                if (pending >= 0) nibble(0)
            }
        } finally { def.end() }
        RandomAccessFile(target, "rw").use { h ->
            h.writeBytes("MComprHD")
            h.writeInt(124)
            h.writeInt(5)
            h.writeBytes(if (cd) "cdzl" else "zlib")
            if (lzma != null) h.writeBytes(if (cd) "cdlz" else "lzma") else h.writeInt(0)
            h.writeLong(0)
            h.writeLong(logical)
            h.writeLong(pos)
            h.writeLong(124)
            h.writeInt(size)
            h.writeInt(if (cd) 2448 else 2048)
            val digest = raw.digest()
            h.write(digest)
            h.write(DiscMeta.overall(digest, meta))
            h.fd.sync()
        }
    }

    fun swapAudio(bytes: ByteArray, start: Int) {
        for (i in start until start + 2352 step 2) {
            val old = bytes[i]
            bytes[i] = bytes[i + 1]
            bytes[i + 1] = old
        }
    }
}
