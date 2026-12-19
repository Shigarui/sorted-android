package com.shigarui.sorted

import android.database.Cursor
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.LocalStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class SafListingTest {
    // Use an interface stub because Android's MatrixCursor is unavailable in local JVM tests.
    private fun listing(): Cursor {
        val columns = listOf("_display_name", "document_id", "_size", "mime_type", "last_modified")
        val rows = listOf(
            listOf("Folder", "a", 99L, "vnd.android.document/directory", null),
            listOf("file.txt", "b", 42L, "text/plain", 123L),
            listOf("cloud.txt", "c", null, "text/plain", null),
            listOf(null, "d", 12L, "text/plain", null),
        )
        var row = -1
        return Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, method, args ->
            when (method.name) {
                "getColumnIndex", "getColumnIndexOrThrow" -> columns.indexOf(args[0])
                "moveToNext" -> ++row < rows.size
                "getString", "getLong" -> rows[row][args[0] as Int]
                "isNull" -> rows[row][args[0] as Int] == null
                else -> error("Unexpected cursor call: ${method.name}")
            }
        } as Cursor
    }

    @Test fun readsReorderedMetadataAndOpaqueIdsInOnePass() {
        val entries = LocalStorage.readSafChildren(listing(), null) { "content://tree/document/$it" }
        assertEquals(3, entries.size)
        assertTrue(entries.first().isDir)
        assertEquals(listOf(0L, 42L, 0L), entries.map { it.size })
        assertEquals(listOf(0L, 123L, 0L), entries.map { it.modifiedMs })
        assertEquals(StorageType.SAF, entries[1].storage)
        assertEquals("content://tree/document/b", entries[1].path)
        assertEquals(entries[1].path, entries[1].uriString)
        assertEquals("text/plain", entries[1].mimeType)
    }

    @Test fun localOverrideKeepsLocalPaths() {
        val entries = LocalStorage.readSafChildren(listing(), "/folder") { error("No URI needed") }
        assertEquals(StorageType.LOCAL, entries[1].storage)
        assertEquals("/folder/file.txt", entries[1].path)
        assertNull(entries[1].uriString)
    }
}
