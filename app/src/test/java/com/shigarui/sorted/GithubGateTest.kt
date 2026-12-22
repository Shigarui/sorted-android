package com.shigarui.sorted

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

class GithubGateTest {
    private class Memory : GithubGate.Store {
        val map = mutableMapOf<String, String>()
        override fun get(key: String) = map[key]
        override fun put(key: String, value: String) { map[key] = value }
    }
    private class Reply(val code: Int, val body: String = "", val headers: Map<String, String> = emptyMap())

    private var clock = 1_790_000_000_000L
    private var network = "wifi"
    private val store = Memory()
    private val sent = mutableListOf<HttpUrl>()
    private val page = """[{"id":1,"tag_name":"v1","assets":[{"name":"a.apk","size":9}]}]"""

    @Before fun fresh() { GithubLibrary.clearCache(); start() }
    @After fun reset() { AppFeeds.gate = null }

    /** A new gate on the same storage, as after a restart. */
    private fun start() = GithubGate(store, { network }) { clock }.also { AppFeeds.gate = it }
    private fun client(reply: (Request) -> Reply) = OkHttpClient.Builder().addInterceptor {
        sent += it.request().url
        val r = reply(it.request())
        Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).message("x").code(r.code)
            .apply { r.headers.forEach { (k, v) -> header(k, v) } }.body(r.body.toResponseBody()).build()
    }.build()
    private fun allowance(left: Int, minutes: Int = 10) =
        mapOf("X-RateLimit-Remaining" to "$left", "X-RateLimit-Reset" to "${clock / 1000 + minutes * 60}")
    private suspend fun refused(block: suspend () -> Unit): AppFeeds.CheckError =
        try { block(); throw AssertionError("expected a refusal") } catch (e: AppFeeds.CheckError) { e }
    private suspend fun stopped(block: suspend () -> Unit) = refused(block).also { assertTrue(it.reason, it.stop) }

    @Test fun oneLimitStopsEveryCallerAndSurvivesARestart() = runTest {
        val c = client { Reply(403, "{}", allowance(0)) }
        assertEquals("GitHub access limited. Retry in 10 min.", stopped { AppFeeds.page("gate/one", c) }.reason)
        start()
        stopped { AppFeeds.page("gate/two", c) }
        assertTrue(refused { GithubLibrary.load("someone", c) }.reason.startsWith("GitHub access limited. Retry in 10 min"))
        assertEquals(1, sent.size)
        clock += 601_000
        stopped { AppFeeds.page("gate/two", c) }
        assertEquals(2, sent.size)
    }

    @Test fun pickerLimitStopsAppUpdatesToo() = runTest {
        val c = client { Reply(429, "{}", allowance(0)) }
        refused { GithubLibrary.load("someone", c) }
        val before = sent.size
        stopped { AppFeeds.page("gate/after", c) }
        assertEquals(before, sent.size)
    }

    @Test fun waitFollowsGithubsInstructions() = runTest {
        var headers = allowance(40) + ("Retry-After" to "120")
        val c = client { Reply(429, "{}", headers) }
        stopped { AppFeeds.page("gate/wait", c) }
        assertEquals(clock + 120_000, start().resumeAt())
        clock += 121_000
        headers = emptyMap() // no instructions: one minute
        stopped { AppFeeds.page("gate/wait", c) }
        assertEquals(clock + 60_000, start().resumeAt())
    }

    @Test fun lastAllowedRequestIsNotFollowedByARefusedOne() = runTest {
        val c = client { Reply(200, page, allowance(0)) }
        assertNull(start().left())
        AppFeeds.page("gate/last", c)
        assertEquals(0, start().left())
        stopped { AppFeeds.page("gate/next", c) }
        assertEquals(1, sent.size)
        clock += 601_000
        assertNull(start().left())
    }

    @Test fun backgroundLeavesRequestsForThePerson() = runTest {
        val c = client { Reply(200, page, allowance(15)) }
        AppFeeds.github("gate/bg", Channel.Stable, c, 15) { true }
        stopped { AppFeeds.github("gate/bg2", Channel.Stable, c, 15) { true } }
        assertEquals(1, sent.size)
        AppFeeds.github("gate/bg2", Channel.Stable, c) { true }
        assertEquals(2, sent.size)
    }

    @Test fun anotherNetworkIsNotHeldBack() = runTest {
        var code = 403
        val c = client { if (code == 403) Reply(403, "{}", allowance(0)) else Reply(200, page) }
        stopped { AppFeeds.page("gate/net", c) }
        network = "mobile"; code = 200
        assertEquals(page, AppFeeds.page("gate/net", c))
    }

    @Test fun changedClockCannotBlockForLong() = runTest {
        val gate = start()
        store.put("pause", "wifi|${clock + 3 * 86_400_000L}")
        store.put("budget", "wifi|0|${clock + 5 * 3_600_000L}")
        assertNull(gate.resumeAt())
        store.put("pause", "nonsense")
        store.put("budget", "wifi|x|y")
        assertNull(gate.resumeAt())
        val c = client { Reply(403, "{}", allowance(0, minutes = 600)) } // clock hours behind
        stopped { AppFeeds.page("gate/clock", c) }
        assertEquals(clock + 3_900_000, gate.resumeAt())
    }

    @Test fun blockedProjectFailsAloneButASecondaryLimitStopsAll() = runTest {
        var body = """{"message":"Repository access blocked"}"""
        val c = client { Reply(403, body, allowance(40)) }
        assertFalse(refused { AppFeeds.page("gate/blocked", c) }.stop)
        assertNull(start().resumeAt())
        body = """{"message":"You have exceeded a secondary rate limit."}"""
        stopped { AppFeeds.page("gate/second", c) }
        assertEquals(clock + 60_000, start().resumeAt())
    }

    @Test fun gateOnlyTalksToTheApi() = runTest {
        val c = client { Reply(200) }
        for (url in listOf("https://example.com/", "http://api.github.com/"))
            try { start().send(c, Request.Builder().url(url).build()); fail(url) } catch (_: IllegalArgumentException) { }
        assertEquals(0, sent.size)
    }

    @Test fun oversizedPageIsReadFiveReleasesAtATime() = runTest {
        AppFeeds.gate = null
        val huge = "x".repeat(1_100_000)
        val c = client { Reply(200, if (it.url.queryParameter("per_page") == "20") huge else page) }
        assertEquals("v1", AppFeeds.github("gate/huge", Channel.Stable, c) { true }.tag)
        assertEquals(listOf("20", "5"), sent.map { it.queryParameter("per_page") })
        val all = client { Reply(200, huge) }
        assertEquals("GitHub sent a page that is too large for Sorted to read.",
            refused { AppFeeds.github("gate/huge2", Channel.Stable, all) { true } }.reason)
    }

    @Test fun waitingKeepsEarlierState() {
        val limit = AppFeeds.rateMessage(null)
        assertNull(WatchTools.failureText(null, limit, true))
        assertNull(WatchTools.failureText(limit, limit, true)) // left by an older version
        assertEquals("Repository moved.", WatchTools.failureText("Repository moved.", limit, true))
        assertEquals("new", WatchTools.failureText("old", "new", false))
    }

    @Test fun capitalLettersAreRefusedAndMoveWithTheirSettings() = runTest {
        val bad = "Shigarui/sorted-android"
        val good = "shigarui/sorted-android"
        try { AppFeeds.latest(bad); fail() } catch (_: IllegalArgumentException) { }
        assertEquals(good, AppFeeds.repo(bad))
        val patch = WatchStore.changes(0, mapOf("pin:$bad" to "1.0.36", "filter:$bad" to "arm64"),
            mapOf(bad to Channel.Beta), mapOf(good to Channel.Beta))
        assertEquals("1.0.36", patch["pin:$good"])
        assertEquals("arm64", patch["filter:$good"])
        assertEquals("Beta", patch["channel:$good"])
        assertTrue(patch.containsKey("pin:$bad")); assertNull(patch["pin:$bad"])
    }
}
