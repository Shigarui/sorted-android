package com.shigarui.sorted

import com.shigarui.sorted.data.AuditLogEntity
import com.shigarui.sorted.data.AuditStatus
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.FailedTransferEntity
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.RulesMarkdownSync
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.rules.ExecutionSink
import com.shigarui.sorted.rules.RuleExecutor
import com.shigarui.sorted.rules.RuleMatcher
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.StorageBackend
import com.shigarui.sorted.storage.TransferOutcome
import com.shigarui.sorted.storage.extractFolderName
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Delete rules (age / type) and auto-extract rules (0.3.9); retired Empty Folders rules (0.4.0). */
class CleanupRulesTest {

    private val dl = "/storage/emulated/0/Download"
    private val day = 86_400_000L
    private val now = System.currentTimeMillis()

    private class Sink(val rules: MutableList<SortRuleEntity>) : ExecutionSink {
        val audits = mutableListOf<AuditLogEntity>()
        val failures = mutableListOf<FailedTransferEntity>()
        override suspend fun getRules() = rules
        override suspend fun getFolderConfigs() = emptyList<FolderSortConfigEntity>()
        override suspend fun logAudit(entry: AuditLogEntity) { audits += entry }
        override suspend fun recordRuleRun(ruleId: String, movedDelta: Int) {}
        override suspend fun enqueueFailure(item: FailedTransferEntity) { failures += item }
        override suspend fun getPendingFailures() = failures.toList()
        override suspend fun resolveFailure(id: String) { failures.removeAll { it.id == id } }
        override suspend fun pruneOldAuditLogs() {}
    }

    /** In-memory folder tree: path -> children. */
    private class Backend(val tree: MutableMap<String, MutableList<FileEntry>>) : StorageBackend {
        val deleted = mutableListOf<String>()
        val extracted = mutableListOf<String>()
        val alreadyExtracted = mutableSetOf<String>()
        var failExtract = false

        override suspend fun list(storage: StorageType, path: String, includeSubfolders: Boolean): List<FileEntry> {
            val direct = tree[path]?.toList() ?: emptyList()
            if (!includeSubfolders) return direct
            return direct + direct.filter { it.isDir }.flatMap { list(storage, it.path, true) }
        }

        override suspend fun transferFile(
            srcType: StorageType, srcPath: String, destType: StorageType, destDirPath: String,
            action: RuleAction, conflict: ConflictPolicy,
        ): TransferOutcome = TransferOutcome.Completed(FilePaths.join(destDirPath, FilePaths.name(srcPath)))

        override suspend fun deleteEntry(entry: FileEntry): String? {
            deleted += entry.path
            tree[FilePaths.parent(entry.path)]?.removeAll { it.path == entry.path }
            return null
        }

        override suspend fun extractArchive(archive: FileEntry, destDir: String, overwrite: Boolean): TransferOutcome {
            if (failExtract) throw java.io.IOException("corrupt archive")
            val target = FilePaths.join(destDir, extractFolderName(archive.name))
            if (target in alreadyExtracted && !overwrite) return TransferOutcome.Skipped("Already extracted to $target")
            extracted += archive.path
            return TransferOutcome.Completed(target, 3)
        }
    }

    private fun file(name: String, ageDays: Long?, dir: String = dl) =
        FileEntry(StorageType.LOCAL, "$dir/$name", name, false, 100L, if (ageDays == null) 0L else now - ageDays * day)

    private fun folder(name: String, ageDays: Long, dir: String = dl) =
        FileEntry(StorageType.LOCAL, "$dir/$name", name, true, 0L, now - ageDays * day)

    private fun deleteRule(mode: MatchMode, pattern: String, olderThanHours: Int = 0, sub: Boolean = false) = SortRuleEntity(
        id = "del", name = "Clean", sourcePath = dl, includeSubfolders = sub,
        matchMode = mode.name, matchPattern = pattern, olderThanHours = olderThanHours,
        action = RuleAction.DELETE.name, destPath = "", triggerMode = TriggerMode.SCHEDULED.name,
    )

    @Test
    fun deletesOnlyFilesOlderThanThirtyDays() = runTest {
        val backend = Backend(mutableMapOf(dl to mutableListOf(file("old.pdf", 45), file("new.pdf", 2), file("unknown.pdf", null))))
        val sink = Sink(mutableListOf(deleteRule(MatchMode.EXTENSIONS, "*", olderThanHours = 30 * 24)))

        val summary = RuleExecutor(backend, sink).runAll()

        assertEquals(listOf("$dl/old.pdf"), backend.deleted)
        assertEquals(1, summary.deletedCount)
        assertEquals(AuditStatus.DELETED.name, sink.audits.single().status)
        assertTrue(summary.shortText().contains("1 deleted"))
    }

