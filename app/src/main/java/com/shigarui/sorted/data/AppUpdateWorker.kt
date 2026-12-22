package com.shigarui.sorted.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.shigarui.sorted.MainActivity
import com.shigarui.sorted.R
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.WatchTools
import com.shigarui.sorted.storage.RemoteApkManifest
import com.shigarui.sorted.games.WatchImport
import com.shigarui.sorted.games.VersionRules
import com.shigarui.sorted.games.ReleaseSources
import com.shigarui.sorted.games.UpdateBatch
import com.shigarui.sorted.storage.AppUpdates
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

internal object WatchChecks {
    const val OPEN = "com.shigarui.sorted.OPEN_APP_UPDATES"
    const val CHANNEL = "release_checks"
    private const val WORK = "sorted-release-checks"
    private const val NOTICE = 12085
    private val lock = Mutex()
    val revision = MutableStateFlow(0)

    fun prefs(ctx: Context) = ctx.getSharedPreferences("app_watches", Context.MODE_PRIVATE)
    fun schedule(ctx: Context, hours: Int, unmetered: Boolean) {
        val prefs = prefs(ctx)
        prefs.edit().putInt("hours", hours).putBoolean("unmetered", unmetered).apply()
        val wm = WorkManager.getInstance(ctx)
        val manager = ctx.getSystemService(NotificationManager::class.java)
        if (hours == 0) {
            wm.cancelUniqueWork(WORK)
            manager.cancel(NOTICE)
        } else {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "App release alerts", NotificationManager.IMPORTANCE_DEFAULT))
            val network = if (unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(hours.toLong(), TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).setRequiresCharging(prefs.getBoolean("charging",false)).build()).build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, request)
        }
        revision.update { it + 1 }
    }

    fun channel(p: SharedPreferences, id: String) =
        AppFeeds.Channel.entries.firstOrNull { it.name == p.getString("channel:$id", null) } ?: AppFeeds.Channel.Stable

    fun blocked(p: SharedPreferences, id: String, key: String?): String? =
        VersionRules.blocked(p.getString("pin:$id", null), p.getString("skip:$id", null), key)

    fun age(p: SharedPreferences, id: String, release: AppFeeds.Release) = age(p, id, release.publishedMs)

    fun age(p: SharedPreferences, id: String, publishedMs: Long) =
        WatchTools.remaining(publishedMs, p.getInt("minAgeDays:$id",p.getInt("minAgeDays",0)))

    @Synchronized fun failure(p: SharedPreferences, id: String, reason: String, limited: Boolean = false) {
        p.edit().putString("failure:$id",WatchTools.failureText(p.getString("failure:$id",null),reason,limited))
            .putInt("failCount:$id",WatchTools.failureCount(p.getInt("failCount:$id",0),limited)).apply()
    }

    private val manifestFields = listOf("manifestPkg","manifestCode","manifestKey","manifestName","manifestAsset","manifestRetry")
    internal fun clearHint(edit: SharedPreferences.Editor, id: String): SharedPreferences.Editor {
        manifestFields.forEach { edit.remove("$it:$id") }
        return edit
    }

    internal fun selected(r: AppFeeds.Release, variant: String?, abis: List<String>): AppFeeds.Asset? {
        val choice = variant?.let { WatchTools.matched(r,it) ?: return null }
        return UpdateBatch.choose(r, abis, choice)
    }

    fun validHint(p: SharedPreferences, id: String, release: AppFeeds.Release): Boolean {
        val variant = p.getString("variant:${channel(p,id)}:$id",null)
        val asset = selected(release, variant, android.os.Build.SUPPORTED_ABIS.toList()) ?: return false
        return p.contains("manifestPkg:$id") && p.getString("manifestKey:$id",null) == UpdateBatch.key(release) &&
            p.getString("manifestAsset:$id",null) == asset.name
    }

    internal fun reusable(asset: String?, saved: String?, key: String, stored: String?, positive: Boolean, retry: Long, now: Long) =
        asset != null && saved == asset && key == stored && (positive || retry - now in 1L..86400000L)

    fun compare(p: SharedPreferences, id: String, release: AppFeeds.Release, current: com.shigarui.sorted.games.UpdatePolicy.Identity?): Int? {
        if (current == null) return null
        if (release.files.size == 1 && p.getString("codeKey:$id", null) == UpdateBatch.key(release) &&
            p.getString("codeAsset:$id", null) == release.files.single().name && p.contains("code:$id"))
            return p.getLong("code:$id", 0L).compareTo(current.code)
        if (p.getString("manifestPkg:$id",null) == current.pkg &&
            validHint(p,id,release))
            return p.getLong("manifestCode:$id",0).compareTo(current.code)
        return VersionRules.compare(release.tag, current.version)
    }

    fun cached(p: SharedPreferences, id: String): AppFeeds.Release? =
        p.getString("release:$id", null)?.let { runCatching { AppFeeds.parse(it, cached = true) }.getOrNull() }

    fun forget(p: SharedPreferences, id: String) {
        clearHint(p.edit(),id).remove("failCount:$id").remove("latestKey:$id").remove("skippedNewer:$id").remove("success:$id").remove("release:$id").remove("seen:$id").remove("alert:$id").remove("failure:$id").remove(id).apply()
    }

    suspend fun check(p: SharedPreferences, id: String, channel: AppFeeds.Channel, reserve: Int = 0): AppFeeds.Release =
        withContext(Dispatchers.IO) {
            val pattern = p.getString("filter:$id", null)
            val invert = p.getBoolean("invert:$id", false)
            val result = AppFeeds.latest(WatchImport.source(id), channel, reserve) { name ->
                pattern.isNullOrBlank() || WatchImport.matches(name, pattern) != invert
            }
            val key = UpdateBatch.key(result)
            val variant = p.getString("variant:$channel:$id",null)
            val asset = selected(result, variant, android.os.Build.SUPPORTED_ABIS.toList())
            val cached = reusable(asset?.name, p.getString("manifestAsset:$id",null), key,
                p.getString("manifestKey:$id",null), p.contains("manifestPkg:$id"),
                p.getLong("manifestRetry:$id",0), System.currentTimeMillis())
            val hint = if (asset == null || cached) null else kotlinx.coroutines.withTimeoutOrNull(20000L) {
                RemoteApkManifest.read(asset.url, WatchImport.source(id))
            }
            lock.withLock {
                ensureActive()
                if (id in p.getStringSet("repos", emptySet()).orEmpty() && channel(p, id) == channel) {
                    val json = UpdateBatch.encode(result)
                    val edit = p.edit().remove("failCount:$id").remove("failure:$id").putLong("success:$id", System.currentTimeMillis())
                    .putString("latestKey:$id", UpdateBatch.key(result)).putInt("skippedNewer:$id", result.skippedNewer)
                    if (!cached && variant == p.getString("variant:$channel:$id",null)) {
                        clearHint(edit,id)
                        if (asset != null) {
                            edit.putString("manifestKey:$id",key).putString("manifestAsset:$id",asset.name)
                            if (hint != null) edit.putString("manifestPkg:$id", hint.pkg)
                                .putLong("manifestCode:$id",hint.code).putString("manifestName:$id",hint.name)
                            else edit.putLong("manifestRetry:$id",System.currentTimeMillis() + 86400000L)
                        }
                    }
                    if (json.length <= 32768) edit.putString("release:$id", json) else edit.remove("release:$id")
                    if (p.getLong(id, -1) == result.id && !p.contains("seen:$id"))
                        edit.putString("seen:$id", UpdateBatch.key(result))
                    edit.apply()
                }
                result
            }
        }

    fun notifications(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        return nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun notify(ctx: Context, pending: Map<String, String>) {
        val p = prefs(ctx)
        if (pending.isEmpty() || !notifications(ctx) || p.getInt("hours", 0) == 0) return
        val intent = Intent(ctx, MainActivity::class.java).setAction(OPEN)
        val tap = PendingIntent.getActivity(ctx, NOTICE, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val summary = pending.keys.take(4).joinToString(", ") { it.substringAfter('/') }
        val label = if (pending.size == 1) "1 release" else "${pending.size} releases"
        val note = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("App Updates · $label to review")
            .setContentText(summary).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(tap).setAutoCancel(true).build()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(NOTICE, note)
            val edit = p.edit()
            pending.forEach { (id, key) -> edit.putString("alert:$id", key) }
            edit.apply()
        } catch (_: SecurityException) { /* Permission changed during the check. */ }
    }
}

class AppUpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    companion object {
        const val BATCH_SIZE = 10
        private const val RESERVE = 15 // of GitHub's 60 an hour, kept for checks someone asks for
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val p = WatchChecks.prefs(ctx)
        val ids = p.getStringSet("repos", emptySet()).orEmpty().sorted()
        val github = ids.filter { ReleaseSources.normalize(WatchImport.source(it)) == null && !p.contains("pin:$it") }
        val other = ids.filter { ReleaseSources.normalize(WatchImport.source(it)) != null && !p.contains("pin:$it") }
        val batch = if (github.size <= BATCH_SIZE) github else {
            val index = p.getInt("batchIndex", 0) % ((github.size + BATCH_SIZE - 1) / BATCH_SIZE)
            val slice = github.drop(index * BATCH_SIZE).take(BATCH_SIZE)
            p.edit().putInt("batchIndex", index + 1).apply()
            slice
        }
        val toCheck = other + batch
        val alerts = linkedMapOf<String, String>()
        var count = 0
        var failed = 0
        var waiting = 0
        for (id in toCheck) {
            ensureActive()
            if (p.getInt("hours", 0) == 0) return@withContext Result.success()
            val channel = WatchChecks.channel(p, id)
            try {
                val r = WatchChecks.check(p, id, channel, RESERVE)
                val current = AppUpdates.matchInstalled(ctx,id,r)
                val key = UpdateBatch.key(r)
                if (WatchChecks.age(p,id,r) == 0L && r.files.isNotEmpty() && WatchChecks.blocked(p, id, key) == null &&
                    (WatchChecks.compare(p, id, r, current) ?: 1) > 0 &&
                    UpdateBatch.alert(key, p.getString("seen:$id", null), p.getString("alert:$id", null), r.tag, null)) alerts[id] = key
                count++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val limited = e is AppFeeds.CheckError && e.stop
                if (limited) waiting++ else failed++
                WatchChecks.failure(p,id,(e as? AppFeeds.CheckError)?.reason ?: "Background check failed", limited)
            }
        }
        ensureActive()
        val remaining = p.getStringSet("repos", emptySet()).orEmpty()
        WatchChecks.notify(ctx, alerts.filter { (id, key) ->
            id in remaining && WatchChecks.blocked(p, id, key) == null && p.getString("seen:$id", null) != key &&
                p.getString("latestKey:$id", null) == key
        })
        val skipped = ids.size - toCheck.size
        p.edit().putLong("lastCheck", System.currentTimeMillis())
            .putString("lastResult", "$count checked · $failed failed" + (if (waiting > 0) " · $waiting waiting" else "") + if (skipped > 0) " · $skipped deferred" else "").apply()
        WatchChecks.revision.update { it + 1 }
        Result.success()
    }
}
