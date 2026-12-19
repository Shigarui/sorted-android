package com.shigarui.sorted

import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.PartialWrite
import com.shigarui.sorted.storage.StreamCheck
import com.shigarui.sorted.storage.TargetLocks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Review items 06 (stream length) and 07 (temporary files owned by one operation). */
class StreamCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun drain(s: java.io.InputStream) = ByteArrayOutputStream().also { s.use { i -> i.copyTo(it) } }.size()

    @Test fun exactLengthPassesShortAndLongFail() {
        assertEquals(5, drain(StreamCheck.checked("hello".byteInputStream(), 5, "a")))
        try { drain(StreamCheck.checked("hel".byteInputStream(), 5, "a")); fail() } catch (e: IOException) { assertTrue(e.message!!.contains("ended early (3 of 5")) }
        try { drain(StreamCheck.checked("hello!".byteInputStream(), 5, "a")); fail() } catch (e: IOException) { assertTrue(e.message!!.contains("changed")) }
        // Unknown size (0 or less) isn't checked: servers use 0 for "don't know"
        assertEquals(3, drain(StreamCheck.checked("abc".byteInputStream(), 0, "a")))
        assertEquals(3, drain(StreamCheck.checked("abc".byteInputStream(), -1, "a")))
        assertEquals(0, drain(StreamCheck.checked("".byteInputStream(), 0, "a")))
    }

    @Test fun sizesOver4GiBDontOverflow() {
        val big = 5L * 1024 * 1024 * 1024
        val s = com.shigarui.sorted.storage.LengthCheckedInputStream("x".byteInputStream(), big, "big")
        s.read()
        try { s.read(); fail() } catch (e: IOException) { assertTrue(e.message!!.contains("1 of $big")) }
    }

    @Test fun serverSizeMustMatchWhenItReportsOne() {
        fun e(size: Long) = FileEntry(StorageType.NAS_WEBDAV, "/a", "a", false, size)
        StreamCheck.confirmSize("a", 10, e(10))
        StreamCheck.confirmSize("a", 10, e(0)) // server doesn't report sizes
        StreamCheck.confirmSize("a", 10, null) // not listed yet
        try { StreamCheck.confirmSize("a", 10, e(7)); fail() } catch (x: IOException) { assertTrue(x.message!!.contains("original was kept")) }
    }

    @Test fun aShortDownloadNeverReplacesTheOldFile() = runBlocking {
        val dst = File(tmp.root, "save.srm").apply { writeText("OLD SAVE") }
        try {
            LocalStorage.replaceOnSuccess(dst) { part ->
                part.outputStream().use { out -> LocalStorage.copyStreamWithProgress(StreamCheck.checked("NEW".byteInputStream(), 8, "save.srm"), out) {} }
            }
            fail()
        } catch (_: IOException) {}
        assertEquals("OLD SAVE", dst.readText())
        assertEquals(listOf("save.srm"), tmp.root.list()!!.toList()) // no temporary file left
    }

    @Test fun twoWritesToOneTargetUseTheirOwnTemporaryFilesOneAtATime() = runBlocking {
        val files = ConcurrentHashMap<String, String>()
        val parts = ConcurrentHashMap.newKeySet<String>()
        var inside = 0
        var maxInside = 0
        val ops = PartialWrite.Ops(
            rename = { f, t -> files[t] = files.remove(f)!! },
            isDirOrNull = { if (files.containsKey(it)) false else null },
            remove = { files.remove(it) },
        )
        suspend fun write(content: String) = PartialWrite.viaPartial("/a.zip", ops) { p ->
            synchronized(this@StreamCheckTest) { inside++; maxInside = maxOf(maxInside, inside) }
            parts += p
            files[p] = content
            delay(50)
            synchronized(this@StreamCheckTest) { inside-- }
        }
        val a = async(Dispatchers.IO) { write("A") }
        val b = async(Dispatchers.IO) { write("B") }
        a.await(); b.await()
        assertEquals(1, maxInside)
        assertEquals(2, parts.size)
        assertEquals(setOf("/a.zip"), files.keys)
    }

    @Test fun locksAreReleasedAfterUse() {
        repeat(3) { TargetLocks.withTargetBlocking("/x") { } }
        runBlocking { repeat(3) { TargetLocks.withTarget("/x") { } } }
        assertFalse(File("/x").exists())
    }
}
