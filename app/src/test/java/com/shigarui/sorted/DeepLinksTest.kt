package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.ui.PaneState
import com.shigarui.sorted.ui.UiRequests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinksTest {
    @Test fun phoneSearchLeavesNestedArchiveAndClearsSelection() {
        val pane = PaneState(0, StorageType.LOCAL, "/Download")
        pane.navigateIntoArchive("/Download/test.zip")
        pane.navigateArchiveDir("nested")
        pane.selectedPaths = setOf("nested/item")
        UiRequests.startSearch(pane, DeepLink.Search("ext:pdf", null))
        assertFalse(pane.inArchive)
        assertEquals("", pane.archiveInternalPath)
        assertTrue(pane.selectedPaths.isEmpty())
        assertEquals("/Download", pane.path)
        assertTrue(pane.searchActive && pane.searchEverywhere)
        assertEquals("ext:pdf", pane.searchQuery)
    }

    @Test fun scopedSearchLeavesArchiveAndUsesRequestedFolder() {
        val pane = PaneState(0, StorageType.LOCAL, "/Download")
        pane.navigateIntoArchive("/Download/test.zip")
        val folder = java.io.File(".").absolutePath
        UiRequests.startSearch(pane, DeepLink.Search("report", folder))
        assertFalse(pane.inArchive)
        assertEquals(folder, pane.path)
        assertTrue(pane.searchActive)
        assertFalse(pane.searchEverywhere)
    }

    @Test fun parsesEveryLink() {
        assertEquals(DeepLink.Open("/storage/emulated/0/Download"), DeepLink.parse("sorted://open?path=/storage/emulated/0/Download/"))
        assertEquals(DeepLink.Open("/storage/emulated/0/My Files"), DeepLink.parse("sorted://open?path=%2Fstorage%2Femulated%2F0%2FMy%20Files"))
        assertEquals(DeepLink.Search("ext:pdf size:>100mb a|b", null), DeepLink.parse("sorted://search?q=ext:pdf size:>100mb a|b"))
        assertEquals(DeepLink.Search("tax 2026", "/storage/emulated/0/Documents"),
            DeepLink.parse("SORTED://search?q=tax+2026&path=/storage/emulated/0/Documents"))
        assertEquals(DeepLink.Search("100%", null), DeepLink.parse("sorted://search?q=100%"))
        assertEquals(DeepLink.RunRules, DeepLink.parse("sorted://run-rules"))
        assertEquals(DeepLink.Trash, DeepLink.parse("sorted://trash"))
        assertEquals(DeepLink.Tab("activity"), DeepLink.parse("sorted://tab/Activity"))
        assertEquals(DeepLink.Tab("updates"), DeepLink.parse("sorted://tab/updates"))
    }

    @Test fun rejectsBadLinks() {
        assertNull(DeepLink.parse(null))
        assertNull(DeepLink.parse("https://open?path=/x"))
        assertNull(DeepLink.parse("sorted://open"))
        assertNull(DeepLink.parse("sorted://open?path=relative/dir"))
        assertNull(DeepLink.parse("sorted://open?path=/storage/emulated/0/../../data"))
        assertNull(DeepLink.parse("sorted://tab/nope"))
        assertNull(DeepLink.parse("sorted://format-phone"))
    }
}
