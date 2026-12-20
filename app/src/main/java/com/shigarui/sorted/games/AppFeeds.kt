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

    data class Release(val id: Long, val tag: String, val apks: List<String>, val notes: String)

    fun parse(raw: String): Release {
        val root = JSONObject(raw)
        require(!root.optBoolean("draft") && !root.optBoolean("prerelease"))
        val assets = root.getJSONArray("assets")
        return Release(root.getLong("id"), root.getString("tag_name").take(100),
            (0 until assets.length()).map { assets.getJSONObject(it).getString("name") }
                .filter { it.endsWith(".apk", ignoreCase = true) },
            if (root.isNull("body")) "" else root.optString("body").take(1200))
    }

    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()
    }

    class CheckError(val reason: String, val stop: Boolean = false) : Exception(reason)

    fun latest(id: String): Release {
        require(repo(id) == id)
        val request = Request.Builder().url("https://api.github.com/repos/$id/releases/latest")
            .header("User-Agent", "Sorted-Android").build()
        return http.newCall(request).execute().use { response ->
            when (response.code) {
                200 -> parse(readBounded(checkNotNull(response.body).byteStream()))
                403, 429 -> throw CheckError("GitHub access limited. Try again later.", true)
                404 -> throw CheckError("Repository or stable release unavailable")
                in 300..399 -> throw CheckError("Repository moved. Review its address.")
                else -> throw CheckError("GitHub returned HTTP " + response.code)
            }
        }
    }
}
