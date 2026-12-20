package com.shigarui.sorted.games

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** A watch list, never an authorization to download or install a package. */
internal object AppFeeds {
    const val LIMIT = 50
    private val github = Regex(
        """(?:https://github\.com/)?([a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?)/([a-z0-9_.-]{1,100})(?:/releases(?:/latest)?)?/?""",
        RegexOption.IGNORE_CASE
    )

    fun repo(input: String): String? {
        ReleaseSources.normalize(input)?.let { return it }
        val match = github.matchEntire(input.trim()) ?: return null
        val name = match.groupValues[2].removeSuffix(".git")
        if (name.isBlank() || name.all { it == '.' }) return null
        return (match.groupValues[1] + "/" + name).lowercase()
    }

    data class Preview(val repos: List<String>, val skipped: Int, val duplicates: Int)

    fun preview(text: String, existing: Set<String>): Preview {
        val raw = text.trim().removePrefix("\uFEFF").trim()
        require(raw.length in 1..1048576)
        val urls = if (raw.startsWith("{") || raw.startsWith("[")) {
            val apps = if (raw.startsWith("[")) JSONArray(raw) else {
                val root = JSONObject(raw)
                if (root.has("apps")) root.getJSONArray("apps") else JSONArray().put(root)
            }
            require(apps.length() <= 1000)
            List(apps.length()) { i ->
                val app = when (val row = apps.opt(i)) {
                    is String -> runCatching { JSONObject(row) }.getOrNull()
                    is JSONObject -> row
                    else -> null
                }
                app?.optString("url").orEmpty()
            }
        } else raw.lineSequence().filter { it.isNotBlank() }.take(1001).toList()
        require(urls.size <= 1000)
        val accepted = linkedSetOf<String>()
        var skipped = 0
        var duplicates = 0
        for (url in urls) {
            val id = repo(url)
            when {
                id == null -> skipped++
                id in existing || id in accepted -> duplicates++
                existing.size + accepted.size >= LIMIT -> skipped++
                else -> accepted.add(id)
            }
        }
        return Preview(accepted.toList(), skipped, duplicates)
    }

    fun readBounded(stream: InputStream): String {
        val buffer = java.io.ByteArrayOutputStream()
        val bytes = ByteArray(8192)
        while (true) {
            val count = stream.read(bytes)
            if (count < 0) return buffer.toString("UTF-8")
            require(buffer.size() + count <= 1048576)
            buffer.write(bytes, 0, count)
        }
    }

    enum class Channel { Stable, Beta, Nightly }
    data class Asset(val name: String, val url: String, val size: Long, val digest: String, val assetId: Long = 0)
    data class Release(val id: Long, val tag: String, val files: List<Asset>, val notes: String, val publishedMs: Long = 0L) {
        val apks get() = files.map { it.name }
    }

    fun parse(raw: String, channel: Channel = Channel.Stable, cached: Boolean = false): Release {
        val choices = if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONArray().put(JSONObject(raw))
        val root = (0 until choices.length()).asSequence().map { choices.getJSONObject(it) }.firstOrNull { item ->
            val title = (item.optString("tag_name") + " " + item.optString("name")).lowercase()
            val nightly = "nightly" in title || "nightlies" in title
            !item.optBoolean("draft") && (cached || when (channel) {
                Channel.Stable -> !item.optBoolean("prerelease") && !nightly
                Channel.Beta -> item.optBoolean("prerelease") && !nightly
                Channel.Nightly -> nightly
            })
        } ?: throw CheckError("No matching release in recent results")
        val assets = root.getJSONArray("assets")
        return Release(root.getLong("id"), root.getString("tag_name").take(100),
            (0 until assets.length()).map { assets.getJSONObject(it) }
                .filter { it.getString("name").endsWith(".apk", ignoreCase = true) }
                .map { Asset(it.getString("name"), it.optString("browser_download_url"), it.optLong("size"),
                    if (it.isNull("digest")) "" else it.optString("digest"), it.optLong("id")) },
            if (root.isNull("body")) "" else root.optString("body").take(1200),
            root.optLong("sortedPublished", WatchTools.published(root.optString("published_at"))))
    }

    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()
    }

    class CheckError(val reason: String, val stop: Boolean = false) : Exception(reason)

    fun latest(id: String, channel: Channel = Channel.Stable): Release {
        require(repo(id) == id)
        if (ReleaseSources.normalize(id) != null) return ReleaseSources.latest(id, channel)
        val path = if (channel == Channel.Stable) "/latest" else "?per_page=20"
        val request = Request.Builder().url("https://api.github.com/repos/$id/releases$path")
            .header("User-Agent", "Sorted-Android").build()
        return http.newCall(request).execute().use { response ->
            when (response.code) {
                200 -> parse(readBounded(checkNotNull(response.body).byteStream()), channel)
                403, 429 -> throw CheckError("GitHub access limited. Try again later.", true)
                404 -> throw CheckError("Repository or release unavailable")
                in 300..399 -> throw CheckError("Repository moved. Review its address.")
                else -> throw CheckError("GitHub returned HTTP " + response.code)
            }
        }
    }
}
