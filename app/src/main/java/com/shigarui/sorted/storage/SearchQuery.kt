package com.shigarui.sorted.storage

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek

/**
 * Everything-style search filters, parsed once and matched against [FileEntry]s.
 *
 * Grammar (space separated, every term must match, case and accents ignored):
 *  - `report` part of the name; `a|b` either; `"two words"` a phrase
 *  - `*.pdf`, `IMG_????.jpg` wildcards match the whole name
 *  - `!tmp` (or `!ext:tmp`) excludes
 *  - `ext:pdf;docx` (also `,` or `|`), `type:image|video|audio|doc|archive|apk|code|folder|file`
 *  - `folder:` / `file:` only folders / only files
 *  - `size:>100mb`, `size:<=2kb`, `size:10mb..1gb`, `size:empty`
 *  - `dm:today|yesterday|thisweek|lastweek|thismonth|thisyear`, `dm:7d` (last 7 days), `dm:>2026-01-01`,
 *    `dm:2026-01-01..2026-02-01`, `dm:2026-03-05`
 *  - `path:download` part of the folder path
 *  - `regex:^IMG_\d+` regular expression on the name
 */
class SearchQuery private constructor(
    private val terms: List<Term>,
    /** Longest plain name fragment that every match must contain: lets backends and the index pre-filter. */
    val nameHint: String,
    val raw: String,
) {
    val isEmpty: Boolean get() = terms.isEmpty()

    /** True when the query uses more than plain name text (so a backend's own name search isn't enough). */
    val hasFilters: Boolean get() = terms.any { it.term !is NameContains }

    fun matches(entry: FileEntry): Boolean = terms.all { it.test(entry) }

    private sealed interface Matcher { fun test(e: FileEntry): Boolean }
    private data class Term(val term: Matcher, val negate: Boolean) {
        fun test(e: FileEntry): Boolean = term.test(e) != negate
    }

    private class NameContains(val options: List<String>) : Matcher {
        override fun test(e: FileEntry): Boolean { val n = fold(e.name); return options.any { n.contains(it) } }
    }
    private class NameGlob(val regexes: List<Regex>) : Matcher {
        override fun test(e: FileEntry): Boolean { val n = fold(e.name); return regexes.any { it.matches(n) } }
    }
    private class NameRegex(val regex: Regex) : Matcher {
        override fun test(e: FileEntry): Boolean = regex.containsMatchIn(e.name)
    }
    private class ExtIn(val exts: Set<String>) : Matcher {
        override fun test(e: FileEntry): Boolean = !e.isDir && fold(e.ext) in exts
    }
    private class KindIn(val kinds: Set<FileKind>, val anyFile: Boolean) : Matcher {
        override fun test(e: FileEntry): Boolean = (anyFile && !e.isDir) || e.kind in kinds
    }
    private class SizeRange(val min: Long?, val max: Long?) : Matcher {
        override fun test(e: FileEntry): Boolean =
            !e.isDir && (min == null || e.size >= min) && (max == null || e.size <= max)
    }
    private class DateRange(val fromMs: Long?, val toMs: Long?) : Matcher {
        override fun test(e: FileEntry): Boolean =
            e.modifiedMs > 0 && (fromMs == null || e.modifiedMs >= fromMs) && (toMs == null || e.modifiedMs < toMs)
    }
    private class PathContains(val options: List<String>) : Matcher {
        override fun test(e: FileEntry): Boolean { val p = fold(e.parentPath); return options.any { p.contains(it) } }
    }
    private object Never : Matcher { override fun test(e: FileEntry) = false }

    companion object {
        /** Lower case with accents removed, so `Café` and `cafe` match. */
        fun fold(s: String): String {
            val lower = s.lowercase()
            if (lower.all { it.code < 128 }) return lower
            return Normalizer.normalize(lower, Normalizer.Form.NFD).replace(COMBINING, "")
        }

        private val COMBINING = Regex("\\p{Mn}+")

        fun parse(text: String, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): SearchQuery {
            val terms = mutableListOf<Term>()
            var hint = ""
            for (token in tokenize(text)) {
                var t = token
                var negate = false
                while (t.startsWith("!")) { negate = !negate; t = t.drop(1) }
                if (t.isEmpty()) continue
                val colon = t.indexOf(':')
                val key = if (colon > 0) t.substring(0, colon).lowercase() else ""
                val value = if (colon > 0) t.substring(colon + 1) else t
                val matcher: Matcher = when (key) {
                    "ext" -> ExtIn(value.split(';', ',', '|').map { fold(it.trim().trimStart('.')) }.filter { it.isNotEmpty() }.toSet())
                    "type" -> parseKinds(value)
                    "folder" -> KindIn(setOf(FileKind.FOLDER), anyFile = false)
                    "file" -> KindIn(emptySet(), anyFile = true)
                    "size" -> parseSize(value) ?: Never
                    "dm", "date" -> parseDate(value, nowMs, zone) ?: Never
                    "path" -> PathContains(value.split('|').map { fold(it) }.filter { it.isNotEmpty() })
                    "regex" -> runCatching { NameRegex(Regex(value, RegexOption.IGNORE_CASE)) }.getOrElse { Never }
                    else -> nameMatcher(t)
                }
                if (matcher is NameContains && !negate && matcher.options.size == 1 && matcher.options[0].length > hint.length) {
                    hint = matcher.options[0]
                }
                terms += Term(matcher, negate)
            }
            return SearchQuery(terms, hint, text)
        }

        private fun nameMatcher(t: String): Matcher {
            val options = t.split('|').map { fold(it) }.filter { it.isNotEmpty() }
            if (options.isEmpty()) return Never
            return if (options.any { '*' in it || '?' in it }) NameGlob(options.map { globToRegex(it) })
            else NameContains(options)
        }

        fun globToRegex(glob: String): Regex {
            val sb = StringBuilder()
            for (c in glob) when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                else -> sb.append(Regex.escape(c.toString()))
            }
            return Regex(sb.toString())
        }

        /** Splits on spaces, keeping `"quoted phrases"` (and `key:"quoted value"`) together. */
        fun tokenize(text: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var quoted = false
            for (c in text) {
                when {
                    c == '"' -> quoted = !quoted
                    c.isWhitespace() && !quoted -> { if (cur.isNotEmpty()) out += cur.toString(); cur.clear() }
                    else -> cur.append(c)
                }
            }
            if (cur.isNotEmpty()) out += cur.toString()
            return out
        }

        private fun parseKinds(value: String): Matcher {
            val kinds = mutableSetOf<FileKind>()
            var anyFile = false
            for (v in value.lowercase().split('|', ',', ';')) when (v.trim()) {
                "image", "images", "pic", "picture", "photo" -> kinds += FileKind.IMAGE
                "video", "videos" -> kinds += FileKind.VIDEO
                "audio", "music" -> kinds += FileKind.AUDIO
                "doc", "docs", "document", "documents" -> kinds += FileKind.DOC
                "archive", "archives", "zip" -> kinds += FileKind.ARCHIVE
                "apk", "apks", "app" -> kinds += FileKind.APK
                "code" -> kinds += FileKind.CODE
                "folder", "folders", "dir" -> kinds += FileKind.FOLDER
                "file", "files" -> anyFile = true
            }
            return if (kinds.isEmpty() && !anyFile) Never else KindIn(kinds, anyFile)
        }

        /** `>100mb`, `<=2kb`, `10mb..1gb`, `500` (bytes, exact), `empty`. */
        fun parseSizeRange(value: String): Pair<Long?, Long?>? {
            val v = value.trim().lowercase()
            if (v == "empty") return 0L to 0L
            if (".." in v) {
                val (a, b) = v.split("..", limit = 2)
                return (if (a.isBlank()) null else parseBytes(a) ?: return null) to
                    (if (b.isBlank()) null else parseBytes(b) ?: return null)
            }
            return when {
                v.startsWith(">=") -> (parseBytes(v.drop(2)) ?: return null) to null
                v.startsWith("<=") -> null to (parseBytes(v.drop(2)) ?: return null)
                v.startsWith(">") -> (parseBytes(v.drop(1))?.plus(1) ?: return null) to null
                v.startsWith("<") -> null to (parseBytes(v.drop(1))?.minus(1) ?: return null)
                else -> { val b = parseBytes(v) ?: return null; b to b }
            }
        }

        private fun parseSize(value: String): Matcher? = parseSizeRange(value)?.let { SizeRange(it.first, it.second) }

        fun parseBytes(s: String): Long? {
            val m = Regex("^([0-9]+(?:\\.[0-9]+)?)\\s*(b|k|kb|m|mb|g|gb|t|tb)?$").find(s.trim()) ?: return null
            val n = m.groupValues[1].toDoubleOrNull() ?: return null
            val mult = when (m.groupValues[2]) {
                "", "b" -> 1L
                "k", "kb" -> 1024L
                "m", "mb" -> 1024L * 1024
                "g", "gb" -> 1024L * 1024 * 1024
                else -> 1024L * 1024 * 1024 * 1024
            }
            val bytes = n * mult
            return if (bytes > Long.MAX_VALUE / 2) null else bytes.toLong()
        }

        /** Returns `[from, to)` in epoch ms. */
        fun parseDateRange(value: String, nowMs: Long, zone: ZoneId): Pair<Long?, Long?>? {
            val v = value.trim().lowercase()
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
            fun day(s: String): LocalDate? = runCatching { LocalDate.parse(s.trim()) }.getOrNull()
            when (v) {
                "today" -> return start(today) to null
                "yesterday" -> return start(today.minusDays(1)) to start(today)
                "thisweek", "week" -> return start(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))) to null
                "lastweek" -> {
                    val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    return start(mon.minusWeeks(1)) to start(mon)
                }
                "thismonth", "month" -> return start(today.withDayOfMonth(1)) to null
                "lastmonth" -> {
                    val first = today.withDayOfMonth(1)
                    return start(first.minusMonths(1)) to start(first)
                }
                "thisyear", "year" -> return start(today.withDayOfYear(1)) to null
            }
            Regex("^(\\d+)\\s*(h|d|w|m|y)$").find(v)?.let { m ->
                val n = m.groupValues[1].toLongOrNull() ?: return null
                val from = when (m.groupValues[2]) {
                    "h" -> nowMs - n * 3_600_000L
                    "d" -> start(today.minusDays(n - 1))
                    "w" -> start(today.minus(n, ChronoUnit.WEEKS))
                    "m" -> start(today.minusMonths(n))
                    else -> start(today.minusYears(n))
                }
                return from to null
            }
            if (".." in v) {
                val (a, b) = v.split("..", limit = 2)
                val from = if (a.isBlank()) null else start(day(a) ?: return null)
                val to = if (b.isBlank()) null else start((day(b) ?: return null).plusDays(1))
                return from to to
            }
            return when {
                v.startsWith(">=") -> start(day(v.drop(2)) ?: return null) to null
                v.startsWith(">") -> start((day(v.drop(1)) ?: return null).plusDays(1)) to null
                v.startsWith("<=") -> null to start((day(v.drop(2)) ?: return null).plusDays(1))
                v.startsWith("<") -> null to start(day(v.drop(1)) ?: return null)
                else -> { val d = day(v) ?: return null; start(d) to start(d.plusDays(1)) }
            }
        }

        private fun parseDate(value: String, nowMs: Long, zone: ZoneId): Matcher? =
            runCatching { parseDateRange(value, nowMs, zone) }.getOrNull()?.let { DateRange(it.first, it.second) }
    }
}
