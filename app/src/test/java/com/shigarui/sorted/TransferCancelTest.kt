package com.shigarui.sorted

import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.ProgressMeter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream

/** Pressing Cancel on a copy must stop the blocking copy loop, not just flag the job. */
class TransferCancelTest {
    private class Endless : InputStream() {
        override fun read(): Int = 0
        override fun read(b: ByteArray, off: Int, len: Int): Int = len
    }

    private object Sink : OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }

    @Test fun `meter throws once its job is cancelled, even without a progress callback`() = runBlocking {
        val job = Job()
        val meter = ProgressMeter(null, job)
        meter.emit(0, 1, 0L, 10L, "a.bin") // fine while active
        job.cancel()
        try {
            meter.emit(0, 1, 5L, 10L, "a.bin")
            fail("expected CancellationException")
        } catch (_: CancellationException) {
        }
    }

    @Test fun `meter without a job never throws`() {
        ProgressMeter(null).emit(0, 1, 5L, 10L, "a.bin", force = true)
    }

    @Test fun `cancelling the coroutine stops a never-ending blocking copy`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var chunks = 0L
        val job = launch(Dispatchers.IO) {
            val meter = ProgressMeter({ }, coroutineContext[Job])
            LocalStorage.copyStreamWithProgress(Endless(), Sink) { delta ->
                chunks += delta
                if (!started.isCompleted) started.complete(Unit)
                // throttled to 100 ms in the real app; the cancel check must still run on every chunk
                meter.emit(0, 1, chunks, 0L, "big.iso")
            }
        }
        started.await()
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertTrue(job.isCancelled)
        assertEquals(true, chunks > 0L)
    }
}
