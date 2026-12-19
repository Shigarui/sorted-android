package com.shigarui.sorted.storage

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Lists every file under a folder, one folder at a time, for storages that only list one level
 * (NAS, connections, picked SAF folders) and for phone storage. Used by rules with "Include subfolders".
 *
 * - Goes [MAX_DEPTH] levels deep (enough for any real folder tree; stops symlink loops).
 * - Never walks into Sorted's own trash (`.SortedTrash`), so a "delete all files" rule can't empty it.
 * - Stops after [maxFolders] folders so a rule on a huge share can't run forever.
 * - A folder that fails to list is skipped (the rest still runs).
 * Folders themselves are never returned: rules only act on files.
 */
object RecursiveWalk {
    const val MAX_DEPTH = 32
    const val MAX_FOLDERS = 20_000

    fun skipFolder(name: String): Boolean = name == Trash.DIR_NAME

    suspend fun files(
        rootPath: String,
        maxDepth: Int = MAX_DEPTH,
        maxFolders: Int = MAX_FOLDERS,
        listOne: suspend (String) -> List<FileEntry>,
    ): List<FileEntry> {
        val out = ArrayList<FileEntry>()
        visitFiles(rootPath, maxDepth, maxFolders, listOne) { out += it }
        return out
    }

    /** Stream files to a counter without retaining a whole share. False means some folders were skipped. */
    suspend fun visitFiles(
        rootPath: String,
        maxDepth: Int = MAX_DEPTH,
        maxFolders: Int = MAX_FOLDERS,
        listOne: suspend (String) -> List<FileEntry>,
        visit: (FileEntry) -> Unit,
    ): Boolean {
        var complete = true
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.addLast(rootPath to 0)
        var folders = 0
        while (queue.isNotEmpty() && folders < maxFolders) {
            currentCoroutineContext().ensureActive()
            val (dir, depth) = queue.removeFirst()
            folders++
            val children = try {
                listOne(dir)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (depth == 0) throw e // the rule's own folder must list, or the caller logs it
                complete = false
                continue
            }
            for (c in children) {
                if (c.isDir) {
                    if (skipFolder(c.name)) continue
                    if (depth < maxDepth && folders + queue.size < maxFolders) queue.addLast(c.path to depth + 1)
                    else complete = false
                } else {
                    visit(c)
                }
            }
        }
        return complete
    }
}
