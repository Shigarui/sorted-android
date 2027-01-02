package com.shigarui.sorted.data

import androidx.room.withTransaction

import android.content.Context
import android.os.Environment
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.io.File

/** Central repository coordinating Room DB, default bookmarks, 14-day audit pruning, and multi-provider Markdown sync. */
class SortedRepo(
    private val ctx: Context,
    private val db: SortedDb,
    private val prefs: Prefs,
    private val cloudSync: CloudSyncManager? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val rulesFlow: Flow<List<SortRuleEntity>> = db.rules().observeAll()
    val folderConfigsFlow: Flow<List<FolderSortConfigEntity>> = db.folderConfigs().observeAll()
    val auditLogsFlow: Flow<List<AuditLogEntity>> = db.auditLogs().observeRecent()
    val failedTransfersFlow: Flow<List<FailedTransferEntity>> = db.failedTransfers().observePending()
    val bookmarksFlow: Flow<List<BookmarkEntity>> = db.bookmarks().observeAll()

    var onRulesChanged: (() -> Unit)? = null

    fun initAsync() {
        scope.launch {
            removeRetiredRules()
            seedDefaultBookmarksIfEmpty()
            pruneOldAuditLogs()
        }
    }

    /**
     * Deletes saved rules whose match mode no longer exists (the "Empty Folders" delete rules removed in 0.4.0)
     * and leaves a line in Activity for each, so they never run. The matcher also refuses them meanwhile.
     */
    suspend fun removeRetiredRules(): Int {
        val retired = db.rules().getAll().filter { !it.hasSupportedMode }
        if (retired.isEmpty()) return 0
        for (rule in retired) {
            db.rules().deleteById(rule.id)
            AppLog.w("Repo", "Removed rule '${rule.name}': match mode ${rule.matchMode} is no longer supported")
            db.auditLogs().insert(
                AuditLogEntity(
                    ruleId = rule.id,
                    ruleName = rule.name,
                    sourcePath = rule.sourcePath,
                    destPath = "",
                    fileName = rule.name,
                    action = rule.action,
                    status = AuditStatus.SKIPPED.name,
                    detail = if (rule.matchMode.equals(MatchMode.RETIRED_EMPTY_FOLDERS, ignoreCase = true))
                        "Rule removed: \"Delete empty folders\" is no longer available (it could delete full folders on some storage)"
                    else "Rule removed: unknown match mode ${rule.matchMode}",
                )
            )
        }
        afterRuleMutation()
        return retired.size
    }

    private suspend fun seedDefaultBookmarksIfEmpty() {
        if (db.bookmarks().getAll().isNotEmpty()) return
        val root = Environment.getExternalStorageDirectory().absolutePath
        val defaults = listOf(
            BookmarkEntity("bm_root", "Internal Storage", StorageType.LOCAL.name, root, "phone", 0),
            BookmarkEntity("bm_downloads", "Downloads", StorageType.LOCAL.name, File(root, "Download").absolutePath, "download", 1),
            BookmarkEntity("bm_documents", "Documents", StorageType.LOCAL.name, File(root, "Documents").absolutePath, "doc", 2),
            BookmarkEntity("bm_dcim", "DCIM / Camera", StorageType.LOCAL.name, File(root, "DCIM").absolutePath, "image", 3),
            BookmarkEntity("bm_pictures", "Pictures", StorageType.LOCAL.name, File(root, "Pictures").absolutePath, "image", 4),
            BookmarkEntity("bm_music", "Music", StorageType.LOCAL.name, File(root, "Music").absolutePath, "music", 5),
            BookmarkEntity("bm_movies", "Movies", StorageType.LOCAL.name, File(root, "Movies").absolutePath, "movie", 6),
        )
        db.bookmarks().upsertAll(defaults)
    }

    suspend fun getRules(): List<SortRuleEntity> = db.rules().getAll()
    suspend fun getFolderConfigs(): List<FolderSortConfigEntity> = db.folderConfigs().getAll()
    suspend fun getFolderConfig(type: StorageType, path: String): FolderSortConfigEntity? =
        db.folderConfigs().get(SortRuleEntity.folderKeyOf(type, path))

    suspend fun saveRule(rule: SortRuleEntity) {
        val now = System.currentTimeMillis()
        val updated = rule.copy(updatedAt = now)
        val priorRule = db.rules().getById(updated.id)
        db.rules().upsert(updated)
        // Ensure a FolderSortConfig row exists so the user can toggle the folder on/off easily
        val fKey = updated.folderKey()
        val previous = db.folderConfigs().get(fKey)
        if (previous != null && updated.trigger == TriggerMode.INSTANT && !previous.watchInstant &&
            (priorRule?.trigger != TriggerMode.INSTANT || priorRule.folderKey() != fKey)) {
            db.folderConfigs().upsert(previous.copy(watchInstant = true, updatedAt = now))
        } else if (previous == null) {
            db.folderConfigs().upsert(
                FolderSortConfigEntity(
                    folderKey = fKey,
                    folderType = updated.sourceType,
                    folderPath = SortRuleEntity.normalizeKeyPath(updated.srcStorage, updated.sourcePath),
                    folderLabel = updated.sourceLabel.ifBlank { updated.sourcePath.substringAfterLast('/').ifBlank { "/" } },
                    autoSortEnabled = true,
                    watchInstant = true,
                    updatedAt = now,
                )
            )
        }
        AppLog.i("Repo", "Saved rule '${updated.name}' (prio=${updated.priority}, enabled=${updated.enabled})")
        afterRuleMutation()
    }

    suspend fun deleteRule(id: String) {
        db.rules().deleteById(id)
        db.failedTransfers().clearRule(id)
        db.auditLogs().clearReceipts(id)
        AppLog.i("Repo", "Deleted rule $id")
        afterRuleMutation()
    }

    suspend fun moveRulePriority(ruleId: String, delta: Int) {
        db.withTransaction {
            val list = db.rules().getAll().toMutableList()
            val idx = list.indexOfFirst { it.id == ruleId }
            if (idx < 0) return@withTransaction
            val target = (idx + delta).coerceIn(0, list.lastIndex)
            if (target == idx) return@withTransaction
            val item = list.removeAt(idx)
            list.add(target, item)
            val renumbered = list.mapIndexed { i, r -> r.copy(priority = (i + 1) * 10, updatedAt = System.currentTimeMillis()) }
            db.rules().upsertAll(renumbered)
        }
        afterRuleMutation()
    }

    suspend fun setFolderAutoSort(
        type: StorageType,
        path: String,
        label: String,
        autoSortEnabled: Boolean,
        watchInstant: Boolean? = null,
    ) {
        val norm = SortRuleEntity.normalizeKeyPath(type, path)
        val key = SortRuleEntity.folderKeyOf(type, norm)
        val existing = db.folderConfigs().get(key)
        val cfg = FolderSortConfigEntity(
            folderKey = key,
            folderType = type.name,
            folderPath = norm,
            folderLabel = label.ifBlank { existing?.folderLabel ?: norm.substringAfterLast('/').ifBlank { "/" } },
            autoSortEnabled = autoSortEnabled,
            watchInstant = watchInstant ?: existing?.watchInstant ?: true,
            updatedAt = System.currentTimeMillis(),
            schedule = existing?.schedule.orEmpty(),
        )
        db.folderConfigs().upsert(cfg)
        AppLog.i("Repo", "Folder toggle $key -> autoSort=$autoSortEnabled instant=${cfg.watchInstant}")
        afterRuleMutation()
    }

    /** Sets when [folderKey]'s Scheduled rules run; blank goes back to the app-wide interval. */
    suspend fun setFolderSchedule(folderKey: String, schedule: String) {
        val existing = db.folderConfigs().get(folderKey) ?: return
        db.folderConfigs().upsert(existing.copy(schedule = schedule, updatedAt = System.currentTimeMillis()))
        AppLog.i("Repo", "Folder schedule -> ${schedule.ifBlank { "app-wide" }}")
        afterRuleMutation()
    }

    suspend fun addBookmark(label: String, type: StorageType, path: String, iconName: String = "folder") {
        val current = db.bookmarks().getAll()
        val norm = SortRuleEntity.normalizeKeyPath(type, path)
        if (current.any { it.storage == type && SortRuleEntity.normalizeKeyPath(type, it.path) == norm }) return
        db.bookmarks().upsert(
            BookmarkEntity(
                label = label,
                storageType = type.name,
                path = norm,
                iconName = iconName,
                orderIndex = (current.maxOfOrNull { it.orderIndex } ?: 0) + 1,
            )
        )
    }

    suspend fun deleteBookmark(id: String) = db.bookmarks().deleteById(id)

    suspend fun logAudit(entry: AuditLogEntity) {
        db.auditLogs().insert(entry)
    }

    suspend fun recordRuleRun(ruleId: String, movedDelta: Int) {
        db.rules().recordRun(ruleId, movedDelta, System.currentTimeMillis())
    }

    suspend fun enqueueFailure(item: FailedTransferEntity) {
        db.failedTransfers().upsert(item)
    }

    suspend fun getPendingFailures(): List<FailedTransferEntity> = db.failedTransfers().getPending()

    suspend fun resolveFailure(id: String) {
        db.failedTransfers().deleteById(id)
    }

    suspend fun clearAuditLogs() = db.auditLogs().clearAll()

    suspend fun markUndone(entry: AuditLogEntity, detail: String) =
        db.auditLogs().updateStatus(entry.id, AuditStatus.UNDONE.name, detail)

    /** Prunes audit log entries older than 14 days. */
    suspend fun pruneOldAuditLogs(nowMs: Long = System.currentTimeMillis()): Int {
        val cutoff = nowMs - RETENTION_14_DAYS_MS
        val deleted = db.auditLogs().pruneOlderThan(cutoff)
        if (deleted > 0) AppLog.i("Repo", "Pruned $deleted audit log rows older than 14 days")
        return deleted
    }

    private val mirrorLock = kotlinx.coroutines.sync.Mutex()
    suspend fun syncMarkdownNow(): String {
        mirrorLock.lock()
        try {
        val rules = db.rules().getAll()
        val configs = db.folderConfigs().getAll()
        val summary = cloudSync?.pushAllEnabled(rules, configs)
            ?: RulesMarkdownSync.writeToWorkspaceAndSaf(ctx, prefs.syncTreeUri, rules, configs)
        prefs.lastSyncSummary = summary
            return summary
        } finally { mirrorLock.unlock() }
    }

    suspend fun pullMarkdownFromSaf(): String = pullMarkdownFrom(SyncProvider.SAF)

    suspend fun pullMarkdownFrom(provider: SyncProvider): String {
        mirrorLock.lock()
        try {
        val (status, parsed) = if (cloudSync != null) {
            cloudSync.pullFromProvider(provider)
        } else {
            val p = RulesMarkdownSync.readFromSaf(ctx, prefs.syncTreeUri)
            (if (p != null) "Pulled from SAF" else "No ${RulesMarkdownSync.FILE_NAME} found in SAF folder") to p
        }
        if (parsed == null) {
            prefs.lastSyncSummary = status
            return status
        }
        if (parsed.rules.isNotEmpty()) db.rules().upsertAll(parsed.rules)
        if (parsed.folderConfigs.isNotEmpty()) db.folderConfigs().upsertAll(parsed.folderConfigs)
        var msg = "$status: ${parsed.rules.size} rule(s) & ${parsed.folderConfigs.size} folder toggle(s)"
        if (parsed.skippedRules.isNotEmpty()) {
            msg += "; skipped ${parsed.skippedRules.size} unsupported rule(s): ${parsed.skippedRules.joinToString()}"
            AppLog.w("Repo", "Markdown pull skipped unsupported rules: ${parsed.skippedRules.joinToString()}")
        }
        prefs.lastSyncSummary = msg
        onRulesChanged?.invoke()
        return msg
        } finally { mirrorLock.unlock() }
    }

    suspend fun getBookmarks(): List<BookmarkEntity> = db.bookmarks().getAll()

    /**
     * Adds rules, folder toggles and bookmarks from a settings backup. A rule or toggle with the same id/key is
     * replaced; nothing here is deleted. Bookmarks for a place already bookmarked are skipped.
     * Returns the number of bookmarks actually added.
     */
    suspend fun importBackup(
        rules: List<SortRuleEntity>,
        configs: List<FolderSortConfigEntity>,
        bookmarks: List<BookmarkEntity>,
    ): Int {
        if (rules.isNotEmpty()) db.rules().upsertAll(rules)
        if (configs.isNotEmpty()) db.folderConfigs().upsertAll(configs)
        val have = db.bookmarks().getAll()
        val haveKeys = have.map { it.storage to SortRuleEntity.normalizeKeyPath(it.storage, it.path) }.toMutableSet()
        val haveIds = have.map { it.id }.toMutableSet()
        var next = (have.maxOfOrNull { it.orderIndex } ?: 0) + 1
        val fresh = mutableListOf<BookmarkEntity>()
        for (b in bookmarks) {
            val key = b.storage to SortRuleEntity.normalizeKeyPath(b.storage, b.path)
            if (b.id in haveIds || key in haveKeys) continue
            fresh += b.copy(orderIndex = next++)
            haveIds += b.id
            haveKeys += key
        }
        if (fresh.isNotEmpty()) db.bookmarks().upsertAll(fresh)
        AppLog.i("Repo", "Imported backup: ${rules.size} rule(s), ${configs.size} folder toggle(s), ${fresh.size} bookmark(s)")
        afterRuleMutation()
        return fresh.size
    }

    suspend fun renderRulesMarkdown(): String =
        RulesMarkdownSync.render(db.rules().getAll(), db.folderConfigs().getAll())

    private val mirrorRevision = java.util.concurrent.atomic.AtomicLong()
    private fun afterRuleMutation() {
        onRulesChanged?.invoke()
        if (prefs.autoSyncRulesMd) {
            val revision = mirrorRevision.incrementAndGet()
            scope.launch {
                kotlinx.coroutines.delay(300)
                if (revision == mirrorRevision.get()) try { syncMarkdownNow() }
                catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    AppLog.w("Repo", "Rules mirror failed: " + e.javaClass.simpleName)
                }
            }
        }
    }

    companion object {
        const val RETENTION_14_DAYS_MS = 14L * 24L * 60L * 60L * 1000L
    }
}
