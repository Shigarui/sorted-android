package com.shigarui.sorted.games

import com.shigarui.sorted.games.AppFeeds.Channel
import com.shigarui.sorted.games.AppFeeds.Release
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal object WatchTools {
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
                val id = requireNotNull(AppFeeds.repo(entry.getString("url")))
                val channel = Channel.valueOf(entry.getString("channel"))
                require(channel in ReleaseSources.channels(id) && id !in this)
                put(id, channel)
            }
        }
    }

    fun merge(local: Map<String, Channel>, remote: Map<String, Channel>, preferRemote: Boolean): Map<String, Channel> {
        val merged = if (preferRemote) local + remote else remote + local
        require(merged.size <= AppFeeds.LIMIT)
        return merged
    }

    fun published(raw: String): Long = runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)

    fun flags(release: Release?, installed: String?, error: String?, archived: Boolean, now: Long): List<String> =
        buildList {
            if (archived) add("Archived project")
            if (error != null) add("Check failed")
            if (release == null) {
                if (error == null) add("Unchecked")
            } else {
                if (release.files.isEmpty()) add("No APK")
                if (release.publishedMs > 0 && now - release.publishedMs >= 365L * 86400000)
                    add("Release over a year old")
                if (error == null && installed != null && UpdateBatch.notNewer(installed, release.tag) &&
                    !UpdateBatch.notNewer(release.tag, installed)) add("Newer release")
                if (isEmpty()) add(if (installed != null && UpdateBatch.notNewer(release.tag, installed))
                    "Current or newer" else "Review version")
            }
        }
}
