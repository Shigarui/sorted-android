package com.shigarui.sorted

import com.shigarui.sorted.games.*
import com.shigarui.sorted.games.AppFeeds.Channel
import com.shigarui.sorted.data.WatchStore
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class UpdateRepairTest {
    @Test fun moveAndPurge() {
        val old = mapOf("a/b" to Channel.Stable)
        val next = WatchTools.merge(old, mapOf("a/b" to Channel.Nightly), true)
        val data = listOf(listOf("code:", "archived:", "variant:Stable:", "codeAsset:"), listOf("", "sign:"), listOf("paths:", "data:"))
        data.forEachIndexed { i, prefixes ->
            val snapshot = prefixes.associate { it+"a/b" to "saved" }
            val move = WatchStore.changes(i,snapshot,old,next)
            val purge = WatchStore.changes(i,snapshot,old,emptyMap())
            prefixes.forEach {
                assertEquals("saved", move[it+"a/b · Stable"])
                assertTrue(purge.containsKey(it+"a/b"))
                assertNull(move[it+"a/b"])
                assertNull(purge[it+"a/b"])
            }
        }
    }

    @Test fun fallback() {
        val raw = """[{"id":2,"tag_name":"2","assets":[{"name":"a.exe"}]},{"id":1,"tag_name":"1","assets":[{"name":"a.apk","size":17}]}]"""
        val chosen = AppFeeds.parse(raw)
        assertEquals(1,chosen.skippedNewer)
        assertEquals(17L,chosen.files.single().size)
        assertEquals(2L,AppFeeds.parse(raw) { false }.id)
        assertEquals(1,ReleaseSources.lab("""[{"tag_name":"2","assets":{"links":[]}},{"tag_name":"1","assets":{"links":[{"name":"a.apk","url":"x"}]}}]""",Channel.Stable).skippedNewer)
    }

    @Test fun conditionalChecks() = runTest {
        var count = 0
        val client = OkHttpClient.Builder().addInterceptor {
            val req = it.request()
            if (++count == 2) assertEquals("v1",req.header("If-None-Match"))
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("ok")
                .code(if(count == 1) 200 else 304).header("ETag","v1")
                .body((if(count == 1) "[]" else "").toResponseBody()).build()
        }.build()
        for (t in listOf(1L, 2L, 16000000001L)) assertEquals("[]",AppFeeds.page("fixture/test",client){ t })
        assertEquals(2,count)
        assertTrue(AppFeeds.rateMessage(161,100).contains("2 min"))
    }
}
