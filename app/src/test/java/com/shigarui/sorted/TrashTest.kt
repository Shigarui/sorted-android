package com.shigarui.sorted

import com.shigarui.sorted.storage.DeleteMode
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.Trash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TrashTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun bypassSkipsTrashForThisSelectionOnly() {
        val root = tmp.newFolder("phone")
        val trash = Trash(root.invariantSeparatorsPath)
        val folder = File(root, "folder").apply { mkdir() }
        File(folder, "nested").writeText("temporary")
        val file = File(root, "file").apply { writeText("temporary") }
        for (item in listOf(file, folder)) {
            assertTrue(trash.canTrash(item.invariantSeparatorsPath))
            val mode = DeleteMode.confirmed(eligible = true, bypass = true)
            val destination = mode.destination { error("Bypass must skip the trash lookup") }
            destination?.moveToTrash(item.path) ?: LocalStorage.deleteLocal(item.path)
            assertFalse(item.exists())
        }
        assertTrue(trash.list().isEmpty())
        file.writeText("next")
        val normal = DeleteMode.confirmed(trash.canTrash(file.invariantSeparatorsPath), bypass = false)
        normal.destination { trash }!!.moveToTrash(file.path)
        assertEquals("next", File(trash.restore(trash.list().single())).readText())
    }

    @Test fun trashPromiseNeverFallsBackToPermanentDelete() {
        val mode = DeleteMode.confirmed(eligible = true, bypass = false)
        val failure = runCatching { mode.destination { null } }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertEquals(DeleteMode.BYPASS_TRASH, DeleteMode.confirmed(eligible = false, bypass = false))
        assertEquals(DeleteMode.BYPASS_TRASH, DeleteMode.confirmed(eligible = false, bypass = true))
        val trash = Trash(tmp.newFolder("drive").path)
        assertEquals(trash, DeleteMode.DEFAULT.destination { trash })
        assertEquals(null, DeleteMode.DEFAULT.destination { null })
    }

    @Test fun moveListRestore() {
        val root = tmp.newFolder("emulated0")
        val trash = Trash(root.absolutePath)
        val f = File(root, "Download/report.pdf").apply { parentFile!!.mkdirs(); writeText("hello") }

        val at = trash.moveToTrash(f.absolutePath)
        assertFalse(f.exists())
        assertTrue(File(at).exists())
        assertTrue(File(trash.dir, ".nomedia").exists())
        val item = trash.list().single()
        assertEquals("report.pdf", item.name)
        assertEquals(f.absolutePath, item.originalPath)
        assertEquals(5L, item.size)
        assertEquals(item.id, trash.findByTrashPath(at)!!.id)

        // Something new took its place: restored copy gets a (restored) name
        f.writeText("new")
        val back = trash.restore(item)
        assertEquals(File(root, "Download/report (restored).pdf").absolutePath, back)
        assertEquals("hello", File(back).readText())
        assertTrue(trash.list().isEmpty())
    }

    @Test fun foldersRecreatedParentsAndScope() {
        val root = tmp.newFolder("emulated0")
        val trash = Trash(root.absolutePath)
        val dir = File(root, "A/B").apply { mkdirs() }
        File(dir, "x.txt").writeText("1")
        trash.moveToTrash(dir.absolutePath)
        File(root, "A").deleteRecursively()
        val restored = trash.restore(trash.list().single())
        assertTrue(File(restored, "x.txt").exists())

        // canTrash works on Android-style "/" paths
        val r = root.absolutePath
        assertFalse(trash.canTrash("$r/Android/data/com.x/f"))
        assertFalse(trash.canTrash("$r/${Trash.DIR_NAME}/1/f"))
        assertFalse(trash.canTrash("/storage/1234-ABCD/f"))
        assertTrue(trash.canTrash("$r/Music/a.mp3"))
    }

    @Test fun purgeAndEmpty() {
        val root = tmp.newFolder("emulated0")
        val trash = Trash(root.absolutePath)
        val day = 86_400_000L
        val now = 100 * day
        val old = File(root, "old.txt").apply { writeText("o") }
        val fresh = File(root, "fresh.txt").apply { writeText("f") }
        trash.moveToTrash(old.absolutePath, nowMs = now - 31 * day)
        trash.moveToTrash(fresh.absolutePath, nowMs = now - day)
        assertEquals(1, trash.purgeExpired(now))
        assertNotNull(trash.list().singleOrNull { it.name == "fresh.txt" })
        assertEquals(1, trash.empty())
        assertTrue(trash.list().isEmpty())
    }
}
