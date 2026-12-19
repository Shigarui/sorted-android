package com.shigarui.sorted.storage

import android.content.Context
import android.os.Environment
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Everything-style filename index of phone storage (`/storage/emulated/0`, minus `Android/data` and `Android/obb`)
 * plus every SD card / USB drive that is plugged in ([StorageVolumes]). A drive is scanned when it arrives and
 * dropped from the index when it leaves, so search never lists files of a drive that isn't there.
 *
 * Names live in memory, so a search scans every file on the phone in milliseconds instead of walking folders.
 * A full scan runs at startup when the saved index is older than [STALE_MS]; between scans the index is kept fresh by
 * folder listings the panes load ([reconcileFolder]) and by every Activity entry rules write ([touch]).
 * Saved to `files/file_index.bin.gz` so it is ready right after a restart.
 */
class FileIndex(private val ctx: Context) {
    data class Status(val ready: Boolean, val building: Boolean, val count: Int, val builtAtMs: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var entries = HashMap<String, FileEntry>()
    private var builtAtMs = 0L
    private var buildJob: Job? = null
    private val driveLock = Mutex()
    private val _status = MutableStateFlow(Status(false, false, 0, 0L))
    val status: StateFlow<Status> = _status

    val root: String = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
    val isReady: Boolean get() = _status.value.ready
    private val file get() = File(ctx.filesDir, "file_index.bin.gz")

    /** Phone storage first, then each mounted drive. */
    private fun roots(): List<String> = listOf(root) + StorageVolumes.volumes.value.map { it.path.trimEnd('/') }

    fun covers(path: String): Boolean = covers(path, roots())

    private fun covers(path: String, roots: List<String>): Boolean {
        if (path == ALL) return true
        val p = path.trimEnd('/')
        val r = rootOf(p, roots) ?: return false
        return !excluded(p, r)
    }

    /** Scans a drive that just arrived and forgets one that left (no-op until the first index is ready). */
    fun volumesChanged() {
        if (!isReady) return
        scope.launch { syncDrives() }
    }

    private suspend fun syncDrives() = driveLock.withLock<Unit>(null) {
        val live = roots()
        val drives = live.drop(1)
        val dropped = synchronized(lock) {
            val before = entries.size
            entries.keys.removeAll { p -> !p.startsWith("$root/") && drives.none { p.startsWith("$it/") } }
            before - entries.size
        }
        var added = 0
        for (d in drives) {
            if (!coroutineContext.isActive) break
            val has = synchronized(lock) { entries.keys.any { it.startsWith("$d/") } }
            if (has || !File(d).canRead()) continue
            val fresh = HashMap<String, FileEntry>()
            scanTree(d, d, fresh)
            synchronized(lock) { entries.putAll(fresh) }
            added += fresh.size
            AppLog.i("FileIndex", "Indexed drive $d: ${fresh.size} items")
        }
        if (dropped > 0 || added > 0) {
            publish()
            runCatching { save() }
        }
    }

    private fun scanTree(top: String, rootPath: String, into: MutableMap<String, FileEntry>) {
        fun walk(dir: File, depth: Int) {
            if (depth > 32 || into.size >= MAX_ENTRIES) return
            val children = dir.listFiles() ?: return
            for (f in children) {
                val path = f.absolutePath
                if (excluded(path, rootPath)) continue
                val isDir = f.isDirectory
                into[path] = FileEntry(StorageType.LOCAL, path, f.name, isDir, if (isDir) 0L else f.length(), f.lastModified())
                if (isDir) walk(f, depth + 1)
            }
        }
        walk(File(top), 0)
    }

    /** Loads the saved index, then rescans if it is stale or missing. */
    fun startAsync(hasAccess: () -> Boolean) {
        scope.launch {
            runCatching { load() }.onFailure { AppLog.w("FileIndex", "Saved index unreadable: ${it.message}") }
            if (!hasAccess()) return@launch
            // A rebuild already walks every mounted drive.
            if (needsRebuild(builtAtMs, System.currentTimeMillis())) rebuild()
            else runCatching { syncDrives() }
        }
    }

    fun rebuildAsync() {
        if (buildJob?.isActive == true) return
        buildJob = scope.launch { rebuild() }
    }

    private suspend fun rebuild() {
        publish(building = true)
        val started = System.currentTimeMillis()
        val fresh = HashMap<String, FileEntry>(entries.size.coerceAtLeast(16_384))
        try {
            val scannedRoots = roots()
            for ((i, r) in scannedRoots.withIndex()) {
                if (!coroutineContext.isActive) return
                if (i > 0 && !File(r).canRead()) continue // a drive Android lists but won't let Sorted read
                scanTree(r, r, fresh)
            }
            if (!coroutineContext.isActive) return
            if (fresh.size >= MAX_ENTRIES) AppLog.w("FileIndex", "Index stopped at $MAX_ENTRIES items; search may miss files")
            synchronized(lock) { entries = fresh; builtAtMs = System.currentTimeMillis() }
            AppLog.i("FileIndex", "Indexed ${fresh.size} items in ${System.currentTimeMillis() - started} ms")
            save()
            if (roots() != scannedRoots) syncDrives()
        } catch (e: Exception) {
            AppLog.w("FileIndex", "Index scan failed: ${e.message}")
        } finally {
            publish(building = false, ready = builtAtMs > 0)
        }
    }

    /**
     * Searches the index under [rootPath] (subfolders included), or phone storage and every plugged-in drive for [ALL].
     * Stale hits whose file is gone are dropped
     * from the index on the way out.
     */
    fun search(query: SearchQuery, rootPath: String, maxResults: Int = 1000): List<FileEntry> {
        if (query.isEmpty) return emptyList()
        val everywhere = rootPath == ALL
        val prefix = rootPath.trimEnd('/') + "/"
        val hint = query.nameHint
        val hits = ArrayList<FileEntry>()
        synchronized(lock) {
            for (e in entries.values) {
                if (!everywhere && !e.path.startsWith(prefix)) continue
                if (hint.isNotEmpty() && !SearchQuery.fold(e.name).contains(hint)) continue
                if (query.matches(e)) {
                    hits += e
                    if (hits.size >= maxResults) break
                }
            }
        }
        val gone = hits.filter { !File(it.path).exists() }
        if (gone.isNotEmpty()) synchronized(lock) { gone.forEach { entries.remove(it.path) } }
        return if (gone.isEmpty()) hits else hits - gone.toSet()
    }

    /** Replaces the direct children of [dirPath] with a fresh listing (and drops anything under removed folders). */
    fun reconcileFolder(dirPath: String, children: List<FileEntry>) {
        if (!isReady) return
        val roots = roots()
        if (!covers(dirPath, roots)) return
        val fresh = HashMap<String, FileEntry>()
        for (child in children) {
            if (child.storage == StorageType.LOCAL && covers(child.path, roots)) fresh[child.path] = child
        }
        synchronized(lock) { reconcileEntries(entries, dirPath, fresh) }
        publish()
    }

    /** Re-reads one path (file or folder) after Sorted moved, copied, deleted or restored it. */
    fun touch(path: String) {
        if (!isReady || !path.startsWith("/") || !covers(path)) return
        scope.launch {
            val f = File(path)
            synchronized(lock) {
                if (!f.exists()) removeTree(entries, path)
                else {
                    val isDir = f.isDirectory
                    if (!isDir && entries[f.absolutePath]?.isDir == true) removeTree(entries, f.absolutePath)
                    entries[f.absolutePath] = FileEntry(StorageType.LOCAL, f.absolutePath, f.name, isDir, if (isDir) 0L else f.length(), f.lastModified())
                }
            }
            if (f.isDirectory) LocalStorage.listLocal(f.absolutePath).let { reconcileFolder(f.absolutePath, it) }
            publish()
        }
    }

    private fun publish(building: Boolean = _status.value.building, ready: Boolean = _status.value.ready) {
        val count = synchronized(lock) { entries.size }
        _status.value = Status(ready, building, count, builtAtMs)
    }

    @Synchronized
    private fun save() {
        val snapshot = synchronized(lock) { ArrayList(entries.values) to builtAtMs }
        val tmp = File(file.path + ".tmp")
        DataOutputStream(GZIPOutputStream(tmp.outputStream().buffered(256 * 1024))).use { out ->
            out.writeInt(FORMAT)
            out.writeLong(snapshot.second)
            out.writeInt(snapshot.first.size)
            for (e in snapshot.first) {
                out.writeUTF(e.path)
                out.writeBoolean(e.isDir)
                out.writeLong(e.size)
                out.writeLong(e.modifiedMs)
            }
        }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun load() {
        if (!file.exists()) return
        DataInputStream(GZIPInputStream(file.inputStream().buffered(256 * 1024))).use { inp ->
            if (inp.readInt() != FORMAT) return
            val at = inp.readLong()
            val n = inp.readInt()
            val map = HashMap<String, FileEntry>(n + 16)
            repeat(n) {
                val path = inp.readUTF()
                val isDir = inp.readBoolean()
                val size = inp.readLong()
                val mod = inp.readLong()
                map[path] = FileEntry(StorageType.LOCAL, path, FilePaths.name(path), isDir, size, mod)
            }
            synchronized(lock) { entries = map; builtAtMs = at }
        }
        publish(ready = true)
        AppLog.i("FileIndex", "Loaded ${entries.size} indexed items")
    }

    companion object {
        /** One pass for direct children, one more only if folders disappeared or became files. */
        internal fun reconcileEntries(index: MutableMap<String, FileEntry>, dir: String, fresh: Map<String, FileEntry>) {
            val prefix = dir.trimEnd('/') + "/"
            val removedDirs = HashSet<String>()
            index.values.removeAll { entry ->
                val path = entry.path
                if (!path.startsWith(prefix) || path.indexOf('/', prefix.length) >= 0) return@removeAll false
                val replacement = fresh[path]
                if (entry.isDir && replacement?.isDir != true) removedDirs.add(path)
                replacement == null
            }
            if (removedDirs.isNotEmpty()) {
                index.keys.removeAll { path ->
                    if (!path.startsWith(prefix)) return@removeAll false
                    val end = path.indexOf('/', prefix.length)
                    end >= 0 && path.substring(0, end) in removedDirs
                }
            }
            index.putAll(fresh)
        }

        internal fun removeTree(index: MutableMap<String, FileEntry>, path: String) {
            // An unindexed folder may still have indexed descendants. Only a known file is a leaf.
            if (index.remove(path)?.isDir == false) return
            val prefix = "$path/"
            index.keys.removeAll { it.startsWith(prefix) }
        }

        private const val FORMAT = 1
        const val STALE_MS = 30 * 60_000L

        internal fun needsRebuild(builtAtMs: Long, nowMs: Long): Boolean =
            builtAtMs == 0L || nowMs - builtAtMs > STALE_MS

        /** Search root meaning "phone storage and every plugged-in drive". */
        const val ALL = "*"

        /** Stops a huge drive from filling the heap; the rest is still found by searching "This folder". */
        const val MAX_ENTRIES = 600_000

        /** The root (phone storage or a drive) that owns [path], or null if it is on none of them. */
        fun rootOf(path: String, roots: List<String>): String? {
            val p = path.trimEnd('/')
            for (root in roots) {
                val r = root.trimEnd('/')
                if (p.startsWith(r) && (p.length == r.length || p[r.length] == '/')) return r
            }
            return null
        }

        /** Folders the index never lists: other apps' data, and Sorted's own trash. Same rule on every drive. */
        fun excluded(path: String, rootPath: String): Boolean {
            val rel = path.removePrefix(rootPath).lowercase()
            return rel.startsWith("/android/data") || rel.startsWith("/android/obb") ||
                rel.startsWith("/" + Trash.DIR_NAME.lowercase())
        }
    }
}
