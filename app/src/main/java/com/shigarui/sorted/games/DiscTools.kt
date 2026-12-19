package com.shigarui.sorted.games

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException

enum class DiscPreset(val label: String, val level: Int, val suffix: String) {
    FAST("Fast", 3, ".chd"), HIGH("High", 9, " (High).chd"), MAXIMUM("Maximum", 9, " (Maximum).chd")
}

enum class DiscAction(val label: String) {
    DVD("DVD / PSP ISO to CHD"), CD("CD to CHD"), EXTRACT("Extract disc"), VERIFY("Verify disc")
}

/** Local-only optical disc jobs. Never mutate the source or replace an existing output. */
object DiscTools {
    private const val MAX_IMAGE = 10L shl 30
    private val trackPattern = Regex("""TRACK:(\d+) TYPE:(\S+) SUBTYPE:NONE FRAMES:(\d+) PREGAP:(\d+) PGTYPE:(\S+) PGSUB:NONE POSTGAP:0""")
    private data class Layout(val bytes: Long, val tracks: List<DiscTrack>, val digest: ByteArray)
    private val lock = Any()

    private fun inspect(file: File): Layout = RandomAccessFile(file, "r").use { f ->
        require(f.readLong() == 0x4d436f6d70724844L && f.readInt() == 124 && f.readInt() == 5) { "Requires a v5 CHD" }
        require(f.readInt() != 0) { "Uncompressed CHD has no verified digest" }
        f.seek(32)
        val bytes = f.readLong()
        val map = f.readLong()
        var at = f.readLong()
        val hunk = f.readInt()
        val unit = f.readInt()
        require(bytes in 1..MAX_IMAGE && hunk in 2048..1048576 && unit in listOf(2048, 2448) &&
            hunk % unit == 0 && bytes % unit == 0L && (bytes - 1) / hunk < 3000000) { "Unsupported disc size or sector layout" }
        val raw = ByteArray(20).also(f::readFully)
        val full = ByteArray(20).also(f::readFully)
        require(map in 124..f.length() - 16) { "Invalid CHD map" }
        f.seek(map)
        require(f.readInt() in 1..(32 shl 20)) { "Invalid or oversized CHD map" }
        val meta = mutableListOf<DiscMeta>()
        val tracks = mutableListOf<DiscTrack>()
        val seen = mutableSetOf<Long>()
        while (at != 0L) {
            require(at in 124..f.length() - 16 && seen.add(at) && seen.size <= 99) { "Invalid disc metadata" }
            f.seek(at)
            val tag = String(ByteArray(4).also(f::readFully), Charsets.US_ASCII)
            val len = f.readInt()
            at = f.readLong()
            require(len ushr 24 == 1 && (len and 0xffffff) in 1..4096) { "Unsupported metadata flags or length" }
            val body = ByteArray(len and 0xffffff).also(f::readFully)
            meta += DiscMeta(tag, body)
            if (tag == "DVD " && unit == 2048 && meta.size == 1) continue
            require(tag == "CHT2" && unit == 2448) { "Only standalone CD and DVD images are supported" }
            val m = trackPattern.matchEntire(String(body).trimEnd('\u0000')) ?: error("Unsupported CD layout or subchannel")
            val (n, kind, frames, gap, pg) = m.destructured
            val stored = pg.startsWith("V")
            require(n.toInt() == tracks.size + 1 && kind in DiscTrack.types.values && frames.toInt() in 1..450000 &&
                gap.toInt() in 0..450000 && (!stored || (pg == "V$kind" && gap.toInt() < frames.toInt()))) { "Unsupported track or gap" }
            tracks += DiscTrack(kind, frames.toInt(), gap.toInt(), stored)
        }
        require(meta.isNotEmpty() && (unit == 2048 || tracks.sumOf { it.padded * 2448L } == bytes)) { "Disc metadata doesn't match image" }
        require(DiscMeta.overall(raw, meta).contentEquals(full)) { "CHD metadata checksum mismatch" }
        Layout(bytes, tracks, raw)
    }