    @Test
    fun deletesAllZipFilesButNotOthers() = runTest {
        val backend = Backend(mutableMapOf(dl to mutableListOf(file("a.zip", 0), file("b.ZIP", 1), file("c.pdf", 9))))
        val sink = Sink(mutableListOf(deleteRule(MatchMode.EXTENSIONS, "zip")))

        RuleExecutor(backend, sink).runAll()

        assertEquals(setOf("$dl/a.zip", "$dl/b.ZIP"), backend.deleted.toSet())
    }

    @Test
    fun dryRunNeverDeletes() = runTest {
        val backend = Backend(mutableMapOf(dl to mutableListOf(file("a.zip", 0))))
        val sink = Sink(mutableListOf(deleteRule(MatchMode.EXTENSIONS, "zip")))

        val summary = RuleExecutor(backend, sink).runAll(dryRun = true)

        assertEquals(1, summary.matchedCount)
        assertTrue(backend.deleted.isEmpty())
        assertTrue(sink.audits.single().detail.startsWith("Would delete"))
    }

    /** A rule saved by 0.3.9 with the removed EMPTY_FOLDERS mode and the "*" pattern it always stored. */
    private fun retiredEmptyFolderRule() = deleteRule(MatchMode.EXTENSIONS, "*", olderThanHours = 24, sub = true)
        .copy(matchMode = MatchMode.RETIRED_EMPTY_FOLDERS)

    @Test
    fun retiredEmptyFolderRuleNeverRunsAndIsNotReadAsAllExtensions() = runTest {
        val backend = Backend(
            mutableMapOf(
                dl to mutableListOf(folder("stale", 5), file("old.txt", 9)),
                "$dl/stale" to mutableListOf(),
            )
        )
        val rule = retiredEmptyFolderRule()
        assertFalse(rule.hasSupportedMode)
        assertNull(MatchMode.parseOrNull("EMPTY_FOLDERS"))
        val sink = Sink(mutableListOf(rule))

        RuleExecutor(backend, sink).runAll()

        assertTrue(backend.deleted.isEmpty())
        assertFalse(RuleMatcher.matches(file("old.txt", 9), rule))
        assertFalse(RuleMatcher.matches(folder("stale", 5), rule))
    }

    @Test
    fun foldersNeverMatchAnyRule() {
        val fileRule = deleteRule(MatchMode.EXTENSIONS, "*")
        assertFalse(RuleMatcher.matches(folder("sub", 3), fileRule))
        assertFalse(RuleMatcher.matches(folder("sub", 3), deleteRule(MatchMode.NAME_GLOB, "*")))
        assertTrue(RuleMatcher.matches(file("a.txt", 3), fileRule))
    }

    @Test
    fun markdownPullSkipsRetiredEmptyFolderRules() {
        val md = RulesMarkdownSync.render(listOf(retiredEmptyFolderRule(), extractRule(deleteAfter = false)), emptyList())
        val parsed = RulesMarkdownSync.parse(md)
        assertEquals(listOf("ex"), parsed.rules.map { it.id })
        assertEquals(listOf("Clean"), parsed.skippedRules)
    }

    private fun extractRule(deleteAfter: Boolean, conflict: ConflictPolicy = ConflictPolicy.SKIP) = SortRuleEntity(
        id = "ex", name = "Unpack", sourcePath = dl, matchMode = MatchMode.EXTENSIONS.name, matchPattern = "zip, rar, 7z",
        action = RuleAction.EXTRACT.name, destPath = "/storage/emulated/0/Games", deleteAfterExtract = deleteAfter,
        conflictPolicy = conflict.name,
    )

    @Test
    fun extractsAndDeletesArchiveWithAllRarVolumes() = runTest {
        val backend = Backend(
            mutableMapOf(
                dl to mutableListOf(
                    file("game.part1.rar", 0), file("game.part2.rar", 0), file("game.part3.rar", 0),
                    file("other.part2.rar", 0), file("notes.txt", 0),
                )
            )
        )
        val sink = Sink(mutableListOf(extractRule(deleteAfter = true)))

        val summary = RuleExecutor(backend, sink).runAll()

        assertEquals(listOf("$dl/game.part1.rar"), backend.extracted)
        assertEquals(setOf("$dl/game.part1.rar", "$dl/game.part2.rar", "$dl/game.part3.rar"), backend.deleted.toSet())
        assertEquals(1, summary.extractedCount)
        val audit = sink.audits.single()
        assertEquals(AuditStatus.EXTRACTED.name, audit.status)
        assertEquals("/storage/emulated/0/Games/game", audit.destPath)
        assertTrue(audit.detail.contains("archive deleted"))
    }

