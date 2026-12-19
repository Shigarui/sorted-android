package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.DriveSpace
import com.shigarui.sorted.storage.DriveTrashWarning
import com.shigarui.sorted.storage.ExternalVolume
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileIndex
import com.shigarui.sorted.storage.Trash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole-phone search over phone storage plus SD cards / USB drives, and free space on the drive pill. */
class DriveSearchTest {
    private val phone = "/storage/emulated/0"
    private val sd = "/storage/811E-1821"
    private val roots = listOf(phone, sd)

    @Test fun `stale and missing indexes rebuild instead of also syncing drives`() {
        val now = 10 * FileIndex.STALE_MS
        assertTrue(FileIndex.needsRebuild(0, now))
        assertTrue(FileIndex.needsRebuild(now - FileIndex.STALE_MS - 1, now))
        assertFalse(FileIndex.needsRebuild(now - FileIndex.STALE_MS, now))
        assertFalse(FileIndex.needsRebuild(now, now))
    }

    private fun entry(path: String, dir: Boolean = false) =
        FileEntry(StorageType.LOCAL, path, path.substringAfterLast('/'), dir)

    // Count collection walks instead of testing wall-clock time on a particular machine.
    private class CountingIndex : HashMap<String, FileEntry>() {
        var scans = 0
        override val keys get() = super.keys.also { scans++ }
        override val values get() = super.values.also { scans++ }
        override val entries get() = super.entries.also { scans++ }
    }

    @Test fun `bulk file removal scans once and replaces changed metadata`() {
        val index = CountingIndex()
        val dir = "$sd/ROMs"
        repeat(2_000) { i -> entry("$dir/$i.zip").let { index[it.path] = it } }
        val changed = entry("$dir/1.zip").copy(size = 123L)
        val added = entry("$dir/new.zip")
        val fresh = listOf(changed, added).associateBy { it.path }
        FileIndex.reconcileEntries(index, "$dir/", fresh)
        assertEquals(1, index.scans)
        assertEquals(fresh, index)
    }

    @Test fun `one extra pass drops removed subtrees and folders replaced by files only`() {
        val index = CountingIndex()
        val dir = "$sd/ROMs"
        val kept = listOf(entry(dir, true), entry("$dir/psx2", true), entry("$dir/psx2/sub/disc"),
            entry("$sd/ROMs-old/psx/disc"), entry("$phone/ROMs/psx/disc"))
        kept.associateByTo(index) { it.path }
        for (name in listOf("psx", "nes", "snes")) {
            val path = "$dir/$name"
            index[path] = entry(path, true)
            index["$path/sub/disc"] = entry("$path/sub/disc")
        }
        val file = entry("$dir/nes")
        FileIndex.reconcileEntries(index, dir, listOf(file, entry("$dir/psx2", true)).associateBy { it.path })
        assertEquals(2, index.scans)
        assertEquals((kept + file).associateBy { it.path }, index)
    }

    @Test fun `touch removes known files directly but prunes folders even without a parent record`() {
        val index = CountingIndex()
        val dir = "$phone/Download"
        val file = entry("$dir/file")
        val sibling = entry("$dir/other/file")
        listOf(file, sibling, entry("$dir/a", true), entry("$dir/a/file"), entry("$dir/b/file"))
            .associateByTo(index) { it.path }
        FileIndex.removeTree(index, file.path)
        assertEquals(0, index.scans)
        FileIndex.removeTree(index, "$dir/a")
        FileIndex.removeTree(index, "$dir/b")
        assertEquals(mapOf(sibling.path to sibling), index)
    }

    @Test fun `a path belongs to the phone or to the drive it is on`() {
        assertEquals(phone, FileIndex.rootOf("$phone/Download/a.zip", roots))
        assertEquals(sd, FileIndex.rootOf("$sd/ROMs/snes/a.sfc", roots))
        assertEquals(sd, FileIndex.rootOf("$sd/", roots))
        assertNull(FileIndex.rootOf("/storage/811E-1821X/a", roots)) // look-alike name
        assertNull(FileIndex.rootOf("/storage/FFFF-0000/a", roots))  // a drive that isn't plugged in
    }

