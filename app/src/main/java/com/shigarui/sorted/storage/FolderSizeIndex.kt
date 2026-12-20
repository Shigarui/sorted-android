package com.shigarui.sorted.storage

import android.content.Context
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class FolderSizeInfo(
    val bytes: Long,
    val fileCount: Int,
    val folderCount: Int,
    val computedAtMs: Long,
)

/**
 * Persistent, bottom-up recursive folder size indexer across Local, Shizuku (`/Android/data`, `/Android/obb`),
 * SAF, and NAS WebDAV. Caches every nested subfolder visited so browsing shows full folder sizes immediately.
 */
class FolderSizeIndex(
    private val ctx: Context,
    private val nas: NasClient,
    private val remote: ConnectionManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Semaphore(3)
    private val cacheFile = File(ctx.filesDir, "folder_size_index.tsv")

    private val map = ConcurrentHashMap<String, FolderSizeInfo>()
    // Publish registration and completion atomically, even for a single remaining scan.
    @Synchronized
    private fun markScanning(key: String, start: Boolean): Boolean {
        val current = _scanning.value
        if (start == (key in current)) return false
        _scanning.value = if (start) current + key else current - key
        return true
    }

    private val _sizes = MutableStateFlow<Map<String, FolderSizeInfo>>(emptyMap())
    val sizes: StateFlow<Map<String, FolderSizeInfo>> = _sizes

    private val _scanning = MutableStateFlow<Set<String>>(emptySet())
    val scanning: StateFlow<Set<String>> = _scanning

    @Volatile private var dirty = false

    fun loadAsync() {
        scope.launch {
            runCatching {
                if (cacheFile.exists()) {
                    val decoded = decode(cacheFile.readText(Charsets.UTF_8))
                    map.putAll(decoded)
                    publish()
                    AppLog.i("Index", "Loaded ${decoded.size} cached folder size(s)")
                }
            }.onFailure { AppLog.w("Index", "Couldn't load folder index: ${it.message}") }
        }
    }

    fun get(storage: StorageType, path: String): FolderSizeInfo? = map[keyOf(storage, path)]

    /** Queues visible folders for background recursive size indexing; skips recently indexed folders unless [force] is true. */
    fun indexFolders(entries: List<FileEntry>, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val folders = entries.filter { it.isDir }
        if (folders.isEmpty()) return

        for (entry in folders) {
            val k = keyOf(entry.storage, entry.path)
            if (!force) {
                val existing = map[k]
                if (existing != null && now - existing.computedAtMs < FRESH_MS) continue
            }
            if (!markScanning(k, true)) continue

            scope.launch {
                try {
                    gate.withPermit {
                        computeFolder(entry)
                    }
                } catch (e: Exception) {
                    AppLog.w("Index", "Size index skipped for ${entry.storage}:${entry.path}: ${e.message}")
                } finally {
                    markScanning(k, false)
                    scheduleFlush()
                }
            }
        }
    }

    /** Invalidates [path] and its ancestors so modified folders re-index accurately. */
    fun invalidate(storage: StorageType, path: String) {
        val norm = SortRuleEntity.normalizeKeyPath(storage, path)
        map.remove(keyOf(storage, norm))
        if (storage != StorageType.SAF) {
            var p = norm
            while (p.length > 1) {
                val parent = FilePaths.parent(p)
                if (parent == p) break
                map.remove(keyOf(storage, parent))
                p = parent
            }
        }
        dirty = true
        publish()
    }

    fun clearAll() {
        map.clear()
        dirty = true
        publish()
        scope.launch { runCatching { cacheFile.delete() } }
    }

    private suspend fun computeFolder(entry: FileEntry) {
        val now = System.currentTimeMillis()
        when (entry.storage) {
            StorageType.LOCAL -> {
                if (ShizukuBridge.isProtectedAndroidDir(entry.path)) {
                    if (!ShizukuBridge.isReadyFor(entry.path)) return
                    val (files, bytes) = ShizukuBridge.statSummary(entry.path)
                    put(StorageType.LOCAL, entry.path, FolderSizeInfo(bytes, files, 0, now))
                } else {
                    walkLocalBottomUp(File(entry.path), 0, now)
                }
            }
            StorageType.NAS_WEBDAV -> {
                walkNasBottomUp(entry.path, 0, now)
            }
            StorageType.REMOTE -> {
                // The connections list itself has no size; folders inside a connection do.
                if (RemotePaths.split(entry.path).first.isNotEmpty()) {
                    walkRemoteBottomUp(entry.path, 0, now)
                }
            }
            StorageType.SAF -> {
                val (bytes, files, folders) = walkSaf(entry.path, 0)
                put(StorageType.SAF, entry.path, FolderSizeInfo(bytes, files, folders, now))
            }
        }
    }

    /** Bottom-up local walk: caches EVERY nested subfolder visited in one pass. */
    private fun walkLocalBottomUp(dir: File, depth: Int, now: Long): FolderSizeInfo {
        if (!dir.exists() || !dir.isDirectory || depth > MAX_DEPTH) {
            return FolderSizeInfo(0L, 0, 0, now)
        }
        val children = dir.listFiles() ?: return FolderSizeInfo(0L, 0, 0, now)
        var bytes = 0L
        var files = 0
        var folders = 0
        for (child in children) {
            if (child.isDirectory) {
                // Avoid diving into Android/data from unprivileged walk; Shizuku handles it when opened directly
                if (ShizukuBridge.isProtectedAndroidDir(child.absolutePath)) {
                    folders++
                    continue
                }
                folders++
                val sub = walkLocalBottomUp(child, depth + 1, now)
                bytes += sub.bytes
                files += sub.fileCount
                folders += sub.folderCount
            } else {
                files++
                bytes += child.length()
            }
        }
        val info = FolderSizeInfo(bytes, files, folders, now)
        put(StorageType.LOCAL, dir.absolutePath, info)
        return info
    }

    /** Bottom-up NAS WebDAV walk: skips Synology system dirs (`#recycle`, `@eaDir`) and caches every nested folder. */
    private suspend fun walkNasBottomUp(path: String, depth: Int, now: Long): FolderSizeInfo {
        if (depth > MAX_NAS_DEPTH) return FolderSizeInfo(0L, 0, 0, now)
        val children = nas.list(path)
        var bytes = 0L
        var files = 0
        var folders = 0
        for (child in children) {
            if (child.isDir) {
                if (child.name.startsWith("#") || child.name.startsWith("@")) continue
                folders++
                val sub = walkNasBottomUp(child.path, depth + 1, now)
                bytes += sub.bytes
                files += sub.fileCount
                folders += sub.folderCount
            } else {
                files++
                bytes += child.size.coerceAtLeast(0L)
            }
        }
        val info = FolderSizeInfo(bytes, files, folders, now)
        put(StorageType.NAS_WEBDAV, path, info)
        return info
    }

    /** Bottom-up walk of a saved connection (SFTP / FTP / WebDAV), same depth limit as the NAS. */
    private suspend fun walkRemoteBottomUp(path: String, depth: Int, now: Long): FolderSizeInfo {
        if (depth > MAX_NAS_DEPTH) return FolderSizeInfo(0L, 0, 0, now)
        var bytes = 0L
        var files = 0
        var folders = 0
        for (child in remote.list(path)) {
            if (child.isDir) {
                if (child.name.startsWith("#") || child.name.startsWith("@")) continue
                folders++
                val sub = walkRemoteBottomUp(child.path, depth + 1, now)
                bytes += sub.bytes
                files += sub.fileCount
                folders += sub.folderCount
            } else {
                files++
                bytes += child.size.coerceAtLeast(0L)
            }
        }
        val info = FolderSizeInfo(bytes, files, folders, now)
        put(StorageType.REMOTE, path, info)
        return info
    }

    private fun walkSaf(path: String, depth: Int): Triple<Long, Int, Int> {
        if (depth > MAX_DEPTH) return Triple(0L, 0, 0)
        var bytes = 0L
        var files = 0
        var folders = 0
        for (child in LocalStorage.listSaf(ctx, path)) {
            if (child.isDir) {
                folders++
                val (b, f, d) = walkSaf(child.path, depth + 1)
                bytes += b; files += f; folders += d
            } else {
                files++
                bytes += child.size
            }
        }
        return Triple(bytes, files, folders)
    }

    private fun put(storage: StorageType, path: String, info: FolderSizeInfo) {
        map[keyOf(storage, path)] = info
        dirty = true
    }

    private val flushQueued = java.util.concurrent.atomic.AtomicBoolean()
    private fun scheduleFlush() {
        if (flushQueued.compareAndSet(false, true)) scope.launch {
            kotlinx.coroutines.delay(750)
            flushQueued.set(false)
            publish()
            persistIfDirty()
        }
    }

    private fun publish() {
        _sizes.value = HashMap(map)
    }

    @Synchronized
    private fun persistIfDirty() {
        if (!dirty) return
        dirty = false
        runCatching {
            val snapshot = HashMap(map)
            cacheFile.writeText(encode(snapshot), Charsets.UTF_8)
        }
    }

    companion object {
        private const val FRESH_MS = 5L * 60L * 1000L // 5 minutes
        private const val MAX_DEPTH = 12
        private const val MAX_NAS_DEPTH = 8

        fun keyOf(storage: StorageType, path: String): String =
            SortRuleEntity.folderKeyOf(storage, path)

        fun encode(entries: Map<String, FolderSizeInfo>): String {
            val sb = StringBuilder()
            for ((k, v) in entries) {
                val safeKey = k.replace('\t', ' ').replace('\n', ' ')
                sb.append(safeKey).append('\t')
                    .append(v.bytes).append('\t')
                    .append(v.fileCount).append('\t')
                    .append(v.folderCount).append('\t')
                    .append(v.computedAtMs).append('\n')
            }
            return sb.toString()
        }

        fun decode(raw: String): Map<String, FolderSizeInfo> {
            val out = LinkedHashMap<String, FolderSizeInfo>()
            for (line in raw.lineSequence()) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                if (parts.size < 5) continue
                val bytes = parts[1].toLongOrNull() ?: continue
                val files = parts[2].toIntOrNull() ?: 0
                val folders = parts[3].toIntOrNull() ?: 0
                val at = parts[4].toLongOrNull() ?: 0L
                out[parts[0]] = FolderSizeInfo(bytes, files, folders, at)
            }
            return out
        }
    }
}
