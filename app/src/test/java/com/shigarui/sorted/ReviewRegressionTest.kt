package com.shigarui.sorted

import com.shigarui.sorted.data.*
import com.shigarui.sorted.games.*
import com.shigarui.sorted.rules.RuleSafety
import com.shigarui.sorted.storage.*
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReviewRegressionTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun disc(folder: String, bytes: String): File {
        val root = tmp.newFolder(folder)
        File(root, "track.bin").writeText(bytes)
        return File(root, "game.cue").apply { writeText("FILE \"track.bin\" BINARY") }
    }

    @Test fun cueDuplicatesRequireIdenticalTracks() {
        val a = disc("a", "123")
        val b = disc("b", "124")
        assertTrue(GameDupes.exactDuplicates(listOf(a, b)).isEmpty())
        assertEquals(1, GameDupes.exactDuplicates(listOf(a, disc("c", "123"))).size)
        File(b.parent, "track.bin").delete()
        assertTrue(GameDupes.exactDuplicates(listOf(a, b)).isEmpty())
    }

    @Test fun cueCannotMutateParentOrMixedInvalidSets() {
        val a = disc("one", "ok")
        File(tmp.root, "outside.bin").writeText("keep")
        a.appendText("\nFILE \"../outside.bin\" BINARY")
        assertTrue(CueSheet.files(a).isEmpty())
        assertEquals("FILE \"a b.bin\" BINARY", CueSheet.rewrite("FILE a.bin BINARY", mapOf("a.bin" to "a b.bin")))
    }

    @Test fun pathsCannotEscapeThroughDotNames() {
        for (s in listOf(".", "..", " .. ")) assertEquals("unnamed", FilePaths.safeName(s))
        for (s in listOf("/storage//emulated/0/abc/..", "/sdcard/.", "/storage/self/primary"))
            assertTrue(RuleSafety.isStorageRoot(StorageType.LOCAL, s))
    }

    @Test fun individualTrimRejectsUnverifiedContent() {
        val f = tmp.newFile("bad.nds")
        val bytes = ByteArray(8192)
        bytes[0x81] = 4
        val crc = RomTools.crc16(bytes, 0, 0x15e)
        bytes[0x15e] = crc.toByte()
        bytes[0x15f] = (crc shr 8).toByte()
        bytes[8191] = 42
        f.writeBytes(bytes)
        assertThrows(IOException::class.java) { RomTools.apply(f, RomTools.Fix.TRIM_NDS) }
        assertArrayEquals(bytes, f.readBytes())
    }

    @Test fun streamingMatchesOriginalAchievementHashes() {
        for (console in listOf(Console.N64, Console.MD, Console.NDS, Console.NES, Console.SNES, Console.GBA)) {
            val rom = ByteArray(524288 + 512) { (it * 7).toByte() }
            when (console) {
                Console.N64 -> byteArrayOf(0x37, 0x80.toByte(), 0x40, 0x12).copyInto(rom)
                Console.MD -> { rom[8] = 0xaa.toByte(); rom[9] = 0xbb.toByte() }
                Console.NDS -> java.nio.ByteBuffer.wrap(rom).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .putInt(32, 1024).putInt(44, 300000).putInt(0x68, Int.MAX_VALUE)
                else -> Unit
            }
            assertEquals(RetroAchievements.raHash(console, rom), RetroAchievements.cartridgeHash(console, rom.inputStream(), rom.size.toLong()))
        }
    }

    @Test fun collisionRollsBackAllTrackRenames() {
        val cue = disc("rollback", "safe")
        val track = File(cue.parent, "track.bin")
        val changed = File(cue.parent, "new.bin")
        val blocked = File(cue.parent, "new.cue").apply { writeText("existing") }
        val plan = GameRename.Item(cue, null, GameRename.Status.RENAME, blocked.name, tracks = listOf(GameRename.Move(track, changed)))
        assertEquals(1, GameRename.apply(listOf(plan)).failed.size)
        assertEquals("existing", blocked.readText())
        assertEquals("safe", track.readText())
        assertFalse(changed.exists())
        assertTrue(cue.exists())
    }

    private fun archive(): File = tmp.newFile("test.zip").also { file ->
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("test.txt"))
            it.write(ByteArray(300000) { 65 })
            it.closeEntry()
        }
    }

    @Test fun cancellingOverwriteKeepsOriginal() {
        val file = tmp.newFile("test.txt").apply { writeText("original") }
        val zip = archive()
        var cancelled = false
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            ArchiveFs.extractAll(zip.path, tmp.root.path, ConflictPolicy.OVERWRITE,
                onBytes = { _, _ -> cancelled = true }, isCancelled = { cancelled })
        }
        assertEquals("original", file.readText())
        ArchiveFs.extractAll(zip.path, tmp.root.path, ConflictPolicy.OVERWRITE)
        assertEquals(300000L, file.length())
    }

    @Test fun tarRootIsAllowedButParentIsNot() {
        val root = tmp.newFolder("archive-root")
        ArchiveFs.zipSlipGuard(File(root, "."), root.canonicalPath + File.separator)
        assertThrows(IOException::class.java) { ArchiveFs.zipSlipGuard(File(root, "../file"), root.canonicalPath + File.separator) }
    }

    @Test fun readerCapsExpandedBytes() {
        assertThrows(IOException::class.java) { ArchiveFs.extractSingleToCache(archive().path, "test.txt", tmp.root, 2048) }
    }

    @Test fun oldUnauthorizedResponseDoesNotInvalidateNewToken() = runTest {
        var calls = 0
        val tokens = TokenSource { AccessToken((++calls).toString(), Long.MAX_VALUE) }
        assertEquals("1", tokens.get())
        tokens.invalidate("1")
        assertEquals("2", tokens.get())
        tokens.invalidate("1")
        assertEquals("2", tokens.get())
    }
}
