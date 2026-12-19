package com.shigarui.sorted.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.shigarui.sorted.App
import com.shigarui.sorted.R
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemotePaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class DataPlan(
    val selected: Set<String> = emptySet(),
    val cloud: String = "",
    val revision: String = "",
    val days: Int = 0,
    val retentionDays: Int = 0,
    val keepNewest: Int = 1,
) {
    fun matches(connection: RemoteConnection) = connection.protocol.isCloud && connection.id == cloud &&
        connection.revision == revision && cloud.matches(Regex("[a-z0-9-]+"))

    fun folder() = RemotePaths.virtual(cloud, "/Sorted Backups")

    fun destination(id: String, version: String) = if (id == cloud && version == revision) this
        else copy(cloud = id, revision = version, retentionDays = 0, keepNewest = 1)
}

/** Kept out of settings exports. The selection can exceed WorkManager's input size limit. */
internal object DataBackups {
    private const val PERIODIC = "android-data-periodic"
    private const val MANUAL = "android-data-now"
    private val prefs get() = App.instance.getSharedPreferences("android_data_backup", Context.MODE_PRIVATE)
    private val work get() = WorkManager.getInstance(App.instance)
    val running = MutableStateFlow<String?>(null)
    val last by lazy { MutableStateFlow(prefs.getString("last", "").orEmpty()) }
    val lock = Mutex()
    @Volatile var active: Job? = null

    fun tree() = DataTree(File(LocalStorage.defaultRoot(), "Android/data"), App.instance.packageName, Build.VERSION.SDK_INT >= 30) {
        App.instance.getExternalFilesDir(null)
    }

    fun plan() = DataPlan(
        prefs.getStringSet("items", emptySet()).orEmpty().toSet(),
        prefs.getString("cloud", "").orEmpty(),
        prefs.getString("revision", "").orEmpty(),
        prefs.getInt("days", 0),
        prefs.getInt("retentionDays", 0),
        prefs.getInt("keepNewest", 1),
    )

    fun save(plan: DataPlan) {
        prefs.edit().putStringSet("items", plan.selected).putString("cloud", plan.cloud)
            .putString("revision", plan.revision).putInt("days", plan.days)
            .putInt("retentionDays", plan.retentionDays)
            .putInt("keepNewest", plan.keepNewest)
            .putString("generation", UUID.randomUUID().toString()).apply()
        if (plan.days == 0) {
            work.cancelUniqueWork(PERIODIC)
        } else {
            val days = plan.days.toLong()
            val request = PeriodicWorkRequestBuilder<DataBackupWorker>(days, TimeUnit.DAYS)
                .setInitialDelay(days, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresBatteryNotLow(true).build())
                .setInputData(workDataOf("periodic" to true))
                .build()
            work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }

    fun run(source: String = "") {
        val request = OneTimeWorkRequestBuilder<DataBackupWorker>()
            .setInputData(workDataOf("source" to source, "generation" to generation()))
            .build()
        work.enqueueUniqueWork(MANUAL, ExistingWorkPolicy.KEEP, request)
    }

    fun generation() = prefs.getString("generation", "").orEmpty()

    fun record(message: String) {
        last.value = "${FilePaths.formatDate(System.currentTimeMillis())} · $message"
        prefs.edit().putString("last", last.value).apply()
    }

    fun requireCloud(plan: DataPlan) {
        if (App.connections.get(plan.cloud)?.let(plan::matches) != true) {
            throw DataBackupError("Cloud connection changed. Select the destination again.")
        }
    }

    // A random installation tag, independent of the account, device identifiers and settings exports.
    val cloudTag by lazy {
        prefs.getString("cloudTag", null) ?: UUID.randomUUID().toString().replace("-", "").take(16).also {
            prefs.edit().putString("cloudTag", it).apply()
        }
    }
    private val backupName = Regex("""Sorted-data-\d{8}-\d{6}-[a-f0-9]{8}(?:-([a-f0-9]{16}))?\.zip""")
    fun isBackup(name: String) = backupName.matches(name)
    fun tagOf(name: String) = backupName.matchEntire(name)?.groups?.get(1)?.value
    fun newName(tag: String? = null): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val suffix = tag?.let { "-$it" }.orEmpty()
        return "Sorted-data-$stamp-${UUID.randomUUID().toString().take(8)}$suffix.zip"
    }
}

