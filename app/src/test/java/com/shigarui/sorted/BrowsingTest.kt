package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.BrowserSort
import com.shigarui.sorted.storage.FolderSorts
import com.shigarui.sorted.storage.StartFolders
import com.shigarui.sorted.storage.StorageVolumes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.0: USB drives / SD cards, start folders, per-folder sort. */
class BrowsingTest {
    private val phone = "/storage/emulated/0"
    private val usb = "/storage/1A2B-3C4D"

    @Test
    fun upStopsAtTheTopOfEachDrive() {
        assertEquals(usb, StorageVolumes.rootFor("$usb/Movies/Shows", phone, listOf(usb)))
        assertEquals(usb, StorageVolumes.rootFor(usb, phone, listOf(usb)))
        assertEquals(phone, StorageVolumes.rootFor("$phone/Download", phone, listOf(usb)))
        // a drive whose name starts like another drive's is not inside it
        assertEquals(phone, StorageVolumes.rootFor("/storage/1A2B-3C4DX/a", phone, listOf(usb)))
    }

    @Test
    fun paneLeavesADriveThatWasPulledOut() {
        assertTrue(StorageVolumes.isOnMissingDrive("$usb/Movies", phone, emptyList()))
        assertFalse(StorageVolumes.isOnMissingDrive("$usb/Movies", phone, listOf(usb)))
        assertFalse(StorageVolumes.isOnMissingDrive("$phone/Download", phone, emptyList()))
        assertFalse(StorageVolumes.isOnMissingDrive("/storage/emulated/0", phone, emptyList()))
        assertFalse(StorageVolumes.isOnMissingDrive("/data/local/tmp", phone, emptyList()))
    }

    @Test
    fun startFoldersRoundTrip() {
        val raw = StartFolders.format(StorageType.LOCAL, "$phone/Download")
        assertEquals(StorageType.LOCAL to "$phone/Download", StartFolders.parse(raw))
        assertEquals(StorageType.REMOTE to "/conn1/home", StartFolders.parse(StartFolders.format(StorageType.REMOTE, "/conn1/home")))
        assertNull(StartFolders.parse(""))
        assertNull(StartFolders.parse("LOCAL\t"))
        assertNull(StartFolders.parse("NOPE\t/x"))
    }

    @Test
    fun folderSortsStickPerFolderAndCanBeReset() {
        var map: Map<String, Int> = emptyMap()
        map = FolderSorts.with(map, "LOCAL:$phone/DCIM", BrowserSort.NEWEST.index)
        map = FolderSorts.with(map, "LOCAL:$phone/Download", BrowserSort.LARGEST.index)
        map = FolderSorts.with(map, "NAS_WEBDAV:/Music", BrowserSort.NAME_ASC.index)
        val back = FolderSorts.parse(FolderSorts.format(map))
        assertEquals(BrowserSort.NEWEST.index, back["LOCAL:$phone/DCIM"])
        assertEquals(BrowserSort.LARGEST.index, back["LOCAL:$phone/Download"])
        assertEquals(BrowserSort.NAME_ASC.index, back["NAS_WEBDAV:/Music"])
        assertNull(back["LOCAL:$phone/Other"])
        val cleared = FolderSorts.with(back, "LOCAL:$phone/DCIM", null)
        assertNull(cleared["LOCAL:$phone/DCIM"])
        assertEquals(2, cleared.size)
    }

    @Test
    fun folderSortsKeepTheNewestFiveHundred() {
        var map: Map<String, Int> = emptyMap()
        for (i in 0 until FolderSorts.MAX_FOLDERS + 20) map = FolderSorts.with(map, "LOCAL:/f$i", 2)
        assertEquals(FolderSorts.MAX_FOLDERS, map.size)
        assertNull(map["LOCAL:/f0"])
        assertEquals(2, map["LOCAL:/f${FolderSorts.MAX_FOLDERS + 19}"])
    }
}
