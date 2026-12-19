package com.shigarui.sorted

import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.LocalStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/** Copy / move must never lose the original or what was already at the destination (review items 01 and 02). */
class TransferSafetyTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun cancelAfterFirstChunk(): (Int, Int, Long, Long, String) -> Unit = { _, _, done, _, _ ->
        if (done > 0) throw CancellationException()
    }

    // --- 02: cancelling an overwrite keeps the old file

    @Test fun cancellingAFileOverwriteBeforeTheFirstByteKeepsTheOldFile() {
        val dst = tmp.newFolder("dest")
        val src = tmp.newFile("save").apply { writeText("new") }
        val old = File(dst, "save").apply { writeText("original") }
        assertThrows(CancellationException::class.java) {
            LocalStorage.copyLocal(src.path, dst.path, ConflictPolicy.OVERWRITE) { _, _, _, _, _ -> throw CancellationException() }
        }
        assertEquals("original", old.readText())
        assertEquals(listOf("save"), dst.list()!!.toList())
    }

    @Test fun cancellingAFileOverwriteMidStreamKeepsTheOldFile() {
        val dst = tmp.newFolder("dest")
        val src = tmp.newFile("big.sav").apply { writeBytes(ByteArray(600_000) { 7 }) }
        val old = File(dst, "big.sav").apply { writeText("original") }
        assertThrows(CancellationException::class.java) {
            LocalStorage.copyLocal(src.path, dst.path, ConflictPolicy.OVERWRITE, cancelAfterFirstChunk())
        }
        assertEquals("original", old.readText())
        assertEquals(listOf("big.sav"), dst.list()!!.toList())
    }

    @Test fun cancellingAFolderOverwriteKeepsEveryOldFile() {
        val src = tmp.newFolder("src", "Saves")
        File(src, "a.sav").writeBytes(ByteArray(600_000) { 1 })
        val dst = tmp.newFolder("dst", "Saves")
        val old = File(dst, "a.sav").apply { writeText("original") }
        assertThrows(CancellationException::class.java) {
            LocalStorage.copyLocal(src.path, dst.parentFile.path, ConflictPolicy.OVERWRITE, cancelAfterFirstChunk())
        }
        assertEquals("original", old.readText())
        assertEquals(listOf("a.sav"), dst.list()!!.toList())
    }

    @Test fun overwriteStillReplacesWhenItFinishes() {
        val dst = tmp.newFolder("dest")
        val src = tmp.newFile("save").apply { writeText("new") }
        File(dst, "save").writeText("original")
        LocalStorage.copyLocal(src.path, dst.path, ConflictPolicy.OVERWRITE)
        assertEquals("new", File(dst, "save").readText())
    }

    @Test fun moveOverwriteSwapsTheFileAndRemovesTheSource() {
        val dst = tmp.newFolder("dest")
        val src = tmp.newFile("save").apply { writeText("new") }
        File(dst, "save").writeText("original")
        LocalStorage.moveLocal(src.path, dst.path, ConflictPolicy.OVERWRITE)
        assertEquals("new", File(dst, "save").readText())
        assertFalse(src.exists())
    }

    @Test fun moveOverwriteMergesFoldersInsteadOfDeletingTheOldOne() {
        val src = tmp.newFolder("src", "GBA")
        File(src, "Ember.sav").writeText("new")
        val dst = tmp.newFolder("dst", "GBA")
        File(dst, "Ember.sav").writeText("old")
        File(dst, "Orbit.sav").writeText("keep me")
        LocalStorage.moveLocal(src.path, dst.parentFile.path, ConflictPolicy.OVERWRITE)
        assertEquals("new", File(dst, "Ember.sav").readText())
        assertEquals("keep me", File(dst, "Orbit.sav").readText())
        assertFalse(src.exists())
    }

    @Test fun aFolderIsNeverReplacedByAFileOrTheOtherWay() {
        val dst = tmp.newFolder("dest")
        File(dst, "x").mkdir()
        File(dst, "x/inside.txt").writeText("keep")
        val file = File(tmp.newFolder("a"), "x").apply { writeText("file") }
        assertThrows(IOException::class.java) { LocalStorage.copyLocal(file.path, dst.path, ConflictPolicy.OVERWRITE) }
        assertThrows(IOException::class.java) { LocalStorage.moveLocal(file.path, dst.path, ConflictPolicy.OVERWRITE) }
        assertEquals("keep", File(dst, "x/inside.txt").readText())
        assertEquals("file", file.readText())

        val folder = tmp.newFolder("b", "y").apply { File(this, "f.txt").writeText("folder") }
        File(dst, "y").writeText("plain file")
        assertThrows(IOException::class.java) { LocalStorage.moveLocal(folder.path, dst.path, ConflictPolicy.OVERWRITE) }
        assertEquals("plain file", File(dst, "y").readText())
        assertEquals("folder", File(folder, "f.txt").readText())
    }

    // --- 01: a folder can't go inside itself

    @Test fun movingAFolderIntoItselfIsRefusedAndKeepsEverything() {
        val tree = tmp.newFolder("tree")
        val game = File(tree, "game").apply { writeText("content") }
        assertThrows(IOException::class.java) { LocalStorage.moveLocal(tree.path, tree.path, ConflictPolicy.RENAME) }
        assertEquals("content", game.readText())
        assertFalse(File(tree, "tree").exists())
    }

    @Test fun movingOrCopyingAFolderIntoItsOwnSubfolderIsRefused() {
        val tree = tmp.newFolder("tree")
        val sub = File(tree, "sub").apply { mkdir() }
        val game = File(tree, "game").apply { writeText("content") }
        for (policy in ConflictPolicy.entries) {
            assertThrows(IOException::class.java) { LocalStorage.moveLocal(tree.path, sub.path, policy) }
            assertThrows(IOException::class.java) { LocalStorage.copyLocal(tree.path, sub.path, policy) }
        }
        assertEquals("content", game.readText())
        assertEquals(emptyList<String>(), sub.list()!!.toList())
    }

    @Test fun aSiblingWithALongerNameIsNotInside() {
        val tree = tmp.newFolder("tree").apply { File(this, "game").writeText("content") }
        val tree2 = tmp.newFolder("tree2")
        LocalStorage.moveLocal(tree.path, tree2.path, ConflictPolicy.RENAME)
        assertEquals("content", File(tree2, "tree/game").readText())
        assertFalse(tree.exists())
    }

    @Test fun nestingCheckHandlesSlashesCaseAndPickedFolders() {
        assertTrue(FilePaths.isSameOrInside("/storage/emulated/0/Games", "/storage/emulated/0/Games/"))
        assertTrue(FilePaths.isSameOrInside("/storage/emulated/0/games/GBA", "/storage/emulated/0/Games"))
        assertFalse(FilePaths.isSameOrInside("/storage/emulated/0/Games2", "/storage/emulated/0/Games"))
        assertFalse(FilePaths.isSameOrInside("/storage/emulated/0", "/storage/emulated/0/Games"))
        assertTrue(FilePaths.isSameOrInside("/conn1/Backups/GBA", "/conn1/Backups"))
        assertFalse(FilePaths.isSameOrInside("/conn2/Backups", "/conn1/Backups"))

        val tree = "content://com.android.externalstorage.documents/tree/primary%3AGames"
        val games = FilePaths.nestingKey("$tree/document/primary%3AGames")
        val gba = FilePaths.nestingKey("$tree/document/primary%3AGames%2FGBA")
        val otherTreeGba = FilePaths.nestingKey("content://com.android.externalstorage.documents/tree/primary%3AGames%2FGBA/document/primary%3AGames%2FGBA")
        assertTrue(FilePaths.isSameOrInside(gba, games))
        assertTrue(FilePaths.isSameOrInside(otherTreeGba, games))
        assertFalse(FilePaths.isSameOrInside(games, gba))
    }
}
