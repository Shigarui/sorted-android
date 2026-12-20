package com.shigarui.sorted.rules

import android.os.FileObserver
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.Prefs
import com.shigarui.sorted.data.SortedRepo
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.storage.FileEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Watches enabled local folders with Android's [FileObserver] (`CLOSE_WRITE | MOVED_TO`)
 * so files matching INSTANT rules are sorted seconds after landing.
 */
class InstantFolderWatcher(
    private val repo: SortedRepo,
    private val executor: RuleExecutor,
    private val prefs: Prefs,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val observers = ConcurrentHashMap<String, FileObserver>()
    private val debounceJobs = ConcurrentHashMap<String, Job>()

    fun refreshAsync() {
        scope.launch { refresh() }
    }

    private val epoch = java.util.concurrent.atomic.AtomicLong()
    private val refreshLock = kotlinx.coroutines.sync.Mutex()
    suspend fun refresh() {
        refreshLock.lock()
        try { rebuild() } finally { refreshLock.unlock() }
    }

    private suspend fun rebuild() {
        if (!prefs.instantWatchEnabled) return stopAll()

        val generation = epoch.get()
        val rules = repo.getRules().filter { it.enabled && it.srcStorage == StorageType.LOCAL && it.trigger == TriggerMode.INSTANT }
        val configs = repo.getFolderConfigs().associateBy { it.folderKey }

        val foldersToWatch = rules
            .filter { r ->
                val cfg = configs[r.folderKey()]
                (cfg?.autoSortEnabled ?: true) && (cfg?.watchInstant ?: true)
            }
            .map { it.sourcePath.trimEnd('/') }
            .distinct()

        for (path in observers.keys.toList() - foldersToWatch.toSet()) observers.remove(path)?.stopWatching()
        for (dirPath in foldersToWatch) {
            if (observers.containsKey(dirPath)) continue
            val dir = File(dirPath)
            if (!dir.exists() || !dir.isDirectory) continue
            try {
                val mask = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO
                val observer = object : FileObserver(dir, mask) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path.isNullOrBlank()) return
                        val target = File(dir, path)
                        scheduleHandle(target)
                    }
                }
                observer.startWatching()
                observers[dirPath] = observer
                if (!prefs.instantWatchEnabled || generation != epoch.get()) {
                    if (observers.remove(dirPath, observer)) observer.stopWatching()
                }
            } catch (e: Exception) {
                AppLog.w("Watcher", "Could not watch $dirPath: ${e.message}")
            }
        }
        AppLog.i("Watcher", "Watching ${observers.size} local folder(s) for instant auto-sort")
    }

    private fun scheduleHandle(file: File) {
        val key = file.absolutePath
        debounceJobs.remove(key)?.cancel()
        debounceJobs[key] = scope.launch {
            delay(1_200L) // allow browser/download manager to finish writing
            if (!debounceJobs.remove(key, coroutineContext[kotlinx.coroutines.Job]!!)) return@launch
            if (!prefs.instantWatchEnabled || key.substringBeforeLast("/") !in observers.keys || !file.exists() || file.isDirectory) return@launch
            val entry = FileEntry(
                storage = StorageType.LOCAL,
                path = file.absolutePath,
                name = file.name,
                isDir = false,
                size = file.length(),
                modifiedMs = file.lastModified(),
            )
            val result = executor.handleLandedFile(entry) { prefs.instantWatchEnabled && observers.containsKey(file.parent.orEmpty()) }
            if (result != null) {
                AppLog.i("Watcher", "Instant sort ${file.name} -> $result")
            }
        }
    }

    fun stopAll() {
        epoch.incrementAndGet()
        debounceJobs.values.forEach { it.cancel() }
        debounceJobs.clear()
        observers.values.forEach { runCatching { it.stopWatching() } }
        observers.clear()
    }
}
