package com.shigarui.sorted.games

import com.shigarui.sorted.storage.executeCancellable

import com.shigarui.sorted.games.AppFeeds.Asset
import com.shigarui.sorted.games.AppFeeds.Channel
import com.shigarui.sorted.games.AppFeeds.CheckError
import com.shigarui.sorted.games.AppFeeds.Release
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

internal object ReleaseSources {
    val UA = "Sorted-Android/" + com.shigarui.sorted.BuildConfig.VERSION_NAME
    val baseClient by lazy { OkHttpClient.Builder().followRedirects(false).build() }
    const val DOLPHIN = "Dolphin"
    const val RETRO = "RetroArch"
    const val PSP = "PPSSPP"
    val presets = listOf(DOLPHIN, RETRO, PSP)
    private const val LAB = "https://gitlab.com/"
    private const val BERG = "https://codeberg.org/"
    private const val BOT = "https://buildbot.libretro.com"
    private const val PSP_PAGE = "https://www.ppsspp.org/download/"
    private val component = Regex("[a-z0-9_][a-z0-9_.-]{0,99}")
    private val client by lazy { baseClient.newBuilder().followRedirects(false).callTimeout(18, TimeUnit.SECONDS).build() }

    fun normalize(raw: String): String? {
        val url = raw.trim().lowercase().trimEnd('/')
        presets.firstOrNull { it.lowercase() == url }?.let { return it }
        when (url) {
            "https://dolphin-emu.org", "https://dolphin-emu.org/download" -> return DOLPHIN
            "https://ppsspp.org", "https://www.ppsspp.org", "https://www.ppsspp.org/download" -> return PSP
            "https://www.retroarch.com", "https://www.retroarch.com/index.php?page=platforms",
            "$BOT/stable", "$BOT/nightly/android", "$BOT/nightly/android/retroarch_aarch64.apk" -> return RETRO
        }
        val prefix = when {
            url.startsWith(LAB) -> LAB
            url.startsWith(BERG) -> BERG
            else -> return null
        }
        val path = url.removePrefix(prefix).removeSuffix(if (prefix == LAB) "/-/releases" else "/releases").removeSuffix(".git")
        val parts = path.split('/')
        if (parts.size !in 2..10 || (prefix == BERG && parts.size != 2) || !parts.all { component.matches(it) }) return null
        return prefix + path
    }

    fun channels(id: String) = when (id) {
        DOLPHIN, PSP -> listOf(Channel.Stable)
        RETRO -> listOf(Channel.Stable, Channel.Nightly)
        else -> Channel.entries.toList()
    }

    fun page(id: String, tag: String): String = when {
        id == DOLPHIN -> "https://dolphin-emu.org/download/"
        id == PSP -> PSP_PAGE
        id == RETRO -> if (tag.contains('-')) "$BOT/nightly/android/" else "$BOT/stable/$tag/android/"
        id.startsWith(LAB) -> "$id/-/releases"
        id.startsWith(BERG) -> "$id/releases"
        else -> "https://github.com/$id/releases/tag/" + android.net.Uri.encode(tag)
    }

    // URL authority and HTTPS are checked by UpdatePolicy before reaching this method.
    fun allows(id: String, url: HttpUrl): Boolean {
        val path = url.encodedPath
        return when {
            id == DOLPHIN -> url.host == "dl.dolphin-emu.org" && path.matches(Regex("""/releases/(\d{4}[a-z]?)/dolphin-\1\.apk"""))
            id == PSP -> url.host == "www.ppsspp.org" && path.matches(Regex("""/files/\d+(?:_\d+)+/ppsspp\.apk"""))
            id == RETRO -> url.host == "buildbot.libretro.com" &&
                path.matches(Regex("""/(?:stable/\d+\.\d+\.\d+/android/|nightly/android/\d{4}-\d{2}-\d{2}-)RetroArch(?:_aarch64|_ra32)?\.apk"""))
            id.startsWith(BERG) -> url.host == "codeberg.org" && path.startsWith("/" + id.removePrefix(BERG) + "/releases/download/", true)
            id.startsWith(LAB) -> url.host == "gitlab.com" && listOf("/-/releases/", "/-/package_files/", "/-/jobs/", "/uploads/", "/-/uploads/", "/-/packages/")
                .any { path.startsWith("/" + id.removePrefix(LAB) + it, true) }
            else -> false
        }
    }

