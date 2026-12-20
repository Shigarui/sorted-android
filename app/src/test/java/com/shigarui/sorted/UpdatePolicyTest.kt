package com.shigarui.sorted

import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.UpdatePolicy
import com.shigarui.sorted.games.UpdatePolicy.Identity
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class UpdatePolicyTest {
    @Test fun channelsStaySeparate() {
        val releases = """[
            {"id":0,"tag_name":"nightly","draft":true,"assets":[]},
            {"id":1,"tag_name":"v2-nightly","prerelease":true,"assets":[]},
            {"id":2,"tag_name":"beta","prerelease":true,"assets":[]},
            {"id":3,"tag_name":"v1","assets":[{"name":"x.apk","size":99,"digest":null}]}
        ]"""
        assertEquals(1L, AppFeeds.parse(releases, AppFeeds.Channel.Nightly).id)
        assertEquals(2L, AppFeeds.parse(releases, AppFeeds.Channel.Beta).id)
        assertEquals(3L, AppFeeds.parse(releases).id)
        assertEquals("", AppFeeds.parse(releases).files.single().digest)
    }

    @Test fun automaticArm64AvoidsAmbiguousFlavors() {
        val abis = listOf("arm64-v8a", "armeabi-v7a")
        val files = listOf("x86_64.apk", "app-arm64-v8a.apk", "app-universal.apk", "debug-arm64.apk")
        assertEquals(files[1], UpdatePolicy.preferred(files, abis))
        assertNull(UpdatePolicy.preferred(files + "free-aarch64.apk", abis))
        assertNull(UpdatePolicy.preferred(listOf("app-x86.apk"), abis))
        assertEquals("app-universal.apk", UpdatePolicy.preferred(files.drop(2), abis))
    }

    @Test fun signedUpdatePolicy() {
        val old = Identity("app", 9, "v1.9", "cert")
        val next = old.copy(code = 10, version = "1.10")
        assertNull(UpdatePolicy.blocked(next, old, "app", "cert"))
        assertNull(UpdatePolicy.blocked(next, null, null, null))
        assertNotNull(UpdatePolicy.blocked(next, old, "other", null))
        assertNotNull(UpdatePolicy.blocked(next, null, null, "other"))
        assertNotNull(UpdatePolicy.blocked(next.copy(signer = "other"), old, null, null))
        assertNotNull(UpdatePolicy.blocked(next.copy(signer = ""), null, null, null))
        assertNotNull(UpdatePolicy.blocked(old, next, null, null))
        assertNotNull(UpdatePolicy.blocked(old, old, null, null))
    }

    @Test fun restrictDownloadOrigins() {
        fun allowed(url: String, first: Boolean = true) = UpdatePolicy.allowed(url.toHttpUrl(), "owner/repo", first)
        assertTrue(allowed("https://github.com/Owner/Repo/releases/download/v1/a.apk"))
        assertFalse(allowed("https://github.com/owner/other/releases/download/v1/a.apk"))
        assertFalse(allowed("https://release-assets.githubusercontent.com/file"))
        assertTrue(allowed("https://release-assets.githubusercontent.com/file", false))
        assertFalse(allowed("https://github.com.example.org/file", false))
        assertFalse(allowed("http://github.com/owner/repo/releases/download/v1/a.apk"))
    }
}
