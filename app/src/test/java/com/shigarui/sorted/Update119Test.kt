package com.shigarui.sorted

import com.shigarui.sorted.games.*
import com.shigarui.sorted.games.AppFeeds.Channel
import com.shigarui.sorted.data.WatchStore
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

import com.shigarui.sorted.data.WatchChecks

class Update119Test {
    @Test fun stableBeyondTwenty() = runTest {
        val paths = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor {
            val req = it.request()
            paths.add(req.url.encodedPath)
            val raw = if (paths.size == 1) List(20) { """{"id":22,"tag_name":"nightly","prerelease":true,"assets":[]}""" }
                .joinToString(",", "[", "]")
            else """{"id":1,"tag_name":"v1","assets":[{"name":"a.apk"},{"name":"b.apk"}]}"""
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("ok").code(200)
                .body(raw.toResponseBody()).build()
        }.build()
        assertEquals(listOf("b.apk"),AppFeeds.github("fixture/deep",Channel.Stable,client){ it=="b.apk" }.apks)
        assertEquals(listOf("/repos/fixture/deep/releases","/repos/fixture/deep/releases/latest"),paths)
        assertEquals("nightly",AppFeeds.github("fixture/deep",Channel.Nightly,client){ true }.tag)
        assertEquals(2,paths.size)
    }

    @Test fun conflictRecreatesPrimaryRow() {
        val id = "a/b"
        val old = mapOf(id to Channel.Stable)
        val next = WatchTools.merge(old,mapOf(id to Channel.Nightly),true)
        assertNotEquals(WatchStore.rowKey(id,old.getValue(id)),WatchStore.rowKey(id,next.getValue(id)))
        for ((store,key) in listOf(0 to "pin",0 to "skip",2 to "data")) {
            val patch = WatchStore.changes(store,mapOf("$key:$id" to true),old,next)
            assertTrue(patch.containsKey("$key:$id"))
            assertNull(patch["$key:$id"])
            assertEquals(true,patch["$key:"+next.keys.single { it!=id }])
        }
    }

    @Test fun diskRevalidationAfterEviction() = runTest {
        val dir = java.nio.file.Files.createTempDirectory("feed").toFile()
        val original = AppFeeds.cacheDir
        try {
            AppFeeds.cacheDir = dir
            var count = 0
            val client = OkHttpClient.Builder().addInterceptor {
                val req = it.request()
                val first = ++count <= 15
                if (!first) assertEquals(req.url.encodedPath,req.header("If-None-Match"))
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("ok")
                    .code(if(first) 200 else 304).header("ETag",req.url.encodedPath)
                    .body((if(first) req.url.encodedPath else "").toResponseBody()).build()
            }.build()
            repeat(2) { repeat(15) { i ->
                val id = "fixture/cache$i"
                assertEquals("/repos/$id/releases",AppFeeds.page(id,client){ 42L })
            } }
            assertEquals(30,count)
        } finally { AppFeeds.cacheDir = original; dir.deleteRecursively() }
    }

    @Test fun savedVariantMustMatch() {
        val r = AppFeeds.parse("""{"id":1,"tag_name":"v2","assets":[{"name":"red.apk","size":20},{"name":"blue.apk","size":25}]}""")
        val selected = WatchChecks.selected(r, WatchTools.pattern("blue.apk",r.tag),emptyList())
        assertEquals("blue.apk",selected?.name)
        assertFalse(WatchChecks.reusable(selected?.name,"red.apk","k","k",true,0,0))
        assertNull(WatchChecks.selected(r,"missing",emptyList()))
    }

    @Test fun negativeCacheExpiresOrChanges() {
        assertTrue(WatchChecks.reusable("a","a","k","k",false,100,50))
        assertFalse(WatchChecks.reusable("a","a","k","k",false,100,100))
        assertFalse(WatchChecks.reusable("b","a","k","k",false,100,50))
        assertFalse(WatchChecks.reusable("a","a","n","k",false,100,50))
    }

    @Test fun countedHealthFilters() {
        val flags = WatchTools.flags(null,null,null,false,0,failures=4,skipped=2)
        assertTrue(WatchTools.matchesFlag(flags,"Repeated check failures"))
        assertTrue(WatchTools.matchesFlag(flags,"Newer releases filtered out"))
        assertFalse(WatchTools.matchesFlag(flags,"Newer release"))
    }

    @Test fun forgetClearsHintAndFailures() {
        val removed = mutableSetOf<String>()
        val editor = android.content.SharedPreferences.Editor::class.java
        val edit = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,arrayOf(editor)) { proxy, method, args ->
            if (method.name=="remove") removed.add(args!![0] as String)
            proxy
        }
        val prefs = android.content.SharedPreferences::class.java
        val p = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,arrayOf(prefs)) { _,_,_ -> edit }
        WatchChecks.forget(p as android.content.SharedPreferences,"x")
        for (key in listOf("failCount","manifestRetry","manifestPkg","manifestName","manifestCode","manifestKey","manifestAsset"))
            assertTrue("$key:x" in removed)
    }
}
