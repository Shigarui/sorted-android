package com.shigarui.sorted

import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.RulesMarkdownSync
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesMarkdownSyncTest {

    @Test
    fun renderAndParseRoundTripsRulesAndFolderToggles() {
        val rules = listOf(
            SortRuleEntity(
                id = "rule-1",
                name = "PDFs to NAS",
                priority = 10,
                enabled = true,
                sourceType = StorageType.LOCAL.name,
                sourcePath = "/storage/emulated/0/Download",
                sourceLabel = "Download",
                includeSubfolders = false,
                matchMode = MatchMode.EXTENSIONS.name,
                matchPattern = "pdf,docx",
                minSizeBytes = 100L,
                maxSizeBytes = 0L,
                action = RuleAction.MOVE.name,
                destType = StorageType.NAS_WEBDAV.name,
                destPath = "/Docs/Inbox",
                destLabel = "Inbox",
                conflictPolicy = ConflictPolicy.RENAME.name,
                triggerMode = TriggerMode.INSTANT.name,
            ),
            SortRuleEntity(
                id = "rule-2",
                name = "Screenshots Archive",
                priority = 20,
                enabled = false,
                sourceType = StorageType.LOCAL.name,
                sourcePath = "/storage/emulated/0/Pictures/Screenshots",
                sourceLabel = "Screenshots",
                includeSubfolders = true,
                matchMode = MatchMode.NAME_GLOB.name,
                matchPattern = "Screenshot_*.png",
                action = RuleAction.COPY.name,
                destType = StorageType.LOCAL.name,
                destPath = "/storage/emulated/0/Pictures/Archive",
                destLabel = "Archive",
                conflictPolicy = ConflictPolicy.SKIP.name,
                triggerMode = TriggerMode.SCHEDULED.name,
            ),
        )
        val configs = listOf(
            FolderSortConfigEntity(
                folderKey = "LOCAL:/storage/emulated/0/Download",
                folderType = StorageType.LOCAL.name,
                folderPath = "/storage/emulated/0/Download",
                folderLabel = "Download",
                autoSortEnabled = true,
                watchInstant = true,
            ),
            FolderSortConfigEntity(
                folderKey = "LOCAL:/storage/emulated/0/Pictures/Screenshots",
                folderType = StorageType.LOCAL.name,
                folderPath = "/storage/emulated/0/Pictures/Screenshots",
                folderLabel = "Screenshots",
                autoSortEnabled = false,
                watchInstant = false,
            ),
        )

        val md = RulesMarkdownSync.render(rules, configs, nowMs = 1_700_000_000_000L)
        assertTrue(md.contains("type: sorted_rules"))

        val parsed = RulesMarkdownSync.parse(md, nowMs = 1_700_000_000_000L)
        assertEquals(2, parsed.rules.size)
        assertEquals(2, parsed.folderConfigs.size)

        val r1 = parsed.rules[0]
        assertEquals("rule-1", r1.id)
        assertEquals("PDFs to NAS", r1.name)
        assertEquals(10, r1.priority)
        assertTrue(r1.enabled)
        assertEquals(StorageType.NAS_WEBDAV, r1.dstStorage)
        assertEquals("/Docs/Inbox", r1.destPath)
        assertEquals("pdf,docx", r1.matchPattern)
        assertEquals(100L, r1.minSizeBytes)

        val r2 = parsed.rules[1]
        assertEquals("rule-2", r2.id)
        assertFalse(r2.enabled)
        assertTrue(r2.includeSubfolders)
        assertEquals(RuleAction.COPY, r2.ruleAction)
        assertEquals(ConflictPolicy.SKIP, r2.conflict)
        assertEquals(TriggerMode.SCHEDULED, r2.trigger)

        val c2 = parsed.folderConfigs.first { it.folderLabel == "Screenshots" }
        assertFalse(c2.autoSortEnabled)
        assertFalse(c2.watchInstant)
    }
}
