package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.CloudQuota
import com.shigarui.sorted.storage.DriveSpace
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FileUsage
import com.shigarui.sorted.storage.RecursiveWalk
import com.shigarui.sorted.storage.StorageQuota
import com.shigarui.sorted.storage.StorageUsage
import com.shigarui.sorted.storage.Trash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class StorageUsageTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `live files and trashed trees are disjoint and refresh sees changes`() = runBlocking {
        val root = tmp.root
        fun file(path: String, bytes: Int) = root.resolve(path).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(bytes))
        }
        val picture = file("DCIM/photo.JPG", 20)
        file("music/song.mp3", 30)
        file("music/demos/song.wav", 10)
        file("Android/data/app/cache.bin", 80)
        file("Android/obb/app/data.obb", 70)
        file("Android/media/report.pdf", 15)
        file(".hidden/unknown", 4)
        file(".trashed-1734567890-deleted.mp4", 5)
        val trash = Trash(root.absolutePath)
        trash.moveToTrash(root.resolve("music").absolutePath)
        val before = StorageUsage.local(root.toPath())
        assertEquals(mapOf(FileKind.IMAGE to 20L, FileKind.DOC to 15L, FileKind.OTHER to 4L), before.categories)
        assertEquals(45L, before.trash)
        assertEquals(84L, before.bytes)
        assertFalse(before.partial)
        trash.moveToTrash(picture.absolutePath)
        val after = StorageUsage.local(root.toPath())
        assertNull(after.categories[FileKind.IMAGE])
        assertEquals(65L, after.trash)
        assertEquals(before.bytes, after.bytes)
    }

    @Test fun `combined capacity and file sizes include every mounted drive`() {
        val tb = 1L shl 40
        assertEquals(StorageQuota(4 * tb, 7 * tb), StorageQuota.mounted(
            listOf(DriveSpace(tb, 3 * tb), DriveSpace(2 * tb, 4 * tb))))
        assertNull(StorageQuota.mounted(emptyList()))
        val combined = FileUsage.combine(listOf(
            FileUsage(mapOf(FileKind.APK to 10L), 1, false),
            FileUsage(mapOf(FileKind.APK to 20L, FileKind.ARCHIVE to tb), 2, true),
        ))
        assertEquals(30L, combined.categories[FileKind.APK])
        assertEquals(3L, combined.trash)
        assertEquals(tb + 33, combined.bytes)
        assertTrue(combined.partial)
    }

    @Test fun `unknown and out of range available space are never reported as a full disk`() {
        assertNull(StorageQuota.fromAvailable(5, -1))
        assertNull(StorageQuota.fromAvailable(-1, 5))
        assertNull(StorageQuota.fromAvailable(1, Long.MAX_VALUE))
        assertEquals(StorageQuota(4, 4), StorageQuota.fromAvailable(4, 0))
        assertEquals(StorageQuota(4, 7), StorageQuota.fromAvailable(4, 3))
    }

    @Test fun `cloud quotas handle missing limits trash and shared allocations`() {
        assertEquals(StorageQuota(123, null, 12), CloudQuota.google(JSONObject("""{"usage":"123","usageInDriveTrash":"12"}""")))
        assertEquals(StorageQuota(4, 9, 1), CloudQuota.oneDrive(JSONObject("""{"used":4,"total":9,"deleted":1}""")))
        assertEquals(StorageQuota(3, 9), CloudQuota.dropbox(JSONObject("""{"used":3,"allocation":{".tag":"individual","allocated":9}}""")))
        assertEquals(StorageQuota(8, 10), CloudQuota.dropbox(JSONObject("""{"used":3,"allocation":{".tag":"team","used":8,"allocated":10}}""")))
        assertNull(CloudQuota.google(JSONObject()))
    }

    private fun dir(name: String) = FileEntry(StorageType.REMOTE, "/$name", name, true)

    @Test fun `folder scans count visible files and flag denied subfolders`() = runBlocking {
        val result = StorageUsage.folder("/") { path ->
            when (path) {
                "/" -> listOf(dir("good"), dir("denied"))
                "/good" -> listOf(FileEntry(StorageType.REMOTE, "/good/a.zip", "a.zip", false, 500))
                else -> throw IOException()
            }
        }
        assertEquals(500L, result.categories[FileKind.ARCHIVE])
        assertTrue(result.partial)
    }

    @Test fun `scan limits are reported and cancellation escapes`() = runBlocking {
        assertFalse(RecursiveWalk.visitFiles("/", maxFolders = 1, listOne = { listOf(dir("next")) }) {})
        assertFalse(RecursiveWalk.visitFiles("/", maxDepth = 0, listOne = { listOf(dir("next")) }) {})
        var calls = 0
        val failure = runCatching {
            StorageUsage.folder("/") {
                if (++calls == 1) listOf(dir("a"), dir("b")) else throw CancellationException()
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(2, calls)
    }
}
