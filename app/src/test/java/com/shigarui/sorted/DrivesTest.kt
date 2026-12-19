package com.shigarui.sorted

import com.shigarui.sorted.data.AuditLogEntity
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
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.StorageBackend
import com.shigarui.sorted.storage.StorageVolumes
import com.shigarui.sorted.storage.TransferOutcome
import com.shigarui.sorted.storage.Trash
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** SD cards and USB drives (0.8.0): per-drive trash, rules that wait for an unplugged drive, safer copies. */
class DrivesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val phone = "/storage/emulated/0"
    private val sd = "/storage/1A2B-3C4D"

    // ---- which trash takes a path

    @Test fun trashRootIsTheVolumeThePathIsOn() {
        val drives = listOf(sd, "/storage/9999-AAAA/")
        assertEquals(sd, Trash.rootOf("$sd/ROMs/snes/game.sfc", phone, drives))
        assertEquals("/storage/9999-AAAA", Trash.rootOf("/storage/9999-AAAA/x", phone, drives))
        assertEquals(phone, Trash.rootOf("$phone/Download/a.zip", phone, drives))
        assertNull(Trash.rootOf("/storage/5555-BBBB/x", phone, drives)) // a drive that isn't plugged in
        assertNull(Trash.rootOf(sd, phone, drives)) // the drive's top folder itself is never trashed
        assertNull(Trash.rootOf("/storage/1A2B-3C4D2/x", phone, drives)) // not fooled by a longer name
    }

    @Test fun aDriveKeepsItsOwnTrashAndRestoresBeforeItExpires() {
        val drive = tmp.newFolder("1A2B-3C4D")
        val trash = Trash(drive.absolutePath)
        val rom = File(drive, "ROMs/snes/Game (USA).sfc").apply { parentFile!!.mkdirs(); writeText("rom") }
        val root = drive.invariantSeparatorsPath // Android paths use '/', the Windows test folder doesn't
        assertTrue(Trash(root).canTrash("$root/ROMs/snes/Game (USA).sfc"))
        assertFalse(Trash(root).canTrash("$root/Android/data/com.x/f"))
        assertFalse(Trash(root).canTrash("$root/${Trash.DIR_NAME}/1/f"))

        val at = trash.moveToTrash(rom.absolutePath)

        assertFalse(rom.exists())
        assertTrue(at.startsWith(File(drive, Trash.DIR_NAME).absolutePath))
        assertTrue(File(trash.dir, ".nomedia").exists())
        // The trash folder is hidden from game walks and from rules ("." folder, RecursiveWalk skips it).
        assertTrue(Trash.DIR_NAME.startsWith("."))
        assertEquals(rom.absolutePath, trash.findByTrashPath(at)!!.originalPath)
        assertEquals(rom.absolutePath, trash.restore(trash.list().single()))
        assertEquals("rom", rom.readText())
        assertTrue(trash.list().isEmpty())
    }

    @Test fun driveTrashExpiresLikeThePhoneOne() {
        val drive = tmp.newFolder("drive")
        val trash = Trash(drive.absolutePath)
        val old = File(drive, "old.bin").apply { writeText("x") }
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        trash.moveToTrash(old.absolutePath, nowMs = now - 31 * day)
        assertEquals(1, trash.purgeExpired(now))
    }

    // ---- unplugged drives

    @Test fun volumeCheckOnlyTreatsPluggedOutDrivesAsGone() {
        assertTrue(StorageVolumes.isGone("$sd/ROMs"))          // /storage/<id> that isn't mounted and isn't there
        assertFalse(StorageVolumes.isGone("$phone/ROMs"))      // phone storage is never "gone"
        assertFalse(StorageVolumes.isGone(tmp.newFolder("readable").absolutePath)) // anything that still reads is fine
    }

    private class Sink(val rules: List<SortRuleEntity>) : ExecutionSink {
        val audits = mutableListOf<AuditLogEntity>()
        val failures = mutableListOf<FailedTransferEntity>()
        override suspend fun getRules() = rules
        override suspend fun getFolderConfigs() = emptyList<FolderSortConfigEntity>()
        override suspend fun logAudit(entry: AuditLogEntity) { audits += entry }
        override suspend fun recordRuleRun(ruleId: String, movedDelta: Int) {}
        override suspend fun enqueueFailure(item: FailedTransferEntity) { failures += item }
        override suspend fun getPendingFailures() = failures.toList()
        override suspend fun resolveFailure(id: String) {}
        override suspend fun pruneOldAuditLogs() {}
    }

    private class Backend(val files: Map<String, List<FileEntry>>) : StorageBackend {
        val listed = mutableListOf<String>()
        val moved = mutableListOf<String>()
        override suspend fun list(storage: StorageType, path: String, includeSubfolders: Boolean): List<FileEntry> {
            listed += path
            return files[path].orEmpty()
        }
        override suspend fun transferFile(
            srcType: StorageType, srcPath: String, destType: StorageType, destDirPath: String,
            action: RuleAction, conflict: ConflictPolicy,
        ): TransferOutcome {
            moved += "$srcPath -> $destDirPath"
            return TransferOutcome.Completed("$destDirPath/${srcPath.substringAfterLast('/')}")
        }
    }

    private fun rule(src: String, dest: String) = SortRuleEntity(
        id = "r", name = "ROMs", sourcePath = src, destPath = dest,
        matchMode = MatchMode.EXTENSIONS.name, matchPattern = "sfc",
        action = RuleAction.MOVE.name, triggerMode = TriggerMode.SCHEDULED.name,
    )

    private fun rom(dir: String) = FileEntry(StorageType.LOCAL, "$dir/Game.sfc", "Game.sfc", false, 10L, 1L)

    @Test fun ruleWithAnUnpluggedDestinationWaitsInsteadOfFailing() = runTest {
        val backend = Backend(mapOf("$phone/Download" to listOf(rom("$phone/Download"))))
        val sink = Sink(listOf(rule("$phone/Download", "$sd/ROMs/snes")))
        val gone = { s: StorageType, p: String -> s == StorageType.LOCAL && p.startsWith(sd) }

        val summary = RuleExecutor(backend, sink, driveGone = gone).runAll()

        assertTrue(backend.moved.isEmpty())
        assertTrue(backend.listed.isEmpty())
        assertTrue(sink.audits.isEmpty())
        assertTrue(sink.failures.isEmpty())
        assertEquals(0, summary.failedCount)
    }

    @Test fun ruleWithAnUnpluggedSourceWaitsAndRunsAgainOnceItIsBack() = runTest {
        val backend = Backend(mapOf("$sd/Incoming" to listOf(rom("$sd/Incoming"))))
        val sink = Sink(listOf(rule("$sd/Incoming", "$sd/ROMs/snes")))

        val waiting = RuleExecutor(backend, sink, driveGone = { _, _ -> true }).runAll()
        assertEquals(0, waiting.scannedFiles)
        assertTrue(backend.moved.isEmpty())

        val back = RuleExecutor(backend, sink, driveGone = { _, _ -> false }).runAll()
        assertEquals(1, back.movedCount)
        assertEquals(listOf("$sd/Incoming/Game.sfc -> $sd/ROMs/snes"), backend.moved)
    }

    @Test fun instantLandingOnAWaitingRuleIsIgnored() = runTest {
        val backend = Backend(emptyMap())
        val instant = rule("$phone/Download", "$sd/ROMs/snes").copy(triggerMode = TriggerMode.INSTANT.name)
        val exec = RuleExecutor(backend, Sink(listOf(instant)), driveGone = { _, p -> p.startsWith(sd) })

        assertNull(exec.handleLandedFile(rom("$phone/Download")))
        assertTrue(backend.moved.isEmpty())
    }

    // ---- copying onto a drive

    @Test fun aFailedCopyLeavesNoHalfWrittenFileOnTheDrive() {
        val src = tmp.newFile("big.iso").apply { writeBytes(ByteArray(512 * 1024) { 7 }) }
        val driveDir = tmp.newFolder("drive/ROMs")
        var calls = 0

        val result = runCatching {
            LocalStorage.copyLocal(src.absolutePath, driveDir.absolutePath, ConflictPolicy.RENAME) { _, _, _, _, _ ->
                if (++calls > 2) throw IOException("No space left on device") // drive full / pulled out part-way
            }
        }

        assertTrue(result.isFailure)
        assertFalse(File(driveDir, "big.iso").exists())
        assertTrue(src.exists())
    }

    @Test fun fat32LimitGetsAPlainExplanation() {
        val big = 5L * 1024 * 1024 * 1024
        val hinted = LocalStorage.fatLimitHint(IOException("File too large"), big)
        assertTrue(hinted.message!!.contains("exFAT"))
        // Other errors, and small files, keep their own message.
        assertEquals("No space left on device", LocalStorage.fatLimitHint(IOException("No space left on device"), big).message)
        assertEquals("File too large", LocalStorage.fatLimitHint(IOException("File too large"), 1_000L).message)
    }
}