    @Test
    fun keepsArchiveWhenDeleteAfterIsOff() = runTest {
        val backend = Backend(mutableMapOf(dl to mutableListOf(file("photos.zip", 0))))
        val sink = Sink(mutableListOf(extractRule(deleteAfter = false)))

        RuleExecutor(backend, sink).runAll()

        assertEquals(listOf("$dl/photos.zip"), backend.extracted)
        assertTrue(backend.deleted.isEmpty())
    }

    @Test
    fun alreadyExtractedArchiveIsSkippedAndNotDeleted() = runTest {
        val backend = Backend(mutableMapOf(dl to mutableListOf(file("photos.zip", 0))))
        backend.alreadyExtracted += "/storage/emulated/0/Games/photos"
        val sink = Sink(mutableListOf(extractRule(deleteAfter = true)))

        val summary = RuleExecutor(backend, sink).runAll()

        assertEquals(1, summary.skippedCount)
        assertTrue(backend.deleted.isEmpty())
    }

    @Test
    fun failedExtractionKeepsArchiveAndIsNotQueued() = runTest {
        val backend = Backend(mutableMapOf(dl to mutableListOf(file("broken.7z", 0))))
        backend.failExtract = true
        val sink = Sink(mutableListOf(extractRule(deleteAfter = true)))

        val summary = RuleExecutor(backend, sink).runAll()

        assertEquals(1, summary.failedCount)
        assertTrue(backend.deleted.isEmpty())
        assertTrue(sink.failures.isEmpty())
        assertEquals(AuditStatus.FAILED.name, sink.audits.single().status)
    }

    @Test
    fun extractRuleOnlyMatchesArchivesAndFirstRarVolume() {
        assertTrue(RuleMatcher.isExtractableArchive("a.zip"))
        assertTrue(RuleMatcher.isExtractableArchive("src.tar.gz"))
        assertTrue(RuleMatcher.isExtractableArchive("game.part01.rar"))
        assertFalse(RuleMatcher.isExtractableArchive("game.part02.rar"))
        assertFalse(RuleMatcher.isExtractableArchive("doc.pdf"))
        val rule = extractRule(false).copy(matchPattern = "*")
        assertFalse(RuleMatcher.matches(file("doc.pdf", 0), rule))
        assertTrue(RuleMatcher.matches(file("a.7z", 0), rule))
    }

    @Test
    fun extractFolderNames() {
        assertEquals("photos", extractFolderName("photos.zip"))
        assertEquals("src", extractFolderName("src.tar.gz"))
        assertEquals("game", extractFolderName("game.part1.rar"))
        assertEquals("game", extractFolderName("/x/y/game.7z"))
    }

    @Test
    fun markdownRoundTripKeepsNewFields() {
        val rules = listOf(
            deleteRule(MatchMode.EXTENSIONS, "tmp", olderThanHours = 24, sub = true),
            extractRule(deleteAfter = true).copy(olderThanHours = 6),
        )
        val parsed = RulesMarkdownSync.parse(RulesMarkdownSync.render(rules, emptyList())).rules.associateBy { it.id }

        val del = parsed.getValue("del")
        assertEquals(RuleAction.DELETE, del.ruleAction)
        assertEquals(MatchMode.EXTENSIONS, del.mode)
        assertEquals(24, del.olderThanHours)
        assertEquals("", del.destPath)
        val ex = parsed.getValue("ex")
        assertEquals(RuleAction.EXTRACT, ex.ruleAction)
        assertTrue(ex.deleteAfterExtract)
        assertEquals(6, ex.olderThanHours)
    }

    @Test
    fun deleteAllFilesButLeaveFoldersAndSubfoldersFromPlainWords() = runTest {
        val phrase = com.shigarui.sorted.rules.RulePhrase.parse("delete all files but leave folders and subfolders")
        val rule = deleteRule(phrase.mode!!, phrase.pattern!!, sub = phrase.includeSubfolders!!)
        val a = "$dl/a"
        val b = "$a/b"
        val backend = Backend(
            mutableMapOf(
                dl to mutableListOf(file("top.pdf", 1), folder("a", 1)),
                a to mutableListOf(file("mid.jpg", 1, a), folder("b", 1, a)),
                b to mutableListOf(file("deep.zip", 1, b), folder("empty", 1, b)),
            )
        )
        val sink = Sink(mutableListOf(rule))

        val summary = RuleExecutor(backend, sink).runAll()

        assertEquals(setOf("$dl/top.pdf", "$a/mid.jpg", "$b/deep.zip"), backend.deleted.toSet())
        assertEquals(3, summary.deletedCount)
        // every folder is still there
        assertEquals(listOf("a"), backend.tree[dl]!!.map { it.name })
        assertEquals(listOf("b"), backend.tree[a]!!.map { it.name })
        assertEquals(listOf("empty"), backend.tree[b]!!.map { it.name })
    }
}
