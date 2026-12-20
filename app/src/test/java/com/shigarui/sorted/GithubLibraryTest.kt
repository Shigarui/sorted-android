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

    @Test fun failedLookupIsNotCached() = runTest {
        val count = intArrayOf(0)
        val client = fake(count) { _, n -> if (n == 2) Triple(403,"{}",emptyMap()) else Triple(200,"""[{"full_name":"a/one"}]""",emptyMap()) }
        assertTrue(runCatching { GithubLibrary.load("a",client) }.exceptionOrNull() is AppFeeds.CheckError)
        assertEquals(1,GithubLibrary.load("a",client).size)
        assertEquals(4,count[0])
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
        assertEquals(setOf("Handheld tools","Controllers","GPU drivers"),GamingHints.labels("a/OdinTools","gamepad","adreno"))
        assertEquals(setOf("Frontends","ROMs & saves"),GamingHints.labels("a/app","Game launcher","rom-manager"))
        assertEquals(setOf("PC games on Android"),GamingHints.labels("a/Winlator","",""))
        assertTrue(GamingHints.labels("retroarch/android","Terminal emulator and Android ROM","").isEmpty())
    }

    @Test fun ownedAndStarredMergeKeepsEveryFlag() = runTest {
        val client = fake(intArrayOf(0)) { req, _ ->
            val owned = req.url.encodedPath.endsWith("/repos")
            Triple(200,if (owned) """[{"full_name":"a/x","description":"game controller mapper"}]"""
                else """[{"full_name":"a/x","fork":true,"archived":true,"description":"Android app","topics":["retroarch"]}]""",emptyMap())
        }
        val row = GithubLibrary.load("a",client).single()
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
        val rows = GithubLibrary.load("a",client)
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
