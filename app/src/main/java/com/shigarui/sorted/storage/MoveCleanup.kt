package com.shigarui.sorted.storage

/**
 * The last step of a move, once everything was copied: removes only the source files that were copied and haven't
 * changed since they were scanned, then the source folders that ended up empty, deepest first, one at a time.
 *
 * A file that changed during the move (an emulator saving, a download finishing), a file that appeared after the
 * scan, or one that couldn't be deleted stays where it was, and so do the folders holding it. A move used to delete
 * the whole source folder after the copy, taking those files with it.
 */
object MoveCleanup {
    /** One source file as it was when it was scanned, before it was copied. */
    data class Copied(val path: String, val size: Long, val modifiedMs: Long)

    /** Collected while copying: every source folder walked (root first) and every source file copied. */
    class Manifest {
        val dirs = mutableListOf<String>()
        val files = mutableListOf<Copied>()
        fun dir(path: String) { dirs += path }
        fun copied(entry: FileEntry) { files += Copied(entry.path, entry.size, entry.modifiedMs) }
        fun copied(path: String, size: Long, modifiedMs: Long) { files += Copied(path, size, modifiedMs) }
    }

    /** [kept] source files stayed (changed, or couldn't be removed); [folderKept] a folder wasn't empty afterwards. */
    data class Result(val removed: Int, val kept: Int, val folderKept: Boolean) {
        /** Originals left behind, for the result line: kept files, or at least 1 when only a folder stayed. */
        val leftBehind: Int get() = if (kept > 0) kept else if (folderKept) 1 else 0
    }

    class Ops(
        val stat: suspend (String) -> FileEntry?,
        val deleteFile: suspend (String) -> Unit,
        val isEmptyDir: suspend (String) -> Boolean,
        val deleteEmptyDir: suspend (String) -> Unit,
    )

    /** Same size, and the same date when both sides know it. */
    fun unchanged(was: Copied, now: FileEntry?): Boolean =
        now != null && !now.isDir && now.size == was.size &&
            (was.modifiedMs <= 0L || now.modifiedMs <= 0L || now.modifiedMs == was.modifiedMs)

    /** Deepest folders first, so a parent is only tried once its subfolders are gone. */
    fun deepestFirst(dirs: List<String>): List<String> =
        dirs.distinct().sortedByDescending { d -> d.replace('\\', '/').trimEnd('/').count { it == '/' } }

    suspend fun run(manifest: Manifest, ops: Ops): Result {
        var removed = 0
        var kept = 0
        for (c in manifest.files) {
            val now = runCatching { ops.stat(c.path) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; null }
            when {
                now == null -> Unit // already gone
                !unchanged(c, now) -> kept++
                else -> runCatching { ops.deleteFile(c.path) }
                    .onSuccess { removed++ }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; kept++ }
            }
        }
        var folderKept = false
        for (d in deepestFirst(manifest.dirs)) {
            val empty = runCatching { ops.isEmptyDir(d) }.getOrDefault(false)
            if (!empty || runCatching { ops.deleteEmptyDir(d) }.isFailure) folderKept = true
        }
        return Result(removed, kept, folderKept)
    }

    /** Single file: removed only if it's still the file that was copied. Returns 1 if it was left in place. */
    suspend fun runOne(was: Copied, ops: Ops): Int =
        run(Manifest().apply { files += was }, ops).kept

    /** The result line's note, or "" when everything was removed. */
    fun note(leftBehind: Int): String = when (leftBehind) {
        0 -> ""
        1 -> "1 original left in place (it changed or was added during the move)"
        else -> "$leftBehind originals left in place (they changed or were added during the move)"
    }
}
