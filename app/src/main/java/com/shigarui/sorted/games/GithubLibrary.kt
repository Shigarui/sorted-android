package com.shigarui.sorted.games

import com.shigarui.sorted.storage.executeCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

internal object GithubLibrary {
    data class Project(val id: String, val owned: Boolean, val starred: Boolean, val fork: Boolean,
                       val archived: Boolean, val android: Boolean, val gaming: Set<String>,
                       val hidden: Boolean = false) // a private repository, seen with the owner's own key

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

    /**
     * [note] is shown above the list: a page limit or a failure that cut the list short. A [partial] list is never cached.
     * [tip] is a hint about a list with nothing visibly wrong.
     */
    data class Loaded(val rows: List<Project>, val note: String = "", val partial: Boolean = false, val tip: String = "")

    private const val CACHE_NANOS = 600_000_000_000L
    private const val CACHE_USERS = 4
    private const val PAGES = 10
    private class Cached(val time: Long, val loaded: Loaded)
    private val cache = LinkedHashMap<String, Cached>()

    internal fun clearCache() = synchronized(cache) { cache.clear() }

    /**
     * One lookup costs up to 20 requests (31 on your own account with a key) against GitHub's shared 60/hour limit, which App Updates also
     * uses. Complete results are kept in memory for 10 minutes per username and key so Browse, back and retry reuse them.
     * A list cut at the page limit is complete as far as GitHub allows and keeps its note. Failures are never
     * cached, and neither is a partial list from a failed later page. [fresh] asks GitHub again whatever is kept.
     */
    suspend fun load(user: String, client: Call.Factory = ReleaseSources.baseClient,
                     fresh: Boolean = false, now: () -> Long = System::nanoTime): Loaded {
        require(username(user) == user)
        val key = user.lowercase() + "|" + AppFeeds.gate?.identity.orEmpty()
        if (!fresh) synchronized(cache) { cache[key] }?.takeIf { now() - it.time in 0L until CACHE_NANOS }?.let { return it.loaded }
        val loaded = fetch(user, client)
        synchronized(cache) {
            cache.remove(key) // also when partial: a newer look must not be followed by the older list
            if (!loaded.partial) cache[key] = Cached(now(), loaded)
            while (cache.size > CACHE_USERS) cache.remove(cache.keys.first())
        }
        return loaded
    }

    private fun failureText(e: Exception) = if (e is AppFeeds.CheckError) e.reason.trimEnd('.') else "connection problem"

    /** Newest repository first, and for stars the newest star. It also decides which ones the page limit keeps. */
    private const val NEWEST = "sort=created&direction=desc"

    /** Reads one page into [projects] and says whether GitHub reports a next page. */
    private suspend fun readPage(user: String, kind: String, page: Int, owned: Boolean, client: Call.Factory,
                                 projects: MutableMap<String,Project>): Boolean =
        ask("users/$user/$kind?$NEWEST&per_page=100&page=$page",client) { response -> addRows(response,owned,false,user,projects) }

    private suspend fun <T> ask(path: String, client: Call.Factory, read: (Response) -> T): T {
        val request = Request.Builder().url("https://api.github.com/$path").header("User-Agent",ReleaseSources.UA).build()
        return (AppFeeds.gate?.send(client, request) ?: client.newCall(request).executeCancellable()).use { response ->
            when (response.code) {
                200 -> Unit
                401 -> throw AppFeeds.CheckError("GitHub did not accept the key")
                404 -> throw AppFeeds.CheckError("GitHub profile unavailable. Check the username.")
                403, 429 -> throw AppFeeds.gate?.limited() ?: AppFeeds.CheckError(AppFeeds.rateMessage(response.header("X-RateLimit-Reset")?.toLongOrNull()))
                else -> throw AppFeeds.CheckError("GitHub returned HTTP " + response.code)
            }
            try {
                read(response)
            } catch (_: IllegalArgumentException) { // readBounded: the page is over its 1 MiB limit
                throw AppFeeds.CheckError("GitHub sent a page that is too large for Sorted to read.")
            } catch (_: org.json.JSONException) {
                throw AppFeeds.CheckError("GitHub sent a page Sorted could not read.")
            }
        }
    }

    private fun body(response: Response) = AppFeeds.readBounded(checkNotNull(response.body).byteStream())

    /** Adds one page and says whether there is another. Private rows count only in [hidden] pages, for [user]'s own. */
    private fun addRows(response: Response, owned: Boolean, hidden: Boolean, user: String,
                        projects: MutableMap<String,Project>): Boolean {
        val rows = JSONArray(body(response))
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val id = row.optString("full_name").lowercase()
            if (row.optBoolean("private") != hidden || AppFeeds.repo(id) != id) continue
            if (hidden && !id.startsWith(user.lowercase() + "/")) continue
            val android = androidHint(row.optString("full_name"),row.optString("description"),
                row.optJSONArray("topics")?.toString().orEmpty())
            val old = projects[id]
            val gaming = GamingHints.labels(id,row.optString("description"),row.optJSONArray("topics")?.toString().orEmpty())
            projects[id] = Project(id,owned || old?.owned == true,!owned || old?.starred == true,
                row.optBoolean("fork"),row.optBoolean("archived"),android || old?.android == true, gaming + old?.gaming.orEmpty(),hidden)
        }
        return response.header("Link").orEmpty().contains("rel=\"next\"")
    }

    internal const val NO_PRIVATE = "Your GitHub key cannot see any private repositories. On GitHub, edit the key: choose All repositories " +
        "or Only select repositories, set Contents to Read-only, then Browse again."

    internal const val LIMITED_KEY = "Missing a new private repository? A GitHub key set to Only select repositories does not include ones " +
        "you create later. On GitHub, edit the key and add them, or choose All repositories. Then choose Refresh."

    /**
     * GitHub's profile pages list public repositories only, even with a key. When [user] is the key's own account, this
     * asks for its private ones too. Returns a note when they are missing, or null.
     */
    private suspend fun addPrivate(user: String, client: Call.Factory, projects: MutableMap<String,Project>): String? {
        if (AppFeeds.gate?.signedIn != true) return null
        try {
            val login = ask("user",client) { JSONObject(body(it)).optString("login") }
            if (!login.equals(user,true)) return null
            for (page in 1..PAGES) {
                val more = ask("user/repos?visibility=private&affiliation=owner&$NEWEST&per_page=100&page=$page",client) {
                    addRows(it,true,true,user,projects)
                }
                if (!more) return if (projects.isEmpty()) NO_PRIVATE else null
            }
            return "Only the first ${PAGES * 100} private repositories were loaded."
        } catch (e: Exception) {
            if (e !is AppFeeds.CheckError && e !is java.io.IOException) throw e
            currentCoroutineContext().ensureActive()
            return "Private repositories could not be loaded (${failureText(e)})."
        }
    }

    private suspend fun fetch(user: String, client: Call.Factory): Loaded = withContext(Dispatchers.IO) {
        val projects = linkedMapOf<String,Project>()
        val notes = mutableListOf<String>()
        // First, so they are not buried under forks. A list with a problem here is not cached, so Browse retries.
        val privateNote = addPrivate(user,client,projects)
        if (privateNote != null) notes += privateNote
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
        val tip = if (AppFeeds.gate?.fineGrained == true && projects.values.any { it.hidden }) LIMITED_KEY else ""
        Loaded(projects.values.toList(),notes.joinToString(" "),privateNote != null,tip)
    }
}
