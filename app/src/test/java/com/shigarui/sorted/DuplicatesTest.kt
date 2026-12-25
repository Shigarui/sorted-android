package com.shigarui.sorted

import com.shigarui.sorted.storage.DuplicateTicks
import com.shigarui.sorted.storage.Duplicates
import com.shigarui.sorted.storage.Duplicates.Copy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class DuplicatesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root get() = tmp.root.canonicalFile
    private fun put(path: String, bytes: ByteArray, modified: Long = 1_700_000_000_000L) = File(root, path).apply {
        parentFile!!.mkdirs(); writeBytes(bytes); setLastModified(modified)
    }
    private fun put(path: String, text: String, modified: Long = 1_700_000_000_000L) = put(path, text.toByteArray(), modified)
    private fun rel(c: Copy) = File(c.path).relativeTo(root).path.replace('\\', '/')
    private suspend fun scan(vararg skip: String) = Duplicates.scan(listOf(root.path), skip.map { File(root, it).path })

    @Test fun findsCopiesWhateverTheyAreCalled() = runTest {
        put("Pictures/beach.jpg", "same picture"); put("Download/IMG_1.jpg", "same picture"); put("x/other.jpg", "same length!")
        put("empty1", ""); put("empty2", "")
        val report = scan()
        assertEquals(listOf("Pictures/beach.jpg", "Download/IMG_1.jpg"), report.groups.single().copies.map(::rel))
        assertEquals("it isn't in Download or a temporary folder", report.groups.single().reason)
        assertEquals(3, report.files)
        assertEquals(0, report.unreadable)
    }

    @Test fun bigFilesThatDifferInOneByteAreNotCopies() = runTest {
        val a = ByteArray(3_000_000) { (it * 31).toByte() }
        val b = a.copyOf().also { it[700_001] = (it[700_001] + 1).toByte() } // outside the quick look
        val c = a.copyOf().also { it[0] = 99 }
        put("a.mp4", a); put("b.mp4", b); put("c.mp4", c)
        assertTrue(scan().groups.isEmpty())
        put("d/a.mp4", a)
        assertEquals(setOf("a.mp4", "d/a.mp4"), scan().groups.single().copies.map(::rel).toSet())
    }

    @Test fun trashHiddenAndAppDataAreLeftOut() = runTest {
        put("a.txt", "text")
        for (p in listOf(".SortedTrash/1/a.txt", ".thumbnails/a.txt", ".hidden.txt", "Android/data/app/a.txt", "LOST.DIR/a.txt", "\$RECYCLE.BIN/a.txt")) put(p, "text")
        assertTrue(scan("Android/data").groups.isEmpty())
        put("Android/data2/a.txt", "text")
        assertEquals(1, scan("Android/data").groups.size)
    }

    @Test fun nestedAndRepeatedFoldersNeverListAFileTwice() = runTest {
        put("in/deep/a.txt", "text")
        val inner = File(root, "in").path
        assertEquals(listOf(root.path), Duplicates.cleanRoots(listOf(inner, root.path, root.path + File.separator)))
        assertTrue(Duplicates.scan(listOf(root.path, inner, inner)).groups.isEmpty())
        put("in2/b.txt", "text")
        assertEquals(2, Duplicates.cleanRoots(listOf(inner, inner + "2")).size) // "in2" is not inside "in"
    }

    @Test fun twoNamesForOneFileAreNotCopies() = runTest {
        val a = put("a.txt", "text")
        val link = File(root, "b.txt")
        val hard = runCatching { Files.createLink(link.toPath(), a.toPath()) }.isSuccess
        org.junit.Assume.assumeTrue(hard)
        val copy = Copy(link.path, 4, 0)
        val e = runCatching { Duplicates.remove(copy, listOf(Copy(a.path, 4, 0))) { fail("must not run") } }.exceptionOrNull()
        assertEquals("both names lead to the same file", e!!.message)
    }

    @Test fun suggestsTheOriginal() {
        fun first(vararg c: Copy) = Duplicates.suggest(c.toList()).let { it.copies.first().path to it.reason }
        assertEquals("/p/a.jpg" to "its name doesn't look like a copy", first(Copy("/p/a (1).jpg", 1, 1), Copy("/p/a.jpg", 1, 9)))
        assertEquals("/p/a.jpg", first(Copy("/p/a - Copy.jpg", 1, 1), Copy("/p/a.jpg", 1, 9)).first)
        assertEquals("/p/Game (Disc 1).chd", first(Copy("/q/Game (Disc 1).chd", 1, 9), Copy("/p/Game (Disc 1).chd", 1, 1)).first)
        assertEquals("/p/a.jpg" to "it isn't in a backup or archive folder", first(Copy("/Old/a.jpg", 1, 1), Copy("/p/a.jpg", 1, 9)))
        assertEquals("/Gold/a.jpg" to "it has the oldest date", first(Copy("/p/a.jpg", 1, 9), Copy("/Gold/a.jpg", 1, 1)))
        assertEquals("/a/a.jpg" to "nothing sets the copies apart, so this is a guess", first(Copy("/b/a.jpg", 1, 1), Copy("/a/a.jpg", 1, 1)))
        assertEquals("/Download/b.bin" to "an app, game or project may need it there",
            first(Copy("/p/b.bin", 1, 1), Copy("/Download/b.bin", 1, 9, "part of a disc game", needed = true)))
        // An app's copy or a backup is left alone, but the person's own copy is the one to keep.
        assertEquals("/p/v.mp4" to "it isn't an app's own copy or a backup",
            first(Copy("/Android/media/x/v.mp4", 1, 1, "an app's own files"), Copy("/p/v.mp4", 1, 9)))
    }

    @Test fun theOriginalIsNeverSwappedForItsBackup() = runTest {
        put("Backup/shot.png", "pic", 1_600_000_000_000L); put("Pictures/shot.png", "pic"); put("Download/shot (1).png", "pic")
        val g = scan().groups
        assertEquals("Pictures/shot.png", rel(g.single().copies.first()))
        assertEquals(listOf("shot (1).png"), DuplicateTicks.suggested(emptySet(), g).map { File(it).name })
    }

    @Test fun copiesThatMayBeNeededAreMarkedAndNeverTickedTogether() = runTest {
        put("RetroArch/system/bios7.bin", "bios"); put("Emu/bios/bios7.bin", "bios"); put("Download/bios7.bin", "bios")
        put("psx/A/A.cue", "sheet"); put("psx/A/track2.bin", "silence"); put("psx/B/B.cue", "sheet2"); put("psx/B/track2.bin", "silence")
        put("Backup/doc.txt", "document"); put("Documents/doc.txt", "document")
        put("code/package.json", "{}"); put("code/src/icon.png", "icon!"); put("icon.png", "icon!")
        put("Android/media/com.app/v.mp4", "vid"); put("Movies/v.mp4", "vid")
        val groups = scan().groups
        val careful = groups.flatMap { it.copies }.associate { rel(it) to it.careful }
        assertEquals("an emulator or app may need it in this folder", careful["RetroArch/system/bios7.bin"])
        assertNull(careful["Download/bios7.bin"])
        assertEquals("part of a disc game", careful["psx/A/track2.bin"])
        assertEquals("in a backup folder", careful["Backup/doc.txt"])
        assertEquals("part of a code project", careful["code/src/icon.png"])
        assertEquals("an app's own files", careful["Android/media/com.app/v.mp4"])
        val ticked = DuplicateTicks.suggested(emptySet(), groups).map { File(it).relativeTo(root).path.replace('\\', '/') }.toSet()
        assertEquals(setOf("Download/bios7.bin", "icon.png"), ticked)
    }

    @Test fun oneCopyAlwaysStaysUnticked() {
        val g = Duplicates.suggest(listOf(Copy("/a", 1, 1), Copy("/b", 1, 2), Copy("/c", 1, 3)))
        var ticked = DuplicateTicks.toggle(emptySet(), g, "/a")!!
        ticked = DuplicateTicks.toggle(ticked, g, "/b")!!
        assertNull(DuplicateTicks.toggle(ticked, g, "/c"))
        assertEquals(ticked, DuplicateTicks.suggested(ticked, listOf(g))) // a choice already made is not added to
        assertEquals(setOf("/b"), DuplicateTicks.toggle(ticked, g, "/a"))
        assertEquals(listOf("/b", "/c"), DuplicateTicks.without(listOf(g), setOf("/a")).single().copies.map { it.path })
        assertTrue(DuplicateTicks.without(listOf(g), setOf("/a", "/c")).isEmpty())
    }

    private fun refusal(doomed: Copy, vararg keep: Copy): String = runBlocking {
        try { Duplicates.remove(doomed, keep.toList()) { fail("must not run") }; "removed" } catch (e: IOException) { e.message!! }
    }
    private fun copy(f: File) = Copy(f.path, f.length(), f.lastModified())

    @Test fun removalComparesAgainFirst() = runTest {
        val a = put("a.txt", "text"); val b = put("b.txt", "text")
        val doomed = copy(b); val kept = copy(a)
        assertEquals("no other copy is left to keep", refusal(doomed))
        a.writeText("TEXT") // same size, changed after the scan
        assertEquals("the files are no longer identical", refusal(doomed, kept))
        a.delete()
        assertEquals("the copy to keep is no longer there", refusal(doomed, kept))
        assertTrue(b.exists())
        val c = put("c.txt", "text")
        Duplicates.remove(doomed, listOf(kept, copy(c))) { assertTrue(it.delete()) } // falls back to a copy that is still there
        assertTrue(c.exists()); assertFalse(b.exists())
        assertEquals("it is no longer there", refusal(doomed, copy(c)))
        assertEquals("both names lead to the same file", refusal(copy(c), copy(c)))
    }

    @Test fun aCopyChangedDuringTheComparisonStays() {
        val a = put("a.bin", ByteArray(600_000)); val b = put("b.bin", ByteArray(600_000))
        val e = runCatching {
            runBlocking { Duplicates.remove(copy(b), listOf(copy(a)), progress = { a.setLastModified(5_000) }) { fail("must not run") } }
        }.exceptionOrNull()
        assertEquals("the files are no longer identical", e!!.message)
    }

    @Test fun stoppingEndsTheScanAndTheRemoval() = runTest {
        val a = put("a.bin", ByteArray(2_000_000)); val b = put("b.bin", ByteArray(2_000_000))
        runBlocking {
            lateinit var job: kotlinx.coroutines.Deferred<*>
            job = async(start = kotlinx.coroutines.CoroutineStart.LAZY) { Duplicates.scan(listOf(root.path)) { if (it.bytesDone > 0) job.cancel() } }
            assertTrue(runCatching { job.await() }.exceptionOrNull() is CancellationException)
            lateinit var removal: kotlinx.coroutines.Deferred<*>
            removal = async(start = kotlinx.coroutines.CoroutineStart.LAZY) { Duplicates.remove(copy(b), listOf(copy(a)), { removal.cancel() }) { fail("must not run") } }
            assertTrue(runCatching { removal.await() }.exceptionOrNull() is CancellationException)
        }
        assertTrue(b.exists())
    }

    @Test fun aMissingFolderIsReported() = runTest {
        assertTrue(runCatching { Duplicates.scan(listOf(File(root, "gone").path)) }.exceptionOrNull() is IOException)
    }
}
