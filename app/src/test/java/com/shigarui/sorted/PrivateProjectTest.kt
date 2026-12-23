package com.shigarui.sorted

import com.shigarui.sorted.games.*
import com.shigarui.sorted.storage.*
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A private project's public download link answers 404; the signed-in API hands out a temporary link instead. */
class PrivateProjectTest {
    @get:Rule val tmp = TemporaryFolder()
    @After fun reset() { AppFeeds.gate = null }

    private val apk = ByteArray(500) { it.toByte() }
    private val public = "https://github.com/me/app/releases/download/v1/a.apk"
    private val signed = "https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sig=x"
    private val sent = mutableListOf<Request>()

    private fun signIn(key: String) {
        val saved = mutableMapOf<String, String>()
        AppFeeds.gate = GithubGate(object : GithubGate.Store {
            override fun get(key: String) = saved[key]
            override fun put(key: String, value: String) { saved[key] = value }
        }, token = { key })
    }

    private fun github(location: String = signed, api: Int = 302) = OkHttpClient.Builder().followRedirects(false).addInterceptor {
        val request = it.request().also(sent::add)
        val host = request.url.host
        val (code, body) = when (host) {
            "github.com" -> 404 to ByteArray(0)
            "api.github.com" -> api to ByteArray(0)
            else -> 200 to apk
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody())
            .apply { if (code == 302) header("Location", location) }.build()
    }.build()

    private fun download(client: OkHttpClient, scope: kotlinx.coroutines.CoroutineScope, assetId: Long = 7): ByteArray {
        val file = tmp.newFile()
        val ticket = QueueTicket(1, TransferQueue(scope)).apply { phase = QueuePhase.RUNNING }
        AppUpdates.fetch(UpdateJob("me/app", AppFeeds.Asset("a.apk", public, 500, "", assetId), "v1"), file, ticket, client)
        assertNull(ticket.networkCall)
        return file.readBytes()
    }

    @Test fun keyUnlocksThePrivateDownloadAndStaysWithTheApi() = runTest {
        signIn("github_pat_test")
        assertArrayEquals(apk, download(github(), this))
        assertEquals(listOf("github.com", "api.github.com", "release-assets.githubusercontent.com"), sent.map { it.url.host })
        assertEquals("/repos/me/app/releases/assets/7", sent[1].url.encodedPath)
        assertEquals("application/octet-stream", sent[1].header("Accept"))
        assertEquals(listOf(null, "Bearer github_pat_test", null), sent.map { it.header("Authorization") })
    }

    @Test fun withoutAKeyTheApiIsNotAsked() = runTest {
        signIn("")
        assertThrows(Exception::class.java) { download(github(), this) }
        assertEquals(listOf("github.com"), sent.map { it.url.host })
    }

    @Test fun aKeyThatCannotReadTheProjectStopsThere() = runTest {
        signIn("github_pat_test")
        assertThrows(Exception::class.java) { download(github(api = 404), this) }
        assertEquals(listOf("github.com", "api.github.com"), sent.map { it.url.host })
    }

    @Test fun unknownDownloadHostIsRefused() = runTest {
        signIn("github_pat_test")
        assertThrows(Exception::class.java) { download(github("https://example.org/a.apk"), this) }
        assertNull(AppFeeds.privateLink(github("http://release-assets.githubusercontent.com/a"), "me/app", 7))
        assertFalse(sent.any { it.url.host == "example.org" })
    }

    @Test fun packageNameIsReadThroughTheSameLink() = runTest {
        signIn("github_pat_test")
        assertNull(RemoteApkManifest.read(public, "me/app", github(), 7)) // not a real APK, but the bytes were asked for
        assertEquals("release-assets.githubusercontent.com", sent.last().url.host)
        assertEquals("bytes=0-0", sent.last().header("Range"))
        assertNull(sent.last().header("Authorization"))
    }

    @Test fun otherSitesNeverUseTheKey() = runTest {
        signIn("github_pat_test")
        assertNull(AppFeeds.privateLink(github(), "https://codeberg.org/me/app", 7))
        assertNull(AppFeeds.privateLink(github(), "me/app", 0))
        assertTrue(sent.isEmpty())
    }
}
