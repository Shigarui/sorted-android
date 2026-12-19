package com.shigarui.sorted

import com.shigarui.sorted.rules.RuleMatcher
import com.shigarui.sorted.storage.DavUpload
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.NasDavException
import com.shigarui.sorted.storage.executeCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/** A cancelled or failed copy must never destroy the file it was going to overwrite, nor leave a partial behind. */
class SafeWriteTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun names(dir: File) = dir.list()!!.toSet()

    // ---- local files

    @Test fun `a failed write leaves the existing file untouched and removes the partial`() = runBlocking {
        val dst = File(tmp.root, "photo.jpg").apply { writeText("ORIGINAL") }
        try {
            LocalStorage.replaceOnSuccess(dst) { part ->
                part.writeText("HALF")
                throw IOException("connection dropped")
            }
            fail("expected IOException")
        } catch (_: IOException) {
        }
        assertEquals("ORIGINAL", dst.readText())
        assertEquals(setOf("photo.jpg"), names(tmp.root))
    }

    @Test fun `a cancelled write leaves the existing file untouched and removes the partial`() = runBlocking {
        val dst = File(tmp.root, "photo.jpg").apply { writeText("ORIGINAL") }
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            LocalStorage.replaceOnSuccess(dst) { part ->
                part.writeText("HALF")
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertEquals("ORIGINAL", dst.readText())
        assertEquals(setOf("photo.jpg"), names(tmp.root))
    }

    @Test fun `a finished write replaces the old file and leaves nothing else`() = runBlocking {
        val dst = File(tmp.root, "photo.jpg").apply { writeText("ORIGINAL") }
        LocalStorage.replaceOnSuccess(dst) { it.writeText("NEW") }
        assertEquals("NEW", dst.readText())
        assertEquals(setOf("photo.jpg"), names(tmp.root))
    }

    @Test fun `a new file is created the same way`() = runBlocking {
        val dst = File(tmp.root, "new.bin")
        LocalStorage.replaceOnSuccess(dst) { it.writeText("NEW") }
        assertEquals("NEW", dst.readText())
        assertEquals(setOf("new.bin"), names(tmp.root))
    }

    @Test fun `a folder with the same name is never deleted`() = runBlocking {
        val dir = File(tmp.root, "photo.jpg").apply { mkdirs() }
        File(dir, "keep.txt").writeText("x")
        var wrote = false
        try {
            LocalStorage.replaceOnSuccess(dir) { wrote = true }
            fail("expected IOException")
        } catch (_: IOException) {
        }
        assertFalse("must refuse before downloading anything", wrote)
        assertTrue(File(dir, "keep.txt").exists())
    }

    @Test fun `partial names are hidden, ignored by the sort rules and fit in a file name`() {
        val short = FilePaths.partName("photo.jpg")
        assertTrue(short, Regex("""\.photo\.jpg\.[0-9a-f]{8}\.sorted\.part""").matches(short))
        assertTrue(FilePaths.partName("photo.jpg") != short) // every write has its own
        assertTrue(RuleMatcher.isTemporaryDownload(short))
        val long = FilePaths.partName("a".repeat(250) + ".zip")
        assertTrue(long.length <= 200)
        assertTrue(long.endsWith(".sorted.part"))
        assertEquals(normOp(long), normOp(FilePaths.partName("a".repeat(250) + ".zip")))
    }

    // ---- NAS upload sequence

    private class Recorder {
        val calls = mutableListOf<String>()
    }

    @Test fun `upload puts a partial then moves it over the real name`() = runBlocking {
        val r = Recorder()
        DavUpload.viaPartial(
            "/share/a/b.zip",
            put = { r.calls += "put $it" },
            move = { f, t, o -> r.calls += "move $f $t $o" },
            isFolder = { false },
            remove = { r.calls += "remove $it" },
        )
        assertEquals(listOf("put /share/a/.b.zip.sorted.part", "move /share/a/.b.zip.sorted.part /share/a/b.zip false"), normOp(r.calls))
    }

    @Test fun `upload over an existing file moves with overwrite`() = runBlocking {
        val r = Recorder()
        DavUpload.viaPartial(
            "/b.zip",
            put = { },
            move = { _, _, o -> r.calls += "move $o"; if (!o) throw NasDavException(412, "x") },
            isFolder = { false },
            remove = { r.calls += "remove" },
        )
        assertEquals(listOf("move false", "move true"), r.calls)
    }

    @Test fun `upload never replaces a folder and removes its partial`() = runBlocking {
        val r = Recorder()
        try {
            DavUpload.viaPartial(
                "/b.zip",
                put = { },
                move = { _, _, o -> r.calls += "move $o"; throw NasDavException(412, "x") },
                isFolder = { true },
                remove = { r.calls += "remove $it" },
            )
            fail("expected IOException")
        } catch (_: IOException) {
        }
        assertEquals(listOf("move false", "remove /.b.zip.sorted.part"), normOp(r.calls))
    }

    @Test fun `a failed upload removes the partial and rethrows`() = runBlocking {
        val r = Recorder()
        try {
            DavUpload.viaPartial(
                "/b.zip",
                put = { throw IOException("reset") },
                move = { _, _, _ -> r.calls += "move" },
                isFolder = { false },
                remove = { r.calls += "remove $it" },
            )
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("reset", e.message)
        }
        assertEquals(listOf("remove /.b.zip.sorted.part"), normOp(r.calls))
    }

    @Test fun `a cancelled upload still removes the partial`() = runBlocking {
        val r = Recorder()
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            DavUpload.viaPartial(
                "/b.zip",
                put = { started.complete(Unit); awaitCancellation() },
                move = { _, _, _ -> r.calls += "move" },
                isFolder = { false },
                remove = { r.calls += "remove $it" },
            )
        }
        started.await()
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertEquals(listOf("remove /.b.zip.sorted.part"), normOp(r.calls))
    }

    // ---- a NAS that accepts the connection and never answers

    @Test fun `cancel aborts a request that is still waiting for the NAS`() = runBlocking {
        ServerSocket(0).use { server ->
            val accepted = CompletableDeferred<Unit>()
            val acceptor = Thread {
                runCatching { server.accept().also { accepted.complete(Unit) } }
            }.apply { isDaemon = true; start() }
            val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
            var failure: Throwable? = null
            val job = launch(Dispatchers.IO) {
                try {
                    client.newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/big.iso").build())
                        .executeCancellable().close()
                } catch (t: Throwable) {
                    failure = t
                    throw t
                }
            }
            withTimeout(5_000) { accepted.await() }
            job.cancel()
            withTimeout(5_000) { job.join() } // without the fix this waits for the 60 s read timeout
            assertTrue(job.isCancelled)
            assertTrue("was $failure", failure is CancellationException)
            acceptor.join(1_000)
        }
    }
}
