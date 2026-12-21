package com.shigarui.sorted.games

import com.shigarui.sorted.games.AppFeeds.Channel
import org.json.JSONArray
import org.json.JSONObject

internal object WatchImport {
    private const val SEP = " · "
    fun source(id: String) = id.substringBefore(SEP)
    fun suffix(id: String) = Channel.entries.find { id.endsWith(SEP + it.name) }
    fun label(id: String, channel: Channel) = source(id) + SEP + channel.name

    fun slot(url: String, channel: Channel, existing: Map<String, Channel>): String? {
        if (channel !in ReleaseSources.channels(url) ||
            existing.any { source(it.key) == url && it.value == channel }) return null
        return if (channel == Channel.Stable && url !in existing) url else label(url, channel)
    }

    data class Entry(val id: String, val channel: Channel, val pkg: String?, val filter: String,
        val invert: Boolean, val hold: Boolean, val note: String)

    // Imported expressions are data. Support this bounded subset without executing untrusted regex.
    fun supported(filter: String) = filter.length <= 140 && filter.split('|').size <= 6 &&
        filter.split('|').all { branch ->
            val literal = branch.removePrefix("^").removeSuffix("$").replace("\\.", ".").replace(".*", "")
            literal.isNotBlank() && literal.all { it.isLetterOrDigit() || it in ". _-" }
        }

    fun matches(name: String, filter: String): Boolean = supported(filter) && filter.split('|').any { branch ->
        val pieces = branch.removePrefix("^").removeSuffix("$").replace("\\.", ".").split(".*")
        var offset = 0
        for ((i, part) in pieces.withIndex()) {
            val pos = if (i == pieces.lastIndex && branch.endsWith("$")) name.length - part.length
                else name.indexOf(part, offset, ignoreCase = true)
            if (pos < offset || !name.regionMatches(pos, part, 0, part.length, true) ||
                (i == 0 && branch.startsWith("^") && pos != 0)) return@any false
            offset = pos + part.length
        }
        true
    }

    private fun rows(text: String): List<JSONObject> {
        val raw = text.trim().removePrefix("\uFEFF").trim()
        require(raw.length in 1..1048576)
        if (!raw.startsWith("{") && !raw.startsWith("[")) {
            val lines = raw.lineSequence().filter { it.isNotBlank() }.take(1001).toList()
            require(lines.size <= 1000)
            return lines.map { JSONObject().put("url", it.trim()) }
        }
        val apps = if (raw.startsWith("[")) JSONArray(raw) else {
            val root = JSONObject(raw)
            if (!root.has("apps")) JSONArray().put(root) else root.getJSONArray("apps")
        }
        require(apps.length() <= 1000)
        return List(apps.length()) { index ->
            when (val row = apps.opt(index)) {
                is JSONObject -> row
                is String -> if (row.trimStart().startsWith("{")) runCatching { JSONObject(row) }.getOrDefault(JSONObject())
                    else JSONObject().put("url", row)
                else -> JSONObject()
            }
        }
    }

    fun review(text: String, existing: Map<String, Channel>): AppFeeds.Preview {
        val watches = existing.toMutableMap()
        val entries = mutableListOf<Entry>()
        val issues = mutableListOf<String>()
        var skipped = 0
        var duplicates = 0
        for ((index, app) in rows(text).withIndex()) {
            val raw = app.optString("url").trim()
            val url = if (raw == "https://dolphin-emu.org/download/?ref=btn") raw.substringBefore('?') else raw
            val source = if (app.has("channel") && suffix(url) != null && suffix(url)?.name == app.optString("channel"))
                AppFeeds.repo(source(url)) else AppFeeds.repo(url)
            val settings = app.opt("additionalSettings")
            val opts = when (settings) {
                is JSONObject -> settings
                is String -> runCatching { JSONObject(settings) }.getOrNull()
                else -> null
            }
            val name = app.optString("name").filter { it.isLetterOrDigit() || it in " ._()-" }.take(50)
            val title = "Row " + (index + 1) + if (name.isEmpty()) "" else " · $name"
            val filter = opts?.optString("apkFilterRegEx").orEmpty()
            val titleFilter = opts?.optString("filterReleaseTitlesByRegEx").orEmpty()
            val hint = listOf(name, url, titleFilter, opts?.optString("appName").orEmpty(), filter).joinToString(" ").lowercase()
            val requested = app.optString("channel")
            val channel = Channel.entries.find { it.name.equals(requested, true) } ?: when {
                "nightly" in hint || (source == ReleaseSources.DOLPHIN && ("dev build" in hint ||
                    opts?.optString("customLinkFilterRegex")?.contains("dolphin-master") == true)) -> Channel.Nightly
                opts?.optBoolean("includePrereleases") == true -> Channel.Beta
                else -> Channel.Stable
            }
            val invalid = when {
                source == null -> "Unsupported address"
                requested.isNotBlank() && !requested.equals(channel.name, true) -> "Unknown channel"
                channel !in ReleaseSources.channels(source) -> "$channel unavailable for $source"
                else -> null
            }
            if (invalid != null || source == null) {
                issues.add("$title · $invalid")
                skipped++
                continue
            }
            val id = slot(source, channel, watches)
            if (id == null) {
                duplicates++
                issues.add("$title · Already tracked · $source · $channel")
                continue
            }
            if (watches.size >= AppFeeds.LIMIT) {
                skipped++
                issues.add("$title · Watch limit reached")
                continue
            }
            val notes = mutableListOf<String>()
            val effective = if (source == ReleaseSources.RETRO && "aarch64" in
                (hint + opts?.optString("customLinkFilterRegex")).lowercase()) "aarch64" else filter
            val safe = effective.isBlank() || supported(effective)
            if (!safe) notes.add("Unsupported APK filter")
            if (settings is String && settings.isNotBlank() && opts == null) notes.add("Unreadable settings")
            if (titleFilter.isNotEmpty() && !titleFilter.equals("nightly", true) ||
                !opts?.optString("filterReleaseNotesByRegEx").isNullOrEmpty()) notes.add("Release filter needs review")
            if (opts?.optBoolean("trackOnly") == true || opts?.optBoolean("skipUpdateNotifications") == true ||
                opts?.optBoolean("exemptFromBackgroundUpdates") == true) notes.add("Restricted updates")
            val hold = notes.isNotEmpty()
            if (opts?.optString("versionExtractionRegEx").orEmpty() !in listOf("", "(.+)", "v?(.+)") ||
                opts?.optString("matchGroupToUse").orEmpty() !in listOf("", "$1")) notes.add("Uses Sorted version detection")
            if (opts?.optBoolean("includePrereleases") == true) notes.add("Mapped to $channel")
            if (opts?.optBoolean("fallbackToOlderReleases") == true) {
                notes.add(if (source in ReleaseSources.presets)
                    "Sorted checks only the current $source build for this channel."
                else "Sorted may use an older matching APK from recent releases.")
            }
            val pkg = app.optString("id").takeIf { it.length <= 220 &&
                Regex("""[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+""").matches(it) }
            entries.add(Entry(id, channel, pkg, if (safe) effective else "", opts?.optBoolean("invertAPKFilter") == true,
                hold, notes.joinToString(" · ")))
            watches[id] = channel
        }
        return AppFeeds.Preview(entries.map { it.id }, skipped, duplicates, entries, issues)
    }
}
