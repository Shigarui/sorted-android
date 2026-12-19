package com.shigarui.sorted

import com.shigarui.sorted.rules.RuleMatcher
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.PartialWrite
import com.shigarui.sorted.storage.abortOnCancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * The `.part`-then-swap sequence used for SFTP, FTP, picked (SAF) folders and Shizuku folders: a cancel or failure
 * must never lose the file being overwritten nor leave a partial behind.
 */
class PartialWriteTest {
    /** In-memory server. [renameOverwrites]: like OpenSSH posix-rename; false: like FTP / plain SFTP (refuses). */
    private class FakeServer(val renameOverwrites: Boolean) {
        val files = ConcurrentHashMap<String, String>() // path -> content, "<dir>" for folders
        val log = mutableListOf<String>()
        var failRename: (from: String, to: String) -> Boolean = { _, _ -> false }
        var removeHook: suspend (String) -> Unit = {}

        val ops = PartialWrite.Ops(
            rename = { from, to ->
                log += "rename ${FilePaths.name(from)} ${FilePaths.name(to)}"
                if (failRename(from, to)) throw IOException("server refused rename")
                val v = files[from] ?: throw IOException("missing $from")
                if (files.containsKey(to) && !renameOverwrites) throw IOException("exists")
                if (files[to] == "<dir>") throw IOException("is a folder")
                files.remove(from)
                files[to] = v
            },
            isDirOrNull = { p -> files[p]?.let { it == "<dir>" } },
            remove = { p ->
                removeHook(p)
                files.remove(p) ?: throw IOException("missing $p")
            },
        )

        fun names() = files.keys.map { FilePaths.name(it) }.toSet()
    }

    private suspend fun FakeServer.upload(path: String, content: String) =
        PartialWrite.viaPartial(path, ops) { partial -> files[partial] = content }

    @Test fun `a new file arrives under its real name with nothing left over`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.upload("/share/a.zip", "NEW")
        assertEquals(mapOf("/share/a.zip" to "NEW"), s.files.toMap())
        assertEquals(listOf("rename .a.zip.sorted.part a.zip"), normOp(s.log))
    }

    @Test fun `overwrite on a server whose rename replaces is one rename`() = runBlocking {
        val s = FakeServer(renameOverwrites = true)
        s.files["/a.zip"] = "OLD"
        s.upload("/a.zip", "NEW")
        assertEquals(mapOf("/a.zip" to "NEW"), s.files.toMap())
        assertEquals(1, s.log.size)
    }

    @Test fun `overwrite on a server that refuses parks the old file then removes it`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.files["/a.zip"] = "OLD"
        s.upload("/a.zip", "NEW")
        assertEquals(mapOf("/a.zip" to "NEW"), s.files.toMap())
        assertEquals(
            listOf("rename .a.zip.sorted.part a.zip", "rename a.zip .a.zip.sorted.old.part", "rename .a.zip.sorted.part a.zip"),
            normOp(s.log),
        )
    }

    @Test fun `a failed upload keeps the old file and removes the partial`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.files["/a.zip"] = "OLD"
        try {
            PartialWrite.viaPartial("/a.zip", s.ops) { partial ->
                s.files[partial] = "HALF"
                throw IOException("connection reset")
            }
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("connection reset", e.message)
        }
        assertEquals(mapOf("/a.zip" to "OLD"), s.files.toMap())
    }

    @Test fun `a cancelled upload keeps the old file and removes the partial`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.files["/a.zip"] = "OLD"
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            PartialWrite.viaPartial("/a.zip", s.ops) { partial ->
                s.files[partial] = "HALF"
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertEquals(mapOf("/a.zip" to "OLD"), s.files.toMap())
    }

    @Test fun `a folder with the same name is never replaced`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.files["/a.zip"] = "<dir>"
        try {
            s.upload("/a.zip", "NEW")
            fail("expected IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("folder"))
        }
        assertEquals(mapOf("/a.zip" to "<dir>"), s.files.toMap())
    }

    @Test fun `if the new file can't be moved in, the old one is put back`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.files["/a.zip"] = "OLD"
        var renames = 0
        // 1st rename (direct) fails as "exists", 2nd (park old) works, 3rd (move new in) fails.
        s.failRename = { _, _ -> ++renames == 3 }
        try {
            s.upload("/a.zip", "NEW")
            fail("expected IOException")
        } catch (_: IOException) {
        }
        assertEquals(mapOf("/a.zip" to "OLD"), s.files.toMap())
    }

    @Test fun `a leftover parked file from an earlier crash doesn't block the swap and is never removed`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.files["/a.zip"] = "OLD"
        s.files["/.a.zip.0badc0de.sorted.old.part"] = "ANCIENT"
        s.upload("/a.zip", "NEW")
        assertEquals(mapOf("/a.zip" to "NEW", "/.a.zip.0badc0de.sorted.old.part" to "ANCIENT"), s.files.toMap())
    }

    @Test fun `a failing clean-up is logged, the real error is reported`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.removeHook = { throw IOException("delete refused") }
        try {
            PartialWrite.viaPartial("/a.zip", s.ops) { throw IOException("upload failed") }
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("upload failed", e.message)
        }
    }

    @Test fun `a clean-up that hangs doesn't hold up Cancel`() = runBlocking {
        val s = FakeServer(renameOverwrites = false)
        s.removeHook = { CompletableDeferred<Unit>().await() } // server never answers the delete
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            PartialWrite.viaPartial("/a.zip", s.ops) { started.complete(Unit); awaitCancellation() }
        }
        started.await()
        val t0 = System.nanoTime()
        job.cancel()
        withTimeout(6_000) { job.join() }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 5_000)
    }

    @Test fun `parked names are hidden and ignored by the sort rules`() {
        val b = FilePaths.backupName("photo.jpg")
        assertTrue(b, Regex("""\.photo\.jpg\.[0-9a-f]{8}\.sorted\.old\.part""").matches(b))
        assertTrue(RuleMatcher.isTemporaryDownload(b))
        assertTrue(FilePaths.backupName("a".repeat(250)).length <= 200)
    }

    // ---- abort on cancel (SFTP channel / FTP sockets)

    @Test fun `cancel closes a connection stuck waiting for the server`() = runBlocking {
        ServerSocket(0).use { server ->
            val socket = Socket("127.0.0.1", server.localPort)
            val accepted = server.accept() // never writes anything
            var aborted = false
            var failure: Throwable? = null
            val reading = CompletableDeferred<Unit>()
            val job = launch(Dispatchers.IO) {
                try {
                    abortOnCancel({ aborted = true; socket.close() }) {
                        reading.complete(Unit)
                        socket.getInputStream().read()
                    }
                } catch (t: Throwable) {
                    failure = t
                    throw t
                }
            }
            reading.await()
            Thread.sleep(100)
            job.cancel()
            withTimeout(5_000) { job.join() } // without the abort this blocks forever
            assertTrue(aborted)
            assertTrue("was $failure", failure is CancellationException)
            accepted.close()
        }
    }

    @Test fun `a block that finishes is never aborted`() = runBlocking {
        var aborted = false
        val v = abortOnCancel({ aborted = true }) { 42 }
        assertEquals(42, v)
        assertFalse(aborted)
    }

    @Test fun `a real failure is reported as itself, not as a cancel`() = runBlocking {
        try {
            abortOnCancel({}) { throw IOException("refused") }
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("refused", e.message)
        }
    }
}
