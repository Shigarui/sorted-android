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
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.TriggerMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** WorkManager worker for scheduled auto-sort rule runs, retry queue processing, and 14-day audit log pruning. */
class SortRuleWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val manual = inputData.getBoolean(KEY_MANUAL, false)
            val ownTimes = inputData.getBoolean(KEY_OWN_TIMES, false)
            val startedAt = System.currentTimeMillis()
            val rules = App.repo.getRules()
            val configs = App.repo.getFolderConfigs().associateBy { it.folderKey }
            val plan = if (ownTimes) SortScheduler.plan(rules, configs, startedAt) else null
            if (plan != null && plan.due.isEmpty()) { // switched off or edited since this was queued
                SortScheduler.syncRuleTimesNow(applicationContext)
                return Result.success()
            }
            AppLog.i("Worker", if (manual) "Running every enabled rule now (shortcut / tile / link)" else if (plan != null) "Running ${plan.due.size} rule(s) on their own schedule" else "Running scheduled auto-sort pass")
            val summary = if (manual) App.executor.runAll(dryRun = false)
            else App.executor.runAll(
                triggerFilter = setOf(TriggerMode.SCHEDULED, TriggerMode.INSTANT),
                dryRun = false,
                dueRuleIds = plan?.due ?: RuleTimes.appWide(rules, configs),
            )
            if (plan != null) {
                SortScheduler.markRun(plan, startedAt)
                SortScheduler.syncRuleTimesNow(applicationContext)
            }
            // Scheduled rules already revisit their sources. Never immediately replay the same work.
            val text = summary.shortText()
            App.prefs.lastRuleRunMs = System.currentTimeMillis()
            App.prefs.lastRuleRunSummary = text
            AppLog.i("Worker", "Scheduled pass done: $text")

            Result.success()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLog.e("Worker", "Scheduled pass failed", e)
            if (inputData.getBoolean(KEY_MANUAL, false)) Result.failure() else Result.retry()
        } finally {
            if (inputData.getBoolean(KEY_MANUAL, false)) RunRulesTileService.requestUpdate(applicationContext)
        }
    }

    companion object {
        const val KEY_MANUAL = "manual"
        const val KEY_OWN_TIMES = "own_times"
    }
}

/**
 * Waits for the next rule with its own schedule, then hands over to [SortRuleWorker]. Kept apart so that editing a rule
 * can replace the wait without cancelling a pass that is moving files.
 */
class RuleTimerWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        SortScheduler.runOwnTimes(applicationContext)
        return Result.success()
    }
}

object SortScheduler {
    private const val WORK_NAME = "sorted_periodic_rules"
    private const val NOW_NAME = "sorted_run_now"
    private const val TIMER_NAME = "sorted_rule_timer"
    private const val OWN_TIMES_NAME = "sorted_rule_own_times"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** When each rule with its own schedule last ran. Stays on this device: it is not in backups or the Markdown file. */
    private val marks get() = App.instance.getSharedPreferences("rule_times", Context.MODE_PRIVATE)

    fun plan(rules: List<SortRuleEntity>, configs: Map<String, FolderSortConfigEntity>, now: Long): RuleTimes.Plan {
        val saved = marks.all.mapNotNull { (id, v) ->
            val raw = v as? String ?: return@mapNotNull null
            raw.substringAfterLast('|').toLongOrNull()?.let { id to RuleTimes.Mark(raw.substringBeforeLast('|'), it) }
        }.toMap()
        return RuleTimes.plan(rules, configs, saved, now, ZoneId.systemDefault())
    }

    suspend fun markRun(plan: RuleTimes.Plan, at: Long): Unit = lock.withLock {
        marks.edit().also { e -> plan.due.forEach { id -> e.putString(id, "${plan.marks.getValue(id).schedule}|$at") } }.commit()
        Unit
    }

    fun syncRuleTimes(ctx: Context) {
        scope.launch {
            try { syncRuleTimesNow(ctx) } catch (e: Exception) { AppLog.e("Scheduler", "Could not set rule times", e) }
        }
    }

    /** Sets the timer for the next rule that has its own schedule. Safe to call at any time, including during a pass. */
    suspend fun syncRuleTimesNow(ctx: Context): Unit = lock.withLock {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        val now = System.currentTimeMillis()
        val plan = if (App.prefs.scheduleEnabled) plan(App.repo.getRules(), App.repo.getFolderConfigs().associateBy { it.folderKey }, now)
        else RuleTimes.Plan(emptyMap(), emptySet(), null)
        marks.edit().clear().also { e -> plan.marks.forEach { (id, m) -> e.putString(id, "${m.schedule}|${m.at}") } }.commit()
        val next = plan.nextAt
        if (next == null) {
            wm.cancelUniqueWork(TIMER_NAME)
            return@withLock
        }
        val wait = (next - now).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<RuleTimerWorker>()
            .setInitialDelay(wait, TimeUnit.MILLISECONDS)
            .setConstraints(constraints(App.prefs))
            .build()
        wm.enqueueUniqueWork(TIMER_NAME, ExistingWorkPolicy.REPLACE, request)
        AppLog.i("Scheduler", "${plan.marks.size} rule(s) have their own schedule; next in ${wait / 60_000}m")
    }

    /** Appended, so a pass already under way finishes first and a rule that came due meanwhile still gets its turn. */
    fun runOwnTimes(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<SortRuleWorker>()
            .setInputData(workDataOf(SortRuleWorker.KEY_OWN_TIMES to true))
            .setConstraints(constraints(App.prefs))
            .build()
        WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(OWN_TIMES_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    private fun constraints(prefs: Prefs) = Constraints.Builder()
        .setRequiredNetworkType(if (prefs.scheduleWifiOnly) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED)
        .build()

    /** Runs every enabled rule once, in the background (app shortcut, Quick Settings tile, `sorted://run-rules`). */
    fun runNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<SortRuleWorker>()
            .setInputData(workDataOf(SortRuleWorker.KEY_MANUAL to true))
            .build()
        WorkManager.getInstance(ctx.applicationContext).enqueueUniqueWork(NOW_NAME, ExistingWorkPolicy.KEEP, request)
        AppLog.i("Scheduler", "Run-now requested")
    }

    fun sync(ctx: Context, prefs: Prefs) {
        syncRuleTimes(ctx)
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (!prefs.scheduleEnabled) {
            wm.cancelUniqueWork(WORK_NAME)
            AppLog.i("Scheduler", "Scheduled auto-sort disabled")
            return
        }
        val minutes = prefs.scheduleMinutes.coerceAtLeast(15).toLong()
        val request = PeriodicWorkRequestBuilder<SortRuleWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(constraints(prefs))
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        AppLog.i("Scheduler", "Scheduled auto-sort every ${minutes}m (wifiOnly=${prefs.scheduleWifiOnly})")
    }
}
