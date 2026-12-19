package com.shigarui.sorted.storage

import com.shigarui.sorted.AppLog
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Write-ahead record of every "temporary file, then swap it in" write on storage that can't replace a file in one step
 * (SFTP, FTP, picked folders, Android/data through the helper). Each entry names its owner (which connection or
 * folder), the target, and the operation's own temporary and parked names, and says how far the swap got. If Sorted
 * is killed halfway, [PartialWrite.recover] uses it to put the old file back or finish the clean-up, touching only
 * the files this operation created. Kept in a small file in app storage, written before each risky step.
 */
object SwapJournal {
    enum class Phase { WRITING, PARKED }

    data class Entry(
        val id: String,
        val owner: String,
        val dest: String,
        val partial: String,
        val backup: String,
        val phase: Phase,
        val startedAt: Long,
        /** True once the user was told it's waiting (so Activity gets one line, not one per start). */
        val announced: Boolean = false,
    )

    enum class Result { CLEANED, RESTORED, FINISHED, AMBIGUOUS }

    /** Told about each recovery (StorageRouter writes it to Activity). */
    @Volatile var onRecovered: ((Entry, Result) -> Unit)? = null

    private val entries = LinkedHashMap<String, Entry>()
    /** Swaps still running in this process: never "recovered" from under a live job. */
    private val live = HashSet<String>()
    @Volatile private var file: File? = null

    fun init(f: File) = synchronized(entries) {
        file = f
        entries.clear()
        live.clear() // a fresh start: nothing from the file is running
        runCatching {
            if (f.exists()) f.readLines().filter { it.isNotBlank() }.mapNotNull(::decode).forEach { entries[it.id] = it }
        }.onFailure { AppLog.w("SwapJournal", "Couldn't read ${f.name}: ${it.message}") }
    }

    fun begin(owner: String, dest: String, partial: String, backup: String): String = synchronized(entries) {
        val e = Entry(TargetLocks.newOpId() + TargetLocks.newOpId(), owner, dest, partial, backup, Phase.WRITING, System.currentTimeMillis())
        entries[e.id] = e
        live += e.id
        save()
        e.id
    }

    fun phase(id: String): Phase? = synchronized(entries) { entries[id]?.phase }

    fun setPhase(id: String, phase: Phase) = synchronized(entries) {
        entries[id]?.let { if (it.phase != phase) { entries[id] = it.copy(phase = phase); save() } }
    }

    fun markAnnounced(id: String) = synchronized(entries) {
        entries[id]?.let { if (!it.announced) { entries[id] = it.copy(announced = true); save() } }
    }

    fun end(id: String) = synchronized(entries) { live -= id; if (entries.remove(id) != null) save() }

    /** The job behind [id] stopped; if it's still journaled (an old file couldn't be put back), recovery may take it. */
    fun release(id: String) = synchronized(entries) { live -= id }

    /** Unfinished swaps, oldest first, optionally only one owner's (and not [except], the caller's own). */
    fun pending(owner: String? = null, except: String? = null): List<Entry> = synchronized(entries) {
        entries.values.filter { (owner == null || it.owner == owner) && it.id != except && it.id !in live }
    }

    private fun save() {
        val f = file ?: return
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(entries.values.joinToString("\n", transform = ::encode))
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw java.io.IOException("rename failed") }
        } catch (e: Exception) {
            AppLog.w("SwapJournal", "Couldn't save: ${e.message}")
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")

    internal fun encode(e: Entry) = listOf(e.id, e.owner, e.dest, e.partial, e.backup, e.phase.name, e.startedAt.toString(), e.announced.toString())
        .joinToString("\t") { enc(it) }

    internal fun decode(line: String): Entry? = runCatching {
        val p = line.split('\t').map(::dec)
        Entry(p[0], p[1], p[2], p[3], p[4], Phase.valueOf(p[5]), p[6].toLong(), p.getOrNull(7) == "true")
    }.getOrNull()
}
