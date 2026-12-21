package com.shigarui.sorted

import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.UpdatePolicy.Identity
import com.shigarui.sorted.storage.AppUpdates
import com.shigarui.sorted.ui.InstallChoice
import com.shigarui.sorted.ui.ManualContent
import com.shigarui.sorted.ui.installOrder
import com.shigarui.sorted.ui.newerInstalledApp
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class UpdateInstallQueueTest {
    private fun choice(pkg: String, id: String = pkg): InstallChoice {
        val current = Identity(pkg, 1, "1.0", "publisher")
        val asset = AppFeeds.Asset("$pkg.apk", "", 10, "")
        return InstallChoice(id, AppUpdates.Ready(File(asset.name),
            current.copy(code = 2, version = "2.0"), "hash", asset, "release"), current)
    }

    @Test fun fifthTabIsUpdatesAndManualExplainsQueue() {
        assertEquals(listOf("Files", "Rules", "Activity", "Settings", "Updates"), MainTab.entries.map { it.label })
        val section = ManualContent.filterSections("Queue app installations").single { it.id == "app_updates" }
        val help = section.entries.single().body
        for (term in listOf("Check all", "Review updates", "Queue installs", "Cancelling stops", "Android prompt", "sorted://tab/updates"))
            assertTrue(term, term in help)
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
