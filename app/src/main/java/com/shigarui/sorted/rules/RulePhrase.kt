package com.shigarui.sorted.rules

import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.TriggerMode
import java.util.Locale

/**
 * Turns a plain sentence into rule settings, on the phone with no AI service:
 * "delete all files but leave folders and subfolders", "move pdfs older than 30 days to /storage/emulated/0/Documents",
 * "extract zips and delete the archive", "delete files matching regex ^IMG_\d+\.jpg$".
 *
 * Only the parts it recognises are set (null = leave that field as it is in the editor); [understood] lists them
 * in plain words so the user can check before saving.
 */
object RulePhrase {

    data class Result(
        val action: RuleAction? = null,
        val includeSubfolders: Boolean? = null,
        val mode: MatchMode? = null,
        val pattern: String? = null,
        val olderThanHours: Int? = null,
        val minSizeBytes: Long? = null,
        val maxSizeBytes: Long? = null,
        /** As typed: absolute (`/storage/...`) or a folder name to put under phone storage. */
        val destPath: String? = null,
        val sourcePath: String? = null,
        val trigger: TriggerMode? = null,
        /** As [RuleSchedule.text], when the sentence says how often. */
        val schedule: String? = null,
        val deleteAfterExtract: Boolean? = null,
        val understood: List<String> = emptyList(),
    ) {
        val isEmpty: Boolean get() = understood.isEmpty()
    }

    private val CATEGORY_WORDS = mapOf(
        "image" to "IMAGE", "images" to "IMAGE", "photo" to "IMAGE", "photos" to "IMAGE", "picture" to "IMAGE",
        "pictures" to "IMAGE", "pics" to "IMAGE", "screenshots" to "IMAGE",
        "video" to "VIDEO", "videos" to "VIDEO", "movies" to "VIDEO", "clips" to "VIDEO",
        "music" to "AUDIO", "audio" to "AUDIO", "songs" to "AUDIO", "recordings" to "AUDIO",
        "document" to "DOC", "documents" to "DOC", "docs" to "DOC",
        "archive" to "ARCHIVE", "archives" to "ARCHIVE", "compressed" to "ARCHIVE",
        "apk" to "APK", "apks" to "APK", "installers" to "APK",
    )

    private val ACTION_VERBS = listOf(
        RuleAction.EXTRACT to listOf("extract", "extracting", "unzip", "unpack", "unrar", "decompress"),
        RuleAction.DELETE to listOf("delete", "deleting", "remove", "removing", "erase", "trash", "wipe", "clear", "purge", "empty"),
        RuleAction.COPY to listOf("copy", "copying", "backup", "back up", "duplicate", "mirror"),
        RuleAction.MOVE to listOf("move", "moving", "put", "send", "organize", "organise", "relocate"),
    ).map { (action, verbs) -> action to verbs.map { Regex("""\b$it\b""") } }
    private val EVERY_N = Regex("""\bevery (\d{1,3}) ?(minute|min|hour|day|week)s?\b""")
    private val AT_TIME = Regex("""\bat (\d{1,2})(?::(\d{2}))? ?(am|pm)?\b""")

    /** "every 6 hours", "weekly", "every day at 3am". A time only counts next to a word for daily. */
    private fun scheduleIn(text: String): RuleSchedule? {
        fun says(vararg words: String) = words.any { Regex("\\b$it\\b").containsMatchIn(text) }
        EVERY_N.find(text)?.let { m ->
            val unit = when (m.groupValues[2]) { "week" -> "d"; else -> m.groupValues[2].take(1) }
            val n = m.groupValues[1].toInt() * if (m.groupValues[2] == "week") 7 else 1
            if (n > 0) return RuleSchedule.parse("every $n$unit")
        }
        if (says("weekly", "every week")) return RuleSchedule.parse("every 7d")
        if (says("hourly", "every hour")) return RuleSchedule.parse("every 1h")
        val night = says("nightly", "every night")
        if (!night && !says("daily", "every day")) return null
        AT_TIME.find(text)?.let { m ->
            val h = m.groupValues[1].toInt()
            val half = m.groupValues[3]
            if (half.isNotEmpty() && h in 1..12) return RuleSchedule.parse("daily ${h % 12 + if (half == "pm") 12 else 0}:${m.groupValues[2].ifEmpty { "00" }}")
            if (half.isEmpty() && m.groupValues[2].isNotEmpty()) return RuleSchedule.parse("daily $h:${m.groupValues[2]}")
        }
        return RuleSchedule.parse(if (night) "daily 02:00" else "every 1d")
    }
    private val punctuation = Regex("""[!?]""")
    private val separators = Regex("""[^a-z0-9.+-]+""")