    fun execute(source: File, action: DiscAction, progress: (String, Long, Long) -> Unit = { _, _, _ -> },
                cancelled: () -> Boolean = { false }, preset: DiscPreset = DiscPreset.FAST): String {
        fun checkRunning() { if (cancelled()) throw CancellationException() }
        checkRunning()
        val root = source.absoluteFile.parentFile!!
        require(source.isFile && source.length() > 0) { "Missing or empty input" }
        val ext = source.extension.lowercase()
        val create = action == DiscAction.CD || action == DiscAction.DVD
        val verify = action == DiscAction.VERIFY
        val tracks = when {
            action == DiscAction.CD && ext == "cue" -> DiscLayout.cue(source)
            create -> {
                require(ext == "iso" && source.length() % 2048 == 0L && source.length() <= MAX_IMAGE) { "Expected a 2048-byte sector ISO up to 10 GiB" }
                if (action == DiscAction.CD) {
                    require(source.length() / 2048 <= 450000) { "Too large for a CD" }
                    listOf(DiscTrack("MODE1", (source.length() / 2048).toInt(), source = source))
                } else emptyList()
            }
            else -> { require(ext == "chd"); emptyList() }
        }
        val existing = if (create) null else inspect(source)
        val cd = (existing?.tracks ?: tracks).isNotEmpty()
        val total = existing?.bytes ?: if (cd) tracks.sumOf { it.padded * 2448L } else source.length()
        require(total in 1..MAX_IMAGE && (!cd || total <= 450000L * 2448)) { "Disc exceeds supported size" }
        val inputs = (listOf(source) + tracks.mapNotNull { it.source }).associateWith { it.length() to it.lastModified() }
        val suffix = if (create) preset.suffix else if (cd) " (tracks)" else ".iso"
        val target = File(root, source.nameWithoutExtension + suffix)
        if (!verify) {
            require(!target.exists()) { target.name + " already exists. Original kept." }
            val space = root.usableSpace
            require(space <= 0 || space > total + total / 100 + 1048576) { "Insufficient free space for safe conversion" }
        }
        val temp = when {
            verify -> null
            !create && cd -> Files.createTempDirectory(root.toPath(), ".sorted-disc-").toFile()
            else -> File.createTempFile(".sorted-disc-", ".part", root)
        }
        val owned = mutableListOf<File>()
        var published = false
        try {
            if (create) {
                ChdWriter.write(temp!!, source, tracks, total, preset) { done ->
                    checkRunning()
                    progress("Compressing · " + preset.label, done, total)
                }
            }
            val file = if (create) temp!! else source
            val layout = existing ?: inspect(file)
            val extracting = action == DiscAction.EXTRACT
            val digest = MessageDigest.getInstance("SHA-1")
            val cue = StringBuilder()
            ChdFile.open(file, verifyHunks = true).use { chd ->
                chd.requireDisc()
                val out = if (extracting && !cd) FileOutputStream(temp!!).buffered(262144) else null
                var trackIndex = 0
                var frame = 0
                var bin: java.io.OutputStream? = null
                val audio = ByteArray(2352)
                try {
                    var done = 0L
                    var index = 0
                    while (done < total) {
                        checkRunning()
                        val data = chd.hunk(index++)
                        val used = minOf(data.size.toLong(), total - done).toInt()
                        digest.update(data, 0, used)
                        out?.write(data, 0, used)
                        if (extracting && cd) for (pos in 0 until used step 2448) {
                            val track = layout.tracks[trackIndex]
                            if (frame == 0) {
                                val num = (trackIndex + 1).toString().padStart(2, '0')
                                val part = File(temp, "Track $num.bin")
                                check(part.createNewFile())
                                owned += part
                                bin = part.outputStream().buffered(131072)
                                cue.appendLine("FILE \"" + part.name + "\" BINARY")
                                cue.appendLine("  TRACK $num " + track.cueType)
                                if (track.storedGap) cue.appendLine("    INDEX 00 00:00:00")
                                else if (track.gap > 0) cue.appendLine("    PREGAP " + DiscTrack.time(track.gap))
                                cue.appendLine("    INDEX 01 " + DiscTrack.time(if (track.storedGap) track.gap else 0))
                            }
                            if (frame < track.frames) {
                                require((track.width until 2448).all { data[pos + it] == 0.toByte() }) {
                                    "Track contains extra data that cannot be exported to BIN"
                                }
                                if (track.kind == "AUDIO") {
                                    data.copyInto(audio, 0, pos, pos + 2352)
                                    ChdWriter.swapAudio(audio, 0)
                                    bin!!.write(audio)
                                } else bin!!.write(data, pos, track.width)
                            }
                            if (++frame == track.padded) {
                                bin!!.close()
                                bin = null
                                trackIndex++
                                frame = 0
                            }
                        }
                        done += used
                        if (index % 32 == 0 || done == total) progress(if (extracting) "Extracting and checking" else "Verifying", done, total)
                    }
                } finally { out?.close(); bin?.close() }
            }
            require(digest.digest().contentEquals(layout.digest)) { "CHD data checksum mismatch" }
            if (extracting && cd) {
                val sheet = File(temp, "Disc.cue")
                check(sheet.createNewFile())
                owned += sheet
                sheet.writeText(cue.toString())
                require(DiscLayout.cue(sheet).map { it.copy(source = null) } == layout.tracks) { "Track verification failed" }
            } else if (extracting) require(temp!!.length() == total) { "Incomplete ISO" }
            checkRunning()
            require(inputs.all { (f, state) -> f.length() == state.first && f.lastModified() == state.second }) { "Input changed during conversion" }
            if (verify) return "Verified " + source.name + if (cd) " · " + layout.tracks.size + " CD tracks" else " · DVD"
            synchronized(lock) {
                checkRunning()
                Files.move(temp!!.toPath(), target.toPath())
                published = true
            }
            return "Created " + target.name + " · original kept"
        } finally {
            if (!published) {
                owned.forEach { it.delete() }
                temp?.delete()
            }
        }
    }
}
