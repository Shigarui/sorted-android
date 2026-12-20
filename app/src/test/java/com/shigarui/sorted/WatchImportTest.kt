package com.shigarui.sorted

import com.shigarui.sorted.games.*
import com.shigarui.sorted.games.AppFeeds.Channel
import org.junit.Assert.*
import org.junit.Test

class WatchImportTest {
    @Test fun importSeparateChannelsAndIgnoreSecrets() {
        val input = """{"apps":[{"url":"https://github.com/Owner/Repo","id":"org.example.app"},
            {"url":"owner/repo","name":"Nightly","additionalSettings":{"includePrereleases":true,"apkFilterRegEx":"arm64","requestHeader":"ignored"}},
            {"url":"owner/repo","channel":"Beta"},{"url":"owner/repo"}]}"""
        val plan = AppFeeds.preview(input, emptySet())
        assertEquals(3, plan.repos.size)
        assertEquals(1, plan.duplicates)
        assertEquals("org.example.app", plan.entries.first().pkg)
        assertEquals("arm64", plan.entries[1].filter)
        val watches = plan.entries.associate { it.id to it.channel }
        assertEquals(3, watches.values.distinct().size)
        assertEquals(watches, WatchTools.decode(WatchTools.encode(watches)))
        assertFalse(WatchTools.encode(watches).contains("ignored"))
        assertEquals(0, WatchImport.review(input, watches).repos.size)
    }

    @Test fun dolphinTrackingParameterAndUnsupportedDev() {
        val plan = AppFeeds.preview("""[{"url":"https://dolphin-emu.org/download/?ref=btn"},
            {"url":"https://dolphin-emu.org/download/?ref=btn","name":"Dolphin (Dev build)"},
            {"url":"https://dolphin-emu.org/download/?key=x"}]""", emptySet())
        assertEquals(listOf("Dolphin"),plan.repos)
        assertEquals(2,plan.skipped)
        assertFalse(plan.issues.toString().contains("key=x"))
    }

    @Test fun importedRulesStayBounded() {
        assertTrue(WatchImport.matches("app-Android-arm64.apk","Android-arm64\\.apk$"))
        assertTrue(WatchImport.matches("app-Vanilla-release.apk","vanilla|standalone"))
        assertTrue(WatchImport.matches("yuri-arm64.apk","^yuri.*\\.apk$"))
        assertFalse(WatchImport.matches("yuri-arm64.apk.tmp","^yuri.*\\.apk$"))
        assertFalse(WatchImport.supported("(a+)+$"))
        val bad = AppFeeds.preview("""[{"url":"a/b","additionalSettings":{"apkFilterRegEx":"(a+)+$"}}]""", emptySet())
        assertTrue(bad.entries.single().hold)
    }

    @Test fun legacyChannelDoesNotDuplicateOnMerge() {
        val old = mapOf("a/b" to Channel.Nightly)
        val newer = mapOf("a/b · Nightly" to Channel.Nightly)
        assertEquals(old, WatchTools.merge(old, newer, false))
        assertEquals("a/b · Stable", WatchImport.slot("a/b", Channel.Stable, old))
        assertNull(WatchImport.slot("a/b", Channel.Nightly, old))
    }

    @Test fun skipExpiresOnReplacementAndPinPersists() {
        assertNull(VersionRules.blocked(null,"r1","r2"))
        assertNotNull(VersionRules.blocked(null,"r1","r1"))
        assertNotNull(VersionRules.blocked("1.0","r1","r2"))
        assertNull(VersionRules.blocked(null,null,null))
    }

    @Test fun prereleasesDatesBuildsAndUnknowns() {
        assertEquals(1, VersionRules.compare("android-v2.1.0-rc2","2.1-beta.12"))
        assertEquals(-1, VersionRules.compare("v2.2-alpha","2.2"))
        assertEquals(0, VersionRules.compare("release-1.2.0+sha","1.2"))
        assertEquals(1, VersionRules.compare("2609b","2609a"))
        assertEquals(1, VersionRules.compare("nightly-2026-12-02","2026-11-29"))
        assertEquals(1, VersionRules.compare("nightly-20261220","2026-12-19"))
        assertNull(VersionRules.compare("2026-02-31","2026-03-01"))
        assertNull(VersionRules.compare("bad-hash","v1.2"))
        assertNull(VersionRules.compare("2026-12-04","1.2.3"))
    }
}
