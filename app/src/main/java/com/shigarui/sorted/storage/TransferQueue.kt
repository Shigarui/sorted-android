package com.shigarui.sorted.storage

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.CountDownLatch

internal enum class QueuePhase(val label: String) {
    WAITING("Waiting"), RUNNING("Running"), PAUSING("Pausing…"), PAUSED("Paused"), CANCELLING("Cancelling…")
}

internal data class QueueRow(
    val id: Long, val title: String, val phase: QueuePhase, val progress: TransferProgress,
    val next: Boolean = false, val blocked: String? = null,
)

internal data class QueueWork(
    val title: String,
    val paths: Set<String>,
    val initial: TransferProgress = TransferProgress(0, 0),
    val run: suspend (QueueTicket) -> Unit,
)

// Native codecs and blocking streams cannot suspend. Park only at a cooperative checkpoint.
// The queue lock is never held while waiting for a resume or doing I/O.
internal class QueueTicket(val id: Long, private val owner: TransferQueue) {
    @Volatile var phase = QueuePhase.WAITING
    @Volatile var job: Job? = null
    @Volatile var networkCall: okhttp3.Call? = null
    var gate: CountDownLatch? = null

    fun checkpoint() {
        if (phase == QueuePhase.RUNNING) return
        owner.park(this)?.await()
        if (phase == QueuePhase.CANCELLING) throw CancellationException("Queue item cancelled")
    }

    fun report(value: TransferProgress) {
        owner.progress(this, value)
        checkpoint()
    }
}

internal class TransferQueue(private val scope: CoroutineScope) {
    private class Entry(val ticket: QueueTicket, val work: QueueWork) {
        var progress = work.initial
    }
    private val entries = linkedMapOf<Long, Entry>()
    private var sequence = 0L
    private var selected: Long? = null
    private var active: QueueTicket? = null
    private val state = MutableStateFlow<List<QueueRow>>(emptyList())
    val rows: StateFlow<List<QueueRow>> = state

    @Synchronized fun enqueue(batch: List<QueueWork>) {
        for (work in batch) {
            val ticket = QueueTicket(++sequence, this)
            entries[ticket.id] = Entry(ticket, work)
        }
        schedule()
    }

    suspend fun awaitEmpty() { rows.first { it.isEmpty() } }

    private fun overlaps(a: Set<String>, b: Set<String>) = a.any { x ->
        b.any { y -> x == y || x.startsWith("$y/") || y.startsWith("$x/") }
    }

    // Parked streams keep file descriptors and buffers. Bound them and avoid touching their files.
    private fun blocked(entry: Entry, live: List<Entry>): String? {
        if (entry.ticket.job != null) return null
        if (live.size >= 4) return "Resume or cancel a paused item first"
        if (live.any { overlaps(it.work.paths, entry.work.paths) }) return "Waiting for a related path"
        return null
    }

    private fun publish() {
        val live = entries.values.filter { it.ticket.job != null }
        state.value = entries.values.map { e ->
            val t = e.ticket
            QueueRow(t.id, e.work.title, t.phase, e.progress, selected == t.id, blocked(e, live))
        }.sortedBy { if (it.id == active?.id) 0 else if (it.next) 1 else 2 }
    }

    private fun schedule() {
        if (active == null) {
            val live = entries.values.filter { it.ticket.job != null }
            val entry = selected?.let { entries[it] } ?: entries.values.firstOrNull {
                it.ticket.phase == QueuePhase.WAITING && blocked(it, live) == null
            }
            if (entry != null) {
                val t = entry.ticket
                active = t
                selected = null
                t.phase = QueuePhase.RUNNING
                if (t.job == null) {
                    val job = scope.launch(start = CoroutineStart.LAZY) {
                        t.checkpoint()
                        entry.work.run(t)
                    }
                    t.job = job
                    job.invokeOnCompletion { finished(t) }
                    job.start()
                } else {
                    t.gate?.countDown()
                    t.gate = null
                }
            }
        }
        publish()
    }

    @Synchronized private fun finished(t: QueueTicket) {
        entries.remove(t.id)
        if (active === t) active = null
        if (selected == t.id) selected = null
        schedule()
    }

    @Synchronized fun progress(t: QueueTicket, value: TransferProgress) {
        val e = entries[t.id] ?: return
        if (t.phase == QueuePhase.CANCELLING) return
        e.progress = value
        // Path conflicts only change on state transitions, never on byte updates.
        val snapshot = state.value
        val i = snapshot.indexOfFirst { it.id == t.id }
        if (i >= 0) state.value = snapshot.toMutableList().apply { this[i] = snapshot[i].copy(progress = value) }
    }

    @Synchronized fun pause(id: Long) {
        val t = entries[id]?.ticket ?: return
        when (t.phase) {
            QueuePhase.RUNNING -> t.phase = QueuePhase.PAUSING
            QueuePhase.WAITING -> {
                if (selected == id) selected = null
                t.phase = QueuePhase.PAUSED
            }
            else -> return
        }
        publish()
    }

    @Synchronized fun park(t: QueueTicket): CountDownLatch? {
        if (t.phase == QueuePhase.PAUSING) {
            t.phase = QueuePhase.PAUSED
            t.gate = CountDownLatch(1)
            active = null
            schedule()
        }
        return t.gate
    }

    @Synchronized fun startNow(id: Long) {
        val entry = entries[id] ?: return
        val t = entry.ticket
        if (t.phase != QueuePhase.WAITING && t.phase != QueuePhase.PAUSED) return
        if (blocked(entry, entries.values.filter { it.ticket.job != null }) != null) return
        selected = id
        active?.let { if (it.phase == QueuePhase.RUNNING) it.phase = QueuePhase.PAUSING }
        schedule()
    }

    fun cancel(id: Long) {
        val job = synchronized(this) {
            val t = entries[id]?.ticket ?: return
            if (selected == id) selected = null
            t.phase = QueuePhase.CANCELLING
            t.networkCall?.cancel()
            if (t.job == null) entries.remove(id)
            t.gate?.countDown()
            schedule()
            t.job
        }
        job?.cancel()
    }
}
