package com.shigarui.sorted

import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.AppFeeds.Channel
import com.shigarui.sorted.games.ReleaseSources
import com.shigarui.sorted.games.UpdatePolicy
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class ReleaseSourcesTest {
    @Test fun canonicalProjectsAndPresets() {
        assertEquals("https://gitlab.com/a/b/c", AppFeeds.repo("https://GitLab.com/A/B/C/-/releases/"))
        assertEquals("https://codeberg.org/a/b", AppFeeds.repo("https://codeberg.org/A/B.git"))
        assertEquals("Dolphin", AppFeeds.repo("https://dolphin-emu.org/download/"))
        assertEquals("RetroArch", AppFeeds.repo("https://buildbot.libretro.com/stable/"))
        assertEquals("PPSSPP", AppFeeds.repo("https://www.ppsspp.org/download/"))
        for (bad in listOf("https://codeberg.org/a/b/c", "https://gitlab.com/a/../b", "https://gitlab.com/a/b?secret",
            "https://user@gitlab.com/a/b", "http://gitlab.com/a/b","https://codeberg.org.evil.test/a/b"))
            assertNull(bad, AppFeeds.repo(bad))
    }

    @Test fun officialSourcesKeepVariantsSeparate() {
        val r = ReleaseSources.dolphin("""[{"name":"other"},{"name":"2603"},{"name":"2603b"},{"name":"2603a"}]""")
        assertEquals("2603b", r.tag)
        assertTrue(UpdatePolicy.allowed(r.files.single().url.toHttpUrl(), "Dolphin", true))
        val p = ReleaseSources.ppsspp("""<a href="/files/2_0/ppsspp_vr.apk"><a href="https://www.ppsspp.org/files/2_0_1/ppsspp.apk">""")
        assertEquals("2.0.1", p.tag)
        assertTrue(UpdatePolicy.allowed(p.files.single().url.toHttpUrl(), "PPSSPP", true))
        assertFalse(UpdatePolicy.allowed(p.files.single().url.toHttpUrl(), "Dolphin", false))
        assertEquals(listOf(Channel.Stable), ReleaseSources.channels("PPSSPP"))
    }

    @Test fun retroNumericVersionsAndNightlyDates() {
        assertEquals("1.22.2", ReleaseSources.retroVersion("""href="/stable/1.22.2/" href="/stable/1.9.9/" """))
        val raw = """href="/nightly/android/2026-11-09-RetroArch_aarch64.apk" href="/nightly/android/2026-11-10-RetroArch_aarch64.apk" href="/nightly/android/2026-11-10-RetroArch_quest.apk" """
        val r = ReleaseSources.retro(raw, null)
        assertEquals("2026-11-10",r.tag)
        assertTrue(UpdatePolicy.allowed(r.files.single().url.toHttpUrl(), "RetroArch", true))
    }

    @Test fun gitlabChannelsAndLinks() {
        val raw = """[{"tag_name":"v3","upcoming_release":true},{"tag_name":"v2-rc1","assets":{"links":[]}},
            {"tag_name":"v1","assets":{"links":[{"id":124,"name":"app.apk","url":"https://gitlab.com/abc/def/-/package_files/124/download"},
            {"name":"app.apk.asc","url":"https://gitlab.com/abc/def/-/package_files/125/download"}]}}]"""
        val r = ReleaseSources.lab(raw, Channel.Stable)
        assertEquals("v1",r.tag)
        assertEquals(124L, r.files.single().assetId)
        assertEquals("v2-rc1",ReleaseSources.lab(raw,Channel.Beta).tag)
        assertTrue(UpdatePolicy.allowed(r.files.single().url.toHttpUrl(),"https://gitlab.com/abc/def",true))
        assertFalse(UpdatePolicy.allowed(r.files.single().url.toHttpUrl(),"https://gitlab.com/abc/other",false))
    }

    @Test fun projectBoundDownloads() {
        val id = "https://codeberg.org/a/b"
        assertTrue(UpdatePolicy.allowed("https://codeberg.org/A/B/releases/download/v2/a.apk".toHttpUrl(),id,true))
        for (url in listOf("https://codeberg.org/a/other/releases/download/v2/a.apk",
            "https://github.com/a/b/releases/download/v2/a.apk","https://objects.githubusercontent.com/o",
            "https://codeberg.org/a/b/releases/download/../../other.apk"))
            assertFalse(UpdatePolicy.allowed(url.toHttpUrl(),id,false))
    }
}
