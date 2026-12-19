package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.MoveCleanup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Review item 03: a move removes only what it copied, unchanged, and folders only once empty. */
class MoveCleanupTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A pretend server: path -> (size, modified); folders are any path that is a prefix of another. */
    private class FakeStore(val files: MutableMap<String, Pair<Long, Long>>, val dirs: MutableSet<String>) {
        val failDelete = mutableSetOf<String>()
        val ops = MoveCleanup.Ops(
            stat = { p -> files[p]?.let { (s, m) -> FileEntry(StorageType.REMOTE, p, p.substringAfterLast('/'), false, s, m) } },
            deleteFile = { p -> if (p in failDelete) error("refused") else files.remove(p) },
            isEmptyDir = { d -> files.keys.none { it.startsWith("$d/") } && dirs.none { it.startsWith("$d/") } },
            deleteEmptyDir = { d -> dirs.remove(d) },
        )
    }

    @Test fun removesCopiedFilesAndEmptyFoldersDeepestFirst() = runBlocking {
        val store = FakeStore(mutableMapOf("/s/a.sav" to (10L to 1L), "/s/sub/b.sav" to (20L to 2L)), mutableSetOf("/s", "/s/sub"))
        val m = MoveCleanup.Manifest().apply {
            dir("/s"); dir("/s/sub")
            copied("/s/a.sav", 10, 1); copied("/s/sub/b.sav", 20, 2)
        }
        val r = MoveCleanup.run(m, store.ops)
        assertEquals(MoveCleanup.Result(removed = 2, kept = 0, folderKept = false), r)
        assertTrue(store.files.isEmpty())
        assertTrue(store.dirs.isEmpty())
    }

    @Test fun aSaveThatChangedOrAppearedDuringTheMoveStaysWithItsFolders() = runBlocking {
        val store = FakeStore(
            mutableMapOf("/s/a.sav" to (10L to 1L), "/s/sub/b.sav" to (99L to 5L), "/s/new.state" to (7L to 9L)),
            mutableSetOf("/s", "/s/sub"),
        )
        val m = MoveCleanup.Manifest().apply {
            dir("/s"); dir("/s/sub")
            copied("/s/a.sav", 10, 1); copied("/s/sub/b.sav", 20, 2) // b changed after it was scanned
        }
        val r = MoveCleanup.run(m, store.ops)
        assertEquals(1, r.removed)
        assertEquals(1, r.kept)
        assertTrue(r.folderKept)
        assertEquals(setOf("/s/sub/b.sav", "/s/new.state"), store.files.keys)
        assertEquals(setOf("/s", "/s/sub"), store.dirs)
        assertEquals(1, r.leftBehind)
    }

    @Test fun onlyANewFileStillCountsAsSomethingLeftBehind() = runBlocking {
        val store = FakeStore(mutableMapOf("/s/a" to (1L to 1L), "/s/late" to (1L to 1L)), mutableSetOf("/s"))
        val m = MoveCleanup.Manifest().apply { dir("/s"); copied("/s/a", 1, 1) }
        val r = MoveCleanup.run(m, store.ops)
        assertEquals(0, r.kept)
        assertEquals(1, r.leftBehind)
        assertTrue("/s/late" in store.files)
    }

    @Test fun aFileThatCouldNotBeDeletedIsCountedNotLost() = runBlocking {
        val store = FakeStore(mutableMapOf("/s/a" to (1L to 1L)), mutableSetOf("/s"))
        store.failDelete += "/s/a"
        val r = MoveCleanup.run(MoveCleanup.Manifest().apply { dir("/s"); copied("/s/a", 1, 1) }, store.ops)
        assertEquals(1, r.kept)
        assertTrue(r.folderKept)
    }

    @Test fun sizeAndDateDecideUnchangedAndAnUnknownDateFallsBackToSize() {
        val was = MoveCleanup.Copied("/a", 10, 100)
        fun now(size: Long, mod: Long) = FileEntry(StorageType.LOCAL, "/a", "a", false, size, mod)
        assertTrue(MoveCleanup.unchanged(was, now(10, 100)))
        assertFalse(MoveCleanup.unchanged(was, now(11, 100)))
        assertFalse(MoveCleanup.unchanged(was, now(10, 101)))
        assertTrue(MoveCleanup.unchanged(was, now(10, 0)))
        assertFalse(MoveCleanup.unchanged(was, null))
        assertEquals(listOf("/s/a/b", "/s/a", "/s"), MoveCleanup.deepestFirst(listOf("/s", "/s/a", "/s/a/b")))
    }

    @Test fun phoneStorageCleanupKeepsChangedAndNewFiles() {
        val src = tmp.newFolder("Saves")
        val sub = File(src, "GBA").apply { mkdir() }
        val a = File(src, "a.sav").apply { writeText("aaaa") }
        val b = File(sub, "b.sav").apply { writeText("bbbb") }
        val m = MoveCleanup.Manifest().apply {
            dir(src.absolutePath); dir(sub.absolutePath)
            copied(a.absolutePath, a.length(), a.lastModified())
            copied(b.absolutePath, b.length(), b.lastModified())
        }
        b.appendText(" saved again") // the emulator wrote to it during the move
        File(sub, "c.state").writeText("new")
        val kept = LocalStorage.removeMovedOriginals(m)
        assertEquals(1, kept)
        assertFalse(a.exists())
        assertTrue(b.exists() && File(sub, "c.state").exists())

        // Everything unchanged: the whole source tree goes
        val src2 = tmp.newFolder("Saves2")
        val inner = File(src2, "x").apply { mkdir() }
        val f = File(inner, "f").apply { writeText("f") }
        val m2 = MoveCleanup.Manifest().apply { dir(src2.absolutePath); dir(inner.absolutePath); copied(f.absolutePath, f.length(), f.lastModified()) }
        assertEquals(0, LocalStorage.removeMovedOriginals(m2))
        assertFalse(src2.exists())
    }
}
