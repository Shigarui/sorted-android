package com.shigarui.sorted.games

import com.shigarui.sorted.storage.executeCancellable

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

    data class Preview(val repos: List<String>, val skipped: Int, val duplicates: Int,
        val entries: List<WatchImport.Entry> = emptyList(), val issues: List<String> = emptyList())

    fun preview(text: String, existing: Map<String, Channel>) = WatchImport.review(text, existing)
    fun preview(text: String, existing: Set<String>): Preview =
        WatchImport.review(text, existing.associateWith { WatchImport.suffix(it) ?: Channel.Stable })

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
    data class Release(val id: Long, val tag: String, val files: List<Asset>, val notes: String, val publishedMs: Long = 0L, val skippedNewer: Int = 0) {
        val apks get() = files.map { it.name }
    }

    fun parse(raw: String, channel: Channel = Channel.Stable, cached: Boolean = false, accept: (String) -> Boolean = { true }): Release {
        val choices = if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONArray().put(JSONObject(raw))
        val matching = (0 until choices.length()).asSequence().map { choices.getJSONObject(it) }.filter { item ->
            val title = (item.optString("tag_name") + " " + item.optString("name")).lowercase()
            val nightly = "nightly" in title || "nightlies" in title
            !item.optBoolean("draft") && (cached || when (channel) {
                Channel.Stable -> !item.optBoolean("prerelease") && !nightly
                Channel.Beta -> item.optBoolean("prerelease") && !nightly
                Channel.Nightly -> nightly
            })
        }
        var newest: Release? = null
        for ((index, root) in matching.withIndex()) {
        val assets = root.getJSONArray("assets")
        val release = Release(root.getLong("id"), root.getString("tag_name").take(100),
            (0 until assets.length()).map { assets.getJSONObject(it) }
                .filter { it.getString("name").endsWith(".apk", ignoreCase = true) && accept(it.getString("name")) }
                .map { Asset(it.getString("name"), it.optString("browser_download_url"), it.optLong("size"),
                    if (it.isNull("digest")) "" else it.optString("digest"), it.optLong("id")) },
            if (root.isNull("body")) "" else root.optString("body").take(1200),
            root.optLong("sortedPublished", WatchTools.published(root.optString("published_at"))))
            if (newest == null) newest = release
            if (release.files.isNotEmpty()) return release.copy(skippedNewer = index)
        }
        return newest ?: throw CheckError("No matching release in recent results")
    }

    private val http by lazy {
        ReleaseSources.baseClient.newBuilder().followRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()
    }

    open class CheckError(val reason: String, val stop: Boolean = false) : Exception(reason)
    private class TooLarge : CheckError("GitHub sent a page that is too large for Sorted to read.")

    // Closing a response can touch the network, which Android forbids on the screen's thread.
    internal suspend fun testKey(): GithubGate.KeyTest =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { checkNotNull(gate).testKey(http) }

    private data class Page(val raw: String, val etag: String?, val time: Long)
    private val pages = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Page>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Page>?) = size > 8
    })
    @Volatile internal var cacheDir: java.io.File? = null
    @Volatile internal var gate: GithubGate? = null
    @Volatile internal var feed: ReleaseFeed? = null
    private val large = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // Disk entries always require server revalidation, including after process death.
    private fun diskFile(key: String): java.io.File? {
        val dir = cacheDir ?: return null
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return java.io.File(dir, java.math.BigInteger(1, hash).toString(16) + ".gz")
    }

    private fun load(key: String): Page? = runCatching {
        val file = diskFile(key)?.takeIf { it.isFile } ?: return null
        java.io.DataInputStream(java.util.zip.GZIPInputStream(file.inputStream())).use {
            val tag = it.readUTF()
            Page(readBounded(it), tag, 0)
        }
    }.getOrNull()

    @Synchronized private fun persist(key: String, page: Page) {
        val file = diskFile(key) ?: return
        runCatching {
            if (page.etag == null) { file.delete(); return }
            val dir = requireNotNull(file.parentFile)
            dir.mkdirs()
            val temp = java.io.File.createTempFile("page", ".tmp", dir)
            try {
                java.io.DataOutputStream(java.util.zip.GZIPOutputStream(temp.outputStream())).use {
                    it.writeUTF(page.etag)
                    it.write(page.raw.toByteArray())
                }
                check(temp.renameTo(file))
            } finally { temp.delete() }
            var bytes = 0L
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.forEachIndexed { i, f ->
                bytes += f.length()
                if (i >= LIMIT * 2 || bytes > 32L * 1024 * 1024) f.delete()
            }
        }
    }

    private val locks = Array(16) { kotlinx.coroutines.sync.Mutex() }
    internal fun rateMessage(reset: Long?, now: Long = System.currentTimeMillis()/1000): String {
        val minutes = reset?.takeIf { it > now }?.let { (it-now+59)/60 }
        return if (minutes == null) "GitHub access limited. Try again later." else "GitHub access limited. Retry in $minutes min."
    }
    internal suspend fun page(id: String, client: okhttp3.Call.Factory = http, stable: Boolean = false,
        rows: Int = 20, reserve: Int = 0, fresh: Boolean = false, now: () -> Long = System::nanoTime): String {
        val mutex = locks[id.hashCode() and 15]
        mutex.lock()
        try {
            val path = if (stable) "$id/releases/latest" else "$id/releases?per_page=$rows"
            val memory = pages[path]
            if (memory != null && now() - memory.time in 0L until 15_000_000_000L) return memory.raw
            val cached = memory ?: load(path)
            val feed = feed.takeIf { !stable }
            // With a key an unchanged page costs nothing, so the slower and less exact feed is not needed.
            val look = if (fresh || gate?.signedIn == true) null else feed?.look(client, id, path, cached?.etag)
            if (look?.unchanged == true && cached != null) return cached.raw.also { pages[path] = cached.copy(time = now()) }
            val request = Request.Builder().url("https://api.github.com/repos/$path")
                .header("User-Agent", ReleaseSources.UA)
                .apply { cached?.etag?.let { header("If-None-Match", it) } }.build()
            val gate = gate
            return (gate?.send(client, request, reserve) ?: client.newCall(request).executeCancellable()).use { response ->
                val page = when (response.code) {
                    200 -> {
                        val raw = try { readBounded(checkNotNull(response.body).byteStream()) }
                            catch (_: IllegalArgumentException) { throw TooLarge() }
                        Page(raw, response.header("ETag"), now())
                    }
                    304 -> cached?.copy(time = now()) ?: throw CheckError("Missing cached release")
                    403, 429 -> throw gate?.limited() ?: CheckError(rateMessage(response.header("X-RateLimit-Reset")?.toLongOrNull()), true)
                    404 -> throw CheckError("Repository or release unavailable. A private one needs a GitHub key that can read it.")
                    in 300..399 -> throw CheckError("Repository moved. Review its address.")
                    else -> throw CheckError("GitHub returned HTTP " + response.code)
                }
                pages[path] = page
                if (response.code == 200) persist(path, page)
                feed?.confirm(path, look, page.raw, page.etag, rows)
                page.raw
            }
        } finally { mutex.unlock() }
    }

    suspend fun latest(id: String, channel: Channel = Channel.Stable, reserve: Int = 0, fresh: Boolean = false,
        accept: (String) -> Boolean = { true }): Release {
        require(repo(id) == id)
        if (ReleaseSources.normalize(id) != null) return ReleaseSources.latest(id, channel, accept)
        return github(id, channel, http, reserve, fresh, accept)
    }

    /**
     * A private project's normal download link answers 404. With a key, the API gives a short-lived link instead.
     * That link works on its own, so the key still goes only to api.github.com. [client] must not follow redirects.
     */
    internal suspend fun privateLink(client: okhttp3.Call.Factory, id: String, assetId: Long): okhttp3.HttpUrl? {
        val gate = gate?.takeIf { it.signedIn } ?: return null
        if (assetId <= 0 || ReleaseSources.normalize(id) != null) return null
        val request = Request.Builder().url("https://api.github.com/repos/$id/releases/assets/$assetId")
            .header("Accept", "application/octet-stream").header("User-Agent", ReleaseSources.UA).build()
        return gate.send(client, request).use { r ->
            if (r.isRedirect) r.header("Location")?.let { request.url.resolve(it) }?.takeIf { UpdatePolicy.allowed(it, id, false) } else null
        }
    }

    /** Projects with very long file lists pass the 1 MiB page limit. Those are read five releases at a time. */
    private suspend fun recent(id: String, client: okhttp3.Call.Factory, reserve: Int, fresh: Boolean): String {
        if (id !in large) try { return page(id, client, reserve = reserve, fresh = fresh) } catch (_: TooLarge) { large.add(id) }
        return page(id, client, rows = 5, reserve = reserve, fresh = fresh)
    }

    internal suspend fun github(id: String, channel: Channel, client: okhttp3.Call.Factory, reserve: Int = 0,
        fresh: Boolean = false, accept: (String) -> Boolean): Release {
        // Nightlies often replace the APK inside one release, which the free feed does not show.
        val recent = recent(id, client, reserve, fresh || channel == Channel.Nightly)
        return try {
            parse(recent, channel, accept = accept)
        } catch (e: CheckError) {
            if (channel != Channel.Stable || e.stop) throw e
            parse(page(id, client, stable = true, reserve = reserve), Channel.Stable, accept = accept)
        }
    }
}