    @Test fun `app data and the trash are skipped on every drive`() {
        assertTrue(FileIndex.excluded("$sd/Android/data/com.x/f", sd))
        assertTrue(FileIndex.excluded("$sd/Android/obb", sd))
        assertTrue(FileIndex.excluded("$sd/${Trash.DIR_NAME}/12/game.sfc", sd))
        assertTrue(FileIndex.excluded("$phone/${Trash.DIR_NAME.lowercase()}/1", phone))
        assertFalse(FileIndex.excluded("$sd/ROMs/snes/a.sfc", sd))
        // a folder named Android deeper down is an ordinary folder
        assertFalse(FileIndex.excluded("$sd/ROMs/Android/data/a.apk", sd))
    }

    @Test fun `free space text and the low-space warning`() {
        val gb = 1024L * 1024 * 1024
        val roomy = DriveSpace(free = 12 * gb, total = 64 * gb)
        assertEquals("12.0 GB free", roomy.freeText)
        assertEquals("12.0 GB free of 64.0 GB", roomy.longText)
        assertFalse(roomy.isLow)
        assertTrue(DriveSpace(free = 300L * 1024 * 1024, total = 64 * gb).isLow)  // under 512 MB
        assertTrue(DriveSpace(free = 3 * gb, total = 128 * gb).isLow)             // under 5%
        assertFalse(DriveSpace(free = 8 * gb, total = 128 * gb).isLow)
    }

    @Test fun `low-space drive trash warnings fire only for low-space external drives`() {
        val mb = 1024L * 1024
        val gb = 1024L * mb
        val volLow = ExternalVolume(sd, "SD card", readOnly = false)
        val volRoomy = ExternalVolume("/storage/9999-AAAA", "USB stick", readOnly = false)
        val vols = listOf(volLow, volRoomy)
        val spaces = mapOf(
            volLow.path to DriveSpace(free = 300 * mb, total = 64 * gb),
            volRoomy.path to DriveSpace(free = 20 * gb, total = 64 * gb),
        )

        // Low-space SD card + trashable -> warns
        val warn = DriveTrashWarning.checkBeforeTrash(listOf("$sd/ROMs/a.sfc"), vols, spaces::get) { true }
        assertNotNull(warn)
        assertEquals("SD card", warn!!.volume.label)
        assertTrue(warn.beforeDeleteMessage().contains("SD card"))
        assertTrue(warn.beforeDeleteMessage().contains("300 MB free"))

        // Trash disabled -> no warning
        assertNull(DriveTrashWarning.checkBeforeTrash(listOf("$sd/ROMs/a.sfc"), vols, spaces::get) { false })

        // Roomy drive -> no warning
        assertNull(DriveTrashWarning.checkBeforeTrash(listOf("${volRoomy.path}/a.sfc"), vols, spaces::get) { true })

        // Phone storage -> no drive-trash warning
        assertNull(DriveTrashWarning.checkBeforeTrash(listOf("$phone/Download/a.sfc"), vols, spaces::get) { true })

        // Trash dialog warning sums trashed bytes per low-space drive
        val items = listOf(
            Trash.Item("1", "a.sfc", "$sd/ROMs/a.sfc", 100L, false, 100 * mb, "$sd/.SortedTrash/1/a.sfc"),
            Trash.Item("2", "b.sfc", "$sd/ROMs/b.sfc", 200L, false, 50 * mb, "$sd/.SortedTrash/2/b.sfc"),
            Trash.Item("3", "c.sfc", "${volRoomy.path}/c.sfc", 300L, false, 80 * mb, "${volRoomy.path}/.SortedTrash/3/c.sfc"),
        )
        val inTrash = DriveTrashWarning.checkInTrash(items, vols, spaces::get)
        assertEquals(1, inTrash.size)
        assertEquals(150 * mb, inTrash.single().trashBytes)
        assertTrue(inTrash.single().inTrashMessage().contains("150 MB"))
    }
}
