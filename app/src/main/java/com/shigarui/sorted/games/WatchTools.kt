package com.shigarui.sorted.games

import com.shigarui.sorted.games.AppFeeds.Channel
import com.shigarui.sorted.games.AppFeeds.Release
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal object WatchTools {
    fun matchesFlag(flags: Collection<String>, label: String) =
        flags.any { it == label || it.startsWith("$label (") }

    data class Emulator(val name: String, val system: String, val id: String)
    val directory = listOf(
        Emulator("Dolphin", "GameCube · Wii", ReleaseSources.DOLPHIN),
        Emulator("RetroArch", "Multiple systems · stable and nightly", ReleaseSources.RETRO),
        Emulator("PPSSPP", "PSP · standard edition", ReleaseSources.PSP),
        Emulator("Azahar", "Nintendo 3DS", "azahar-emu/azahar"),
        Emulator("Flycast", "Dreamcast · Naomi", "flyinghead/flycast"),
        Emulator("melonDS", "Nintendo DS", "rafaelvcaetano/melonds-android"),
        Emulator("SkyEmu", "Game Boy · GBA · DS", "skylersaleh/skyemu"),
    )

    // Only substitute the actual tag at token boundaries. Preserve architecture and flavor numbers.
    fun pattern(name: String, tag: String): String {
        val version = tag.trim().removePrefix("v").removePrefix("V")
        val file = name.lowercase()
        if (version.length < 3 || version.none { it.isDigit() }) return file
        val token = Regex("""(?<![a-z0-9])v?${Regex.escape(version.lowercase())}(?![a-z0-9])""")
        return token.replace(file, "{release}")
    }

    fun matched(r: Release, saved: String?): String? {
        if (saved == null) return null
        return r.apks.singleOrNull { pattern(it, r.tag) == saved }
    }

    fun encode(list: Map<String, Channel>): String = JSONObject().apply {
        put("format", "sorted-apps-1")
        put("apps", JSONArray().apply {
            list.toSortedMap().forEach { (id, channel) ->
                put(JSONObject().put("url", id).put("channel", channel.name))
            }
        })
    }.toString(2)

    fun decode(text: String): Map<String, Channel> {
        val root = try { JSONObject(text) } catch (_: StackOverflowError) { throw IllegalArgumentException("Invalid app list") }
        require(root.length() == 2 && root.getString("format") == "sorted-apps-1")
        val apps = root.getJSONArray("apps")
        require(apps.length() <= AppFeeds.LIMIT)
        return buildMap {
            repeat(apps.length()) { i ->
                val entry = apps.getJSONObject(i)
                require(entry.length() == 2)
                val raw = entry.getString("url")
                val source = requireNotNull(AppFeeds.repo(WatchImport.source(raw)))
                val id = if (raw == source) source else raw
                val channel = Channel.valueOf(entry.getString("channel"))
                require(id == source || id == WatchImport.label(source, channel))
                require(channel in ReleaseSources.channels(source) && id !in this)
                require(none { WatchImport.source(it.key) == source && it.value == channel })
                put(id, channel)
            }
        }
    }

    fun merge(local: Map<String, Channel>, remote: Map<String, Channel>, preferRemote: Boolean): Map<String, Channel> {
        val distinct = (if (preferRemote) remote else local).toMutableMap()
        for ((id, channel) in (if (preferRemote) local else remote)) {
            val source = WatchImport.source(id)
            if (distinct.any { WatchImport.source(it.key) == source && it.value == channel }) continue
            val key = if (id in distinct) WatchImport.label(source, channel) else id
            distinct[key] = channel
        }
        require(distinct.size <= AppFeeds.LIMIT)
        return decode(encode(distinct))
    }

    fun published(raw: String): Long = runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)

    fun remaining(published: Long, days: Int, now: Long = System.currentTimeMillis()): Long {
        if (days !in listOf(1,3,7) || published <= 0) return 0
        val delay = days * 86400000L
        return (delay - (now - published).coerceAtLeast(0)).coerceAtLeast(0)
    }
    fun failureCount(previous: Int, limited: Boolean) = if (limited) previous else previous.coerceIn(0,9998)+1
    /** Being told to wait says nothing about the app, so it keeps its earlier state and is not a failed check. */
    fun failureText(previous: String?, reason: String, limited: Boolean) =
        if (!limited) reason else previous?.takeUnless { it.startsWith("GitHub access limited") }

    fun flags(release: Release?, installed: String?, error: String?, archived: Boolean, now: Long,
        comparison: Int? = release?.let { VersionRules.compare(it.tag, installed) }, failures: Int = 0, skipped: Int = 0): List<String> =
        buildList {
            if (failures >= 3) add("Repeated check failures ($failures)")
            if (skipped > 0) add("Newer releases filtered out ($skipped)")
            if (archived) add("Archived project")
            if (error != null) add("Check failed")
            if (release == null) {
                if (error == null) add("Unchecked")
            } else {
                if (release.files.isEmpty()) add("No APK")
                if (release.publishedMs > 0 && now - release.publishedMs >= 365L * 86400000)
                    add("Release over a year old")
                if (error == null && (comparison ?: 0) > 0) add("Newer release")
                if (isEmpty()) add(if (comparison != null && comparison <= 0)
                    "Current or newer" else "Review version")
            }
        }
}
