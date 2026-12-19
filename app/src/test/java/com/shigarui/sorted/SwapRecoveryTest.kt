package com.shigarui.sorted

import com.shigarui.sorted.storage.PartialWrite
import com.shigarui.sorted.storage.SwapJournal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Restart recovery for parked files: a kill at any step of a swap is put right on the next start or write. */
class SwapRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var journal: File

    @Before fun setUp() {
        journal = File(tmp.root, "swap-journal.txt")
        SwapJournal.init(journal)
    }

    /** A server whose rename won't replace an existing file (like many SFTP / FTP servers). */
    private class Server(val owner: String = "remote:test") {
        val files = ConcurrentHashMap<String, String>()
        var offline = false
        val ops = PartialWrite.Ops(
            rename = { f, t ->
                if (offline) throw IOException("offline")
                if (files.containsKey(t)) throw IOException("exists")
                files[t] = files.remove(f) ?: throw IOException("missing $f")
            },
            isDirOrNull = { if (offline) throw IOException("offline") else if (files.containsKey(it)) false else null },
            remove = { if (offline) throw IOException("offline"); files.remove(it) },
            owner = owner,
        )
    }

    private fun entry(s: Server, phase: SwapJournal.Phase): SwapJournal.Entry {
        SwapJournal.begin(s.owner, "/a.sav", "/.a.sav.11111111.sorted.part", "/.a.sav.11111111.sorted.old.part")
        val e = SwapJournal.pending().ifEmpty { null }
        // begin() marks it live (this process); simulate a restart by reloading the journal from disk
        SwapJournal.init(journal)
        val id = SwapJournal.pending().single().id
        SwapJournal.setPhase(id, phase)
        SwapJournal.init(journal)
        return SwapJournal.pending().single().also { assertTrue(e == null) }
    }

    @Test fun killedWhileWritingRemovesOnlyItsTemporaryFile() = runBlocking {
        val s = Server()
        s.files["/a.sav"] = "OLD"
        s.files["/.a.sav.11111111.sorted.part"] = "half"
        s.files["/.a.sav.22222222.sorted.part"] = "someone else's"
        entry(s, SwapJournal.Phase.WRITING)
        PartialWrite.recoverAll(s.owner, s.ops)
        assertEquals(mapOf("/a.sav" to "OLD", "/.a.sav.22222222.sorted.part" to "someone else's"), s.files.toMap())
        assertTrue(SwapJournal.pending().isEmpty())
    }

    @Test fun killedAfterParkingPutsTheOldFileBack() = runBlocking {
        val s = Server()
        s.files["/.a.sav.11111111.sorted.old.part"] = "OLD"
        s.files["/.a.sav.11111111.sorted.part"] = "NEW"
        entry(s, SwapJournal.Phase.PARKED)
        val seen = mutableListOf<SwapJournal.Result>()
        SwapJournal.onRecovered = { _, r -> seen += r }
        PartialWrite.recoverAll(s.owner, s.ops)
        SwapJournal.onRecovered = null
        assertEquals(mapOf("/a.sav" to "OLD"), s.files.toMap())
        assertEquals(listOf(SwapJournal.Result.RESTORED), seen)
    }

    @Test fun killedAfterTheNewFileLandedRemovesTheParkedCopy() = runBlocking {
        val s = Server()
        s.files["/a.sav"] = "NEW"
        s.files["/.a.sav.11111111.sorted.old.part"] = "OLD"
        entry(s, SwapJournal.Phase.PARKED)
        PartialWrite.recoverAll(s.owner, s.ops)
        assertEquals(mapOf("/a.sav" to "NEW"), s.files.toMap())
    }

    @Test fun killedJustBeforeParkingLeavesTheOldFile() = runBlocking {
        val s = Server()
        s.files["/a.sav"] = "OLD"
        s.files["/.a.sav.11111111.sorted.part"] = "NEW"
        entry(s, SwapJournal.Phase.PARKED) // journaled PARKED, rename never happened
        PartialWrite.recoverAll(s.owner, s.ops)
        assertEquals(mapOf("/a.sav" to "OLD"), s.files.toMap())
    }

    @Test fun unclearStateChangesNothing() = runBlocking {
        val s = Server()
        s.files["/.a.sav.11111111.sorted.part"] = "NEW" // target and parked copy both gone
        val e = entry(s, SwapJournal.Phase.PARKED)
        assertEquals(SwapJournal.Result.AMBIGUOUS, PartialWrite.recover(e, s.ops))
        assertEquals(mapOf("/.a.sav.11111111.sorted.part" to "NEW"), s.files.toMap())
    }

    @Test fun anOfflineServerKeepsTheEntryForNextTime() = runBlocking {
        val s = Server()
        s.files["/.a.sav.11111111.sorted.old.part"] = "OLD"
        entry(s, SwapJournal.Phase.PARKED)
        s.offline = true
        PartialWrite.recoverAll(s.owner, s.ops)
        assertEquals(1, SwapJournal.pending().size)
        s.offline = false
        // The next write on that connection finishes it first
        PartialWrite.viaPartial("/b.sav", s.ops) { p -> s.files[p] = "B" }
        assertEquals(mapOf("/a.sav" to "OLD", "/b.sav" to "B"), s.files.toMap())
        assertTrue(SwapJournal.pending().isEmpty())
    }

    @Test fun aSuccessfulOverwriteLeavesNoJournalEntry() = runBlocking {
        val s = Server()
        s.files["/a.sav"] = "OLD"
        PartialWrite.viaPartial("/a.sav", s.ops) { p -> s.files[p] = "NEW" }
        assertEquals(mapOf("/a.sav" to "NEW"), s.files.toMap())
        assertTrue(SwapJournal.pending().isEmpty())
        assertEquals("", journal.readText())
    }

    @Test fun aRunningSwapIsNeverRecoveredFromUnderItself() = runBlocking {
        val s = Server()
        s.files["/a.sav"] = "OLD"
        val writing = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            PartialWrite.viaPartial("/a.sav", s.ops) { p -> s.files[p] = "NEW"; writing.complete(Unit); finish.await() }
        }
        writing.await()
        assertTrue(SwapJournal.pending().isEmpty()) // live: not offered for recovery
        PartialWrite.recoverAll(s.owner, s.ops)
        assertEquals(2, s.files.size) // its temporary file is still there
        finish.complete(Unit)
        job.join()
        assertEquals(mapOf("/a.sav" to "NEW"), s.files.toMap())
    }

    @Test fun journalLinesSurviveOddNames() {
        val e = SwapJournal.Entry("id", "saf:content://x/tree/a%3Ab", "/tab\tname\n.sav", "/p", "/b", SwapJournal.Phase.PARKED, 5L, true)
        assertEquals(e, SwapJournal.decode(SwapJournal.encode(e)))
    }
}
