package com.shigarui.sorted

import android.content.SharedPreferences
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.UpdatePolicy.Identity
import com.shigarui.sorted.storage.AppUpdates
import com.shigarui.sorted.storage.UpdateJob
import com.shigarui.sorted.ui.AvailableUpdate
import com.shigarui.sorted.ui.InstallChoice
import com.shigarui.sorted.ui.ManualContent
import com.shigarui.sorted.ui.RowAction
import com.shigarui.sorted.ui.installOrder
import com.shigarui.sorted.ui.newerInstalledApp
import com.shigarui.sorted.ui.rowAction
import com.shigarui.sorted.ui.updateAll
import com.shigarui.sorted.ui.watchedChoice
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

class UpdateInstallQueueTest {
    private fun choice(pkg: String, id: String = pkg): InstallChoice {
        val current = Identity(pkg, 1, "1.0", "publisher")
        val asset = AppFeeds.Asset("$pkg.apk", "", 10, "")
        return InstallChoice(id, AppUpdates.Ready(File(asset.name),
            current.copy(code = 2, version = "2.0"), "hash", asset, "release"), current, AppFeeds.Channel.Stable)
    }

    @Test fun fifthTabIsUpdatesAndManualExplainsQueue() {
        assertEquals(listOf("Files", "Rules", "Activity", "Settings", "Updates"), MainTab.entries.map { it.label })
        val section = ManualContent.filterSections("Queue app installations").single { it.id == "app_updates" }
        val help = section.entries.single().body
        for (term in listOf("Check all", "Update all", "Choose build", "Review updates", "Queue installs", "Cancelling stops", "Android prompt", "sorted://tab/updates"))
            assertTrue(term, term in help)
    }

    private fun row(id: String, pkg: String = id, suggested: Boolean = true, ready: Boolean = false) =
        AvailableUpdate(id, id, "1.0", "2.0", if (ready) choice(pkg, id) else null, null, pkg,
            if (suggested && !ready) UpdateJob(id, AppFeeds.Asset("$id.apk", "", 10, ""), "release") else null)

    @Test fun eachRowOffersItsOneNextStep() {
        assertEquals(RowAction.UPDATE, rowAction(row("a"), false))
        assertEquals(RowAction.DOWNLOADING, rowAction(row("a"), true))
        assertEquals(RowAction.INSTALL, rowAction(row("a", ready = true), false))
        assertEquals(RowAction.DOWNLOADING, rowAction(row("a", ready = true), true))
        assertEquals(RowAction.CHOOSE, rowAction(row("a", suggested = false), false))
    }

    @Test fun updateAllSkipsUnclearReadyDownloadingAndTwoChannelApps() {
        val rows = listOf(row("a"), row("unclear", suggested = false), row("ready", ready = true), row("busy"),
            row("two", "pkg"), row("two · Nightly", "pkg"), row("b"))
        assertEquals(listOf("a", "b"), updateAll(rows, setOf("busy")).map { it.repo })
        assertTrue(updateAll(emptyList(), emptySet()).isEmpty())
    }

    @Test fun stagedApkRemovedByAndroidIsDetected() {
        val dir = java.nio.file.Files.createTempDirectory("staged").toFile()
        try {
            val apk = File(dir, "one.apk").apply { writeText("x") }
            val item = choice("one").let { it.copy(ready = it.ready.copy(file = apk)) }
            assertFalse(item.apkMissing)
            assertTrue(apk.delete())
            assertTrue(item.apkMissing)
        } finally { dir.deleteRecursively() }
    }

    @Test fun onlyKnownNewerInstalledVersionsAreListed() {
        assertFalse(newerInstalledApp(null))
        assertFalse(newerInstalledApp(-1))
        assertFalse(newerInstalledApp(0))
        assertTrue(newerInstalledApp(1))
    }

    @Test fun queueKeepsOneChannelPerPackageAndSelfLast() {
        val self = choice("sorted")
        val a = choice("one")
        val anotherChannel = choice("one", "nightly")
        val b = choice("two")
        assertEquals(listOf(a, b, self), installOrder(listOf(self, a, anotherChannel, b), "sorted"))
        assertEquals(listOf(anotherChannel, b), installOrder(listOf(anotherChannel, b), "sorted"))
        assertTrue(installOrder(emptyList(), "sorted").isEmpty())
    }

    @Test fun stagedWatchRechecksChannelAndCurrentHoldsBeforeInstalling() {
        val id = "owner/repo"
        val values = mutableMapOf<String, Any>("repos" to setOf(id))
        val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, _, args ->
            values[args[0]] ?: args[1]
        } as SharedPreferences
        val item = choice("app.one", id)
        val ready = item.ready.copy(publishedMs = System.currentTimeMillis())
        fun recheck() = watchedChoice(prefs, id, ready, item.current)
        val reviewed = checkNotNull(recheck())
        assertEquals("owner/repo · Stable", reviewed.label)
        assertEquals(reviewed, recheck())
        values["channel:$id"] = "Beta"
        assertNotEquals(reviewed, recheck())
        values.remove("channel:$id")
        for ((key, value) in listOf("minAgeDays" to 1, "pin:$id" to "1.0", "skip:$id" to ready.releaseKey)) {
            values[key] = value
            assertNull(key, recheck())
            values.remove(key)
        }
        values.clear()
        assertNull(recheck())
    }

    @Test fun restartRemovesStagedApksFromEarlierProcessOnly() {
        val dir = kotlin.io.path.createTempDirectory("app-updates").toFile()
        try {
            val started = System.currentTimeMillis()
            val self = File(dir, "self.apk").apply { writeText("x"); setLastModified(started - 60_000) }
            val partial = File(dir, "resume.part").apply { writeText("x"); setLastModified(started - 60_000) }
            val fresh = File(dir, "fresh.apk").apply { writeText("x"); setLastModified(started + 1_000) }
            AppUpdates.sweepStaged(dir, started)
            assertFalse(self.exists())
            assertTrue(partial.exists())
            assertTrue(fresh.exists())
            AppUpdates.sweepStaged(File(dir, "missing"), started)
        } finally { dir.deleteRecursively() }
        val help = ManualContent.filterSections("Queue app installations").single { it.id == "app_updates" }.entries.single().body
        assertTrue("leftover download is removed" in help)
    }

    @Test fun onlyConfirmedPackageVersionAndSignerAdvanceTheQueue() {
        val item = choice("one")
        val target = item.ready.identity
        assertTrue(item.installedAfterPrompt(target))
        assertFalse(item.installedAfterPrompt(null))
        assertFalse(item.installedAfterPrompt(item.current))
        assertFalse(item.installedAfterPrompt(target.copy(pkg = "two")))
        assertFalse(item.installedAfterPrompt(target.copy(signer = "unknown")))
        assertFalse(item.installedAfterPrompt(target.copy(code = 3)))
    }
}
