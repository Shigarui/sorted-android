package com.shigarui.sorted

import com.shigarui.sorted.games.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class GithubLibraryTest {
    @Before fun fresh() = GithubLibrary.clearCache()

    private fun fake(count: IntArray, reply: (Request, Int) -> Triple<Int,String,Map<String,String>>) = OkHttpClient.Builder().addInterceptor {
        val req = it.request()
        val (code,body,headers) = reply(req,++count[0])
        val response = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("m").code(code)
        headers.forEach { (k,v) -> response.header(k,v) }
        response.body(body.toResponseBody()).build()
    }.build()

    private fun errorFor(code: Int, headers: Map<String,String> = emptyMap()): String {
        val client = fake(intArrayOf(0)) { _, _ -> Triple(code,"{}",headers) }
        return runCatching { runBlocking { GithubLibrary.load("a",client) } }.exceptionOrNull().let {
            assertTrue(it is AppFeeds.CheckError)
            (it as AppFeeds.CheckError).reason
        }
    }

    @Test fun errorsAreExplained() {
        assertEquals("GitHub profile unavailable. Check the username.",errorFor(404))
        assertEquals("GitHub access limited. Try again later.",errorFor(403))
        assertTrue(errorFor(429,mapOf("X-RateLimit-Reset" to (System.currentTimeMillis()/1000+600).toString())).startsWith("GitHub access limited. Retry in "))
        assertEquals("GitHub returned HTTP 500",errorFor(500))
    }

    @Test fun repeatLookupsReuseTenMinuteCache() = runTest {
        val count = intArrayOf(0)
        val client = fake(count) { _, _ -> Triple(200,"""[{"full_name":"a/one"}]""",emptyMap()) }
        var clock = 1L
        val first = GithubLibrary.load("Abc",client) { clock }
        assertEquals(2,count[0])
        clock += 599_000_000_000L
        assertSame(first,GithubLibrary.load("abc",client) { clock })
        assertEquals(2,count[0])
        clock += 2_000_000_000L
        GithubLibrary.load("abc",client) { clock }
        assertEquals(4,count[0])
    }

    @Test fun refreshSkipsTheCacheAndReplacesIt() = runTest {
        var rows = """[{"full_name":"a/one"}]"""
        var code = 200
        val count = intArrayOf(0)
        val client = fake(count) { req, _ ->
            if (req.url.encodedPath.endsWith("/repos")) Triple(200,rows,emptyMap()) else Triple(code,"[]",emptyMap())
        }
        GithubLibrary.load("a",client)
        rows = """[{"full_name":"a/two"},{"full_name":"a/one"}]"""
        assertEquals(1,GithubLibrary.load("a",client).rows.size)
        assertEquals(2,GithubLibrary.load("a",client,fresh = true).rows.size)
        assertEquals(4,count[0])
        assertEquals(2,GithubLibrary.load("a",client).rows.size) // the refreshed list is the one kept
        assertEquals(4,count[0])
        code = 500
        assertTrue(GithubLibrary.load("a",client,fresh = true).partial)
        GithubLibrary.load("a",client) // a cut-short refresh is not followed by the older list
        assertEquals(8,count[0])
    }

    @Test fun failedRefreshKeepsTheOldList() = runTest {
        var code = 200
        val client = fake(intArrayOf(0)) { _, _ -> Triple(code,"[]",emptyMap()) }
        val first = GithubLibrary.load("a",client)
        code = 403
        assertTrue(runCatching { GithubLibrary.load("a",client,fresh = true) }.exceptionOrNull() is AppFeeds.CheckError)
        assertSame(first,GithubLibrary.load("a",client))
    }

    @Test fun failedLookupIsNotCached() = runTest {
        val count = intArrayOf(0)
        val client = fake(count) { _, n -> if (n == 1) Triple(403,"{}",emptyMap()) else Triple(200,"""[{"full_name":"a/one"}]""",emptyMap()) }
        assertTrue(runCatching { GithubLibrary.load("a",client) }.exceptionOrNull() is AppFeeds.CheckError)
        assertEquals(1,GithubLibrary.load("a",client).rows.size)
        assertEquals(3,count[0])
    }

    @Test fun cacheKeepsFourNewestUsers() = runTest {
        val count = intArrayOf(0)
        val client = fake(count) { _, _ -> Triple(200,"[]",emptyMap()) }
        for (u in listOf("u1","u2","u3","u4","u5")) GithubLibrary.load(u,client)
        assertEquals(10,count[0])
        GithubLibrary.load("u5",client)
        assertEquals(10,count[0])
        GithubLibrary.load("u1",client)
        assertEquals(12,count[0])
    }

    @Test fun gamingCategories() {
        assertEquals(setOf("Emulation"),GamingHints.labels("a/AzaharPlus-Shig","",""))
        assertEquals(setOf("Ports & recompilations"),GamingHints.labels("a/ff9-recomp-android","",""))
        assertEquals(setOf("Handheld tools","Controllers","GPU drivers"),GamingHints.labels("a/OdinTools","gamepad","adreno-driver"))
        assertEquals(setOf("Frontends","ROMs & saves"),GamingHints.labels("a/app","Game launcher","rom-manager"))
        assertEquals(setOf("PC games on Android"),GamingHints.labels("a/Winlator","",""))
        assertTrue(GamingHints.labels("retroarch/android","Terminal emulator and Android ROM","").isEmpty())
    }

    @Test fun gamingGuardsAgainstLooseWords() {
        for ((id, text) in listOf("a/turnip-recipes" to "Grow a turnip", "a/adreno-info" to "Adreno 740 specs",
            "a/airport-app" to "Port of Seattle ferry times", "a/ports" to "port of call tracker", "a/app" to "A port of the Linux tool")) {
            assertEquals("$id $text",emptySet<String>(),GamingHints.labels(id,text,""))
        }
        assertEquals(setOf("GPU drivers"),GamingHints.labels("a/turnip-driver","",""))
        assertEquals(setOf("GPU drivers"),GamingHints.labels("a/x","Adreno GPU driver",""))
        assertEquals(setOf("GPU drivers"),GamingHints.labels("a/adrenotools","",""))
        assertEquals(setOf("Ports & recompilations"),GamingHints.labels("a/game","Port to Android of a classic",""))
    }

    @Test fun androidHintNeedsWholeWord() {
        for ((name, text, topics) in listOf(Triple("androidx/androidx","Jetpack extension libraries",""),
            Triple("a/androidx-media","","[\"androidx\"]"), Triple("a/AndroidX-Compose","",""), Triple("a/android-x86","Run it on your PC",""),
            Triple("a/tools","Built on AndroidX and android-x86_64",""), Triple("android/platform-tools","",""),
            Triple("a/androidtools","",""), Triple("a/app","Uses androidx.core","[\"androidx-compose\"]"))) {
            assertFalse("$name $text $topics",GithubLibrary.androidHint(name,text,topics))
        }
        for ((name, text, topics) in listOf(Triple("a/dolphin-android","",""), Triple("a/NowInAndroid","",""),
            Triple("a/AndroidTV-launcher","",""), Triple("a/x","An Android app",""), Triple("a/x","","[\"android-emulator\"]"),
            Triple("retroarch/android","",""), Triple("a/x","Port for Android 14 handhelds",""), Triple("a/x","AndroidX free, plain Android",""))) {
            assertTrue("$name $text $topics",GithubLibrary.androidHint(name,text,topics))
        }
    }

    @Test fun androidxRowsLoadWithoutAndroidHint() = runTest {
        val client = fake(intArrayOf(0)) { req, _ ->
            Triple(200,if (req.url.encodedPath.endsWith("/repos")) """[{"full_name":"a/AndroidX-Media","topics":["androidx"]},{"full_name":"a/Melon-Android"}]""" else "[]",emptyMap())
        }
        assertEquals(listOf("a/androidx-media" to false,"a/melon-android" to true),GithubLibrary.load("a",client).rows.map { it.id to it.android })
    }

    private val page = """[{"full_name":"a/one"}]"""

    @Test fun oversizedPageHasClearMessage() {
        val client = fake(intArrayOf(0)) { _, _ -> Triple(200,"[" + " ".repeat(1048577) + "]",emptyMap()) }
        val e = runCatching { runBlocking { GithubLibrary.load("a",client) } }.exceptionOrNull()
        assertTrue(e is AppFeeds.CheckError)
        assertEquals("GitHub sent a page that is too large for Sorted to read.",(e as AppFeeds.CheckError).reason)
    }

    @Test fun unreadablePageHasClearMessage() {
        val client = fake(intArrayOf(0)) { _, _ -> Triple(200,"not json",emptyMap()) }
        val e = runCatching { runBlocking { GithubLibrary.load("a",client) } }.exceptionOrNull()
        assertEquals("GitHub sent a page Sorted could not read.",(e as AppFeeds.CheckError).reason)
    }

    @Test fun laterPageFailureReturnsPartialListUncached() = runTest {
        val count = intArrayOf(0)
        val client = fake(count) { _, n ->
            when (n) {
                1 -> Triple(200,page,mapOf("Link" to "<x>; rel=\"next\""))
                2 -> Triple(403,"{}",emptyMap())
                else -> Triple(200,page,emptyMap())
            }
        }
        val partial = GithubLibrary.load("a",client)
        assertEquals(listOf("a/one"),partial.rows.map { it.id })
        assertTrue(partial.partial)
        assertTrue(partial.note,partial.note.startsWith("Partial list: owned repositories stopped loading (GitHub access limited"))
        assertTrue(partial.note.contains("Stars were skipped"))
        assertEquals(2,count[0])
        val full = GithubLibrary.load("a",client)
        assertFalse(full.partial)
        assertEquals("",full.note)
        assertEquals(4,count[0]) // the partial list was not cached
        GithubLibrary.load("a",client)
        assertEquals(4,count[0])
    }

    @Test fun starredFailureKeepsOwnedRepositories() = runTest {
        val client = fake(intArrayOf(0)) { req, _ ->
            if (req.url.encodedPath.endsWith("/repos")) Triple(200,page,emptyMap()) else Triple(500,"{}",emptyMap())
        }
        val partial = GithubLibrary.load("a",client)
        assertEquals(1,partial.rows.size)
        assertTrue(partial.partial)
        assertEquals("Partial list: stars stopped loading (GitHub returned HTTP 500). Browse again later for the rest.",partial.note)
    }

    @Test fun firstPageFailureStillThrows() {
        val client = fake(intArrayOf(0)) { _, _ -> Triple(500,"{}",emptyMap()) }
        assertTrue(runCatching { runBlocking { GithubLibrary.load("a",client) } }.exceptionOrNull() is AppFeeds.CheckError)
    }

    @Test fun pageLimitIsExplainedAndCached() = runTest {
        val count = intArrayOf(0)
        val client = fake(count) { req, _ ->
            if (req.url.encodedPath.endsWith("/repos")) Triple(200,page,mapOf("Link" to "<x>; rel=\"next\"")) else Triple(200,"[]",emptyMap())
        }
        val loaded = GithubLibrary.load("a",client)
        assertEquals("Only the first 1000 owned repositories were loaded.",loaded.note)
        assertFalse(loaded.partial)
        assertEquals(11,count[0])
        assertSame(loaded,GithubLibrary.load("a",client))
        assertEquals(11,count[0])
    }

    @Test fun ownedAndStarredMergeKeepsEveryFlag() = runTest {
        val client = fake(intArrayOf(0)) { req, _ ->
            val owned = req.url.encodedPath.endsWith("/repos")
            Triple(200,if (owned) """[{"full_name":"a/x","description":"game controller mapper"}]"""
                else """[{"full_name":"a/x","fork":true,"archived":true,"description":"Android app","topics":["retroarch"]}]""",emptyMap())
        }
        val row = GithubLibrary.load("a",client).rows.single()
        assertTrue(row.owned && row.starred && row.fork && row.archived && row.android)
        assertEquals(setOf("Controllers","Emulation"),row.gaming)
    }

    @Test fun validate() {
        assertEquals("abc-3",GithubLibrary.username(" @abc-3 "))
        for (s in listOf("x/y","a?b","-a","a--b","", "a".repeat(40))) assertNull(GithubLibrary.username(s))
    }

    @Test fun pagesAndSelection() = runTest {
        var n = 0
        val client = OkHttpClient.Builder().addInterceptor {
            val req = it.request()
            assertNull(req.header("Authorization"))
            assertEquals("api.github.com",req.url.host)
            val response = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("ok").code(200)
            val raw = when (++n) {
                1 -> {
                    response.header("Link","<https://ignored.example>; rel=\"next\"")
                    """[{"full_name":"A/One","fork":true,"description":"Android app"}]"""
                }
                2 -> {
                    assertEquals("2",req.url.queryParameter("page"))
                    """[{"full_name":"a/two","archived":true},{"full_name":"a/hidden","private":true}]"""
                }
                else -> {
                    assertTrue(req.url.encodedPath.endsWith("/starred"))
                    """[{"full_name":"a/ONE","fork":true},{"full_name":"b/nightly","topics":["android"]}]"""
                }
            }
            response.body(raw.toResponseBody()).build()
        }.build()
        val rows = GithubLibrary.load("a",client).rows
        assertEquals(3,n)
        assertEquals(3,rows.size)
        assertTrue(rows.first().let { it.owned && it.starred && it.android && it.fork })
        assertTrue(rows[1].archived)
        assertTrue(rows.last().android)
        val plan = AppFeeds.preview(GithubLibrary.selection(listOf("a/one","b/nightly")),mapOf("a/one" to AppFeeds.Channel.Stable))
        assertEquals("b/nightly",plan.entries.single().id)
        assertEquals(AppFeeds.Channel.Stable,plan.entries.single().channel)
    }
}
