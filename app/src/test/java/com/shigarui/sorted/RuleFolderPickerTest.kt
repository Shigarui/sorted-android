package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.ui.RuleFolder
import com.shigarui.sorted.ui.folderTrail
import org.junit.Assert.*
import org.junit.Test

class RuleFolderPickerTest {
    private val phone = RuleFolder(StorageType.LOCAL, "/storage/emulated/0", "Phone")
    private val drive = RuleFolder(StorageType.REMOTE, "/drive", "Drive")
    private val nas = RuleFolder(StorageType.NAS_WEBDAV, "/", "NAS")
    private val roots = listOf(phone, drive, nas)

    @Test fun localTrailStopsAtVolume() {
        assertEquals(listOf(phone.path, phone.path + "/My Games", phone.path + "/My Games/PS1"),
            folderTrail(phone.type, phone.path + "/My Games/PS1/", roots).map { it.path })
    }

    @Test fun unknownRootsAndTraversalOpenLocations() {
        for (path in listOf("", "/", "/drive2", "/drive/../elsewhere", "/missing"))
            assertTrue(folderTrail(drive.type, path, roots).isEmpty())
        assertTrue(folderTrail(phone.type, phone.path + "1", roots).isEmpty())
    }

    @Test fun connectionAndNasRootsStaySeparate() {
        assertEquals(listOf(drive), folderTrail(drive.type, "/drive", roots))
        assertEquals(listOf("/", "/drive", "/drive/Roms"),
            folderTrail(nas.type, "/drive/Roms", roots).map { it.path })
    }

    @Test fun documentIdsStayOpaque() {
        val uri = "content://docs/tree/a%3Ab/document/a%3Ab%2Fc"
        assertEquals(uri, folderTrail(StorageType.SAF, uri, roots).single().path)
        assertTrue(folderTrail(StorageType.SAF, phone.path, roots).isEmpty())
    }
}
