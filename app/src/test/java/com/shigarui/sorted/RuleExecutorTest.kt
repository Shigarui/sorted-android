package com.shigarui.sorted

import com.shigarui.sorted.data.AuditLogEntity
import com.shigarui.sorted.data.AuditStatus
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.FailedTransferEntity
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.rules.ExecutionSink
import com.shigarui.sorted.rules.RuleExecutor
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.StorageBackend
import com.shigarui.sorted.storage.TransferOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RuleExecutorTest {
    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()

    private inner class SyncFixture(action: RuleAction) {
        val a = temp.newFolder("left")
        val b = temp.newFolder("right")
        val rule = SortRuleEntity(name = "Sync", sourcePath = a.invariantSeparatorsPath, destPath = b.invariantSeparatorsPath,
            action = action.name, matchPattern = "txt", includeSubfolders = true, triggerMode = TriggerMode.SCHEDULED.name)
        val sink = FakeSink(mutableListOf(rule))
        suspend fun pass(preview: Boolean = false): com.shigarui.sorted.rules.ExecutionSummary {
            val backend = FakeBackend()
            for (dir in listOf(a, b)) {
                backend.filesByFolder[dir.invariantSeparatorsPath] = dir.walkTopDown().filter { it.isFile }.map {
                    FileEntry(StorageType.LOCAL, it.invariantSeparatorsPath, it.name, false, it.length(), it.lastModified())
                }.toMutableList()
            }
            return RuleExecutor(backend, sink).runAll(setOf(TriggerMode.SCHEDULED), dryRun = preview)
        }
    }

    @Test fun oneWayPreservesPathsAndProtectsDestinationEdits() = runTest {
        with(SyncFixture(RuleAction.SYNC_ONE)) {
            val src = a.resolve("nested/note.txt").apply { requireNotNull(parentFile).mkdirs(); writeText("abc") }
            val dst = b.resolve("nested/note.txt")
            a.resolve("ignore.png").writeText("skip")
            b.resolve("extra.txt").writeText("keep")
            assertEquals(1, pass(true).planned.size)
            assertTrue(!dst.exists() && !a.resolve("extra.txt").exists())
            assertEquals(1, pass().copiedCount)
            assertEquals("abc", dst.readText())
            assertEquals(0, pass().copiedCount)
            val stamp = src.lastModified()
            src.writeText("xyz")
            src.setLastModified(stamp)
            assertEquals(1, pass().copiedCount)
            assertEquals("xyz", dst.readText())
            dst.writeText("independent")
            assertEquals(1, pass().skippedCount)
            assertEquals("independent", dst.readText())
            assertTrue(!b.resolve("ignore.png").exists() && !a.resolve("extra.txt").exists())
        }
    }

    @Test fun twoWayTracksBothSidesAcrossRestartsWithoutPropagatingDeletes() = runTest {
        with(SyncFixture(RuleAction.SYNC_TWO)) {
            val left = a.resolve("x.txt")
            val right = b.resolve("x.txt").apply { writeText("right") }
            a.resolve("y.txt").writeText("left")
            assertEquals(2, pass().copiedCount)
            assertEquals("left", b.resolve("y.txt").readText())
            left.writeText("updated")
            assertEquals(1, pass().copiedCount)
            assertEquals("updated", right.readText())
            right.writeText("reverse")
            assertEquals(1, pass(true).planned.size)
            assertEquals("updated", left.readText())
            assertEquals(1, pass().copiedCount)
            assertEquals("reverse", left.readText())
            left.delete()
            assertEquals(1, pass().copiedCount)
            left.writeText("mine")
            right.writeText("theirs")
            assertEquals(0, pass().copiedCount)
            assertEquals("mine", left.readText())
            assertEquals("theirs", right.readText())
            assertEquals(1, sink.audits.count { it.detail.contains("conflict") })
        }
    }

    @Test fun syncMoveVerifiesAndNeverReplacesAnOccupiedName() = runTest {
        with(SyncFixture(RuleAction.SYNC_MOVE)) {
            val src = a.resolve("sub/x.txt").apply { requireNotNull(parentFile).mkdirs(); writeText("new") }
            val dst = b.resolve("sub/x.txt")
            b.resolve("sub").writeText("block folder creation")
            assertEquals(1, pass().failedCount)
            assertEquals("new", src.readText())
            b.resolve("sub").delete()
            assertEquals(1, pass().movedCount)
            assertTrue(!src.exists())
            assertEquals("new", dst.readText())
            src.writeText("other")
            assertEquals(1, pass().skippedCount)
            assertEquals("other", src.readText())
            assertEquals("new", dst.readText())
        }
    }

    @Test fun syncRejectsOverlapsAndHonorsDisabledSecondFolder() = runTest {
        with(SyncFixture(RuleAction.SYNC_TWO)) {
            a.resolve("x.txt").writeText("x")
            sink.rules[0] = rule.copy(destPath = rule.sourcePath + "/nested")
            assertEquals(0, pass().scannedFiles)
            sink.rules[0] = rule
            sink.configs += FolderSortConfigEntity(SortRuleEntity.folderKeyOf(StorageType.LOCAL, rule.destPath),
                "LOCAL", rule.destPath, "right", autoSortEnabled = false)
            assertEquals(0, pass().scannedFiles)
            assertTrue(!b.resolve("x.txt").exists())
        }
    }

    @Test fun repeatedFailuresCollapseAndSuccessClearsQueue() = runTest {
        val rule = SortRuleEntity(name = "Recurring", sourcePath = "/in", matchPattern = "*", destPath = "/out")
        val file = FileEntry(StorageType.LOCAL, "/in/file.txt", "file.txt", false, 10, 20)
        val backend = FakeBackend(mutableMapOf("/in" to mutableListOf(file)), true)
        val sink = FakeSink(mutableListOf(rule))
        val executor = RuleExecutor(backend, sink)
        repeat(3) { executor.runAll() }
        assertEquals(2, sink.failures.single().retryCount)
        backend.shouldFailTransfer = false
        executor.runAll()
        assertTrue(sink.failures.isEmpty())
        assertEquals(1, backend.transfers.size)
    }


    @Test fun recurringCopySkipsUnchangedAndRechecksChangedFiles() = runTest {
        val rule = SortRuleEntity(name = "Photos", sourcePath = "/in", matchPattern = "*", destPath = "/cloud",
            destType = StorageType.REMOTE.name, action = RuleAction.COPY.name)
        val file = FileEntry(StorageType.LOCAL, "/in/image.png", "image.png", false, 10, 20)
        val backend = FakeBackend(mutableMapOf("/in" to mutableListOf(file)))
        val sink = FakeSink(mutableListOf(rule))
        val executor = RuleExecutor(backend, sink)
        repeat(3) { executor.runAll() }
        assertEquals(1, backend.transfers.size)
        backend.filesByFolder.getValue("/in")[0] = file.copy(modifiedMs = 21)
        executor.runAll()
        assertEquals(2, backend.transfers.size)
    }

    @Test fun aRuleThatIsNotDueKeepsItsFilesFromLowerRules() = runTest {
        for (storage in listOf(StorageType.LOCAL, StorageType.SAF)) {
            fun rule(id: String, priority: Int, pattern: String, subfolders: Boolean) = SortRuleEntity(
                id = id, name = id, priority = priority, sourceType = storage.name, sourcePath = "/in", matchPattern = pattern,
                destPath = "/$id", triggerMode = TriggerMode.SCHEDULED.name, includeSubfolders = subfolders,
            )
            fun file(name: String) = FileEntry(storage, "/in/$name", name, false, 10, 20)
            val backend = FakeBackend(mutableMapOf("/in" to mutableListOf(file("bill.pdf"), file("pic.png"))))
            val sink = FakeSink(mutableListOf(rule("nightly", 10, "pdf", false), rule("hourly", 20, "*", true)))
            val executor = RuleExecutor(backend, sink)
            val scheduled = setOf(TriggerMode.SCHEDULED)

            executor.runAll(scheduled, dueRuleIds = setOf("hourly"))
            assertEquals(listOf("MOVE:/in/pic.png->/hourly/pic.png"), backend.transfers)
            backend.filesByFolder.getValue("/in").removeAll { it.name == "pic.png" }
            executor.runAll(scheduled, dueRuleIds = setOf("nightly"))
            assertEquals("MOVE:/in/bill.pdf->/nightly/bill.pdf", backend.transfers.last())
            assertEquals(2, backend.transfers.size)
        }
    }

    private class FakeSink(
        val rules: MutableList<SortRuleEntity> = mutableListOf(),
        val configs: MutableList<FolderSortConfigEntity> = mutableListOf(),
    ) : ExecutionSink {
        private val copies = mutableMapOf<Pair<String, String>, com.shigarui.sorted.data.CopyReceipt>()
        override suspend fun recordCopy(entry: com.shigarui.sorted.data.CopyReceipt) { copies[entry.ruleId to entry.path] = entry }
        override suspend fun receipt(rule: String, path: String) = copies[rule to path]
        val audits = mutableListOf<AuditLogEntity>()
        val failures = mutableListOf<FailedTransferEntity>()
        val runCounts = mutableMapOf<String, Int>()
        var pruneCalls = 0

        override suspend fun getRules(): List<SortRuleEntity> = rules
        override suspend fun getFolderConfigs(): List<FolderSortConfigEntity> = configs
        override suspend fun logAudit(entry: AuditLogEntity) { audits += entry }
        override suspend fun recordRuleRun(ruleId: String, movedDelta: Int) {
            runCounts[ruleId] = (runCounts[ruleId] ?: 0) + movedDelta
        }
        override suspend fun enqueueFailure(item: FailedTransferEntity) {
            failures.removeAll { it.id == item.id }
            failures += item
        }
        override suspend fun getPendingFailures(): List<FailedTransferEntity> = failures.toList()
        override suspend fun resolveFailure(id: String) { failures.removeAll { it.id == id } }
        override suspend fun pruneOldAuditLogs() { pruneCalls++ }
    }

    private class FakeBackend(
        val filesByFolder: MutableMap<String, MutableList<FileEntry>> = mutableMapOf(),
        var shouldFailTransfer: Boolean = false,
    ) : StorageBackend {
        val transfers = mutableListOf<String>()

        override suspend fun list(storage: StorageType, path: String, includeSubfolders: Boolean): List<FileEntry> =
            filesByFolder[path]?.toList() ?: emptyList()

        override suspend fun transferFile(
            srcType: StorageType,
            srcPath: String,
            destType: StorageType,
            destDirPath: String,
            action: RuleAction,
            conflict: ConflictPolicy,
        ): TransferOutcome {
            if (shouldFailTransfer) throw IOException("NAS unreachable")
            val dest = FilePaths.join(destDirPath, FilePaths.name(srcPath))
            transfers += "$action:$srcPath->$dest"
            return TransferOutcome.Completed(dest)
        }
    }

    @Test
    fun preparedRulesRespectSafListingScopeAndPriority() = runTest {
        val a = "content://provider/tree/A"
        val b = "content://provider/tree/B"
        val rule = SortRuleEntity(name = "A only", sourceType = StorageType.SAF.name,
            sourcePath = a, matchPattern = "*", destPath = "/out", priority = 1)
        val general = rule.copy(id = "all", sourcePath = b, priority = 10, matchPattern = ".jpg, pdf")
        val specific = general.copy(id = "invoice", priority = 5, matchMode = MatchMode.NAME_GLOB.name,
            matchPattern = "invoice*.pdf")
        val files = listOf("invoice1.PDF", "photo.jpg", "invoice2.pdf", ".hidden.jpg", "part.tmp").map {
            FileEntry(StorageType.SAF, "$b/document/$it", it, false)
        }
        val backend = FakeBackend(mutableMapOf(b to files.toMutableList()))
        val sink = FakeSink(mutableListOf(general, rule, specific))
        RuleExecutor(backend, sink).runAll(dryRun = true)
        assertEquals(listOf("invoice", "all", "invoice"), sink.audits.map { it.ruleId })
    }

    @Test
    fun directSafRuleNeverActsOnNestedFilesFromRecursiveListing() = runTest {
        val folder = "content://provider/tree/one"
        val direct = SortRuleEntity(name = "Top level", id = "direct", sourceType = StorageType.SAF.name,
            sourcePath = folder, matchPattern = "*", destPath = "/out", priority = 5)
        val recursive = direct.copy(id = "recursive", includeSubfolders = true, matchPattern = "jpg", priority = 1)
        val top = FileEntry(StorageType.SAF, "$folder/document/one", "top.txt", false)
        val nested = top.copy(path = "$folder/document/two", name = "nested.txt")
        val photo = top.copy(path = "$folder/document/three", name = "photo.jpg")
        val backend = object : StorageBackend by FakeBackend() {
            override suspend fun list(storage: StorageType, path: String, includeSubfolders: Boolean) =
                if (includeSubfolders) listOf(top, nested, photo) else listOf(top, photo)
        }
        val sink = FakeSink(mutableListOf(recursive, direct))
        RuleExecutor(backend, sink).runAll(dryRun = true)
        assertEquals(listOf("direct", "recursive"), sink.audits.map { it.ruleId })
        assertEquals(listOf("top.txt", "photo.jpg"), sink.audits.map { it.fileName })
    }

    @Test
    fun dryRunPlansWithoutMovingFiles() = runTest {
        val dl = "/storage/emulated/0/Download"
        val file = FileEntry(StorageType.LOCAL, "$dl/doc.pdf", "doc.pdf", false, 2048L)
        val rule = SortRuleEntity(
            id = "r1",
            name = "PDFs",
            sourcePath = dl,
            matchMode = MatchMode.EXTENSIONS.name,
            matchPattern = "pdf",
            destPath = "/storage/emulated/0/Documents",
        )
        val backend = FakeBackend(mutableMapOf(dl to mutableListOf(file)))
        val sink = FakeSink(mutableListOf(rule))
        val executor = RuleExecutor(backend, sink)

        val summary = executor.runAll(dryRun = true)
        assertEquals(1, summary.matchedCount)
        assertEquals(0, summary.movedCount)
        assertTrue(backend.transfers.isEmpty())
        assertEquals(AuditStatus.DRY_RUN.name, sink.audits.single().status)
    }

    @Test
    fun failureQueuesAndRetriesCleanlyWhenBackendRecovers() = runTest {
        val dl = "/storage/emulated/0/Download"
        val file = FileEntry(StorageType.LOCAL, "$dl/backup.zip", "backup.zip", false, 4096L)
        val rule = SortRuleEntity(
            id = "r_nas",
            name = "Archives to NAS",
            sourcePath = dl,
            matchMode = MatchMode.EXTENSIONS.name,
            matchPattern = "zip",
            destType = StorageType.NAS_WEBDAV.name,
            destPath = "/Backups",
        )
        val backend = FakeBackend(mutableMapOf(dl to mutableListOf(file)), shouldFailTransfer = true)
        val sink = FakeSink(mutableListOf(rule))
        val executor = RuleExecutor(backend, sink)

        val firstRun = executor.runAll(dryRun = false)
        assertEquals(1, firstRun.failedCount)
        assertEquals(1, sink.failures.size)
        assertEquals(AuditStatus.FAILED.name, sink.audits.last().status)
        assertEquals(1, sink.pruneCalls)

        // NAS recovers -> retry queue succeeds
        backend.shouldFailTransfer = false
        val (ok, left) = executor.retryPendingFailures()
        assertEquals(1, ok)
        assertEquals(0, left)
        assertTrue(sink.failures.isEmpty())
        assertEquals(AuditStatus.MOVED.name, sink.audits.last().status)
        assertEquals(1, sink.runCounts["r_nas"])
    }

    @Test
    fun handleLandedFileOnlyTriggersInstantRules() = runTest {
        val dl = "/storage/emulated/0/Download"
        val file = FileEntry(StorageType.LOCAL, "$dl/song.mp3", "song.mp3", false, 3000L)
        val scheduledRule = SortRuleEntity(
            id = "r_sched",
            name = "Scheduled MP3",
            sourcePath = dl,
            matchMode = MatchMode.EXTENSIONS.name,
            matchPattern = "mp3",
            destPath = "/storage/emulated/0/Music",
            triggerMode = TriggerMode.SCHEDULED.name,
        )
        val backend = FakeBackend()
        val sink = FakeSink(mutableListOf(scheduledRule))
        val executor = RuleExecutor(backend, sink)

        assertNull(executor.handleLandedFile(file))

        sink.rules[0] = scheduledRule.copy(triggerMode = TriggerMode.INSTANT.name)
        val status = executor.handleLandedFile(file)
        assertEquals(AuditStatus.MOVED, status)
        assertEquals(1, backend.transfers.size)
    }
}