    // "doc" is left out on purpose: "docs" means the Documents category.
    private val KNOWN_EXTS = setOf(
        "pdf", "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "mp4", "mkv", "mov", "avi", "webm", "3gp",
        "mp3", "m4a", "flac", "wav", "ogg", "opus", "zip", "rar", "7z", "tar", "gz", "iso", "docx", "xls",
        "xlsx", "ppt", "pptx", "txt", "csv", "md", "json", "xml", "html", "epub", "torrent", "srt", "log", "tmp",
        "bak", "nds", "gba", "sfc", "smc", "nes", "n64", "z64", "chd", "cue", "bin",
    )

    /** Top-level folders a sentence may name without a full path ("from Download", "to Documents"). */
    private val COMMON_FOLDERS = listOf(
        "Download", "Downloads", "Documents", "Pictures", "DCIM", "Movies", "Music", "Podcasts", "Ringtones",
        "Alarms", "Notifications", "Recordings", "Audiobooks", "ROMs", "Roms",
    )

    private val UNIT_HOURS = mapOf(
        "hour" to 1, "hours" to 1, "hr" to 1, "hrs" to 1, "h" to 1,
        "day" to 24, "days" to 24, "d" to 24,
        "week" to 24 * 7, "weeks" to 24 * 7, "w" to 24 * 7,
        "month" to 24 * 30, "months" to 24 * 30,
        "year" to 24 * 365, "years" to 24 * 365,
    )

    private val SIZE_UNITS = mapOf(
        "b" to 1L, "kb" to 1024L, "k" to 1024L, "mb" to 1024L * 1024, "m" to 1024L * 1024,
        "gb" to 1024L * 1024 * 1024, "g" to 1024L * 1024 * 1024,
    )

    // A regex or a quoted name is taken out first, exactly as typed (case and symbols kept).
    private val REGEX_PART = Regex(
        """\b(?:matching|matches|match|with|using|by)?\s*(?:a\s+)?(?:regex|regexp|regular expression)\s*:?\s*(?:`([^`]+)`|"([^"]+)"|'([^']+)'|/(.+?)/(?=\s|$)|(\S+))""",
        RegexOption.IGNORE_CASE,
    )
    private val NAME_PART = Regex(
        """\b(?:named|called|whose name (?:contains|has)|name contains|with names? (?:like|containing))\s+(?:`([^`]+)`|"([^"]+)"|'([^']+)'|(\S+))""",
        RegexOption.IGNORE_CASE,
    )
    private val AGE = Regex("""\b(?:older than|more than|over|at least)\s+(\d{1,5})\s*([a-z]+)(?:\s+old)?\b|\b(\d{1,5})\s*([a-z]+)\s+old\b""")
    private val MIN_SIZE = Regex("""\b(?:bigger|larger|greater|more|over|above)\s+(?:than\s+)?(\d+(?:\.\d+)?)\s*(kb|mb|gb|k|m|g|b)\b""")
    private val MAX_SIZE = Regex("""\b(?:smaller|less|under|below)\s+(?:than\s+)?(\d+(?:\.\d+)?)\s*(kb|mb|gb|k|m|g|b)\b""")
    private val DEST = Regex("""\b(?:to|into|in to)\s+(?:the\s+)?(/[^\s,;]+|[A-Za-z][\w .-]*?)(?=\s+(?:folder\b|older\b|if\b|when\b|every\b|bigger\b|larger\b|smaller\b|and\b|then\b|instantly\b|daily\b|hourly\b)|[,;.]?\s*$|,)""", RegexOption.IGNORE_CASE)
    private val SOURCE = Regex("""\b(?:from|in|inside|under)\s+(?:the\s+)?(/[^\s,;]+|[A-Za-z][\w.-]*)""", RegexOption.IGNORE_CASE)
    private val DOT_EXT = Regex("""(?<![\w/])\.([a-z0-9]{1,6})\b""")

