package com.shigarui.sorted.storage

import com.shigarui.sorted.games.DiscAction
import com.shigarui.sorted.games.DiscPreset
import com.shigarui.sorted.games.DiscTools

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.MainActivity
import com.shigarui.sorted.R
import com.shigarui.sorted.data.AuditLogEntity
import com.shigarui.sorted.data.AuditStatus
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.FailedTransferEntity
import com.shigarui.sorted.data.QueueStatus
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue

data class ClipboardState(
    val items: List<FileEntry>,
    val action: RuleAction, // RuleAction.MOVE = Cut, RuleAction.COPY = Copy
) {
    val isCut: Boolean get() = action == RuleAction.MOVE
    val summary: String
        get() {
            val verb = if (isCut) "Cut" else "Copied"
            return if (items.size == 1) "$verb: ${items.first().name}" else "$verb: ${items.size} items"
        }
}

/** App-scoped Cut / Copy clipboard so you can cut items, back up several folders, and paste anywhere. */
object FileClipboard {
    private val _state = MutableStateFlow<ClipboardState?>(null)
    val state: StateFlow<ClipboardState?> = _state

    fun cut(items: List<FileEntry>) {
        if (items.isEmpty()) return
        _state.value = ClipboardState(items.toList(), RuleAction.MOVE)
    }

    fun copy(items: List<FileEntry>) {
        if (items.isEmpty()) return
        _state.value = ClipboardState(items.toList(), RuleAction.COPY)
    }

    fun clear() {
        _state.value = null
    }
}

sealed interface TransferJob

data class DiscJob(val source: java.io.File, val action: DiscAction, val preset: DiscPreset) : TransferJob

data class TransferJobRequest(
    val files: List<FileEntry>,
    val destStorage: StorageType,
    val destPath: String,
    val action: RuleAction,
    val conflict: ConflictPolicy = ConflictPolicy.RENAME,
) : TransferJob

data class ExtractJobRequest(
    val archivePath: String,
    val destDir: String,
    val conflict: ConflictPolicy = ConflictPolicy.RENAME,
) : TransferJob

data class ZipJobRequest(
    val sourcePaths: List<String>,
    val destZipPath: String,
) : TransferJob

data class ActiveTransferState(
    val title: String,
    val progress: TransferProgress,
    val queuedBatches: Int = 0,
)

data class TransferDoneEvent(
    val message: String,
    val affectedPaths: List<Pair<StorageType, String>>,
)

/**
 * Application-scoped transfer queue + optional NAS background keep-alive controller.
 * Survives screen rotation, fold/unfold, tab switches, and screen lock (via [TransferService]).
 */
object TransferManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ConcurrentLinkedQueue<TransferJob>()

    private val _active = MutableStateFlow<ActiveTransferState?>(null)
    val active: StateFlow<ActiveTransferState?> = _active

    private val _events = MutableSharedFlow<TransferDoneEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<TransferDoneEvent> = _events

    private val _keepAliveActive = MutableStateFlow(false)
    val keepAliveActive: StateFlow<Boolean> = _keepAliveActive

    @Volatile private var currentJob: Job? = null

    fun hasWork(): Boolean = queue.isNotEmpty() || _active.value != null

    fun syncKeepAlive(ctx: Context) {
        val want = App.prefs.keepNasAliveInBackground && App.prefs.nasConfigured
        _keepAliveActive.value = want
        if (want) {
            startServiceSafely(ctx, TransferService.ACTION_KEEP_ALIVE)
        } else if (!hasWork()) {
            ctx.applicationContext.stopService(Intent(ctx.applicationContext, TransferService::class.java))
        }
    }

    fun stopKeepAlive(ctx: Context) {
        App.prefs.keepNasAliveInBackground = false
        _keepAliveActive.value = false
        if (!hasWork()) {
            ctx.applicationContext.stopService(Intent(ctx.applicationContext, TransferService::class.java))
        }
    }

    fun enqueue(ctx: Context, request: TransferJob) {
        if (request is TransferJobRequest && request.files.isEmpty()) return
        queue.add(request)
        _active.value?.let { cur -> _active.value = cur.copy(queuedBatches = queue.size) }
        val started = startServiceSafely(ctx, null)
        if (!started) {
            scope.launch { drain() }
        }
    }

    private fun startServiceSafely(ctx: Context, action: String?): Boolean {
        return runCatching {
            val intent = Intent(ctx.applicationContext, TransferService::class.java).apply {
                if (action != null) this.action = action
            }
            ContextCompat.startForegroundService(ctx.applicationContext, intent)
            true
        }.onFailure { e ->
            AppLog.w("Transfer", "Foreground service start fallback: ${e.message}")
        }.getOrDefault(false)
    }

    fun cancelActive() {
        queue.clear()
        currentJob?.cancel()
        AppLog.i("Transfer", "User cancelled active transfer")
    }

    suspend fun drain() {
        while (true) {
            val req = queue.poll() ?: break
            val job = scope.launch {
                when (req) {
                    is TransferJobRequest -> executeBatch(req)
                    is ExtractJobRequest -> executeExtract(req)
                    is ZipJobRequest -> executeZip(req)
                    is DiscJob -> runArchiveJob(
                        req.action.label, req.source.name, "Checking disc…",
                        listOf(StorageType.LOCAL to FilePaths.parent(req.source.path)),
                    ) { cb ->
                        DiscTools.execute(req.source, req.action, { phase, done, total ->
                            cb.onFiles(0, 1, phase)
                            cb.onBytes(done, total)
                        }, cb.isCancelled, req.preset)
                    }
                }
            }
            currentJob = job
            job.join()
            currentJob = null
        }
        _active.value = null
    }

    private suspend fun executeBatch(req: TransferJobRequest) {
        val label = "Manual ${req.action.label}"
        val batchCount = req.files.size
        var ok = 0
        var fail = 0
        var kept = 0
        var cancelled = false
        val touched = mutableListOf<Pair<StorageType, String>>()
        touched += req.destStorage to req.destPath

        for ((idx, f) in req.files.withIndex()) {
            touched += f.storage to FilePaths.parent(f.path)
            val title = if (batchCount > 1) "${req.action.label} (${idx + 1}/$batchCount) · ${f.name}" else "${req.action.label} · ${f.name}"
            _active.value = ActiveTransferState(
                title = title,
                progress = TransferProgress(
                    doneItems = 0,
                    totalItems = if (f.isDir) 0 else 1,
                    bytesDone = 0L,
                    totalBytes = if (f.isDir) 0L else f.size.coerceAtLeast(0L),
                    currentName = f.name,
                    phase = if (f.isDir) "Scanning folder…" else "",
                ),
                queuedBatches = queue.size,
            )
            try {
                val outcome = App.storage.transferWithProgress(
                    srcType = f.storage,
                    srcPath = f.path,
                    destType = req.destStorage,
                    destDirPath = req.destPath,
                    action = req.action,
                    conflict = req.conflict,
                    onProgress = { p ->
                        _active.value = ActiveTransferState(title = title, progress = p, queuedBatches = queue.size)
                    },
                )
                when (outcome) {
                    is TransferOutcome.Completed -> {
                        ok++
                        kept += outcome.kept
                        val st = if (req.action == RuleAction.MOVE) AuditStatus.MOVED else AuditStatus.COPIED
                        AppLog.i("Files", "$label succeeded: ${f.name} (${outcome.itemCount} item(s)) -> ${req.destStorage}:${outcome.destPath}")
                        App.repo.logAudit(
                            AuditLogEntity(
                                ruleId = "manual",
                                ruleName = label,
                                sourcePath = f.path,
                                destPath = outcome.destPath,
                                fileName = f.name,
                                fileSize = f.size,
                                action = req.action.name,
                                status = st.name,
                                detail = (if (f.isDir) "Folder (${outcome.itemCount} file(s)) -> ${req.destStorage.label}" else "-> ${req.destStorage.label}") +
                                    MoveCleanup.note(outcome.kept).let { if (it.isEmpty()) "" else " · $it" },
                            )
                        )
                    }
                    is TransferOutcome.Skipped -> {
                        AppLog.i("Files", "$label skipped ${f.name}: ${outcome.reason}")
                        App.repo.logAudit(
                            AuditLogEntity(
                                ruleId = "manual",
                                ruleName = label,
                                sourcePath = f.path,
                                destPath = FilePaths.join(req.destPath, f.name),
                                fileName = f.name,
                                fileSize = f.size,
                                action = req.action.name,
                                status = AuditStatus.SKIPPED.name,
                                detail = outcome.reason,
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                // Cancel closes the NAS stream under a blocked read, which surfaces as an IOException:
                // still a cancel, not a failure to queue for retry.
                if (e is CancellationException || !currentCoroutineContext().isActive) {
                    cancelled = true
                    AppLog.w("Files", "$label cancelled during ${f.name}")
                    break
                }
                fail++
                val errMsg = e.message ?: e.javaClass.simpleName
                AppLog.e("Files", "$label failed for ${f.path} -> ${req.destStorage}:${req.destPath}: $errMsg", e)
                App.repo.logAudit(
                    AuditLogEntity(
                        ruleId = "manual",
                        ruleName = label,
                        sourcePath = f.path,
                        destPath = FilePaths.join(req.destPath, f.name),
                        fileName = f.name,
                        fileSize = f.size,
                        action = req.action.name,
                        status = AuditStatus.FAILED.name,
                        detail = errMsg,
                    )
                )
                App.repo.enqueueFailure(
                    FailedTransferEntity(
                        ruleId = "manual",
                        ruleName = label,
                        sourceType = f.storage.name,
                        sourcePath = f.path,
                        destType = req.destStorage.name,
                        destPath = req.destPath,
                        fileName = f.name,
                        fileSize = f.size,
                        action = req.action.name,
                        conflictPolicy = req.conflict.name,
                        errorMessage = errMsg,
                        status = QueueStatus.QUEUED.name,
                    )
                )
            }
        }

        for ((st, p) in touched.distinct()) {
            App.folderIndex.invalidate(st, p)
        }

        val keptNote = MoveCleanup.note(kept).let { if (it.isEmpty()) "" else " · $it" }
        val summary = when {
            cancelled -> "${req.action.label} cancelled"
            fail > 0 -> "${req.action.label}: $ok done, $fail failed (see Activity)$keptNote"
            else -> "${req.action.label}: $ok done$keptNote"
        }
        _events.tryEmit(TransferDoneEvent(summary, touched.distinct()))
    }

    private class ArchiveCallbacks(
        val onFiles: (Int, Int, String) -> Unit,
        val onBytes: (Long, Long) -> Unit,
        val isCancelled: () -> Boolean,
    )

    /** Runs an extract/zip job with banner + notification progress; [work] returns the success message. */
    private suspend fun runArchiveJob(
        verb: String,
        name: String,
        phase: String,
        touched: List<Pair<StorageType, String>>,
        work: (ArchiveCallbacks) -> String,
    ) {
        val title = "$verb · $name"
        val job = currentCoroutineContext()[Job]
        var files = 0
        var totalFiles = 0
        var currentName = name
        var bytesDone = 0L
        var totalBytes = 0L
        val meter = ProgressMeter(callback = { p -> _active.value = ActiveTransferState(title, p, queue.size) })
        meter.emit(0, 0, 0L, 0L, name, phase = phase, force = true)
        AppLog.i(verb, "$verb $name started")

        val callbacks = ArchiveCallbacks(
            onFiles = { d, t, f ->
                files = d; totalFiles = t; currentName = f
                meter.emit(files, totalFiles, bytesDone, totalBytes, currentName)
            },
            onBytes = { d, t ->
                bytesDone = d; totalBytes = t
                meter.emit(files, totalFiles, bytesDone, totalBytes, currentName)
            },
            isCancelled = { job?.isActive == false },
        )
        val summary = try {
            work(callbacks).also { AppLog.i(verb, it) }
        } catch (_: CancellationException) {
            AppLog.w(verb, "$verb of $name cancelled")
            "$verb cancelled"
        } catch (e: Exception) {
            AppLog.e(verb, "$verb of $name failed: ${e.message}", e)
            "$verb failed: ${e.message ?: e.javaClass.simpleName}"
        } catch (_: OutOfMemoryError) {
            AppLog.e(verb, "$verb of $name ran out of memory")
            "$verb failed: not enough memory for $name"
        }

        for ((st, p) in touched) App.folderIndex.invalidate(st, p)
        _events.tryEmit(TransferDoneEvent(summary, touched))
    }

    private suspend fun executeExtract(req: ExtractJobRequest) {
        val name = FilePaths.name(req.archivePath)
        runArchiveJob(
            verb = "Extract",
            name = name,
            phase = "Opening archive…",
            touched = listOf(StorageType.LOCAL to FilePaths.parent(req.destDir), StorageType.LOCAL to req.destDir),
        ) { cb ->
            val n = ArchiveFs.extractAll(
                archivePath = req.archivePath,
                destDir = req.destDir,
                conflict = req.conflict,
                onProgress = cb.onFiles,
                onBytes = cb.onBytes,
                isCancelled = cb.isCancelled,
            )
            "Extracted $n file(s) from $name to ${FilePaths.name(req.destDir)}"
        }
    }

    private suspend fun executeZip(req: ZipJobRequest) {
        val name = FilePaths.name(req.destZipPath)
        runArchiveJob(
            verb = "Zip",
            name = name,
            phase = "Scanning files…",
            touched = listOf(StorageType.LOCAL to FilePaths.parent(req.destZipPath)),
        ) { cb ->
            ArchiveFs.createZip(
                sourcePaths = req.sourcePaths,
                destZipPath = req.destZipPath,
                onProgress = cb.onFiles,
                onBytes = cb.onBytes,
                isCancelled = cb.isCancelled,
            )
            "Created $name"
        }
    }
}

/**
 * Foreground `dataSync` service holding CPU + Wi-Fi locks while transfers run, and optionally
 * keeping the NAS WebDAV connection warm in the background with a 25-second heartbeat.
 */
class TransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var runner: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                TransferManager.cancelActive()
                if (!TransferManager.keepAliveActive.value) {
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
            }
            ACTION_STOP_KEEP_ALIVE -> {
                TransferManager.stopKeepAlive(this)
                if (!TransferManager.hasWork()) {
                    stopSelfSafely()
                    return START_NOT_STICKY
                }
            }
        }

        ServiceCompat.startForeground(this, NOTE_ID, buildNotification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        acquireLocks()

        if (runner?.isActive != true) {
            runner = scope.launch {
                val updater = launch {
                    val nm = getSystemService(NotificationManager::class.java)
                    while (isActive) {
                        runCatching { nm.notify(NOTE_ID, buildNotification(this@TransferService)) }
                        delay(750L)
                    }
                }
                try {
                    var lastPingMs = 0L
                    while (TransferManager.hasWork() || TransferManager.keepAliveActive.value) {
                        if (TransferManager.hasWork()) {
                            TransferManager.drain()
                            lastPingMs = System.currentTimeMillis()
                        } else if (TransferManager.keepAliveActive.value) {
                            val now = System.currentTimeMillis()
                            if (now - lastPingMs >= HEARTBEAT_MS) {
                                App.nas.ping()
                                lastPingMs = System.currentTimeMillis()
                            }
                            delay(2_000L)
                        }
                    }
                } catch (e: Exception) {
                    AppLog.e("TransferService", "Service loop error", e)
                } finally {
                    updater.cancel()
                    stopSelfSafely()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun acquireLocks() {
        if (wake?.isHeld != true) {
            wake = runCatching {
                (getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sorted:transfers")
                    .apply { acquire(6 * 60 * 60 * 1000L) }
            }.getOrNull()
        }
        if (wifiLock?.isHeld != true) {
            wifiLock = runCatching {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wm.createWifiLock(mode, "Sorted:nas_wifi").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
    }

    private fun releaseLocks() {
        runCatching { wake?.let { if (it.isHeld) it.release() } }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        wake = null
        wifiLock = null
    }

    private fun stopSelfSafely() {
        releaseLocks()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        const val NOTE_ID = 71
        const val HEARTBEAT_MS = 25_000L
        const val ACTION_CANCEL = "com.shigarui.sorted.CANCEL_TRANSFERS"
        const val ACTION_KEEP_ALIVE = "com.shigarui.sorted.KEEP_ALIVE"
        const val ACTION_STOP_KEEP_ALIVE = "com.shigarui.sorted.STOP_KEEP_ALIVE"

        fun buildNotification(ctx: Context): Notification {
            val active = TransferManager.active.value
            val open = PendingIntent.getActivity(
                ctx,
                0,
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

            if (active != null) {
                val cancel = PendingIntent.getService(
                    ctx,
                    1,
                    Intent(ctx, TransferService::class.java).setAction(ACTION_CANCEL),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val prog = active.progress
                val text = buildList {
                    if (prog.totalBytes > 0L) add("${FilePaths.humanSize(prog.bytesDone)} / ${FilePaths.humanSize(prog.totalBytes)}")
                    if (prog.totalItems > 1) add("${prog.doneItems}/${prog.totalItems} files")
                    val spd = FilePaths.humanSpeed(prog.bytesPerSec)
                    if (spd.isNotEmpty()) add(spd)
                    if (isEmpty()) add(prog.phase.ifBlank { prog.currentName })
                }.joinToString(" · ")

                return NotificationCompat.Builder(ctx, App.CH_TRANSFERS)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle(active.title)
                    .setContentText(text)
                    .setProgress(100, prog.percent, prog.isIndeterminate)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setSilent(true)
                    .setContentIntent(open)
                    .addAction(0, "Cancel", cancel)
                    .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                    .build()
            }

            // Idle NAS Keep-Alive notification
            val disconnect = PendingIntent.getService(
                ctx,
                2,
                Intent(ctx, TransferService::class.java).setAction(ACTION_STOP_KEEP_ALIVE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val linkText = when (val l = App.nas.link.value) {
                is NasLink.Up -> "Connected via ${l.via} · keeping WebDAV alive"
                is NasLink.Down -> "Reconnecting (${l.reason})"
                else -> "Keeping NAS WebDAV session active"
            }
            return NotificationCompat.Builder(ctx, App.CH_TRANSFERS)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Sorted NAS Connected")
                .setContentText(linkText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(open)
                .addAction(0, "Disconnect", disconnect)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }
}
