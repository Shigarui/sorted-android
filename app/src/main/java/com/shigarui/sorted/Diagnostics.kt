package com.shigarui.sorted

import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.widget.Toast
import com.shigarui.sorted.storage.ShizukuBridge
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings -> Diagnostics -> Export activity log: saves to Download/Sorted and opens Share. Scrubbed by [LogScrubber]: no logins, passwords, keys or tokens. */
object Diagnostics {
    /** This device's saved logins, hosts and keys (never written anywhere; only used to hide them). */
    fun privacyTerms(): List<String> =
        runCatching { App.prefs.privacyTerms() }.getOrDefault(emptyList()) +
            runCatching { App.connections.privacyTerms() }.getOrDefault(emptyList())

    /**
     * Collects app/device state, recent exits, crash reports, the activity log and this app's logcat, then removes
     * logins, keys, tokens, e-mail and IP addresses with [LogScrubber]. Blocking: call off the main thread.
     */
    fun collect(ctx: Context, logLines: Int = 1500): LogScrubber.Result {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val p = App.prefs
        val sb = StringBuilder()
        sb.append("Sorted diagnostics ").append(fmt.format(Date())).append('\n')
        sb.append("App ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ")
            .append("${Build.MANUFACTURER} ${Build.MODEL}\n")
        val allFiles = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true
        sb.append("All files access: $allFiles · Install apps: ${com.shigarui.sorted.storage.ApkInstaller.canRequestInstalls(ctx)} · DeepAccess: ${ShizukuBridge.diagnosticSummary(ctx)}\n")
        sb.append("NAS configured: ${p.nasConfigured} · LAN set: ${p.nasLanUrl.isNotEmpty()} · Remote set: ${p.nasRemoteUrl.isNotEmpty()}\n")
        sb.append("${App.connections.diagnosticSummary()}\n")
        sb.append("Schedule enabled:${p.scheduleEnabled} (${p.scheduleMinutes}m, wifiOnly=${p.scheduleWifiOnly}) · InstantWatch: ${p.instantWatchEnabled}\n")
        sb.append("Last rule run: ${p.lastRuleRunSummary}\n")
        val enabledSyncs = App.cloudSync.enabledProviders().joinToString(", ") { it.label }.ifEmpty { "none" }
        sb.append("Sync providers enabled: $enabledSyncs · SAF folder: ${p.syncTreeLabel.ifEmpty { "none" }} · AutoSync: ${p.autoSyncRulesMd}\n")
        sb.append("Last sync: ${p.lastSyncSummary}\n")

        sb.append("\n== Recent exits (crashes, ANRs, kills) ==\n")
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val am = ctx.getSystemService(ActivityManager::class.java)
                for (x in am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10)) {
                    sb.append("${fmt.format(Date(x.timestamp))} reason=${x.reason} status=${x.status} ${x.description ?: ""}\n")
                    if (x.reason == ApplicationExitInfo.REASON_ANR || x.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                        x.traceInputStream?.bufferedReader()?.use { it.readText() }?.let { sb.append(it.take(6000)).append('\n') }
                    }
                }
            } catch (e: Exception) {
                sb.append("(couldn't read: ${e.message})\n")
            }
        } else {
            sb.append("(requires Android 11+)\n")
        }

        sb.append("\n== Crash reports ==\n")
        AppLog.dir().listFiles { f -> f.name.startsWith("crash-") }?.sortedBy { it.name }?.takeLast(5)?.forEach {
            sb.append("--- ${it.name}\n").append(it.readText().take(8000)).append('\n')
        }

        sb.append("\n== Activity log ==\n")
        for (name in listOf("app.1.log", "app.log")) {
            val f = File(AppLog.dir(), name)
            if (f.exists()) sb.append(f.readLines().takeLast(logLines).joinToString("\n")).append('\n')
        }

        sb.append("\n== Logcat (this app) ==\n")
        try {
            val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", logLines.toString(), "--pid", Process.myPid().toString()))
            sb.append(proc.inputStream.bufferedReader().use { it.readText() })
        } catch (e: Exception) {
            sb.append("(logcat unavailable: ${e.message})\n")
        }
        return LogScrubber.scrubWithReport(sb.toString(), privacyTerms())
    }

    /** Writes a text file to Download/Sorted and returns its content Uri (shareable). */
    fun saveToDownloads(ctx: Context, name: String, text: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Sorted")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
        ctx.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) }
        return uri
    }

    fun export(act: Activity) {
        Toast.makeText(act, "Collecting the activity log…", Toast.LENGTH_SHORT).show()
        Thread {
            val text = collect(act).text
            val name = "sorted-diagnostics-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"
            try {
                val uri = saveToDownloads(act, name, text)
                act.runOnUiThread {
                    Toast.makeText(act, "Saved to Download/Sorted/$name", Toast.LENGTH_LONG).show()
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, name)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    act.startActivity(Intent.createChooser(send, "Share the activity log"))
                }
            } catch (e: Exception) {
                AppLog.e("Diagnostics", "Export failed", e)
                act.runOnUiThread { Toast.makeText(act, "Couldn't save the log: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }
}
