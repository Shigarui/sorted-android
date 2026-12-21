package com.shigarui.sorted

import com.shigarui.sorted.data.DataArchive
import com.shigarui.sorted.data.DataBackupError
import com.shigarui.sorted.data.DataBackups
import com.shigarui.sorted.data.DataPlan
import com.shigarui.sorted.data.DataTree
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemoteProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class DataArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    private val old by lazy { temp.newFolder("old") }
    private val fresh by lazy { temp.newFolder("fresh") }
    private val zip by lazy { temp.newFile("data.zip") }
    private fun tree(dir: File) = DataTree(dir, "own.app", false)

    private fun export(vararg names: String) = runBlocking {
        zip.outputStream().use { DataArchive.export(tree(old), names.toSet(), it) {} }
    }

    private fun restore(space: Long = Long.MAX_VALUE) = runBlocking {
        DataArchive.restore(tree(fresh), zip, space) {}
    }

    @Test fun selectedFolderRoundTrip() {
        File(old, "first.app/empty").mkdirs()
        File(old, "second.app").mkdirs()
        File(old, "second.app/excluded").writeText("other")
        val payload = ByteArray(400_000) { it.toByte() }
        File(old, "first.app/.hidden 雪").writeBytes(payload)
        File(old, ".nomedia").createNewFile()
        val count = export("first.app", ".nomedia")
        assertEquals(DataArchive.Counts(2, 2), count)
        ZipFile(zip).use { assertNotNull(it.getEntry("Android/data/first.app/.hidden 雪")) }
        assertEquals(count, restore())
        assertArrayEquals(payload, File(fresh, "first.app/.hidden 雪").readBytes())
        assertTrue(File(fresh, "first.app/empty").isDirectory)
        assertTrue(File(fresh, ".nomedia").isFile)
        assertFalse(File(fresh, "second.app").exists())
    }

    @Test fun allFoldersAndRetryNeverReplaceExistingFiles() {
        for (pkg in listOf("a", "b")) {
            File(old, pkg).mkdir()
            File(old, "$pkg/save").writeText("old")
        }
        export("a", "b")
        File(fresh, "a").mkdir()
        File(fresh, "a/save").writeText("keep")
        assertEquals(DataArchive.Counts(1, 2, 1), restore())
        assertEquals("keep", File(fresh, "a/save").readText())
        assertEquals("old", File(fresh, "b/save").readText())
        assertEquals(2, restore().skipped)
    }

    @Test fun missingAndEmptySelectionFail() {
        assertThrows(DataBackupError::class.java) { export() }
        assertThrows(DataBackupError::class.java) { export("missing") }
        assertThrows(DataBackupError::class.java) { export("../escape") }
    }

    @Test fun initializesOwnPackageBeforeRestoringIntoIt() {
        File(old, "own.app").mkdir()
        File(old, "own.app/save").writeText("test")
        export("own.app")
        val target = DataTree(fresh, "own.app", true) { assertTrue(File(fresh, "own.app").mkdir()) }
        val result = runBlocking { DataArchive.restore(target, zip, Long.MAX_VALUE) {} }
        assertEquals(1, result.files)
        assertEquals("test", File(fresh, "own.app/save").readText())
    }

    @Test fun interruptedFileIsNeverPublished() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                tree(fresh).create("save") {
                    it.write(42)
                    throw CancellationException()
                }
            }
        }
        assertTrue(fresh.listFiles()!!.isEmpty())
    }

    // The pre-update Android/data backup relies on this for the install queue's Stop queue button.
    @Test fun cancellingStopsAnExportBeforeTheNextBlock() {
        File(old, "game").mkdir()
        File(old, "game/save").writeBytes(ByteArray(400_000))
        var reached = false
        assertThrows(CancellationException::class.java) {
            runBlocking {
                DataArchive.export(tree(old), setOf("game"), zip.outputStream()) { coroutineContext.cancel() }
                reached = true
            }
        }
        assertFalse(reached)
    }

    @Test fun fileCannotReplaceFolderOrItsContents() {
        File(old, "conflict").writeText("file")
        File(fresh, "conflict").mkdir()
        File(fresh, "conflict/safe").writeText("keep")
        export("conflict")
        assertEquals(1, restore().skipped)
        assertEquals("keep", File(fresh, "conflict/safe").readText())
    }

    private fun makeZip(badName: String, comment: String = "Sorted Android/data v1") {
        ZipOutputStream(zip.outputStream()).use {
            it.setComment(comment)
            it.putNextEntry(ZipEntry("Android/data/good/"))
            it.closeEntry()
            it.putNextEntry(ZipEntry(badName))
            it.write(1)
            it.closeEntry()
        }
    }

    @Test fun invalidPathsRejectedBeforeWritingAnything() {
        for (bad in listOf("../out", "/abs", ".", "good/../out", "good//out", "good/..\\escape",
            "good/:x", "absent/orphan", "good", " trailing", "good/foo/")) {
            makeZip("Android/data/$bad")
            assertThrows(IOException::class.java) { restore() }
            assertTrue(fresh.listFiles()!!.isEmpty())
        }
        makeZip("Android/obb/out")
        assertThrows(IOException::class.java) { restore() }
        assertTrue(fresh.listFiles()!!.isEmpty())
    }

    @Test fun refusesUnmarkedZipOrInsufficientSpace() {
        makeZip("Android/data/good/sample", "")
        assertThrows(DataBackupError::class.java) { restore() }
        makeZip("Android/data/good/sample")
        assertThrows(DataBackupError::class.java) { restore(0) }
        assertTrue(fresh.listFiles()!!.isEmpty())
    }

    @Test fun damagedChecksumRejectedBeforeFirstFolder() {
        makeZip("Android/data/good/sample")
        val bytes = zip.readBytes()
        val central = bytes.indices.last { bytes[it] == 0x50.toByte() && bytes.getOrNull(it + 1) == 0x4b.toByte() &&
            bytes.getOrNull(it + 2) == 1.toByte() && bytes.getOrNull(it + 3) == 2.toByte() }
        bytes[central + 16] = bytes[central + 16].inc()
        zip.writeBytes(bytes)
        assertThrows(DataBackupError::class.java) { restore() }
        assertTrue(fresh.listFiles()!!.isEmpty())
    }

    @Test fun cloudTargetsAreScopedToSavedRevisionAndBackupNames() {
        val connection = RemoteConnection("drive", "Drive", RemoteProtocol.GDRIVE, "", revision = "first")
        val plan = DataPlan(setOf("a"), "drive", "first", 7)
        assertEquals("/drive/Sorted Backups", plan.folder())
        assertTrue(plan.matches(connection))
        assertFalse(plan.matches(connection.copy(revision = "second")))
        assertFalse(plan.matches(connection.copy(protocol = RemoteProtocol.FTP)))
        assertFalse(plan.matches(connection.copy(id = "another")))
        val name = DataBackups.newName()
        assertTrue(DataBackups.isBackup(name))
        assertFalse(DataBackups.isBackup("../$name"))
        assertFalse(DataBackups.isBackup("other.zip"))
    }
}
