package com.shigarui.sorted.storage

import com.shigarui.sorted.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs the blocking [block] and calls [abort] (close the socket / channel / call) the moment the calling coroutine
 * is cancelled, so Cancel (X) takes effect while a server is slow or stalled, not only between chunks. Whatever the
 * aborted block throws is reported as the cancellation it is.
 */
internal suspend fun <T> abortOnCancel(abort: () -> Unit, block: () -> T): T = coroutineScope {
    val finished = AtomicBoolean(false)
    // Own dispatcher: the caller's thread is busy in [block], so the watcher must be able to run elsewhere.
    val watcher = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } catch (e: CancellationException) {
            if (!finished.get()) runCatching(abort)
            throw e
        }
    }
    try {
        block()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        throw e
    } finally {
        finished.set(true)
        watcher.cancel()
    }
}

/**
 * "Write to a hidden `.part` file next to the target, then swap it in" for servers and folders without an atomic
 * overwrite (SFTP, FTP, picked SAF folders, Shizuku folders). A cancel or failure removes only the `.part`; the file
 * that was going to be overwritten is never deleted before the new one is complete, and is put back if the swap fails.
 */
object PartialWrite {
    class Ops(
        /** Renames [from] to [to] (same folder). Should throw if [to] exists and the server won't replace it. */
        val rename: suspend (from: String, to: String) -> Unit,
        /** true = folder, false = file, null = nothing there. */
        val isDirOrNull: suspend (String) -> Boolean?,
        val remove: suspend (String) -> Unit,
        /** Which connection or folder this is ("remote:<id>", "saf:<uri>", "shell"): swaps are journaled under it. */
        val owner: String? = null,
    )

    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun partialOf(path: String, op: String = TargetLocks.newOpId()) = sibling(path, FilePaths.partName(FilePaths.name(path), op))

    fun backupOf(path: String, op: String = TargetLocks.newOpId()) = sibling(path, FilePaths.backupName(FilePaths.name(path), op))

    private fun sibling(path: String, name: String) = FilePaths.join(FilePaths.parent(path), name)

    /** [partial]: a temporary name the caller already created (it must come from [partialOf]); one is made otherwise. */
    suspend fun viaPartial(path: String, ops: Ops, partial: String? = null, write: suspend (partial: String) -> Unit) =
        TargetLocks.withTarget(path) {
            // Finish anything an earlier, interrupted write on this connection or folder left halfway
            ops.owner?.let { recoverAll(it, ops) }
            val op = TargetLocks.newOpId()
            val part = partial ?: partialOf(path, op)
            val backup = backupOf(path, op)
            val jid = ops.owner?.let { SwapJournal.begin(it, path, part, backup) }
            try {
                write(part)
                swapIn(part, path, ops, backup, jid)
            } catch (t: Throwable) {
                bestEffort("remove partial ${FilePaths.name(part)}") {
                    ops.remove(part)
                    // A parked old file that couldn't be put back stays journaled, so the next start restores it
                    jid?.let { if (SwapJournal.phase(it) == SwapJournal.Phase.WRITING) SwapJournal.end(it) }
                }
                throw t
            } finally {
                jid?.let(SwapJournal::release)
            }
        }

    /** Recovers every unfinished swap of [owner]; one that can't be reached yet stays for next time. */
    suspend fun recoverAll(owner: String, ops: Ops) {
        for (e in SwapJournal.pending(owner)) {
            try {
                val r = recover(e, ops)
                SwapJournal.end(e.id)
                AppLog.i("PartialWrite", "Interrupted write of ${FilePaths.name(e.dest)}: $r")
                SwapJournal.onRecovered?.invoke(e, r)
            } catch (c: CancellationException) {
                throw c
            } catch (x: Exception) {
                AppLog.w("PartialWrite", "Couldn't recover ${FilePaths.name(e.dest)} yet: ${x.message}")
            }
        }
    }

    /**
     * Puts one interrupted swap right, using only the names this operation owned. Before parking: the old file is
     * untouched, so only the temporary file goes. After parking: if the target is missing, the old file is put back
     * (the copy never reported success, so its source is still there); if the new file had landed, the parked old one
     * is removed. Anything else (a folder appeared, both are gone) is left alone and reported as [SwapJournal.Result.AMBIGUOUS].
     * Throws when the storage can't be reached, so the entry is kept for later.
     */
    suspend fun recover(e: SwapJournal.Entry, ops: Ops): SwapJournal.Result {
        suspend fun removeIfFile(p: String) { if (ops.isDirOrNull(p) == false) ops.remove(p) }
        if (e.phase == SwapJournal.Phase.WRITING) {
            removeIfFile(e.partial)
            return SwapJournal.Result.CLEANED
        }
        val backup = ops.isDirOrNull(e.backup)
        val dest = ops.isDirOrNull(e.dest)
        return when {
            backup == null && dest == false -> { removeIfFile(e.partial); SwapJournal.Result.CLEANED } // never parked
            backup == false && dest == null -> {
                ops.rename(e.backup, e.dest)
                removeIfFile(e.partial)
                SwapJournal.Result.RESTORED
            }
            backup == false && dest == false -> {
                ops.remove(e.backup)
                removeIfFile(e.partial)
                SwapJournal.Result.FINISHED
            }
            else -> SwapJournal.Result.AMBIGUOUS
        }
    }

    /** Moves the finished [partial] over [dest]; replaces a file, never a folder, and keeps the old file until it is done. */
    private suspend fun swapIn(partial: String, dest: String, ops: Ops, backup: String, jid: String?) {
        val first = try {
            ops.rename(partial, dest)
            jid?.let(SwapJournal::end)
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }
        when (ops.isDirOrNull(dest)) {
            null -> throw first
            true -> throw IOException("A folder named ${FilePaths.name(dest)} already exists here")
            false -> Unit
        }
        // The server won't rename over an existing file: park the old one, move the new one in, then drop the old one.
        // The backup name is this operation's own, so nothing that happens to share a name is ever removed.
        // Journal first: if Sorted dies right after the rename, the next start knows to put the old file back.
        jid?.let { SwapJournal.setPhase(it, SwapJournal.Phase.PARKED) }
        try {
            ops.rename(dest, backup)
        } catch (t: Throwable) {
            jid?.let { SwapJournal.setPhase(it, SwapJournal.Phase.WRITING) }
            throw t
        }
        try {
            ops.rename(partial, dest)
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching { ops.rename(backup, dest) }
                    .onSuccess { jid?.let { SwapJournal.setPhase(it, SwapJournal.Phase.WRITING) } }
                    .onFailure { AppLog.w("PartialWrite", "Could not put ${FilePaths.name(dest)} back (it is in ${FilePaths.name(backup)}): ${it.message}") }
            }
            throw t
        }
        bestEffort("remove old ${FilePaths.name(dest)}") {
            ops.remove(backup)
            jid?.let(SwapJournal::end)
        }
    }

    /**
     * Runs a clean-up step without letting it hold up Cancel: waits at most 3 s, then leaves it running in the
     * background. A failure is logged, never thrown.
     */
    suspend fun bestEffort(what: String, block: suspend () -> Unit) {
        val job = cleanup.async {
            try {
                block()
            } catch (t: Throwable) {
                AppLog.w("PartialWrite", "Could not $what: ${t.message}")
            }
        }
        withContext(NonCancellable) {
            if (withTimeoutOrNull(3_000) { job.await() } == null) {
                AppLog.w("PartialWrite", "Still trying to $what in the background")
            }
        }
    }
}
