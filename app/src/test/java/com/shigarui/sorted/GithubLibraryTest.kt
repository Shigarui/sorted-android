package com.shigarui.sorted

import com.shigarui.sorted.games.*
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class GithubLibraryTest {
    @Test fun gamingCategories() {
        assertEquals(setOf("Emulation"),GamingHints.labels("a/AzaharPlus-Shig","",""))
        assertEquals(setOf("Ports & recompilations"),GamingHints.labels("a/ff9-recomp-android","",""))
        assertEquals(setOf("Handheld tools","Controllers","GPU drivers"),GamingHints.labels("a/OdinTools","gamepad","adreno"))
        assertEquals(setOf("Frontends","ROMs & saves"),GamingHints.labels("a/app","Game launcher","rom-manager"))
        assertEquals(setOf("PC games on Android"),GamingHints.labels("a/Winlator","",""))
        assertTrue(GamingHints.labels("retroarch/android","Terminal emulator and Android ROM","").isEmpty())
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
