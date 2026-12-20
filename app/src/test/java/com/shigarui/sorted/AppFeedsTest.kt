package com.shigarui.sorted

import com.shigarui.sorted.games.AppFeeds
import org.junit.Assert.*
import org.junit.Test

class AppFeedsTest {
    @Test fun onlyPublicGitHubPaths() {
        assertEquals("a/b", AppFeeds.repo("https://github.com/A/B/releases/latest"))
        for (url in listOf("https://github.com.evil.test/a/b", "http://github.com/a/b",
            "a/..", "a/b?token=x", "a/b#x", "https://user@github.com/a/b", "a/b/c"))
            assertNull(url, AppFeeds.repo(url))
    }

    @Test fun reviewImportWithoutCredentials() {
        val result = AppFeeds.preview("""{"apps":[{"url":"https://github.com/Foo/Bar","additionalSettings":"ignored"},
            {"url":"foo/bar"},{"url":"x/y"},{"url":"https://example.org/x"}]}""", setOf("x/y"))
        assertEquals(listOf("foo/bar"), result.repos)
        assertEquals(1, result.skipped)
        assertEquals(2, result.duplicates)
    }

    @Test fun boundedInputAndCapacity() {
        val plan = AppFeeds.preview((1..55).joinToString("\n") { "a/b$it" }, emptySet())
        assertEquals(50, plan.repos.size)
        assertEquals(5, plan.skipped)
        assertThrows(IllegalArgumentException::class.java) {
            AppFeeds.readBounded(ByteArray(1048577).inputStream())
        }
    }

    @Test fun onlyStableStandaloneAssets() {
        val payload = """{"id":87,"tag_name":"v1.10","body":null,"prerelease":false,
            "assets":[{"name":"game.APK"},{"name":"game.apk.sha256"},{"name":"game.apks"}]}"""
        assertEquals(AppFeeds.Release(87,"v1.10",listOf(AppFeeds.Asset("game.APK", "", 0, "")),""), AppFeeds.parse(payload))
        assertThrows(AppFeeds.CheckError::class.java) { AppFeeds.parse(payload.replace("false","true")) }
    }
}