    private fun request(url: String) = Request.Builder().url(url).header("User-Agent", UA)

    private suspend fun send(request: Request) = AppFeeds.gate?.takeIf { request.url.host == GithubGate.HOST }
        ?.send(client, request) ?: client.newCall(request).executeCancellable()

    private suspend fun read(url: String): String = send(request(url).build()).use { r ->
        // Only GitHub answers 403 for "slow down". Elsewhere it means this project cannot be read.
        if (r.code != 200) throw CheckError("Source returned HTTP " + r.code,
            r.code == 429 || r.code == 403 && r.request.url.host == GithubGate.HOST)
        AppFeeds.readBounded(checkNotNull(r.body).byteStream())
    }

    private val sizes = java.util.concurrent.ConcurrentHashMap<String, Pair<Long,Long>>()
    private suspend fun sized(id: String, asset: Asset): Asset? {
        val url = asset.url.toHttpUrlOrNull() ?: return null
        if (!UpdatePolicy.allowed(url, id, true)) return null
        val now = System.nanoTime()
        sizes[asset.url]?.let { if (now - it.first < 30_000_000_000L) return asset.copy(size = it.second) }
        if (asset.size > 0) return asset
        var current = url
        repeat(6) { hop ->
            if (!UpdatePolicy.allowed(current, id, hop == 0)) return null
            client.newCall(request(current.toString()).header("Accept-Encoding", "identity").head().build()).executeCancellable().use {
                if (it.isRedirect) {
                    current = current.resolve(it.header("Location") ?: return null) ?: return null
                } else {
                    val size = it.header("Content-Length")?.toLongOrNull() ?: 0L
                    return if (it.code == 200 && size > 0) asset.copy(size = size).also {
                        if (sizes.size >= 128) sizes.clear()
                        sizes[asset.url] = now to size
                    } else null
                }
            }
        }
        return null
    }

    private fun build(tag: String, urls: List<String>, note: String) =
        Release(0, tag, urls.distinct().map { Asset(it.substringAfterLast('/'), it, 0, "") }, note)

    fun dolphin(raw: String): Release {
        val tags = JSONArray(raw)
        val tag = (0 until tags.length()).map { tags.getJSONObject(it).getString("name") }
            .filter { it.matches(Regex("""\d{4}[a-z]?""")) }.maxOrNull() ?: throw CheckError("No stable Dolphin tag")
        return build(tag, listOf("https://dl.dolphin-emu.org/releases/$tag/dolphin-$tag.apk"), "Dolphin · official Android release")
    }

    fun ppsspp(raw: String): Release {
        val version = Regex("""href=["'](?:https://www\.ppsspp\.org)?/files/(\d+(?:_\d+)+)/ppsspp\.apk["']""")
            .find(raw)?.groupValues?.get(1) ?: throw CheckError("No standard PPSSPP Android build")
        return build(version.replace('_','.'), listOf("https://www.ppsspp.org/files/$version/ppsspp.apk"), "PPSSPP · standard edition")
    }

    fun retroVersion(raw: String): String =
        Regex("""href=["'](?:/stable/)?(\d+\.\d+\.\d+)/["']""").findAll(raw).map { it.groupValues[1] }
            .maxWithOrNull { a, b -> a.split('.').map { it.toLong() }.zip(b.split('.').map { it.toLong() })
                .firstOrNull { it.first != it.second }?.let { it.first.compareTo(it.second) } ?: 0 }
            ?: throw CheckError("No stable RetroArch directory")

