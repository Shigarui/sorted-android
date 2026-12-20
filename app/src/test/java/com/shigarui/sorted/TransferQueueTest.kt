package com.shigarui.sorted

import com.shigarui.sorted.storage.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TransferQueueTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun checkQueue(test: suspend TransferQueue.() -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val queue = TransferQueue(scope)
        try { withTimeout(10000) { queue.test(); queue.awaitEmpty() } }
        finally { queue.rows.value.forEach { queue.cancel(it.id) }; scope.cancel() }
    }

    @Test fun pauseSwitchAndResumeRetainProgressAndFifoOrder() = checkQueue {
        val steps = CopyOnWriteArrayList<String>()
        val checkpoint = CompletableDeferred<Unit>()
        val extracting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        enqueue(listOf(
            QueueWork("copy", setOf("a")) { ticket ->
                steps.add("begin")
                ticket.report(TransferProgress(0, 1, 30, 100))
                checkpoint.await()
                ticket.checkpoint()
                steps.add("end")
            },
            QueueWork("zip", setOf("b")) { steps.add("zip") },
            QueueWork("extract", setOf("c")) { steps.add("extract"); extracting.complete(Unit); release.await() },
        ))
        val snapshot = rows.first { it.first().progress.percent == 30 }
        val copy = snapshot.first().id
        startNow(snapshot.last().id)
        assertEquals(QueuePhase.PAUSING, rows.value.first().phase)
        assertEquals(listOf("begin"), steps.toList())
        checkpoint.complete(Unit)
        val paused = rows.first { it.first().title == "extract" }
        assertEquals(QueuePhase.PAUSED, paused.single { it.id == copy }.phase)
        assertEquals(30, paused.single { it.id == copy }.progress.percent)
        extracting.await()
        startNow(copy)
        release.complete(Unit)
        awaitEmpty()
        assertEquals(listOf("begin", "extract", "end", "zip"), steps.toList())
    }

    @Test fun cancelOnlyOneAndKeepConflictingOutputWaiting() = checkQueue {
        val started = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val steps = CopyOnWriteArrayList<String>()
        enqueue(listOf(
            QueueWork("folder", setOf("local:/dest")) { t ->
                started.complete(Unit); go.await(); t.checkpoint(); steps.add("wrong")
            },
            QueueWork("overlap", setOf("local:/dest/file")) { steps.add("ok") },
            QueueWork("skip", setOf("b")) { steps.add("wrong") }
        ))
        started.await()
        val ids = rows.value.map { it.id }
        cancel(ids.last())
        pause(ids.first())
        go.complete(Unit)
        val parked = rows.first { it.first().phase == QueuePhase.PAUSED }
        assertNotNull(parked.last().blocked)
        startNow(ids[1])
        assertTrue(steps.isEmpty())
        cancel(ids.first())
        awaitEmpty()
        assertEquals(listOf("ok"), steps.toList())
    }

    @Test fun pauseWaitingItemAndCancelActive() = checkQueue {
        val done = CopyOnWriteArrayList<String>()
        enqueue(listOf(QueueWork("a", setOf("a")) { awaitCancellation() },
            QueueWork("b", setOf("b")) { done.add("b") }, QueueWork("c", setOf("c")) { done.add("c") }))
        val ids = rows.value.map { it.id }
        pause(ids[1])
        cancel(ids.first())
        rows.first { it.size == 1 }
        assertEquals(listOf("c"), done.toList())
        startNow(ids[1])
        awaitEmpty()
        assertEquals(listOf("c", "b"), done.toList())
    }

    @Test fun zipExtractionSwitchesMidEntryAndResumesWithoutRestart() = checkQueue {
        val input = tmp.newFile("demo.zip")
        val folder = tmp.newFolder()
        val data = ByteArray(512 * 1024) { (it * 31).toByte() }
        ZipOutputStream(input.outputStream()).use {
            it.putNextEntry(ZipEntry("demo.bin")); it.write(data); it.closeEntry()
        }
        val finished = CompletableDeferred<Unit>()
        val next = CompletableDeferred<Unit>()
        val boundary = java.util.concurrent.CountDownLatch(1)
        val result = CompletableDeferred<Int>()
        enqueue(listOf(
            QueueWork("extract", setOf(folder.path)) { ticket ->
                result.complete(ArchiveFs.extractAll(input.path, folder.path, onBytes = { bytes, total ->
                    ticket.report(TransferProgress(0, 1, bytes, total))
                    if (bytes < total) {
                        boundary.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        ticket.checkpoint()
                    }
                }))
            },
            QueueWork("other", setOf("other")) { next.complete(Unit); finished.await() }
        ))
        val initial = rows.first { it.first().progress.bytesDone > 0 }
        startNow(initial.last().id)
        boundary.countDown()
        next.await()
        assertFalse(File(folder, "demo.bin").exists())
        startNow(initial.first().id)
        finished.complete(Unit)
        assertEquals(1, result.await())
        assertArrayEquals(data, File(folder, "demo.bin").readBytes())
    }

    @Test fun cancelledExtractionCleansPartialEntry() {
        val input = tmp.newFile("demo.zip")
        val folder = tmp.newFolder()
        ZipOutputStream(input.outputStream()).use {
            it.putNextEntry(ZipEntry("demo.bin")); it.write(ByteArray(524288)); it.closeEntry()
        }
        var stop = false
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            ArchiveFs.extractAll(input.path, folder.path, onBytes = { _, _ -> stop = true }, isCancelled = { stop })
        }
        assertTrue(folder.listFiles()!!.isEmpty())
    }
}