class DataBackupWorker(ctx: Context, args: WorkerParameters) : CoroutineWorker(ctx, args) {
    private val resolver get() = applicationContext.contentResolver
    private var phase = "Starting"

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        DataBackups.lock.withLock {
            val periodic = inputData.getBoolean("periodic", false)
            val prefix = if (periodic) "Scheduled · " else ""
            val plan = DataBackups.plan()
            if (periodic && (plan.days == 0 || plan.cloud.isBlank())) return@withLock Result.success()
            if (!periodic && inputData.getString("generation") != DataBackups.generation()) {
                DataBackups.record("Selection changed. Please start again.")
                return@withLock Result.failure()
            }
            val source = inputData.getString("source").orEmpty()
            val restoring = source.isNotEmpty()
            DataBackups.active = currentCoroutineContext()[Job]
            DataBackups.running.value = phase
            val stage = File(applicationContext.noBackupFilesDir, "android-data.tmp")
            try {
                val notification = NotificationCompat.Builder(applicationContext, App.CH_TRANSFERS)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle(if (restoring) "Restoring Android/data" else "Backing up Android/data")
                    .setContentText("See progress in Sorted → Settings")
                    .setOngoing(true).setProgress(0, 0, true).build()
                try {
                    setForeground(ForegroundInfo(4109, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
                } catch (e: IllegalStateException) {
                    // A background start may be restricted. Scheduled work can still use its normal time slot.
                    if (!periodic) throw e
                }
                val summary = if (restoring) restore(plan, source, stage) else export(plan, stage)
                DataBackups.record(prefix + summary)
                Result.success()
            } catch (e: Exception) {
                val reason = when (e) {
                    is CancellationException -> if (phase == "Cleanup") "Backup saved · Cleanup cancelled" else "Cancelled"
                    is DataBackupError -> e.message
                    is java.util.zip.ZipException -> "Invalid or damaged ZIP."
                    else -> "$phase failed. Check access, free space and cloud sign-in."
                }
                DataBackups.record(prefix + reason + if (restoring) " Any completed files remain." else "")
                if (e is CancellationException) throw e
                Result.failure()
            } finally {
                stage.delete()
                DataBackups.active = null
                DataBackups.running.value = null
            }
        }
    }

    private suspend fun export(plan: DataPlan, stage: File): String {
        val name = DataBackups.newName(if (plan.cloud.isEmpty()) null else DataBackups.cloudTag)
        phase = "Reading Android/data"
        if (plan.cloud.isNotEmpty()) DataBackups.requireCloud(plan)
        val count = stage.outputStream().use { output ->
            DataArchive.export(DataBackups.tree(), plan.selected, output) { DataBackups.running.value = it }
        }
        val where = if (plan.cloud.isEmpty()) {
            phase = "Saving to Downloads"
            DataBackups.running.value = phase
            saveLocal(stage, name)
            "Downloads"
        } else {
            phase = "Cloud upload"
            DataBackups.running.value = phase
            DataBackups.requireCloud(plan)
            App.connections.mkdirIfMissing(plan.folder())
            val path = "${plan.folder()}/$name"
            val size = stage.length()
            DataBackups.requireCloud(plan)
            stage.inputStream().use { input ->
                App.connections.write(path, size, input) { sent ->
                    DataBackups.running.value = "Uploading · ${FilePaths.humanSize(sent)} of ${FilePaths.humanSize(size)}"
                }
            }
            DataBackups.requireCloud(plan)
            val uploaded = App.connections.stat(path)
            if (uploaded == null || uploaded.isDir || uploaded.name != name || uploaded.size != size) {
                throw DataBackupError("Could not verify uploaded ZIP.")
            }
            "Sorted Backups"
        }
        val saved = "Saved ${count.files} files, ${count.folders} folders to $where/$name"
        if (plan.retentionDays !in BackupRetention.range) return saved
        phase = "Cleanup"
        DataBackups.running.value = "Backup saved · Checking old ZIPs"
        return saved + " · " + cleanup(plan, name)
    }

    private suspend fun saveLocal(stage: File, name: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(downloads, values) ?: error("Downloads unavailable")
        try {
            stage.inputStream().use { input ->
                resolver.openOutputStream(uri)!!.use { output ->
                    val job = currentCoroutineContext()[Job]!!
                    LocalStorage.copyStreamWithProgress(input, output) { job.ensureActive() }
                }
            }
            currentCoroutineContext().ensureActive()
            check(resolver.openFileDescriptor(uri, "r")?.use { it.statSize } == stage.length())
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private val downloads get() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private suspend fun cleanup(plan: DataPlan, saved: String): String {
        if (plan.cloud.isEmpty()) return cleanupDownloads(plan.retentionDays, saved)
        val folder = plan.folder()
        return BackupRetention.run(plan.retentionDays, saved, list = {
            DataBackups.requireCloud(plan)
            BackupRetention.cloudFiles(folder, App.connections.list(folder), saved, plan.keepNewest)
        }) { zip ->
            DataBackups.requireCloud(plan)
            val path = "$folder/${zip.name}"
            val current = App.connections.stat(path)
            check(current != null && !current.isDir && current.name == zip.name && current.modifiedMs == zip.modifiedMs)
            DataBackups.requireCloud(plan)
            App.connections.delete(path, isDir = false)
        }
    }

    private suspend fun cleanupDownloads(days: Int, saved: String): String {
        val scope = "${MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.IS_PENDING} = 0"
        val args = arrayOf(applicationContext.packageName, "${Environment.DIRECTORY_DOWNLOADS}/")
        return BackupRetention.run(days, saved, list = {
            val fields = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.DATE_MODIFIED)
            val rows = resolver.query(downloads, fields, "$scope AND ${MediaColumns.DISPLAY_NAME} LIKE 'Sorted-data-%.zip'",
                args, null) ?: error("Downloads unavailable")
            rows.use {
                buildList {
                    while (it.moveToNext()) {
                        val name = it.getString(1)
                        if (DataBackups.tagOf(name) == null) {
                            add(BackupRetention.Zip(name, TimeUnit.SECONDS.toMillis(it.getLong(2)), it.getLong(0)))
                        }
                    }
                }
            }
        }) { zip ->
            val uri = ContentUris.withAppendedId(downloads, zip.id)
            val unchanged = "$scope AND ${MediaColumns.DISPLAY_NAME} = ? AND ${MediaColumns.DATE_MODIFIED} = ?"
            check(resolver.delete(uri, unchanged, args + arrayOf(zip.name, (zip.modifiedMs / 1000).toString())) == 1)
        }
    }

    private suspend fun restore(plan: DataPlan, source: String, stage: File): String {
        phase = "Reading backup"
        val stream: InputStream = if (source.startsWith("content://")) {
            resolver.openInputStream(Uri.parse(source)) ?: error("Cannot read document")
        } else {
            require(DataBackups.isBackup(source))
            DataBackups.requireCloud(plan)
            App.connections.openRead("${plan.folder()}/$source")
        }
        stream.use { input ->
            stage.outputStream().use { output ->
                val job = currentCoroutineContext()[Job]!!
                var total = 0L
                LocalStorage.copyStreamWithProgress(input, output) {
                    job.ensureActive()
                    total += it
                    DataBackups.running.value = "Reading ZIP · ${FilePaths.humanSize(total)}"
                }
            }
        }
        phase = "Restore"
        val count = DataArchive.restore(DataBackups.tree(), stage, stage.usableSpace) { DataBackups.running.value = it }
        return buildString {
            append("Restored ${count.files} files in ${count.folders} folders · ${count.skipped} existing items skipped")
            if (count.unavailable.isNotEmpty()) {
                append(". Skipped ${count.unavailable.size} missing app folders. Install and open the apps, then retry. ")
                append(count.unavailable.take(3).joinToString())
            }
        }
    }
}
