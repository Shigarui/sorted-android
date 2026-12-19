package com.shigarui.sorted

import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.rules.RuleFactory
import com.shigarui.sorted.rules.RuleMatcher
import com.shigarui.sorted.storage.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RuleMatcherTest {

    private fun localFile(path: String, size: Long = 1024L): FileEntry = FileEntry(
        storage = StorageType.LOCAL,
        path = path,
        name = path.substringAfterLast('/'),
        isDir = false,
        size = size,
    )

    @Test
    fun priorityOrderFirstMatchingRuleWins() {
        val file = localFile("/storage/emulated/0/Download/invoice_2026.pdf")
        val generalPdf = SortRuleEntity(
            id = "r_general",
            name = "All PDFs",
            priority = 20,
            sourcePath = "/storage/emulated/0/Download",
            matchMode = MatchMode.EXTENSIONS.name,
            matchPattern = "pdf",
            destPath = "/storage/emulated/0/Documents",
        )
        val invoiceRule = SortRuleEntity(
            id = "r_invoice",
            name = "Invoices",
            priority = 10,
            sourcePath = "/storage/emulated/0/Download",
            matchMode = MatchMode.NAME_GLOB.name,
            matchPattern = "invoice_*.pdf",
            destPath = "/storage/emulated/0/Documents/Invoices",
        )

        val winner = RuleMatcher.findFirstMatch(file, listOf(generalPdf, invoiceRule))
        assertEquals("r_invoice", winner?.id)
    }

    @Test
    fun perFolderToggleDisablesMatchingRules() {
        val file = localFile("/storage/emulated/0/Download/photo.jpg")
        val rule = SortRuleEntity(
            id = "r_img",
            name = "Photos",
            priority = 10,
            sourcePath = "/storage/emulated/0/Download",
            matchMode = MatchMode.MIME_GROUP.name,
            matchPattern = "IMAGE",
            destPath = "/storage/emulated/0/Pictures",
        )
        val disabledCfg = FolderSortConfigEntity(
            folderKey = SortRuleEntity.folderKeyOf(StorageType.LOCAL, "/storage/emulated/0/Download"),
            folderType = StorageType.LOCAL.name,
            folderPath = "/storage/emulated/0/Download",
            folderLabel = "Download",
            autoSortEnabled = false,
        )

        val winner = RuleMatcher.findFirstMatch(file, listOf(rule), mapOf(disabledCfg.folderKey to disabledCfg))
        assertNull(winner)
    }

    @Test
    fun folderScopingRespectsIncludeSubfolders() {
        val nested = localFile("/storage/emulated/0/Download/sub/a.pdf")
        val directOnly = SortRuleEntity(
            id = "r_direct",
            name = "Direct only",
            sourcePath = "/storage/emulated/0/Download",
            includeSubfolders = false,
            matchMode = MatchMode.EXTENSIONS.name,
            matchPattern = ".pdf",
            destPath = "/storage/emulated/0/Documents",
        )
        assertNull(RuleMatcher.findFirstMatch(nested, listOf(directOnly)))

        val recursive = directOnly.copy(id = "r_sub", includeSubfolders = true)
        assertEquals("r_sub", RuleMatcher.findFirstMatch(nested, listOf(recursive))?.id)
    }

    @Test
    fun partialDownloadsAndHiddenFilesAreIgnored() {
        val rule = SortRuleEntity(
            id = "r_any",
            name = "Any",
            sourcePath = "/storage/emulated/0/Download",
            matchMode = MatchMode.NAME_GLOB.name,
            matchPattern = "*",
            destPath = "/storage/emulated/0/Documents",
        )
        assertNull(RuleMatcher.findFirstMatch(localFile("/storage/emulated/0/Download/movie.mp4.crdownload"), listOf(rule)))
        assertNull(RuleMatcher.findFirstMatch(localFile("/storage/emulated/0/Download/file.part"), listOf(rule)))
        assertNull(RuleMatcher.findFirstMatch(localFile("/storage/emulated/0/Download/.hidden.pdf"), listOf(rule)))
    }

    @Test
    fun sizeBoundsAndRegexWork() {
        val small = localFile("/storage/emulated/0/Download/IMG_001.jpg", size = 500L)
        val large = localFile("/storage/emulated/0/Download/IMG_002.jpg", size = 5_000_000L)
        val rule = SortRuleEntity(
            id = "r_big_img",
            name = "Big Camera Photos",
            sourcePath = "/storage/emulated/0/Download",
            matchMode = MatchMode.REGEX.name,
            matchPattern = "^IMG_\\d+\\.jpg$",
            minSizeBytes = 1_000_000L,
            destPath = "/storage/emulated/0/DCIM",
        )
        assertNull(RuleMatcher.findFirstMatch(small, listOf(rule)))
        assertEquals("r_big_img", RuleMatcher.findFirstMatch(large, listOf(rule))?.id)
    }

    @Test
    fun ruleFactoryFromSampleFileBuildsIfThatThenThisRule() {
        val sample = localFile("/storage/emulated/0/Download/tax-2026.PDF")
        val rule = RuleFactory.fromSampleFile(
            sample = sample,
            suggestedDestType = StorageType.NAS_WEBDAV,
            suggestedDestPath = "/Documents/Taxes",
            suggestedDestLabel = "Taxes",
            nextPriority = 30,
        )
        assertEquals(StorageType.LOCAL, rule.srcStorage)
        assertEquals("/storage/emulated/0/Download", rule.sourcePath)
        assertEquals(MatchMode.EXTENSIONS, rule.mode)
        assertEquals("pdf", rule.matchPattern)
        assertEquals(StorageType.NAS_WEBDAV, rule.dstStorage)
        assertEquals("/Documents/Taxes", rule.destPath)
        assertEquals(30, rule.priority)
    }
}
