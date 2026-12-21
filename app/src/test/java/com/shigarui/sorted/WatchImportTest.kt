package com.shigarui.sorted

import com.shigarui.sorted.games.*
import com.shigarui.sorted.games.AppFeeds.Channel
import org.junit.Assert.*
import org.junit.Test

class WatchImportTest {
    @Test fun olderReleaseOptionOnlyChangesThePreviewForRepositoryFeeds() {
        val releases = """[
            {"id":3,"tag_name":"v3","assets":[{"name":"desktop.exe"}]},
            {"id":2,"tag_name":"v2","assets":[{"name":"debug.apk"}]},
            {"id":1,"tag_name":"v1","assets":[{"name":"debug.apk"},{"name":"app.apk"}]}]"""
        val lab = """[
            {"tag_name":"v3","assets":{"links":[{"name":"desktop.exe"}]}},
            {"tag_name":"v2","assets":{"links":[{"name":"debug.apk"}]}},
            {"tag_name":"v1","assets":{"links":[{"name":"debug.apk"},{"name":"app.apk"}]}}]"""
        for (enabled in listOf(false, true)) {
            for (host in listOf("github.com", "gitlab.com", "codeberg.org")) {
                val input = """{"url":"https://$host/example/app","additionalSettings":{
                    "fallbackToOlderReleases":$enabled,"apkFilterRegEx":"debug","invertAPKFilter":true}}"""
                val preview = AppFeeds.preview(input, emptySet())
                assertEquals(0, preview.skipped)
                val entry = preview.entries.single()
                assertFalse(entry.hold)
                if (enabled) assertTrue(entry.note, entry.note.contains("recent releases"))
                else assertEquals("", entry.note)
                val accept = { name: String -> WatchImport.matches(name, entry.filter) != entry.invert }
                val chosen = if (host == "gitlab.com") ReleaseSources.lab(lab, entry.channel, accept)
                    else AppFeeds.parse(releases, entry.channel, accept = accept)
                assertEquals("v1", chosen.tag)
                assertEquals(listOf("app.apk"), chosen.apks)
                assertEquals(2, chosen.skippedNewer)
            }
        }
    }

    @Test fun olderReleaseNoteDoesNotPromiseAMatchOrClearAReviewHold() {
        val preview = AppFeeds.preview("""[
            {"url":"example/app","additionalSettings":{"fallbackToOlderReleases":true,"apkFilterRegEx":"arm64"}},
            {"url":"example/held","additionalSettings":{"fallbackToOlderReleases":true,"trackOnly":true}}]""", emptySet())
        val (entry, held) = preview.entries
        val result = AppFeeds.parse("""[{"id":2,"tag_name":"v2","assets":[]},
            {"id":1,"tag_name":"v1","assets":[{"name":"x86.apk"}]}]""", entry.channel) {
            WatchImport.matches(it, entry.filter)
        }
        assertEquals("v2", result.tag)
        assertTrue(result.files.isEmpty())
        assertEquals(0, result.skippedNewer)
        assertTrue(held.hold)
        assertTrue(held.note.contains("Restricted updates"))
        assertTrue(held.note.contains("recent releases"))
    }

    @Test fun emulatorPresetsOnlyCheckTheCurrentBuild() {
        for (source in listOf("Dolphin", "PPSSPP", "RetroArch")) {
            val entry = AppFeeds.preview("""{"url":"$source","additionalSettings":{
                "fallbackToOlderReleases":true}}""", emptySet()).entries.single()
            assertFalse(entry.hold)
            assertTrue(entry.note, entry.note.contains("only the current $source build"))
        }
        val dolphin = ReleaseSources.dolphin("""[{"name":"2609"},{"name":"2608"}]""")
        assertEquals(listOf("dolphin-2609.apk"), dolphin.apks)
        assertEquals(0, dolphin.skippedNewer)
    }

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
