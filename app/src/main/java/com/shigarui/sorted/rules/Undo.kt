package com.shigarui.sorted.rules

import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.AuditLogEntity
import com.shigarui.sorted.data.AuditStatus
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.TransferOutcome
import com.shigarui.sorted.storage.Trash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Reverses what a rule did, from its Activity entry. Phone storage only (the log doesn't record which NAS or
 * connection a path belonged to).
 *  - Moved: moved back to where it came from (a ` (restored)` name if something new is there now)
 *  - Copied: the copy goes to the trash
 *  - Extracted: the extracted folder goes to the trash (an archive deleted afterwards is in the trash too)
 *  - Deleted: restored from the trash
 * A file put back is held from rules for [com.shigarui.sorted.Prefs.UNDO_HOLD_DAYS] days, so an instant or scheduled
 * rule doesn't sort it straight away again.
 */
object Undo {
    private fun isPhonePath(p: String) = p.startsWith("/storage/") || p.startsWith("/sdcard/")

    fun canUndo(e: AuditLogEntity): Boolean = when (e.status) {
        AuditStatus.MOVED.name -> isPhonePath(e.sourcePath) && isPhonePath(e.destPath)
        AuditStatus.EXTRACTED.name -> isPhonePath(e.destPath) && e.detail.startsWith("New folder · ")
        // A sync update replaced an earlier copy. Trashing it would not restore that version.
        AuditStatus.COPIED.name -> !RuleAction.parse(e.action).isSync && isPhonePath(e.destPath)
        AuditStatus.DELETED.name -> e.destPath.contains("/${Trash.DIR_NAME}/")
        else -> false
    }

    /** Undoes [e], marks it Undone in the log and returns a short message for the user. */
    suspend fun undo(e: AuditLogEntity): String = withContext(Dispatchers.IO) {
        if (!canUndo(e)) throw IOException("This entry can't be undone")
        val msg = when (e.status) {
            AuditStatus.MOVED.name -> moveBack(e)
            AuditStatus.COPIED.name, AuditStatus.EXTRACTED.name -> {
                val f = File(e.destPath)
                if (!f.exists()) throw IOException("${f.name} is already gone")
                val entry = FileEntry(StorageType.LOCAL, f.absolutePath, f.name, f.isDirectory, f.length(), f.lastModified())
                val trashed = App.storage.delete(entry)
                if (trashed != null) "Moved ${f.name} to the trash" else "Deleted ${f.name}"
            }
            else -> {
                val item = App.storage.findTrashItem(e.destPath)
                    ?: throw IOException("${e.fileName} is no longer in the trash (or its drive isn't plugged in)")
                val back = App.storage.restoreFromTrash(item)
                App.prefs.holdFromRules(back)
                App.fileIndex.touch(back)
                "Restored to ${FilePaths.parent(back)}"
            }
        }
        App.repo.markUndone(e, msg)
        AppLog.i("Undo", "${e.status} ${e.fileName}: $msg")
        msg
    }

    private suspend fun moveBack(e: AuditLogEntity): String {
        val now = File(e.destPath)
        if (!now.exists()) throw IOException("${now.name} isn't at ${now.parent} any more")
        val original = File(e.sourcePath)
        val parent = original.parentFile ?: throw IOException("No folder to move back into")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Could not recreate ${parent.absolutePath}")
        val target = if (original.exists()) Trash.freeName(parent, original.name) else original
        App.prefs.holdFromRules(target.absolutePath) // before the rename, so the folder watcher never sees it unheld
        val back = if (runCatching { java.nio.file.Files.move(now.toPath(), target.toPath()) }.isSuccess) {
            target.absolutePath
        } else {
            // Different volumes (SD card <-> phone): copy back, then remove the moved copy
            when (val out = App.storage.transferFile(StorageType.LOCAL, now.absolutePath, StorageType.LOCAL, parent.absolutePath, RuleAction.MOVE, ConflictPolicy.RENAME)) {
                is TransferOutcome.Completed -> out.destPath
                is TransferOutcome.Skipped -> throw IOException(out.reason)
            }
        }
        App.prefs.holdFromRules(back)
        App.fileIndex.touch(now.absolutePath)
        App.fileIndex.touch(back)
        return "Moved back to ${parent.absolutePath}"
    }
}
