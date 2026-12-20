package com.shigarui.sorted.games

import com.shigarui.sorted.games.AppFeeds.Asset
import com.shigarui.sorted.games.AppFeeds.Release
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal object UpdateBatch {
    // Nightly publishers often replace assets on a release without changing the tag.
    fun key(release: Release): String {
        val data = buildString {
            appendLine(release.id)
            appendLine(release.tag)
            release.files.sortedBy { it.name }.forEach {
                appendLine(it.name)
                appendLine(it.size)
                appendLine(it.digest)
                appendLine(it.assetId)
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(data.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun notNewer(tag: String, installed: String?): Boolean = (VersionRules.compare(tag, installed) ?: 1) <= 0

    fun alert(key: String, seen: String?, notified: String?, tag: String, installed: String?) =
        key != seen && key != notified && !notNewer(tag, installed)

    fun choose(release: Release, abis: List<String>, selected: String?): Asset? {
        val name = selected ?: UpdatePolicy.preferred(release.apks, abis) ?: return null
        return release.files.singleOrNull { it.name == name && it.size in 1..2147483648L }
    }

    // Cache public metadata only, never signed redirect URLs or APK contents.
    fun encode(r: Release): String = JSONObject().apply {
        put("id", r.id)
        put("tag_name", r.tag)
        put("body", r.notes)
        put("sortedPublished", r.publishedMs)
        put("assets", JSONArray().apply {
            r.files.forEach { asset ->
                put(JSONObject().put("name", asset.name).put("size", asset.size)
                    .put("browser_download_url", asset.url).put("digest", asset.digest).put("id", asset.assetId))
            }
        })
    }.toString()
}
