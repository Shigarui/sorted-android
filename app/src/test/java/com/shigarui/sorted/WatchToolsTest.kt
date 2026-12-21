package com.shigarui.sorted

import com.shigarui.sorted.data.BeforeUpdate
import com.shigarui.sorted.games.*
import com.shigarui.sorted.games.AppFeeds.Channel
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class WatchToolsTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun release(vararg names: String) = AppFeeds.Release(1, "v2.1.1",
        names.map { AppFeeds.Asset(it, "", 15, "") }, "")

    @Test fun directoryContainsUniqueSupportedSources() {
        val ids = WatchTools.directory.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(ids.containsAll(ReleaseSources.presets))
        ids.forEach { assertEquals(it, AppFeeds.repo(it)) }
    }

    @Test fun rememberedVariantKeepsArchitectureAndFlavor() {
        val key = WatchTools.pattern("app-vanilla-arm64-v2.1.0.apk", "v2.1.0")
        val right = "app-vanilla-arm64-2.1.1.apk"
        assertEquals(right, WatchTools.matched(release(right, "app-play-arm64-2.1.1.apk"), key))
        assertNull(WatchTools.matched(release("app-vanilla-arm32-2.1.1.apk"), key))
        assertNull(WatchTools.matched(release(right, right), key))
        assertNull(WatchTools.matched(release("app-vanilla-arm64-3.5.apk"), key))
    }

    @Test fun syncedListOnlyIncludesPortableFields() {
        val sources = mapOf("Dolphin" to Channel.Stable, "RetroArch" to Channel.Nightly, "abc/def" to Channel.Beta)
        val encoded = WatchTools.encode(sources)
        assertEquals(sources, WatchTools.decode(encoded))
        val json = org.json.JSONObject(encoded)
        assertEquals(2, json.length())
        assertEquals(2, json.getJSONArray("apps").getJSONObject(0).length())
        assertEquals(3, AppFeeds.preview(encoded, emptySet()).repos.size)
    }

    @Test fun malformedOrOversizedSyncCannotReplaceWatches() {
        val original = WatchTools.encode(mapOf("PPSSPP" to Channel.Stable))
        for (bad in listOf(original.replace("Stable","Nightly"), original.replace("PPSSPP","https://fake.example/path"),
                original.replace("sorted-apps-1","other"))) {
            assertThrows(IllegalArgumentException::class.java) { WatchTools.decode(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            WatchTools.merge((1..50).associate { "repo/a$it" to Channel.Stable }, mapOf("Dolphin" to Channel.Stable), false)
        }
    }

    @Test fun mergeBothWaysKeepsDistinctSources() {
        val left = mapOf("RetroArch" to Channel.Nightly, "a/b" to Channel.Stable)
        val right = mapOf("RetroArch" to Channel.Stable, "PPSSPP" to Channel.Stable)
        assertEquals(left + right + ("RetroArch · Nightly" to Channel.Nightly), WatchTools.merge(left, right, true))
        assertEquals(right + left + ("RetroArch · Stable" to Channel.Stable), WatchTools.merge(left, right, false))
    }

    @Test fun oldReleaseAndArchiveAreIndependent() {
        val r = release("test.apk").copy(publishedMs = WatchTools.published("2020-01-01T00:00:00Z"))
        val now = WatchTools.published("2024-01-01T00:00:00Z")
        val flags = WatchTools.flags(r, "1.10", null, false, now)
        assertTrue("Newer release" in flags)
        assertTrue("Release over a year old" in flags)
        assertFalse("Archived project" in flags)
        val stale = WatchTools.flags(r,"1.10","offline",true,now)
        assertTrue("Check failed" in stale && "Archived project" in stale)
        assertFalse("Newer release" in stale)
        assertEquals(r, AppFeeds.parse(UpdateBatch.encode(r), cached = true))
        assertEquals(listOf("Review version"), WatchTools.flags(release("test.apk"), "nightly", null, false, now))
    }

    @Test fun zipPreservesSelectedSaveAndConfig() = runBlocking {
        val source = tmp.newFolder("saves")
        val config = tmp.newFolder("config")
        val bytes = ByteArray(600000) { it.toByte() }
        File(source, "game.srm").writeBytes(bytes)
        File(config, "options.ini").writeText("setting=1")
        val target = File(tmp.root,"backup.zip")
        BeforeUpdate.pack(listOf(source,config), target)
        ZipFile(target).use { zip ->
            assertArrayEquals(bytes, zip.getInputStream(zip.getEntry("1-saves/game.srm")).readBytes())
            assertEquals("setting=1", zip.getInputStream(zip.getEntry("2-config/options.ini")).bufferedReader().readText())
        }
        assertArrayEquals(bytes, File(source,"game.srm").readBytes())
    }

    @Test fun missingEmptyAndRecursiveBackupsStopCleanly() = runBlocking {
        val empty = tmp.newFolder("empty")
        val target = File(tmp.root, "backup.zip")
        for (source in listOf(empty,tmp.root,File(tmp.root,"missing"))) {
            assertTrue(runCatching { BeforeUpdate.pack(listOf(source),target) }.isFailure)
            assertFalse(target.exists())
        }
        assertFalse(tmp.root.listFiles()!!.any { it.extension == "partial" })
    }

    @Test fun stoppingABackupMidWayLeavesNoZip() = runBlocking {
        val source = tmp.newFolder("big")
        java.io.RandomAccessFile(File(source, "save.bin"), "rw").use { it.setLength(256L shl 20) }
        val target = File(tmp.root, "backup.zip")
        fun partials() = tmp.root.listFiles()!!.filter { it.extension == "partial" }
        val job = launch(Dispatchers.IO) { BeforeUpdate.pack(listOf(source), target) }
        while (job.isActive && partials().isEmpty()) delay(1)
        job.cancelAndJoin()
        assertTrue("backup finished before it could be stopped", job.isCancelled)
        assertFalse(target.exists())
        assertTrue(partials().isEmpty())
    }
}
