package com.shigarui.sorted.games

import com.shigarui.sorted.storage.executeCancellable
import okhttp3.Call
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Asks github.com's public release feed whether a project changed, which does not use the hourly API allowance.
 * The feed never supplies a version or a download: it can only say "use the page you already have". It cannot show
 * APKs added or replaced after publishing, so it is believed only for quiet projects and only for about a day.
 * Set once in App.onCreate. While AppFeeds.feed is null every check asks the API.
 */
internal class ReleaseFeed(private val store: GithubGate.Store, private val clock: () -> Long = System::currentTimeMillis) {
    /** [content] identifies what the feed says. Its [etag] alone does not: see [content]. */
    class Look(val etag: String, val content: String, val tags: List<String>?, val unchanged: Boolean)

    /** [trusted]: when the feed [content] may be believed. [page]: ETag of the API page it was compared with. */
    private class Mark(val etag: String, val content: String, val trusted: Long, val verified: Long, val newest: Long, val page: String)

    private fun mark(path: String): Mark? {
        val part = store.get("feed:$path")?.split('\n')?.takeIf { it.size == 6 } ?: return null
        return Mark(part[0], part[1], part[2].toLongOrNull() ?: return null, part[3].toLongOrNull() ?: return null,
            part[4].toLongOrNull() ?: return null, part[5])
    }

    /** [page] is the saved API page's ETag. Null means the feed cannot help and the API has to be asked. */
    suspend fun look(client: Call.Factory, id: String, path: String, page: String?): Look? {
        val now = clock()
        if ((store.get("pause")?.toLongOrNull() ?: 0L) - now in 1..PAUSE) return null
        val mark = mark(path)?.takeIf { it.page == page }
        // Too recently released, or too long since the API confirmed it: the answer would not count, so do not ask.
        if (mark != null && (mark.verified - mark.newest < QUIET || now - mark.verified !in 0 until life(id))) return null
        val request = Request.Builder().url("https://github.com/$id/releases.atom").header("User-Agent", ReleaseSources.UA)
            .apply { if (mark != null && mark.etag.isNotEmpty()) header("If-None-Match", mark.etag) }.build()
        return try {
            client.newCall(request).executeCancellable().use { r ->
                when (r.code) {
                    304 -> mark?.let { Look(it.etag, it.content, null, now >= it.trusted) }
                    200 -> r.header("ETag")?.let { etag ->
                        val body = AppFeeds.readBounded(checkNotNull(r.body).byteStream())
                        val content = content(body)
                        Look(etag, content, tags(body), mark != null && content == mark.content && now >= mark.trusted)
                    }
                    403, 429 -> null.also { store.put("pause", (now + PAUSE).toString()) }
                    else -> null
                }
            }
        } catch (_: java.io.IOException) { null } catch (_: IllegalArgumentException) { null } // over 1 MiB
    }

    /** Remembers the page the API just confirmed, holding up to [rows] releases, and the feed seen just before it. */
    fun confirm(path: String, look: Look?, raw: String, page: String?, rows: Int) {
        if (page == null) return
        val now = clock()
        val old = mark(path)
        val releases = runCatching { JSONArray(raw) }.getOrNull()?.let { all -> (0 until all.length()).map { all.getJSONObject(it) } } ?: return
        val etag = look?.etag ?: old?.etag.orEmpty()
        val trusted = when {
            look == null -> old?.trusted ?: Long.MAX_VALUE
            look.tags != null && look.tags.take(rows).all { tag -> releases.any { it.optString("tag_name") == tag } } -> 0L
            look.content == old?.content -> old.trusted
            // A tag without a release: either it never gets one, or the release is still being built or not listed yet.
            else -> now + QUIET
        }
        store.put("feed:$path", listOf(etag, look?.content ?: old?.content.orEmpty(), trusted, now, newest(releases), page).joinToString("\n"))
    }

    private fun life(id: String) = DAY + (id.hashCode() and 15) * HOUR // spread out, so projects do not all expire together

    companion object {
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR
        private const val QUIET = 2 * DAY
        private const val PAUSE = HOUR / 4
        private val entry = Regex("""<id>tag:github\.com,2008:Repository/\d+/([^<]+)</id>""")

        private val signed = Regex("""\?jwt=[\w.-]+""")

        /** Images in release notes get a new signed link every few minutes, which changes the feed's ETag but says nothing. */
        internal fun content(feed: String): String = java.math.BigInteger(1, java.security.MessageDigest.getInstance("SHA-256")
            .digest(feed.replace(signed, "").toByteArray())).toString(16)

        internal fun tags(feed: String): List<String> = entry.findAll(feed).map {
            it.groupValues[1].replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        }.toList()

        /** Latest publish or upload on the page. Unknown counts as far in the future, which keeps the API in use. */
        internal fun newest(releases: List<JSONObject>): Long = releases.flatMap { release ->
            val assets = release.optJSONArray("assets") ?: JSONArray()
            (0 until assets.length()).map { assets.getJSONObject(it).optString("updated_at") } + release.optString("published_at")
        }.maxOfOrNull { WatchTools.published(it) }?.takeIf { it > 0 } ?: (Long.MAX_VALUE / 2)
    }
}
