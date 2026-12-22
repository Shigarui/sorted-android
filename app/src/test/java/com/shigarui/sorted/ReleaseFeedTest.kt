package com.shigarui.sorted

import com.shigarui.sorted.data.AppUpdateWorker
import com.shigarui.sorted.data.WatchStore
import com.shigarui.sorted.games.*
import com.shigarui.sorted.games.AppFeeds.Channel
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ReleaseFeedTest {
    private class Memory : GithubGate.Store {
        val map = mutableMapOf<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }

    private val hour = 3_600_000L
    private val day = 24 * hour
    private var clock = 1_790_000_000_000L
    private var nano = 0L
    private val store = Memory()
    private val gateStore = Memory()
    private val sent = mutableListOf<Request>()
    private lateinit var dir: java.io.File
    private val api get() = sent.count { it.url.host == "api.github.com" }
    private val feeds get() = sent.count { it.url.host == "github.com" }

    // The fake GitHub: release tags with their age in days, tags without a release, and what the API is told to say.
    private var releases = listOf("v1" to 9)
    private var bareTags = emptyList<String>()
    private var apiLag: List<Pair<String, Int>>? = null
    private var apk = "a.apk"
    private var feedCode = 200
    private var signedImages = false
    private var born = clock

    private val github = OkHttpClient.Builder().addInterceptor {
        val req = it.request(); sent += req
        val isFeed = req.url.host == "github.com"
        val body = if (isFeed) (releases.map { r -> r.first } + bareTags).joinToString("") { t -> "<entry><id>tag:github.com,2008:Repository/7/$t</id></entry>" } +
                (if (signedImages) "a.jpg?jwt=ab-${sent.size}.x_y&quot; alt" else "")
            else (apiLag ?: releases).joinToString(",", "[", "]") { (tag, age) ->
                val at = java.time.Instant.ofEpochMilli(born - age * day)
                """{"id":${tag.hashCode()},"tag_name":"$tag","published_at":"$at","assets":[{"name":"$apk","size":9,"updated_at":"$at"}]}"""
            }
        val etag = "W/\"${body.hashCode()}\""
        val code = if (isFeed && feedCode != 200) feedCode else if (req.header("If-None-Match") == etag) 304 else 200
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("x").code(code).header("ETag", etag)
            .body((if (code == 200) body else "").toResponseBody()).build()
    }.build()

    @Before fun start() {
        dir = java.nio.file.Files.createTempDirectory("feed").toFile()
        AppFeeds.cacheDir = dir
        AppFeeds.feed = ReleaseFeed(store) { clock }
    }
    @After fun stop() { AppFeeds.feed = null; AppFeeds.gate = null; AppFeeds.cacheDir = null; dir.deleteRecursively() }

    /** Moves past the 15-second in-memory reuse as well as the wall clock. */
    private fun later(ms: Long) { clock += ms; nano += 16_000_000_000L }
    private suspend fun ask(id: String, fresh: Boolean = false) = AppFeeds.page(id, github, fresh = fresh) { nano }

    @Test fun quietProjectUsesNoAllowanceUntilItReleases() = runTest {
        val first = ask("feed/quiet")
        repeat(3) { later(hour); assertEquals(first, ask("feed/quiet")) }
        assertEquals(1, api)
        assertEquals(4, feeds)
        releases = listOf("v2" to 0) + releases
        later(hour)
        assertTrue(ask("feed/quiet").contains("v2"))
        assertEquals(2, api)
    }

    @Test fun newImageLinksInTheNotesAreNotAChange() = runTest {
        signedImages = true
        ask("feed/images")
        repeat(3) { later(hour); ask("feed/images") }
        assertEquals(1, api)
        releases = listOf("v2" to 0) + releases
        later(hour)
        assertTrue(ask("feed/images").contains("v2"))
    }

    @Test fun recentReleaseStillAsksSoReplacedApksAreSeen() = runTest {
        releases = listOf("v1" to 1)
        ask("feed/recent")
        apk = "fixed.apk"
        later(hour)
        assertTrue(ask("feed/recent").contains("fixed.apk"))
        assertEquals(1, feeds) // its answer could not count, so it was not asked again
    }

    @Test fun apiConfirmsAboutOnceADayAndWheneverSomeoneChecksOneApp() = runTest {
        ask("feed/daily")
        apk = "late.apk"
        later(23 * hour)
        assertFalse(ask("feed/daily").contains("late.apk"))
        later(17 * hour)
        assertTrue(ask("feed/daily").contains("late.apk"))
        assertEquals(2, api)
        apk = "later.apk"
        later(hour)
        assertTrue(ask("feed/daily", fresh = true).contains("later.apk"))
    }

    @Test fun releaseTheApiDoesNotListYetIsNotMissed() = runTest {
        ask("feed/lag")
        apiLag = releases
        releases = listOf("v2" to 0) + releases
        later(hour); ask("feed/lag")
        apiLag = null
        later(hour)
        assertTrue(ask("feed/lag").contains("v2"))
    }

    @Test fun tagWithoutAReleaseIsTrustedOnlyAfterTwoDays() = runTest {
        bareTags = listOf("v0.9")
        ask("feed/bare")
        later(20 * hour); ask("feed/bare")
        later(20 * hour); ask("feed/bare")
        assertEquals(3, api)
        later(20 * hour); ask("feed/bare")
        later(hour); ask("feed/bare")
        assertEquals(3, api)
    }

    @Test fun nightlyAlwaysAsksTheApi() = runTest {
        releases = listOf("nightly" to 9)
        AppFeeds.github("feed/nightly", Channel.Nightly, github) { true }
        assertEquals(0, feeds)
        assertEquals(1, api)
    }

    @Test fun brokenFeedFallsBackAndIsLeftAlone() = runTest {
        feedCode = 429
        ask("feed/broken"); later(60_000); ask("feed/broken")
        assertEquals(2, api)
        assertEquals(1, feeds)
        later(hour); feedCode = 404
        ask("feed/broken")
        assertEquals(3, api)
        assertEquals(2, feeds)
    }

    @Test fun answerForAnotherSavedPageIsNotUsed() = runTest {
        ask("feed/page")
        val key = store.map.keys.single()
        store.map[key] = store.map.getValue(key).substringBeforeLast('\n') + "\nW/\"other\""
        later(hour); ask("feed/page")
        assertEquals(2, api)
        store.map[key] = "broken"
        later(hour); ask("feed/page")
        assertEquals(3, api)
    }

    @Test fun quietProjectsAreCheckedWhileGithubSaysWait() = runTest {
        AppFeeds.gate = GithubGate(gateStore) { clock }
        val page = ask("feed/wait")
        later(hour)
        gateStore.put("pause", "|${clock + 600_000}")
        assertEquals(page, ask("feed/wait"))
        try { ask("feed/other"); fail() } catch (e: AppFeeds.CheckError) { assertTrue(e.stop) }
        assertEquals(1, api)
    }

    @Test fun feedTagsAreDecoded() = assertEquals(listOf("a&b", "v1.0/x"), ReleaseFeed.tags(
        "<id>tag:github.com,2008:https://github.com/a/b/releases</id><id>tag:github.com,2008:Repository/1/a&amp;b</id> <id>tag:github.com,2008:Repository/1/v1.0/x</id>"))

    @Test fun longestWaitGoesFirst() {
        val tried = mapOf("a" to 50L, "b" to 10L, "c" to 0L, "d" to 900L)
        fun due(since: Long, now: Long) = AppUpdateWorker.due(tried.keys, since, now) { tried.getValue(it) }
        assertEquals(listOf("c", "b", "a"), due(100, 1000)) // d was tried after this check began
        assertEquals(listOf("c", "d", "b", "a"), due(100, 500)) // d is in the future after a clock change
        assertEquals(4, due(Long.MAX_VALUE, 1000).size)
    }

    @Test fun waitTimeLeavesWithTheWatch() {
        val patch = WatchStore.changes(0, mapOf("tried:a/b" to 5L), mapOf("a/b" to Channel.Stable), emptyMap())
        assertTrue(patch.containsKey("tried:a/b")); assertNull(patch["tried:a/b"])
    }
}
