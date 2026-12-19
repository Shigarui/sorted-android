package com.shigarui.sorted.data

import com.shigarui.sorted.storage.FileEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.TimeUnit

/** Only run after a new Android/data ZIP has been saved and its size checked. */
internal object BackupRetention {
    val range = 1..3650

    data class Zip(val name: String, val modifiedMs: Long, val id: Long = 0)

    /** Only this installation's tagged ZIPs qualify. Older untagged ZIPs remain restorable. */
    fun cloudFiles(folder: String, entries: List<FileEntry>, saved: String, keepNewest: Int): List<Zip> {
        require(keepNewest >= 1)
        val tag = requireNotNull(DataBackups.tagOf(saved))
        val ours = entries.filter {
            !it.isDir && it.path == "$folder/${it.name}" && DataBackups.tagOf(it.name) == tag
        }.distinctBy { it.name }
        // A stale listing must not cause cleanup before the new upload appears.
        check(ours.any { it.name == saved })
        // The verified upload counts as one even if the provider clock is wrong.
        // Unknown dates are reported separately and never count toward the remaining minimum.
        val (unknown, dated) = ours.partition { it.modifiedMs <= 0 }
        val eligible = dated.filter { it.name != saved }
            .sortedWith(compareByDescending<FileEntry> { it.modifiedMs }.thenByDescending { it.name })
            .drop(keepNewest - 1)
        return (unknown + eligible).map { Zip(it.name, it.modifiedMs) }
    }

    suspend fun run(
        days: Int,
        saved: String,
        now: Long = System.currentTimeMillis(),
        list: suspend () -> List<Zip>,
        delete: suspend (Zip) -> Unit,
    ): String {
        if (days !in range) return ""
        val cutoff = now - TimeUnit.DAYS.toMillis(days.toLong())
        val entries = try {
            currentCoroutineContext().ensureActive()
            list()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return "Could not check old backups"
        }
        var removed = 0
        var failed = 0
        var undated = 0
        for (zip in entries) {
            currentCoroutineContext().ensureActive()
            if (!DataBackups.isBackup(zip.name)) continue
            if (zip.modifiedMs <= 0) {
                undated++
                continue
            }
            if (zip.name == saved || zip.modifiedMs >= cutoff) continue
            try {
                delete(zip)
                removed++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        return buildString {
            append("Old backups deleted · $removed")
            if (failed > 0) append(" · $failed could not be deleted")
            if (undated > 0) append(" · $undated skipped (unknown date)")
        }
    }
}