    fun retro(raw: String, version: String?): Release {
        val matches = Regex("""href=["'](/(?:stable/\d+\.\d+\.\d+/android/|nightly/android/(\d{4}-\d{2}-\d{2})-)RetroArch(?:_aarch64|_ra32)?\.apk)["']""")
            .findAll(raw).toList()
        val tag = version ?: matches.map { it.groupValues[2] }.filter { it.isNotEmpty() }.maxOrNull()
            ?: throw CheckError("No dated RetroArch build")
        val prefix = if (version == null) "/nightly/android/$tag-" else "/stable/$tag/android/"
        return build(tag, matches.map { it.groupValues[1] }.filter { it.startsWith(prefix) }.map { BOT + it },
            "RetroArch · choose the same edition as your installed app. AArch64 and universal can be separate packages.")
    }

    fun lab(raw: String, channel: Channel, accept: (String) -> Boolean = { true }): Release {
        var first: Release? = null
        var skipped = 0
        val releases = JSONArray(raw)
        val beta = Regex("""(?:^|[^a-z])(alpha|beta|preview|rc|pre)(?:[^a-z]|$)""")
        for (i in 0 until releases.length()) {
            val r = releases.getJSONObject(i)
            if (r.optBoolean("upcoming_release")) continue
            val tag = r.getString("tag_name")
            val label = (tag + " " + r.optString("name")).lowercase()
            val kind = when {
                "nightly" in label || "nightlies" in label -> Channel.Nightly
                beta.containsMatchIn(label) -> Channel.Beta
                else -> Channel.Stable
            }
            if (kind != channel) continue
            val links = r.getJSONObject("assets").getJSONArray("links")
            val files = (0 until links.length()).mapNotNull { n ->
                val item = links.getJSONObject(n)
                val url = item.optString("url")
                val name = listOf(item.optString("name"), url.substringAfterLast('/'),
                    item.optString("direct_asset_url").substringAfterLast('/')).firstOrNull { it.endsWith(".apk", true) }
                    ?: return@mapNotNull null
                Asset(name, url, 0, "", item.optLong("id"))
            }
            val release = Release(0, tag.take(100), files.filter { accept(it.name) }, r.optString("description").take(1200), WatchTools.published(r.optString("released_at")))
            if (first == null) first = release
            if (release.files.isNotEmpty()) return release.copy(skippedNewer = skipped)
            skipped++
        }
        return first ?: throw CheckError("No matching GitLab release")
    }

    suspend fun archived(id: String): Boolean {
        require(AppFeeds.repo(id) == id && id !in presets)
        val endpoint = when {
            id.startsWith(LAB) -> LAB + "api/v4/projects/" + id.removePrefix(LAB).replace("/", "%2F")
            id.startsWith(BERG) -> BERG + "api/v1/repos/" + id.removePrefix(BERG)
            else -> "https://api.github.com/repos/$id"
        }
        return org.json.JSONObject(read(endpoint)).getBoolean("archived")
    }

    suspend fun latest(id: String, channel: Channel, accept: (String) -> Boolean = { true }): Release {
        require(channel in channels(id))
        val r = when {
            id == PSP -> ppsspp(read(PSP_PAGE))
            id == DOLPHIN -> dolphin(read("https://api.github.com/repos/dolphin-emu/dolphin/tags?per_page=20"))
            id == RETRO && channel == Channel.Nightly -> retro(read("$BOT/nightly/android/"), null)
            id == RETRO -> {
                val v = retroVersion(read("$BOT/stable/"))
                retro(read("$BOT/stable/$v/android/"), v)
            }
            id.startsWith(LAB) -> lab(read(LAB + "api/v4/projects/" + id.removePrefix(LAB).replace("/", "%2F") +
                "/releases?per_page=20"), channel, accept)
            id.startsWith(BERG) -> AppFeeds.parse(read(BERG + "api/v1/repos/" + id.removePrefix(BERG) + "/releases?limit=20"), channel, accept = accept)
            else -> throw CheckError("Unknown source")
        }
        val eligible = r.files.filter { accept(it.name) }.take(20).mapNotNull { sized(id, it) }
        if (eligible.isEmpty() && r.files.any { accept(it.name) } && (id in presets || r.files.isNotEmpty()))
            throw CheckError("No supported same-source APK with a known size")
        return r.copy(files = eligible)
    }
}
