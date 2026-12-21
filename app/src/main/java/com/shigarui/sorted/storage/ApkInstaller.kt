package com.shigarui.sorted.storage

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.StorageType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Installs single `.apk` files and split-APK bundles (`.apks` / `.xapk`) from Local,
 * Shizuku (`/Android/data`), SAF, or directly from NAS WebDAV (auto-staged into cache).
 */
object ApkInstaller {
    private val SINGLE_APK_EXT = setOf("apk")
    private val SPLIT_BUNDLE_EXT = setOf("apks", "xapk")
    const val ACTION_INSTALL_RESULT = "com.shigarui.sorted.ACTION_APK_INSTALL_RESULT"

    fun isInstallable(name: String): Boolean {
        val e = FilePaths.ext(name).lowercase(Locale.US)
        return e in SINGLE_APK_EXT || e in SPLIT_BUNDLE_EXT
    }

    fun isSplitBundle(name: String): Boolean =
        FilePaths.ext(name).lowercase(Locale.US) in SPLIT_BUNDLE_EXT

    fun canRequestInstalls(ctx: Context): Boolean =
        runCatching { ctx.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    fun openInstallPermissionSettings(ctx: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${ctx.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }

    /**
     * Stages [entry] if needed (NAS, Shizuku, SAF) and launches Android's package installer.
     * Returns a user-facing status message, or null if the installer UI opened cleanly.
     */
    suspend fun installEntry(
        ctx: Context,
        entry: FileEntry,
        onProgress: ((TransferProgress) -> Unit)? = null,
    ): String? {
        if (!canRequestInstalls(ctx)) {
            withContext(Dispatchers.Main) {
                openInstallPermissionSettings(ctx)
            }
            return "Enable \"Allow from this source\" for Sorted, then tap ${entry.name} again."
        }

        val localFile = stagePackageFile(ctx, entry, onProgress)
        AppLog.i("Install", "Installing ${entry.name} from ${entry.storage} (${localFile.length()} B)")

        return if (isSplitBundle(entry.name)) {
            installSplitBundle(ctx, localFile, onProgress)
            null
        } else {
            withContext(Dispatchers.Main) {
                installSingleApk(ctx, localFile)
            }
            null
        }
    }

    private suspend fun stagePackageFile(
        ctx: Context,
        entry: FileEntry,
        onProgress: ((TransferProgress) -> Unit)? = null,
    ): File = withContext(Dispatchers.IO) {
        if (entry.storage == StorageType.LOCAL && !ShizukuBridge.isProtectedAndroidDir(entry.path)) {
            val f = File(entry.path)
            if (!f.exists()) throw IOException("Package file not found: ${entry.name}")
            if (!LocalStorage.needsStaging(ctx, entry)) return@withContext f
        }

        val dir = File(ctx.cacheDir, "install").apply { mkdirs() }
        // Clean old staged installers so cache stays tidy
        dir.listFiles()?.forEach { old ->
            if (System.currentTimeMillis() - old.lastModified() > 24L * 60 * 60 * 1000) old.delete()
        }
        val out = File.createTempFile("install-", ".part", dir)
        try {
        val startNs = System.nanoTime()
        var lastEmitNs = 0L

        fun emit(done: Long, total: Long, force: Boolean = false) {
            val cb = onProgress ?: return
            val now = System.nanoTime()
            if (!force && now - lastEmitNs < 100_000_000L) return
            lastEmitNs = now
            val elapsedSec = (now - startNs) / 1_000_000_000.0
            val speed = if (elapsedSec > 0.15 && done > 0L) done / elapsedSec else 0.0
            cb(
                TransferProgress(
                    doneItems = if (done >= total && total > 0L) 1 else 0,
                    totalItems = 1,
                    bytesDone = done,
                    totalBytes = total.coerceAtLeast(done),
                    bytesPerSec = speed,
                    currentName = entry.name,
                )
            )
        }

        when (entry.storage) {
            StorageType.LOCAL -> {
                val total = entry.size.coerceAtLeast(0L)
                var done = 0L
                emit(0L, total, force = true)
                (if (ShizukuBridge.isProtectedAndroidDir(entry.path)) ShizukuBridge.openInputStream(entry.path) else File(entry.path).inputStream()).use { inp ->
                    out.outputStream().use { o ->
                        LocalStorage.copyStreamWithProgress(inp, o) { delta ->
                            done += delta
                            emit(done, total)
                        }
                    }
                }
                emit(done, done, force = true)
            }
            StorageType.NAS_WEBDAV -> {
                App.nas.download(entry.path).use { res ->
                    val total = res.body?.contentLength()?.takeIf { it > 0L } ?: entry.size.coerceAtLeast(0L)
                    var done = 0L
                    emit(0L, total, force = true)
                    res.body!!.byteStream().use { inp ->
                        out.outputStream().use { o ->
                            LocalStorage.copyStreamWithProgress(inp, o) { delta ->
                                done += delta
                                emit(done, total)
                            }
                        }
                    }
                    emit(done, done, force = true)
                }
            }
            StorageType.REMOTE -> {
                val total = entry.size.coerceAtLeast(0L)
                var done = 0L
                emit(0L, total, force = true)
                App.connections.openRead(entry.path).use { inp ->
                    out.outputStream().use { o ->
                        LocalStorage.copyStreamWithProgress(inp, o) { delta ->
                            done += delta
                            emit(done, total)
                        }
                    }
                }
                emit(done, done, force = true)
            }
            StorageType.SAF -> {
                val total = entry.size.coerceAtLeast(0L)
                var done = 0L
                emit(0L, total, force = true)
                ctx.contentResolver.openInputStream(Uri.parse(entry.path))?.use { inp ->
                    out.outputStream().use { o ->
                        LocalStorage.copyStreamWithProgress(inp, o) { delta ->
                            done += delta
                            emit(done, total)
                        }
                    }
                } ?: throw IOException("Could not read SAF package ${entry.name}")
                emit(done, done, force = true)
            }
        }
        if (entry.size > 0 && entry.size != out.length()) throw IOException("Incomplete package")
        java.nio.file.Files.move(out.toPath(), File(dir, out.nameWithoutExtension + "." + File(entry.name).extension).toPath()).toFile()
        } finally { out.delete() }
    }

    internal fun singleApkIntent(ctx: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    internal fun installSingleApk(ctx: Context, apkFile: File) {
        prompt(ctx, singleApkIntent(ctx, apkFile).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal fun prompt(ctx: Context, intent: Intent) {
        val state = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(state)
        if (state.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND &&
            runCatching { ctx.startActivity(intent) }.isSuccess) return
        fun retry() {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(ctx.applicationContext, "Open Sorted and retry installation", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        try {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) {
            retry()
            return
        }
        val id = android.os.SystemClock.elapsedRealtime().toInt()
        if (nm.getNotificationChannel("install") == null) nm.createNotificationChannel(android.app.NotificationChannel("install", "Install confirmations", android.app.NotificationManager.IMPORTANCE_HIGH))
        val pending = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        nm.notify(id, android.app.Notification.Builder(ctx, "install").setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Sorted · Finish installation").setContentText("Tap to review Android’s confirmation")
            .setContentIntent(pending).setAutoCancel(true).build())
        } catch (_: SecurityException) { retry() }
    }

    /** Installs all `.apk` splits contained inside a `.apks` or `.xapk` zip archive via [PackageInstaller]. */
    private suspend fun installSplitBundle(ctx: Context, bundleFile: File, onProgress: ((TransferProgress) -> Unit)?) = withContext(Dispatchers.IO) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = pi.createSession(params)
        var apkCount = 0
        var expanded = 0L
        val names = mutableSetOf<String>()
        try {
            pi.openSession(sessionId).use { session ->
                ZipInputStream(BufferedInputStream(FileInputStream(bundleFile))).use { zis ->
                    while (true) {
                        val ze = zis.nextEntry ?: break
                        if (!ze.isDirectory && ze.name.lowercase(Locale.US).endsWith(".apk")) {
                            val splitName = FilePaths.safeName(FilePaths.name(ze.name))
                        require(names.size < 128 && names.add(splitName.lowercase())) { "Too many or duplicate APK splits" }
                        session.openWrite(splitName, 0, -1L).use { out ->
                                val meter = ProgressMeter(onProgress, coroutineContext[kotlinx.coroutines.Job])
                                val buffer = ByteArray(128 * 1024)
                                var written = 0L
                                while (true) {
                                    ensureActive()
                                    val n = zis.read(buffer)
                                    if (n < 0) break
                                expanded += n
                                require(expanded <= 4L * 1024 * 1024 * 1024) { "Package exceeds 4 GiB" }
                                    out.write(buffer, 0, n)
                                    written += n
                                    meter.emit(0, 0, written, ze.size.coerceAtLeast(0), splitName, "Preparing splits")
                                }
                                session.fsync(out)
                            }
                            apkCount++
                        }
                        zis.closeEntry()
                    }
                }
                if (apkCount == 0) {
                    session.abandon()
                    throw IOException("No .apk files found inside ${bundleFile.name}")
                }
                val callbackIntent = Intent(ctx, ApkInstallReceiver::class.java).apply {
                    action = ACTION_INSTALL_RESULT
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                val pending = PendingIntent.getBroadcast(ctx, sessionId, callbackIntent, flags)
                ensureActive()
                session.commit(pending.intentSender)
                AppLog.i("Install", "Committed split-APK session #$sessionId ($apkCount split(s)) for ${bundleFile.name}")
            }
        } catch (e: Exception) {
            runCatching { pi.abandonSession(sessionId) }
            throw e
        }
    }
}

class ApkInstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ApkInstaller.ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { ApkInstaller.prompt(ctx, confirm) }.onFailure { AppLog.w("Install", "Open Sorted and retry installation") }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                AppLog.i("Install", "Package installed successfully")
                Toast.makeText(ctx, "App installed", Toast.LENGTH_SHORT).show()
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                AppLog.i("Install", "App install cancelled by user")
            }
            else -> {
                AppLog.w("Install", "App install failed (status=$status): $message")
                Toast.makeText(ctx, "Install failed: ${message.ifBlank { "error $status" }}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
