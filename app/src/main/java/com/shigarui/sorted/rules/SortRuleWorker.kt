package com.shigarui.sorted.rules

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.workDataOf
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.Prefs
import com.shigarui.sorted.data.TriggerMode
import java.util.concurrent.TimeUnit

/** WorkManager worker for scheduled auto-sort rule runs, retry queue processing, and 14-day audit log pruning. */
class SortRuleWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val manual = inputData.getBoolean(KEY_MANUAL, false)
            AppLog.i("Worker", if (manual) "Running every enabled rule now (shortcut / tile / link)" else "Running scheduled auto-sort pass")
            val summary = if (manual) App.executor.runAll(dryRun = false)
            else App.executor.runAll(
                triggerFilter = setOf(TriggerMode.SCHEDULED, TriggerMode.INSTANT),
                dryRun = false,
            )
            val (retriedOk, retriedFail) = App.executor.retryPendingFailures()
            val text = buildString {
                append(summary.shortText())
                if (retriedOk > 0 || retriedFail > 0) {
                    append(" · Queue retried: $retriedOk ok")
                    if (retriedFail > 0) append(", $retriedFail left")
                }
            }
            App.prefs.lastRuleRunMs = System.currentTimeMillis()
            App.prefs.lastRuleRunSummary = text
            AppLog.i("Worker", "Scheduled pass done: $text")
            if (manual) RunRulesTileService.requestUpdate(applicationContext)
            Result.success()
        } catch (e: Exception) {
            AppLog.e("Worker", "Scheduled pass failed", e)
            if (inputData.getBoolean(KEY_MANUAL, false)) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val KEY_MANUAL = "manual"
    }
}

object SortScheduler {
    private const val WORK_NAME = "sorted_periodic_rules"
    private const val NOW_NAME = "sorted_run_now"

    /** Runs every enabled rule once, in the background (app shortcut, Quick Settings tile, `sorted://run-rules`). */
    fun runNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<SortRuleWorker>()
            .setInputData(workDataOf(SortRuleWorker.KEY_MANUAL to true))
            .build()
        WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(NOW_NAME, ExistingWorkPolicy.KEEP, request)
        AppLog.i("Scheduler", "Run-now requested")
    }

    fun sync(ctx: Context, prefs: Prefs) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (!prefs.scheduleEnabled) {
            wm.cancelUniqueWork(WORK_NAME)
            AppLog.i("Scheduler", "Scheduled auto-sort disabled")
            return
        }
        val minutes = prefs.scheduleMinutes.coerceAtLeast(15).toLong()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (prefs.scheduleWifiOnly) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED)
            .build()
        val request = PeriodicWorkRequestBuilder<SortRuleWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        AppLog.i("Scheduler", "Scheduled auto-sort every ${minutes}m (wifiOnly=${prefs.scheduleWifiOnly})")
    }
}