    fun parse(sentence: String): Result {
        var text = sentence.trim()
        if (text.isEmpty()) return Result()
        val understood = mutableListOf<String>()

        var mode: MatchMode? = null
        var pattern: String? = null

        REGEX_PART.find(text)?.let { m ->
            val p = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim()
            if (!p.isNullOrEmpty()) {
                mode = MatchMode.REGEX
                pattern = p
                understood += "Name matches the regex $p"
                text = text.removeRange(m.range)
            }
        }
        if (mode == null) {
            NAME_PART.find(text)?.let { m ->
                val p = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim()
                if (!p.isNullOrEmpty()) {
                    mode = MatchMode.NAME_GLOB
                    pattern = if ('*' in p || '?' in p) p else "*$p*"
                    understood += "Name looks like $pattern"
                    text = text.removeRange(m.range)
                }
            }
        }

        // Paths keep their case; everything else is read in lower case.
        var destPath: String? = null
        DEST.find(text)?.let { m ->
            val raw = m.groupValues[1].trim().trimEnd('.', ',')
            val folder = if (raw.startsWith("/")) raw else COMMON_FOLDERS.firstOrNull { it.equals(raw, ignoreCase = true) }
            if (folder != null) {
                destPath = if (folder == "Downloads") "Download" else folder
                text = text.removeRange(m.range)
            }
        }
        var sourcePath: String? = null
        SOURCE.findAll(text).firstOrNull { m ->
            val raw = m.groupValues[1]
            raw.startsWith("/") || COMMON_FOLDERS.any { it.equals(raw, ignoreCase = true) }
        }?.let { m ->
            val raw = m.groupValues[1]
            sourcePath = if (raw.startsWith("/")) raw else COMMON_FOLDERS.first { it.equals(raw, ignoreCase = true) }.let { if (it == "Downloads") "Download" else it }
            text = text.removeRange(m.range)
        }

        val lower = " " + text.lowercase(Locale.US).replace(punctuation, " ") + " "
        val words = lower.split(separators).filter { it.isNotEmpty() }
        fun has(vararg ws: String) = ws.any { w -> if (' ' in w) lower.contains(" $w") else w in words }

        // --- Action: the verb that comes first wins ("extract zips and delete the archive" is an Extract rule).
        val action = if (has("sort games", "games into", "console folders", "by console")) {
            RuleAction.SORT_GAMES
        } else {
            ACTION_VERBS.mapNotNull { (act, verbs) ->
                verbs.mapNotNull { v -> v.find(lower)?.range?.first }.minOrNull()?.let { act to it }
            }.minByOrNull { it.second }?.first
        }
        action?.let { understood.add(0, "Action: ${it.label}") }

        // --- Subfolders. Folders themselves are never touched by any rule.
        val mentionsSub = has("subfolder", "subfolders", "sub-folder", "sub-folders", "sub folders", "sub folder",
            "subdirectories", "subdirectory", "recursive", "recursively", "every folder", "all folders", "nested", "and below")
        val onlyTop = has("only this folder", "not subfolders", "not in subfolders", "top level", "top-level", "this folder only")
        val includeSub = when {
            onlyTop -> false
            mentionsSub -> true
            else -> null
        }
        when (includeSub) {
            true -> understood += "Includes every subfolder"
            false -> understood += "This folder only (no subfolders)"
            null -> {}
        }
        val keepsFolders = has("leave folders", "keep folders", "keep the folders", "leave the folders", "but folders",
            "leave folders and", "keep folders and", "folder structure", "not folders", "leave the folder", "keep the folder")
        if (keepsFolders || (action == RuleAction.DELETE && includeSub == true)) {
            understood += "Folders and subfolders are kept (rules only ever act on files)"
        }

        // --- What files
        if (mode == null) {
            val exts = LinkedHashSet<String>()
            DOT_EXT.findAll(lower).forEach { exts += it.groupValues[1] }
            for (w in words) {
                val base = w.trimEnd('.')
                when {
                    base in KNOWN_EXTS -> exts += base
                    base.endsWith("s") && base.dropLast(1) in KNOWN_EXTS -> exts += base.dropLast(1)
                    base == "zips" || base == "zipped" -> exts += "zip"
                }
            }
            if (action == RuleAction.EXTRACT && exts.isEmpty()) {
                exts += listOf("zip", "rar", "7z")
            }
            // "file" alone is the verb "file it" for MOVE; ignore it as an extension.
            exts.remove("file")
            val cats = words.mapNotNull { CATEGORY_WORDS[it] }.distinct()
                .filterNot { it == "ARCHIVE" && exts.isNotEmpty() }
                .filterNot { it == "APK" && "apk" in exts }
            val everything = has("all files", "every file", "everything", "all the files", "any file", "all items",
                "any files", "each file", "whatever")
            when {
                exts.isNotEmpty() -> {
                    mode = MatchMode.EXTENSIONS
                    pattern = exts.joinToString(", ")
                    understood += "Files ending in " + exts.joinToString(", ") { ".$it" }
                }
                cats.isNotEmpty() -> {
                    mode = MatchMode.MIME_GROUP
                    pattern = cats.joinToString(", ")
                    understood += "File type: " + cats.joinToString(", ") { it.lowercase(Locale.US) }
                }
                everything || (action == RuleAction.DELETE && (keepsFolders || includeSub == true)) ||
                    action == RuleAction.SORT_GAMES -> {
                    mode = MatchMode.EXTENSIONS
                    pattern = "*"
                    understood += "Every file"
                }
            }
        }

        // --- Age
        var olderThanHours: Int? = null
        AGE.findAll(lower).firstNotNullOfOrNull { m ->
            val n = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull()
            val unit = m.groupValues[2].ifEmpty { m.groupValues[4] }
            val per = UNIT_HOURS[unit]
            if (n != null && per != null && n > 0) Triple(n, unit, per) else null // "more than 5 mb" is a size, not an age
        }?.let { (n, unit, per) ->
            olderThanHours = (n.toLong() * per).coerceAtMost(100_000L * 24).toInt()
            understood += "Older than $n $unit"
        }

        // --- Size
        fun bytes(m: MatchResult): Long? {
            val v = m.groupValues[1].toDoubleOrNull() ?: return null
            val mult = SIZE_UNITS[m.groupValues[2]] ?: return null
            return (v * mult).toLong()
        }
        val minSize = MIN_SIZE.find(lower)?.let { m -> bytes(m)?.also { understood += "Bigger than ${m.groupValues[1]} ${m.groupValues[2].uppercase(Locale.US)}" } }
        val maxSize = MAX_SIZE.find(lower)?.let { m -> bytes(m)?.also { understood += "Smaller than ${m.groupValues[1]} ${m.groupValues[2].uppercase(Locale.US)}" } }

        // --- When
        val schedule = scheduleIn(lower)
        val trigger = when {
            has("manually", "manual", "on demand", "only when i run", "when i tap", "when i press") -> TriggerMode.MANUAL
            has("every hour", "hourly", "daily", "every day", "nightly", "scheduled", "on a schedule", "every night", "weekly") || schedule != null -> TriggerMode.SCHEDULED
            has("instantly", "instant", "right away", "as soon as", "when it lands", "when they land", "immediately", "on arrival") -> TriggerMode.INSTANT
            olderThanHours != null -> TriggerMode.SCHEDULED // brand-new files are never "older than" anything
            else -> null
        }
        val scheduled = schedule.takeIf { trigger == TriggerMode.SCHEDULED }
        trigger?.let { understood += "Runs: ${scheduled?.label(false) ?: it.label}" + if (olderThanHours != null && it == TriggerMode.SCHEDULED) " (age rules need a schedule)" else "" }

        val deleteAfter = if (action == RuleAction.EXTRACT &&
            has("delete the archive", "delete archive", "remove the archive", "delete the zip", "delete it", "then delete", "and delete", "remove it after")
        ) true else null
        if (deleteAfter == true) understood += "Delete the archive after extracting"

        destPath?.let { understood += "Destination: $it" }
        sourcePath?.let { understood += "Folder: $it" }

        return Result(
            action = action,
            includeSubfolders = includeSub,
            mode = mode,
            pattern = pattern,
            olderThanHours = olderThanHours,
            minSizeBytes = minSize,
            maxSizeBytes = maxSize,
            destPath = destPath,
            sourcePath = sourcePath,
            trigger = trigger,
            schedule = scheduled?.text,
            deleteAfterExtract = deleteAfter,
            understood = understood,
        )
    }

    /** A folder name from [Result.destPath] / [Result.sourcePath] under [phoneRoot]; absolute paths stay as they are. */
    fun resolvePath(raw: String, phoneRoot: String): String =
        if (raw.startsWith("/")) raw.trimEnd('/').ifEmpty { "/" } else phoneRoot.trimEnd('/') + "/" + raw.trim('/')
}
