package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.CategoryFiles
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FileUsage
import com.shigarui.sorted.storage.StorageUsage
import com.shigarui.sorted.storage.Trash
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class CategoryFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(path: String, bytes: Int) = File(tmp.root, path).apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(bytes))
    }

    private fun entry(name: String, size: Long, modified: Long = 1) =
        FileEntry(StorageType.REMOTE, "/1/$name", name, false, size, modified)

    private fun collect(limit: Int, entries: List<FileEntry>) =
        CategoryFiles.Collector(limit).apply { entries.forEach { e -> add(e.size) { e } } }.result()

    @Test fun `each list holds exactly the files its category total counts`() = runBlocking {
        file("DCIM/a.mp4", 50)
        file("Movies/.hidden/b.MKV", 30)
        file("Movies/notes.txt", 7)
        file("Android/data/app/cache.mp4", 900)
        file("Android/media/app/c.mp4", 5)
        file(".trashed-1734567890-gone.mp4", 400)
        val deleted = file("old.mp4", 200)
        Trash(tmp.root.absolutePath).moveToTrash(deleted.absolutePath)

        val root = tmp.root.toPath()
        val totals = StorageUsage.local(root).categories
        assertEquals(setOf(FileKind.VIDEO, FileKind.DOC), totals.keys)
        for ((kind, bytes) in totals) {
            val list = CategoryFiles.local(listOf(root), kind)
            assertEquals(bytes, list.bytes)
            assertEquals(bytes, list.files.sumOf { it.size })
            assertTrue(list.files.all { it.kind == kind })
        }
        assertEquals(setOf("a.mp4", "b.MKV", "c.mp4"), CategoryFiles.local(listOf(root), FileKind.VIDEO).files.map { it.name }.toSet())
    }

    @Test fun `several drives are listed together and a missing one is flagged`() = runBlocking {
        file("phone/a.zip", 10)
        file("card/b.zip", 20)
        val roots = listOf("phone", "card").map { File(tmp.root, it).toPath() }
        assertEquals(30L, CategoryFiles.local(roots, FileKind.ARCHIVE).bytes)
        val gone = File(tmp.root, "pulled").toPath()
        val rest = CategoryFiles.local(roots + gone, FileKind.ARCHIVE)
        assertEquals(2, rest.count)
        assertTrue(rest.partial)
        assertTrue(runCatching { CategoryFiles.local(listOf(gone), FileKind.ARCHIVE) }.exceptionOrNull() is IOException)
    }

    @Test fun `a full list keeps the largest files but counts them all`() {
        val all = collect(2, listOf(entry("a", 5), entry("b", 50), entry("c", 1), entry("d", 20)))
        assertEquals(setOf("b", "d"), all.files.map { it.name }.toSet())
        assertEquals(4, all.count)
        assertEquals(76L, all.bytes)
        assertTrue(all.capped)
        assertFalse(collect(4, all.files).capped)
    }

    @Test fun `deleted files leave the list and the totals`() {
        val list = collect(2, listOf(entry("a", 5), entry("b", 50), entry("d", 20))).without(setOf("/1/b", "/1/unknown"))
        assertEquals(listOf("d"), list.files.map { it.name })
        assertEquals(2, list.count)
        assertEquals(25L, list.bytes)

        val usage = FileUsage(mapOf(FileKind.VIDEO to 75L, FileKind.DOC to 3L), 0, false)
        assertEquals(28L, usage.without(FileKind.VIDEO, 50).bytes)
        assertEquals(mapOf(FileKind.DOC to 3L), usage.without(FileKind.VIDEO, 75).categories)
    }

    @Test fun `files without a date are never offered as the oldest`() {
        val files = listOf(entry("undated", 1, 0), entry("new", 2, 900), entry("old", 3, 100))
        fun names(order: CategoryFiles.Order) = files.sortedWith(order.comparator).map { it.name }
        assertEquals(listOf("old", "new", "undated"), names(CategoryFiles.Order.OLDEST))
        assertEquals(listOf("new", "old", "undated"), names(CategoryFiles.Order.NEWEST))
        assertEquals(listOf("old", "new", "undated"), names(CategoryFiles.Order.LARGEST))
        assertEquals(listOf("new", "old", "undated"), names(CategoryFiles.Order.NAME))
    }

    @Test fun `a file that changed or went away since the scan is left alone`() = runBlocking {
        val f = file("a.pdf", 10)
        val listed = CategoryFiles.local(listOf(tmp.root.toPath()), FileKind.DOC).files.single()
        assertNull(CategoryFiles.changed(listed))
        f.setLastModified(listed.modifiedMs + 60_000)
        assertNotNull(CategoryFiles.changed(listed))
        f.writeBytes(ByteArray(11))
        f.setLastModified(listed.modifiedMs)
        assertNotNull(CategoryFiles.changed(listed))
        f.delete()
        assertNotNull(CategoryFiles.changed(listed))
        f.mkdirs()
        assertNotNull(CategoryFiles.changed(listed))
    }

    @Test fun `network scans hand over every counted file`() = runBlocking {
        val seen = mutableListOf<Pair<String, FileKind>>()
        val usage = StorageUsage.folder("/", { f, kind -> seen += f.name to kind }) {
            listOf(entry("a.zip", 500), entry("b.jpg", 20), entry("unknown.zip", -1))
        }
        assertEquals(listOf("a.zip" to FileKind.ARCHIVE, "b.jpg" to FileKind.IMAGE), seen)
        assertEquals(520L, usage.bytes)
        assertTrue(usage.partial)
    }
}
