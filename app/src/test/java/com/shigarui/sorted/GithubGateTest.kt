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
    private var key = ""
    private val auth = mutableListOf<String?>()
    private fun signIn(value: String) = GithubGate(store, { network }, { key }) { clock }.also { key = value; AppFeeds.gate = it }
    private fun client(reply: (Request) -> Reply) = OkHttpClient.Builder().addInterceptor {
        sent += it.request().url
        auth += it.request().header("Authorization")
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

    @Test fun keyIsSentOnlyToTheApiAndNeverStoredByTheGate() = runTest {
        val gate = signIn("secret_key_one")
        val c = client { Reply(200, page, allowance(4999)) }
        AppFeeds.page("key/ok", c)
        assertEquals(listOf<String?>("Bearer secret_key_one"), auth)
        assertEquals(4999, gate.left())
        for (url in listOf("https://github.com/", "https://api.github.com.example.com/", "http://api.github.com/"))
            try { gate.send(c, Request.Builder().url(url).build()); fail(url) } catch (_: IllegalArgumentException) { }
        assertEquals(1, sent.size)
        assertFalse(store.map.toString().contains("secret_key_one"))
    }

    @Test fun keyAndPublicAccessHaveSeparateWaits() = runTest {
        val c = client { if (it.header("Authorization") == null) Reply(403, "{}", allowance(0)) else Reply(200, page, allowance(4000)) }
        stopped { AppFeeds.page("key/anon", c) }
        val gate = signIn("k1")
        assertNull(gate.resumeAt())
        AppFeeds.page("key/user", c)
        network = "mobile" // an account's allowance follows it to another network
        assertEquals(4000, gate.left())
        key = "k2"
        assertNull(gate.left()) // another account
        key = ""
        network = "wifi"
        assertNotNull(gate.resumeAt())
    }

    @Test fun limitOnAKeyWaitsInsteadOfUsingUpPublicAccess() = runTest {
        val gate = signIn("k1")
        val c = client { Reply(403, "{}", allowance(0)) }
        stopped { AppFeeds.page("key/limit", c) }
        stopped { AppFeeds.page("key/limit2", c) }
        assertEquals(listOf<String?>("Bearer k1"), auth)
        assertTrue(gate.signedIn)
    }

    @Test fun rejectedKeyFallsBackOnceUntilItIsReplaced() = runTest {
        val gate = signIn("bad")
        val c = client { if (it.header("Authorization") == "Bearer bad") Reply(401) else Reply(200, page, allowance(50)) }
        AppFeeds.page("key/bad", c)
        AppFeeds.page("key/bad2", c)
        assertEquals(listOf("Bearer bad", null, null), auth)
        assertTrue(gate.keyRejected); assertFalse(gate.signedIn)
        assertEquals(50, gate.left())
        key = "good"
        assertTrue(gate.signedIn); assertFalse(gate.keyRejected)
    }

    @Test fun ownerThatRefusesKeysIsReadPublicly() = runTest {
        val gate = signIn("k1")
        var public = Reply(200, page, allowance(50))
        val c = client { if (it.header("Authorization") != null) Reply(403, "Resource not accessible by personal access token", allowance(4000)) else public }
        AppFeeds.page("key/org", c)
        assertEquals(listOf("Bearer k1", null), auth)
        assertTrue(gate.signedIn)
        public = Reply(403, "{}", allowance(0))
        assertEquals("GitHub access limited. Retry in 10 min.", stopped { AppFeeds.page("key/org2", c) }.reason)
        assertNull(gate.resumeAt()) // other projects still go through with the key
        public = Reply(403, "blocked", allowance(40))
        clock += 601_000
        assertFalse(refused { AppFeeds.page("key/org3", c) }.stop)
    }

    @Test fun keySkipsTheFreeFeed() = runTest {
        AppFeeds.feed = ReleaseFeed(Memory()) { clock }
        try {
            val c = client { Reply(200, page, allowance(50)) }
            signIn("k1")
            AppFeeds.page("key/feed", c)
            assertEquals(listOf("api.github.com"), sent.map { it.host })
            key = ""
            AppFeeds.page("key/feed2", c)
            assertEquals(listOf("api.github.com", "github.com", "api.github.com"), sent.map { it.host })
        } finally { AppFeeds.feed = null }
    }

    @Test fun testingAKeyReportsWhatGithubSaid() = runTest {
        val gate = signIn("k1")
        var reply = Reply(200, "{}", allowance(4999))
        val c = client { if (it.header("Authorization") == null) Reply(200, "{}", allowance(60)) else reply }
        assertEquals(GithubGate.KeyTest.WORKS, gate.testKey(c))
        assertEquals("/rate_limit", sent.single().encodedPath)
        reply = Reply(200, "{}", allowance(4999) + ("X-OAuth-Scopes" to "repo"))
        assertEquals(GithubGate.KeyTest.BROAD, gate.testKey(c))
        reply = Reply(401)
        assertEquals(GithubGate.KeyTest.REJECTED, gate.testKey(c))
        reply = Reply(200, "{}", allowance(4999))
        assertEquals(GithubGate.KeyTest.WORKS, gate.testKey(c)) // testing again gives a rejected key another try
        reply = Reply(500)
        try { gate.testKey(c); fail() } catch (_: java.io.IOException) { }
    }

    @Test fun onlyKeyShapedTextIsAccepted() {
        assertTrue(GithubGate.looksLikeKey("github_pat_" + "a1B2_".repeat(16)))
        assertTrue(GithubGate.looksLikeKey("ghp_" + "a".repeat(36)))
        for (bad in listOf("", "hunter2", "https://github.com/settings/tokens", "ghp_" + "a".repeat(30) + "\n", "ghp_ " + "a".repeat(36)))
            assertFalse(bad, GithubGate.looksLikeKey(bad))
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

    private fun account(privateRows: String, privateCode: Int = 200) = client {
        when {
            it.url.encodedPath == "/user" -> Reply(200, """{"login":"Me"}""")
            it.url.encodedPath == "/user/repos" -> Reply(privateCode, privateRows)
            it.url.encodedPath.endsWith("/repos") -> Reply(200, """[{"full_name":"me/fork","fork":true}]""")
            else -> Reply(200, "[]")
        }
    }

    @Test fun ownPrivateRepositoriesAreListedFirstWithAKey() = runTest {
        val c = account("""[{"full_name":"Me/Secret","private":true},{"full_name":"other/secret","private":true}]""")
        assertEquals(listOf("me/fork"), GithubLibrary.load("me", c).rows.map { it.id }) // no key: public only
        assertFalse(sent.any { it.encodedPath.startsWith("/user") && !it.encodedPath.startsWith("/users") })
        signIn("a".repeat(40)) // the public list was cached; a new key must not reuse it
        val loaded = GithubLibrary.load("me", c)
        assertEquals(listOf("me/secret" to true, "me/fork" to false), loaded.rows.map { it.id to it.hidden })
        assertEquals("", loaded.note)
        key = "" // forgetting the key hides them again at once
        assertEquals(listOf("me/fork"), GithubLibrary.load("me", c).rows.map { it.id })
    }

    @Test fun someoneElsesProfileNeverShowsMyPrivateRepositories() = runTest {
        signIn("b".repeat(40))
        val loaded = GithubLibrary.load("friend", account("""[{"full_name":"Me/Secret","private":true}]"""))
        assertFalse(loaded.rows.any { it.hidden })
        assertFalse(sent.any { it.encodedPath == "/user/repos" })
        assertEquals("", loaded.note)
    }

    @Test fun aKeyWithoutPrivateAccessSaysHowToFixIt() = runTest {
        signIn("c".repeat(40))
        val loaded = GithubLibrary.load("me", account("[]"))
        assertEquals(GithubLibrary.NO_PRIVATE, loaded.note)
        assertEquals(listOf("me/fork"), loaded.rows.map { it.id })
        // Not cached: after the key is changed on GitHub, Browse sees the difference
        assertTrue(GithubLibrary.load("me", account("""[{"full_name":"me/x","private":true}]""")).rows.first().hidden)
    }

    @Test fun newestRepositoriesAreAskedForFirst() = runTest {
        signIn("e".repeat(40))
        val c = account("""[{"full_name":"me/new","private":true},{"full_name":"me/a-old","private":true}]""")
        assertEquals(listOf("me/new", "me/a-old", "me/fork"), GithubLibrary.load("me", c).rows.map { it.id })
        val lists = sent.filter { it.encodedPath != "/user" }
        assertEquals(3, lists.size) // private, owned, stars
        for (url in lists) {
            assertEquals("created", url.queryParameter("sort"))
            assertEquals("desc", url.queryParameter("direction"))
        }
        assertEquals("private", lists.first().queryParameter("visibility"))
    }

    @Test fun onlyAKeyThatCanBeLimitedGetsTheMissingRepositoryTip() = runTest {
        val rows = """[{"full_name":"me/x","private":true}]"""
        signIn("github_pat_" + "a".repeat(40))
        val loaded = GithubLibrary.load("me", account(rows))
        assertEquals(GithubLibrary.LIMITED_KEY, loaded.tip)
        assertEquals("", loaded.note)
        assertFalse(loaded.partial) // a tip is not a problem, so the list is still kept
        assertEquals("", GithubLibrary.load("friend", account(rows)).tip)
        signIn("ghp_" + "b".repeat(36))
        assertEquals("", GithubLibrary.load("me", account(rows)).tip)
        signIn("github_pat_" + "c".repeat(40)) // sees none: the stronger note covers it
        val none = GithubLibrary.load("me", account("[]"))
        assertEquals(GithubLibrary.NO_PRIVATE, none.note)
        assertEquals("", none.tip)
    }

    @Test fun aFailedPrivateListKeepsThePublicOne() = runTest {
        signIn("d".repeat(40))
        val loaded = GithubLibrary.load("me", account("{}", 500))
        assertEquals(listOf("me/fork"), loaded.rows.map { it.id })
        assertTrue(loaded.note, loaded.note.startsWith("Private repositories could not be loaded"))
    }
}
