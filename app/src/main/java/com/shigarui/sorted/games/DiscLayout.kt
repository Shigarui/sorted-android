package com.shigarui.sorted.games

import java.io.File
import java.io.IOException

/** A CUE frame range includes INDEX 00 bytes, but never a synthetic PREGAP. */
internal data class DiscTrack(
    val kind: String, val frames: Int, val gap: Int = 0, val storedGap: Boolean = false,
    val source: File? = null, val offset: Long = 0,
) {
    val width get() = if (kind == "MODE1") 2048 else 2352
    val padded get() = (frames + 3) / 4 * 4
    val cueType get() = types.entries.first { it.value == kind }.key

    fun metadata(number: Int): String {
        val pg = if (storedGap) "V$kind" else "MODE1"
        return "TRACK:$number TYPE:$kind SUBTYPE:NONE FRAMES:$frames PREGAP:$gap PGTYPE:$pg PGSUB:NONE POSTGAP:0"
    }

    companion object {
        val types = mapOf("MODE1/2048" to "MODE1", "MODE1/2352" to "MODE1_RAW",
            "MODE2/2352" to "MODE2_RAW", "AUDIO" to "AUDIO")
        fun time(frames: Int) = "%02d:%02d:%02d".format(java.util.Locale.ROOT, frames / 4500, frames / 75 % 60, frames % 75)
    }
}

internal object DiscLayout {
    private val fileLine = Regex("""FILE\s+(?:"([^"]+)"|(\S+))\s+BINARY""", RegexOption.IGNORE_CASE)
    private val trackLine = Regex("""TRACK\s+(\d{1,2})\s+(\S+)""", RegexOption.IGNORE_CASE)
    private val timing = Regex("""(INDEX\s+0[01]|PREGAP)\s+(\d{1,3}):([0-5]\d):(\d\d)""", RegexOption.IGNORE_CASE)
    private data class Entry(val file: File, val kind: String, var index: Int = -1, var zero: Int = -1, var gap: Int = -1)

    fun cue(cue: File): List<DiscTrack> {
        require(cue.isFile && cue.length() in 1..262144) { "Missing or oversized CUE" }
        val root = cue.canonicalFile.parentFile!!
        val entries = mutableListOf<Entry>()
        val files = mutableSetOf<File>()
        var current: File? = null
        cue.readLines().forEachIndexed { i, line ->
            val s = line.removePrefix("\uFEFF").trim()
            if (s.isEmpty() || s.startsWith("REM ", true)) return@forEachIndexed
            val f = fileLine.matchEntire(s)
            val t = trackLine.matchEntire(s)
            val at = timing.matchEntire(s)
            fun invalid(): Nothing = throw IOException("Unsupported CUE layout at line " + (i + 1))
            when {
                f != null -> {
                    if (current != entries.lastOrNull()?.file) invalid()
                    val name = f.groupValues[1].ifEmpty { f.groupValues[2] }
                    if ('/' in name || '\\' in name || ':' in name || !name.endsWith(".bin", true)) invalid()
                    val bin = File(root, name).canonicalFile
                    require(bin.parentFile == root && bin.isFile && files.add(bin)) { "Missing, outside or repeated BIN: $name" }
                    current = bin
                }
                t != null -> {
                    if (t.groupValues[1].toInt() != entries.size + 1) invalid()
                    entries += Entry(current ?: invalid(), DiscTrack.types[t.groupValues[2].uppercase()] ?: invalid())
                }
                at != null -> {
                    val e = entries.lastOrNull() ?: invalid()
                    val (_, key, m, sec, frame) = at.groupValues
                    if (current != e.file || frame.toInt() >= 75 || e.index >= 0) invalid()
                    val value = m.toInt() * 4500 + sec.toInt() * 75 + frame.toInt()
                    when {
                        key.endsWith("01") -> e.index = value
                        e.zero >= 0 || e.gap >= 0 -> invalid()
                        key.endsWith("00") -> e.zero = value
                        else -> e.gap = value
                    }
                }
                else -> invalid()
            }
        }
        require(entries.isNotEmpty() && entries.last().file == current) { "Incomplete CUE" }
        return entries.mapIndexed { i, e ->
            val width = if (e.kind == "MODE1") 2048 else 2352
            val start = if (e.zero >= 0) e.zero else e.index
            val next = entries.getOrNull(i + 1)?.takeIf { it.file == e.file }
            val length = e.file.length()
            require(start >= 0 && e.index >= start && length % width == 0L &&
                (entries.getOrNull(i - 1)?.file == e.file || start == 0) &&
                (next == null || (next.kind == "MODE1") == (width == 2048))) { "Invalid track or sector size at track " + (i + 1) }
            val end = if (next == null) length / width else (if (next.zero >= 0) next.zero else next.index).toLong()
            require(end > e.index && end <= length / width && end <= 450000) { "Invalid track length at track " + (i + 1) }
            DiscTrack(e.kind, (end - start).toInt(), if (e.zero >= 0) e.index - start else e.gap.coerceAtLeast(0),
                e.zero >= 0, e.file, start.toLong() * width)
        }
    }
}
