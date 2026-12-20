package com.shigarui.sorted.games

import com.shigarui.sorted.storage.executeCancellable
import kotlinx.coroutines.Dispatchers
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

    fun selection(ids: Collection<String>) = JSONArray().apply {
        for (id in ids) put(JSONObject().put("url",id).put("channel","Stable"))
    }.toString()

    suspend fun load(user: String, client: Call.Factory = ReleaseSources.baseClient): List<Project> = withContext(Dispatchers.IO) {
        require(username(user) == user)
        val projects = linkedMapOf<String,Project>()
        for (kind in listOf("repos","starred")) {
            val owned = kind == "repos"
            for (page in 1..10) {
                val request = Request.Builder()
                    .url("https://api.github.com/users/$user/$kind?per_page=100&page=$page")
                    .header("User-Agent",ReleaseSources.UA).build()
                val more = client.newCall(request).executeCancellable().use { response ->
                    when (response.code) {
                        200 -> Unit
                        404 -> throw AppFeeds.CheckError("GitHub profile unavailable. Check the username.")
                        403, 429 -> throw AppFeeds.CheckError(AppFeeds.rateMessage(response.header("X-RateLimit-Reset")?.toLongOrNull()))
                        else -> throw AppFeeds.CheckError("GitHub returned HTTP " + response.code)
                    }
                    val rows = JSONArray(AppFeeds.readBounded(checkNotNull(response.body).byteStream()))
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONObject(i)
                        val id = row.optString("full_name").lowercase()
                        if (row.optBoolean("private") || AppFeeds.repo(id) != id) continue
                        val android = "android" in id || row.optString("description").contains("android",true) ||
                            row.optJSONArray("topics")?.toString()?.contains("android",true) == true
                        val old = projects[id]
                        val gaming = GamingHints.labels(id,row.optString("description"),row.optJSONArray("topics")?.toString().orEmpty())
                        projects[id] = Project(id,owned || old?.owned == true,!owned || old?.starred == true,
                            row.optBoolean("fork"),row.optBoolean("archived"),android || old?.android == true, gaming + old?.gaming.orEmpty())
                    }
                    response.header("Link").orEmpty().contains("rel=\"next\"")
                }
                if (!more) break
            }
        }
        projects.values.toList()
    }
}
