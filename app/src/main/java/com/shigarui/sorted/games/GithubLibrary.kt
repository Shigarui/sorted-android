package com.shigarui.sorted.games

import com.shigarui.sorted.storage.executeCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

internal object GithubLibrary {
    data class Project(val id: String, val owned: Boolean, val starred: Boolean, val fork: Boolean,
                       val archived: Boolean, val android: Boolean, val gaming: Set<String>)

    fun username(raw: String): String? = raw.trim().removePrefix("@")
        .takeIf { it.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?")) && "--" !in it }

    private val camelBreak = Regex("([a-z0-9])([A-Z])")
    private val nonWord = Regex("[^a-z0-9]+")
    private val androidWord = Regex(" android (?!x(?:86|64)? )")

    /**
     * "Android" as a whole word in the repository name (camelCase split, so NowInAndroid counts), description or
     * topics. The owner is ignored, and AndroidX or Android-x86 (androidx, AndroidX, android-x, android-x86) do not count.
     */
    fun androidHint(fullName: String, description: String, topics: String): Boolean {
        val text = "${fullName.substringAfter('/')} $description $topics".replace(camelBreak,"$1 $2")
        return androidWord.containsMatchIn(" " + text.lowercase().replace(nonWord," ") + " ")
    }

    fun selection(ids: Collection<String>) = JSONArray().apply {
        for (id in ids) put(JSONObject().put("url",id).put("channel","Stable"))
    }.toString()

    /** [note] is shown above the list: a page limit or a failure that cut the list short. A [partial] list is never cached. */
    data class Loaded(val rows: List<Project>, val note: String = "", val partial: Boolean = false)

    private const val CACHE_NANOS = 600_000_000_000L
    private const val CACHE_USERS = 4
    private const val PAGES = 10
    private class Cached(val time: Long, val loaded: Loaded)
    private val cache = LinkedHashMap<String, Cached>()

    internal fun clearCache() = synchronized(cache) { cache.clear() }

    /**
     * One lookup costs up to 20 anonymous requests against GitHub's shared 60/hour limit, which App Updates also
     * uses. Complete results are kept in memory for 10 minutes per username so Browse, back and retry reuse them.
     * A list cut at the page limit is complete as far as GitHub allows and keeps its note. Failures are never
     * cached, and neither is a partial list from a failed later page.
     */
    suspend fun load(user: String, client: Call.Factory = ReleaseSources.baseClient,
                     now: () -> Long = System::nanoTime): Loaded {
        require(username(user) == user)
        val key = user.lowercase()
        synchronized(cache) { cache[key] }?.takeIf { now() - it.time in 0L until CACHE_NANOS }?.let { return it.loaded }
        val loaded = fetch(user, client)
        if (!loaded.partial) synchronized(cache) {
            cache.remove(key)
            cache[key] = Cached(now(), loaded)
            while (cache.size > CACHE_USERS) cache.remove(cache.keys.first())
        }
        return loaded
    }

    private fun failureText(e: Exception) = if (e is AppFeeds.CheckError) e.reason.trimEnd('.') else "connection problem"

    /** Reads one page into [projects] and says whether GitHub reports a next page. */
    private suspend fun readPage(user: String, kind: String, page: Int, owned: Boolean, client: Call.Factory,
                                 projects: MutableMap<String,Project>): Boolean {
        val request = Request.Builder()
            .url("https://api.github.com/users/$user/$kind?per_page=100&page=$page")
            .header("User-Agent",ReleaseSources.UA).build()
        return (AppFeeds.gate?.send(client, request) ?: client.newCall(request).executeCancellable()).use { response ->
            when (response.code) {
                200 -> Unit
                404 -> throw AppFeeds.CheckError("GitHub profile unavailable. Check the username.")
                403, 429 -> throw AppFeeds.gate?.limited() ?: AppFeeds.CheckError(AppFeeds.rateMessage(response.header("X-RateLimit-Reset")?.toLongOrNull()))
                else -> throw AppFeeds.CheckError("GitHub returned HTTP " + response.code)
            }
            val rows = try {
                JSONArray(AppFeeds.readBounded(checkNotNull(response.body).byteStream()))
            } catch (_: IllegalArgumentException) { // readBounded: the page is over its 1 MiB limit
                throw AppFeeds.CheckError("GitHub sent a page that is too large for Sorted to read.")
            } catch (_: org.json.JSONException) {
                throw AppFeeds.CheckError("GitHub sent a page Sorted could not read.")
            }
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val id = row.optString("full_name").lowercase()
                if (row.optBoolean("private") || AppFeeds.repo(id) != id) continue
                val android = androidHint(row.optString("full_name"),row.optString("description"),
                    row.optJSONArray("topics")?.toString().orEmpty())
                val old = projects[id]
                val gaming = GamingHints.labels(id,row.optString("description"),row.optJSONArray("topics")?.toString().orEmpty())
                projects[id] = Project(id,owned || old?.owned == true,!owned || old?.starred == true,
                    row.optBoolean("fork"),row.optBoolean("archived"),android || old?.android == true, gaming + old?.gaming.orEmpty())
            }
            response.header("Link").orEmpty().contains("rel=\"next\"")
        }
    }

    private suspend fun fetch(user: String, client: Call.Factory): Loaded = withContext(Dispatchers.IO) {
        val projects = linkedMapOf<String,Project>()
        val notes = mutableListOf<String>()
        for (kind in listOf("repos","starred")) {
            val owned = kind == "repos"
            val what = if (owned) "owned repositories" else "stars"
            for (page in 1..PAGES) {
                val more = try {
                    readPage(user,kind,page,owned,client,projects)
                } catch (e: Exception) {
                    if (e !is AppFeeds.CheckError && e !is java.io.IOException) throw e
                    ensureActive()
                    // Nothing loaded yet: report the error. Otherwise keep what GitHub already gave us.
                    if (projects.isEmpty()) throw e
                    val skipped = if (owned) " Stars were skipped." else ""
                    notes += "Partial list: $what stopped loading (${failureText(e)}).$skipped Browse again later for the rest."
                    return@withContext Loaded(projects.values.toList(),notes.joinToString(" "),true)
                }
                if (!more) break
                if (page == PAGES) notes += "Only the first ${PAGES * 100} $what were loaded."
            }
        }
        Loaded(projects.values.toList(),notes.joinToString(" "))
    }
}
