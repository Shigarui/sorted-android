package com.shigarui.sorted.rules

import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.AuditLogEntity
import com.shigarui.sorted.data.AuditStatus
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.FailedTransferEntity
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.QueueStatus
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.StorageBackend
import com.shigarui.sorted.storage.TransferOutcome

data class PlannedAction(
    val rule: SortRuleEntity,
    val file: FileEntry,
    val destDir: String,
)

data class ExecutionSummary(
    val dryRun: Boolean,
    val scannedFiles: Int,
    val matchedCount: Int,
    val movedCount: Int,
    val copiedCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val deletedCount: Int = 0,
    val extractedCount: Int = 0,
    val planned: List<PlannedAction> = emptyList(),
) {
    fun shortText(): String = if (dryRun) {
        "Dry run: $matchedCount match(es) across $scannedFiles file(s)" +
            (if (skippedCount > 0 || failedCount > 0) ". $skippedCount skipped, $failedCount failed. See Activity." else "")
    } else {
        val done = movedCount + copiedCount
        buildString {
            append("$done sorted")
            if (extractedCount > 0) append(", $extractedCount extracted")
            if (deletedCount > 0) append(", $deletedCount deleted")
            if (skippedCount > 0) append(", $skippedCount skipped")
            if (failedCount > 0) append(", $failedCount failed")
        }
    }
}

/** Persistence hooks for [RuleExecutor] so JVM tests can run without Android Room. */
interface ExecutionSink {
    suspend fun getRules(): List<SortRuleEntity>
    suspend fun getFolderConfigs(): List<FolderSortConfigEntity>
    suspend fun logAudit(entry: AuditLogEntity)
    suspend fun logBatch(entries: List<AuditLogEntity>) { entries.forEach { logAudit(it) } }
    suspend fun receipt(rule: String, path: String): com.shigarui.sorted.data.CopyReceipt? = null
    suspend fun recordCopy(entry: com.shigarui.sorted.data.CopyReceipt) {}
    suspend fun recordRuleRun(ruleId: String, movedDelta: Int)
    suspend fun enqueueFailure(item: FailedTransferEntity)
    suspend fun getPendingFailures(): List<FailedTransferEntity>
    suspend fun resolveFailure(id: String)
    suspend fun pruneOldAuditLogs()
}

/**
 * Executes priority-ordered auto-sort rules across Local, SAF, and NAS WebDAV.
 * Supports Dry Run preview, single-file instant landings, per-folder runs, and failure queue retries.
 */
class RuleExecutor(
    private val backend: StorageBackend,
    private val sink: ExecutionSink,
    /** Paths rules must leave alone for now (files the user just put back with Undo). */
    private val isHeldBack: (String) -> Boolean = { false },
    /** True when a path is on an SD card / USB drive that isn't plugged in (those rules wait instead of failing). */
    private val driveGone: (StorageType, String) -> Boolean = { _, _ -> false },
) {

    /** A rule whose source folder or destination is on an unplugged drive just waits for it. */
    private fun waitsForDrive(r: SortRuleEntity): Boolean =
        driveGone(r.srcStorage, r.sourcePath) || (r.ruleAction.needsDestination && driveGone(r.dstStorage, r.destPath))

    private val execution = kotlinx.coroutines.sync.Mutex()
    private val recent = linkedMapOf<String, Long>()
    private var pending = emptyList<FailedTransferEntity>()
    private val audits = mutableListOf<AuditLogEntity>()
    private suspend fun log(entry: AuditLogEntity) {
        audits += entry
        if (audits.size >= 40) flush()
    }
    private suspend fun flush() {
        if (audits.isEmpty()) return
        val batch = audits.toList()
        audits.clear()
        sink.logBatch(batch)
    }
    private suspend fun <T> serialized(block: suspend () -> T): T {
        execution.lock()
        try {
            pending = sink.getPendingFailures()
            return block()
        } finally {
            try { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { flush() } }
            finally { execution.unlock() }
        }
    }
    suspend fun runAll(triggerFilter: Set<TriggerMode>? = null, onlyFolderKey: String? = null,
        onlyRuleId: String? = null, dryRun: Boolean = false, dueRuleIds: Set<String>? = null): ExecutionSummary =
        serialized { runLocked(triggerFilter, onlyFolderKey, onlyRuleId, dryRun, dueRuleIds) }

    private suspend fun runLocked(
        triggerFilter: Set<TriggerMode>? = null,
        onlyFolderKey: String? = null,
        onlyRuleId: String? = null,
        dryRun: Boolean = false,
        /** Null runs every candidate. Otherwise the others still claim the files they would win, but leave them for their own turn. */
        dueRuleIds: Set<String>? = null,
    ): ExecutionSummary {
        val allRules = sink.getRules()
        val folderConfigs = sink.getFolderConfigs().associateBy { it.folderKey }
        if (!dryRun) {
            val active = allRules.filter { it.enabled }.associateBy { it.id }
            pending.filter { it.ruleId !in active }.forEach { sink.resolveFailure(it.id) }
            val valid = pending.filter { it.ruleId in active }
            val unique = valid.sortedByDescending { it.lastAttemptAt }.distinctBy { it.ruleId to it.sourcePath }
            (valid - unique.toSet()).forEach { sink.resolveFailure(it.id) }
            pending = unique
        }

        val candidates = allRules
            .filter { r ->
                r.enabled &&
                    (triggerFilter == null || r.trigger in triggerFilter) &&
                    (onlyFolderKey == null || r.folderKey() == onlyFolderKey ||
                        (r.ruleAction == RuleAction.SYNC_TWO &&
                            SortRuleEntity.folderKeyOf(r.dstStorage, r.destPath) == onlyFolderKey)) &&
                    (onlyRuleId == null || r.id == onlyRuleId)
            }
            .filter { r ->
                val wait = waitsForDrive(r)
                if (wait) AppLog.i("Rules", "Rule '${r.name}' waits: its drive isn't plugged in")
                !wait
            }

        val candidateRules = RuleMatcher.prepare(candidates, folderConfigs)
        if (candidateRules.isEmpty()) {
            return ExecutionSummary(dryRun, 0, 0, 0, 0, 0, 0)
        }

        // Group distinct source folders to avoid listing the same folder repeatedly.
        fun due(r: RuleMatcher.PreparedRule) = dueRuleIds == null || r.rule.id in dueRuleIds
        // Picked folders can't be matched by path, so a waiting rule there claims its files from its own listing.
        val dueSaf = candidateRules.filter { due(it) && it.rule.srcStorage == StorageType.SAF }.mapTo(hashSetOf()) { it.source }
        val sourceScopes = candidateRules
            .filter { due(it) || (it.rule.srcStorage == StorageType.SAF && it.source in dueSaf) }
            .map { Triple(it.rule.srcStorage, it.source, it.rule.includeSubfolders) }
            .distinct()
            // Visit direct SAF children before recursive listings so both kinds of rule compete for them.
            .sortedBy { it.first == StorageType.SAF && it.third }

        val nowMs = System.currentTimeMillis()
        val seenFilePaths = HashSet<String>()
        val checkedPairs = HashSet<Pair<String, String>>()
        var scanned = 0
        var matched = 0
        var moved = 0
        var copied = 0
        var skipped = 0
        var failed = 0
        var deleted = 0
        var extracted = 0
        val planned = mutableListOf<PlannedAction>()
        val perRuleHits = mutableMapOf<String, Int>()

        for ((srcType, srcPath, includeSub) in sourceScopes) {
            // SAF document IDs are opaque. Only the provider listing establishes folder membership.
            val scopedRules = candidateRules.filter {
                it.rule.srcStorage == srcType && (srcType != StorageType.SAF ||
                    (it.source == srcPath && (!includeSub || it.rule.includeSubfolders)))
            }
            val entries = try {
                backend.list(srcType, srcPath, includeSub)
            } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                AppLog.w("Rules", "Could not list $srcType:$srcPath: ${e.message}")
                continue
            }

            if (!dryRun && srcType != StorageType.SAF) {
                val listed = entries.mapTo(hashSetOf()) { it.path }
                pending.filter { it.sourceType == srcType.name && FilePaths.parent(it.sourcePath) == srcPath &&
                    it.sourcePath !in listed && scopedRules.any { candidate -> candidate.rule.id == it.ruleId }
                }.forEach { sink.resolveFailure(it.id) }
            }
            val companions = if (srcType == StorageType.LOCAL && scopedRules.any { it.rule.ruleAction == RuleAction.SORT_GAMES }) {
                entries.filter { it.ext.equals("cue", true) }.flatMap { com.shigarui.sorted.games.GameSort.companions(it) }
                    .mapTo(hashSetOf()) { it.path }
            } else emptySet()
            for (file in entries) {
                if (file.path in companions || (srcType == StorageType.LOCAL && file.ext.equals("srm", true) && scopedRules.any { it.rule.ruleAction == RuleAction.SORT_GAMES })) continue
                if (triggerFilter != null && !dryRun && (recent[file.path] ?: 0L) > System.currentTimeMillis()) continue
                if (file.isDir || isHeldBack(file.path)) continue
                val uniqueKey = "${file.storage.name}:${file.path}"
                if (!seenFilePaths.add(uniqueKey)) continue
                scanned++

                val winningRule = RuleMatcher.firstPreparedMatch(file, scopedRules, nowMs) ?: continue
                if (dueRuleIds != null && winningRule.id !in dueRuleIds) continue
                if (!dryRun && triggerFilter != null) {
                    val failure = pending.firstOrNull { it.ruleId == winningRule.id && it.sourcePath == file.path }
                    if (failure != null && (failure.retryCount >= 8 ||
                        nowMs - failure.lastAttemptAt < (60000L shl failure.retryCount.coerceIn(0, 7)))) continue
                }
                if (winningRule.ruleAction.isSync) {
                    val pair = if (winningRule.ruleAction == RuleAction.SYNC_TWO)
                        winningRule.id to (RuleMatcher.relativePath(file, winningRule) ?: continue) else null
                    if (pair != null && pair in checkedPairs) continue
                    val result = try {
                        FolderSync.run(winningRule, file, sink, dryRun, isHeldBack)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        FolderSync.Result(AuditStatus.FAILED, winningRule.destPath,
                            "Sync failed: ${e.message}. Check folders and run again.")
                    }
                    // Only revisit this pair if the other side changed and still needs its filters checked.
                    if (pair != null && !result.needsReverse) checkedPairs.add(pair)
                    if (result.detail.isNotEmpty()) {
                        log(audit(winningRule, file, result.status, result.target, result.detail))
                    }
                    when (result.status) {
                        AuditStatus.SKIPPED -> { if (result.detail.isNotEmpty()) skipped++; continue }
                        AuditStatus.FAILED -> { failed++; continue }
                        AuditStatus.MOVED -> moved++
                        AuditStatus.COPIED -> copied++
                        else -> Unit
                    }
                    matched++
                    planned += PlannedAction(winningRule, file, FilePaths.parent(result.target))
                    if (!dryRun) {
                        recent[result.target] = System.currentTimeMillis() + 15000
                        if (recent.size > 4096) recent.remove(recent.keys.first())
                        perRuleHits[winningRule.id] = (perRuleHits[winningRule.id] ?: 0) + 1
                    }
                    continue
                }
                matched++
                planned += PlannedAction(winningRule, file, winningRule.destPath)

                if (dryRun) {
                    log(
                        AuditLogEntity(
                            ruleId = winningRule.id,
                            ruleName = winningRule.name,
                            sourcePath = file.path,
                            destPath = FilePaths.join(winningRule.destPath, file.name),
                            fileName = file.name,
                            fileSize = file.size,
                            action = winningRule.action,
                            status = AuditStatus.DRY_RUN.name,
                            detail = dryRunDetail(winningRule),
                        )
                    )
                    continue
                }

                when (executeSingle(winningRule, file)) {
                    AuditStatus.MOVED -> {
                        moved++
                        perRuleHits[winningRule.id] = (perRuleHits[winningRule.id] ?: 0) + 1
                    }
                    AuditStatus.COPIED -> {
                        copied++
                        perRuleHits[winningRule.id] = (perRuleHits[winningRule.id] ?: 0) + 1
                    }
                    AuditStatus.DELETED -> {
                        deleted++
                        perRuleHits[winningRule.id] = (perRuleHits[winningRule.id] ?: 0) + 1
                    }
                    AuditStatus.EXTRACTED -> {
                        extracted++
                        perRuleHits[winningRule.id] = (perRuleHits[winningRule.id] ?: 0) + 1
                    }
                    AuditStatus.SKIPPED -> skipped++
                    AuditStatus.FAILED -> failed++
                    AuditStatus.DRY_RUN, AuditStatus.UNDONE -> {}
                }
            }
        }

        if (!dryRun) {
            for ((ruleId, count) in perRuleHits) {
                sink.recordRuleRun(ruleId, count)
            }
            sink.pruneOldAuditLogs()
        }

        return ExecutionSummary(
            dryRun = dryRun,
            scannedFiles = scanned,
            matchedCount = matched,
            movedCount = moved,
            copiedCount = copied,
            skippedCount = skipped,
            failedCount = failed,
            deletedCount = deleted,
            extractedCount = extracted,
            planned = planned,
        )
    }

    /** Evaluates a single newly landed file (called by [InstantFolderWatcher]). */
    suspend fun handleLandedFile(file: FileEntry, enabled: () -> Boolean = { true }): AuditStatus? =
        serialized { if (enabled()) landed(file) else null }
    private suspend fun landed(file: FileEntry): AuditStatus? {
        recent.entries.removeAll { it.value < System.currentTimeMillis() }
        if (file.path in recent.keys) return null
        if (file.isDir || RuleMatcher.isTemporaryDownload(file.name) || isHeldBack(file.path)) return null
        val rules = sink.getRules().filter { it.enabled && !it.ruleAction.isSync && it.trigger == TriggerMode.INSTANT && !waitsForDrive(it) }
        val configs = sink.getFolderConfigs().associateBy { it.folderKey }
        if (file.storage == StorageType.LOCAL && rules.any { it.ruleAction == RuleAction.SORT_GAMES &&
                it.sourcePath.trimEnd('/') == FilePaths.parent(file.path) } &&
            (file.ext.equals("srm", true) || com.shigarui.sorted.games.GameSort.isTrackOfCue(java.io.File(file.path)))) return null
        val match = RuleMatcher.findFirstMatch(file, rules, configs) ?: return null
        if (configs[match.folderKey()]?.watchInstant == false) return null
        val status = executeSingle(match, file)
        if (status in COUNTED) {
            sink.recordRuleRun(match.id, 1)
        }
        return status
    }

    private fun dryRunDetail(rule: SortRuleEntity): String {
        val dest = rule.destLabel.ifBlank { rule.destPath }
        return when (rule.ruleAction) {
            RuleAction.DELETE -> "Would delete" + if (rule.olderThanHours > 0) " (older than ${ageLabel(rule.olderThanHours)})" else ""
            RuleAction.EXTRACT -> "Would extract to $dest" + if (rule.deleteAfterExtract) ", then delete the archive" else ""
            RuleAction.SORT_GAMES -> "Would move to $dest/<console folder>"
            else -> "Would ${rule.ruleAction.label.lowercase()} to $dest"
        }
    }

    private fun audit(rule: SortRuleEntity, file: FileEntry, status: AuditStatus, dest: String, detail: String) =
        AuditLogEntity(
            ruleId = rule.id,
            ruleName = rule.name,
            sourcePath = file.path,
            destPath = dest,
            fileName = file.name,
            fileSize = file.size,
            action = rule.action,
            status = status.name,
            detail = detail,
        )

    private suspend fun executeSingle(rule: SortRuleEntity, file: FileEntry): AuditStatus = when (rule.ruleAction) {
        RuleAction.SYNC_ONE, RuleAction.SYNC_TWO, RuleAction.SYNC_MOVE -> error("Sync needs a folder pass")
        RuleAction.DELETE -> executeDelete(rule, file)
        RuleAction.EXTRACT -> executeExtract(rule, file)
        RuleAction.SORT_GAMES -> executeSortGame(rule, file)
        RuleAction.MOVE, RuleAction.COPY -> executeTransfer(rule, file)
    }

    private suspend fun executeDelete(rule: SortRuleEntity, file: FileEntry): AuditStatus = try {
        val trashPath = backend.deleteEntry(file)
        log(
            audit(rule, file, AuditStatus.DELETED, trashPath.orEmpty(), if (trashPath != null) "Moved to trash" else "Deleted")
        )
        AuditStatus.DELETED
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        // Not queued for retry: the item is still there, so the next pass tries again.
        val msg = e.message ?: e.javaClass.simpleName
        AppLog.e("Rules", "Delete rule '${rule.name}' failed on ${file.name}: $msg", e)
        log(audit(rule, file, AuditStatus.FAILED, "", msg))
        AuditStatus.FAILED
    }

    private suspend fun executeExtract(rule: SortRuleEntity, file: FileEntry): AuditStatus = try {
        val overwrite = rule.conflict == ConflictPolicy.OVERWRITE
        when (val outcome = backend.extractArchive(file, rule.destPath, overwrite)) {
            is TransferOutcome.Skipped -> {
                log(audit(rule, file, AuditStatus.SKIPPED, rule.destPath, outcome.reason))
                AuditStatus.SKIPPED
            }
            is TransferOutcome.Completed -> {
                var detail = (if (outcome.newFolder) "New folder · " else "") + "Extracted ${outcome.itemCount} file(s)"
                if (rule.deleteAfterExtract) {
                    detail += try {
                        backend.deleteEntry(file)
                        deleteOtherRarVolumes(file)
                        ", archive deleted"
                    } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
                        AppLog.w("Rules", "Extracted ${file.name} but could not delete it: ${e.message}")
                        ", could not delete archive: ${e.message}"
                    }
                }
                log(audit(rule, file, AuditStatus.EXTRACTED, outcome.destPath, detail))
                AuditStatus.EXTRACTED
            }
        }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        val msg = e.message ?: e.javaClass.simpleName
        AppLog.e("Rules", "Extract rule '${rule.name}' failed on ${file.name}: $msg", e)
        log(audit(rule, file, AuditStatus.FAILED, rule.destPath, msg))
        AuditStatus.FAILED
    }

    /** After extracting `game.part1.rar` with delete-after on, also remove `game.part2.rar`, ... */
    private suspend fun deleteOtherRarVolumes(first: FileEntry) {
        val parent = FilePaths.parent(first.path)
        val siblings = backend.list(first.storage, parent, false).filter { !it.isDir }
        val names = RuleMatcher.otherRarVolumes(first.name, siblings.map { it.name }).toSet()
        siblings.filter { it.name in names }.forEach { backend.deleteEntry(it) }
    }

    /** Moves a game into `dest/<console folder>`, with the track files of a cue sheet and any matching `.srm` save. */
    private suspend fun executeSortGame(rule: SortRuleEntity, file: FileEntry): AuditStatus {
        val console = com.shigarui.sorted.games.GameSort.consoleFor(file)
            ?: return AuditStatus.SKIPPED.also { log(audit(rule, file, AuditStatus.SKIPPED, "", "Not a game Sorted recognises")) }
        val destDir = com.shigarui.sorted.games.GameSort.destFolder(rule.destPath, console)
        val companions = com.shigarui.sorted.games.GameSort.companions(file) + com.shigarui.sorted.games.GameSort.saves(file)
        if (file.ext.equals("cue", true) && companions.none { !it.ext.equals("srm", true) }) return AuditStatus.SKIPPED
        if (companions.isNotEmpty() && rule.dstStorage == StorageType.LOCAL &&
            companions.any { java.io.File(destDir, it.name).exists() }) {
            log(audit(rule, file, AuditStatus.SKIPPED, destDir, "A disc track or save already exists"))
            return AuditStatus.SKIPPED
        }
        val move = rule.copy(destPath = destDir, action = RuleAction.MOVE.name, destLabel = console.label)
        val status = executeTransfer(move, file, sortGame = true)
        if (status == AuditStatus.MOVED) {
            for (t in companions) {
                if (executeTransfer(move.copy(conflictPolicy = ConflictPolicy.SKIP.name), t) != AuditStatus.MOVED)
                    return AuditStatus.FAILED
            }
        }
        return status
    }

    private suspend fun executeTransfer(rule: SortRuleEntity, file: FileEntry, sortGame: Boolean = false): AuditStatus {
        val copy = rule.ruleAction == RuleAction.COPY
        val stamp = listOf(rule.sourceType, file.size, file.modifiedMs, rule.destType, rule.destPath, rule.conflict).joinToString("|")
        if (copy && (file.modifiedMs > 0 || rule.conflict == ConflictPolicy.RENAME)) {
            val last = sink.receipt(rule.id, file.path)
            if (last?.fingerprint == stamp && (rule.dstStorage != StorageType.LOCAL || java.io.File(last.destination).exists()))
                return AuditStatus.SKIPPED
        }
        val failures = pending.filter { it.ruleId == rule.id && it.sourcePath == file.path }
        val prior = failures.firstOrNull()
        failures.drop(1).forEach { sink.resolveFailure(it.id) }
        return try {
            val outcome = backend.transferFile(
                srcType = file.storage,
                srcPath = file.path,
                destType = rule.dstStorage,
                destDirPath = rule.destPath,
                action = rule.ruleAction,
                conflict = if (copy && file.modifiedMs <= 0 && rule.conflict == ConflictPolicy.RENAME) ConflictPolicy.SKIP else rule.conflict,
            )
            prior?.let { sink.resolveFailure(it.id) }
            when (outcome) {
                is TransferOutcome.Completed -> {
                    if (copy) sink.recordCopy(com.shigarui.sorted.data.CopyReceipt(rule.id, file.path, stamp, outcome.destPath))
                    recent[outcome.destPath] = System.currentTimeMillis() + 15000
                    if (recent.size > 4096) recent.remove(recent.keys.first())
                    val status = if (rule.ruleAction == RuleAction.MOVE) AuditStatus.MOVED else AuditStatus.COPIED
                    log(
                        AuditLogEntity(
                            ruleId = rule.id,
                            ruleName = rule.name,
                            sourcePath = file.path,
                            destPath = outcome.destPath,
                            fileName = file.name,
                            fileSize = file.size,
                            action = rule.action,
                            status = status.name,
                            detail = "${status.label} to ${rule.destLabel.ifBlank { rule.destPath }}" +
                                com.shigarui.sorted.storage.MoveCleanup.note(outcome.kept).let { if (it.isEmpty()) "" else " · $it" },
                        )
                    )
                    status
                }
                is TransferOutcome.Skipped -> {
                    log(
                        AuditLogEntity(
                            ruleId = rule.id,
                            ruleName = rule.name,
                            sourcePath = file.path,
                            destPath = FilePaths.join(rule.destPath, file.name),
                            fileName = file.name,
                            fileSize = file.size,
                            action = rule.action,
                            status = AuditStatus.SKIPPED.name,
                            detail = outcome.reason,
                        )
                    )
                    AuditStatus.SKIPPED
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val msg = e.message ?: e.javaClass.simpleName
            AppLog.e("Rules", "Rule '${rule.name}' failed on ${file.name}: $msg", e)
            log(
                AuditLogEntity(
                    ruleId = rule.id,
                    ruleName = rule.name,
                    sourcePath = file.path,
                    destPath = FilePaths.join(rule.destPath, file.name),
                    fileName = file.name,
                    fileSize = file.size,
                    action = rule.action,
                    status = AuditStatus.FAILED.name,
                    detail = msg,
                )
            )
            sink.enqueueFailure(
                FailedTransferEntity(
                    id = prior?.id ?: java.util.UUID.randomUUID().toString(),
                    ruleId = rule.id,
                    ruleName = rule.name,
                    sourceType = file.storage.name,
                    sourcePath = file.path,
                    destType = rule.destType,
                    destPath = rule.destPath,
                    fileName = file.name,
                    fileSize = file.size,
                    action = if (sortGame) RuleAction.SORT_GAMES.name else rule.action,
                    conflictPolicy = rule.conflictPolicy,
                    errorMessage = msg,
                    retryCount = prior?.retryCount?.coerceIn(0, 7)?.plus(1) ?: 0,
                    status = QueueStatus.QUEUED.name,
                )
            )
            AuditStatus.FAILED
        }
    }

    companion object {
        private val COUNTED = setOf(AuditStatus.MOVED, AuditStatus.COPIED, AuditStatus.DELETED, AuditStatus.EXTRACTED)

        fun ageLabel(hours: Int): String = if (hours % 24 == 0) "${hours / 24} day(s)" else "$hours hour(s)"
    }

    /** Retries all queued failed transfers; returns (succeeded, stillFailed). */
    suspend fun retryPendingFailures(): Pair<Int, Int> {
        val pending = sink.getPendingFailures()
        var ok = 0
        var stillFailed = 0
        for (item in pending) {
            if (retryOne(item)) ok++ else stillFailed++
        }
        return ok to stillFailed
    }

    suspend fun retryOne(item: FailedTransferEntity): Boolean = serialized { retryLocked(item) }
    private suspend fun retryLocked(item: FailedTransferEntity): Boolean {
        if (pending.none { it.id == item.id } || isHeldBack(item.sourcePath)) return false
        val rule = sink.getRules().firstOrNull { it.id == item.ruleId && it.enabled } ?: return false
        if (rule.sourceType != item.sourceType || rule.destType != item.destType ||
            (rule.ruleAction != RuleAction.SORT_GAMES && (rule.action != item.action || rule.destPath != item.destPath))) {
            sink.resolveFailure(item.id)
            return false
        }
        if (waitsForDrive(rule)) return false
        if (sink.getFolderConfigs().any { it.folderKey == rule.folderKey() && !it.autoSortEnabled }) return false
        val retryAction = RuleAction.parse(item.action)
        if (retryAction == RuleAction.SORT_GAMES) {
            if (item.sourceType != StorageType.LOCAL.name) return false
            if (rule.ruleAction != retryAction) return false
            val game = java.io.File(item.sourcePath)
            if (!game.isFile) return false
            return executeSortGame(rule, FileEntry(StorageType.LOCAL, game.absolutePath, game.name, false,
                game.length(), game.lastModified())) == AuditStatus.MOVED
        }
        if (retryAction != RuleAction.MOVE && retryAction != RuleAction.COPY) {
            sink.resolveFailure(item.id) // delete/extract rules re-run on the next pass instead
            return true
        }
        return try {
            val outcome = backend.transferFile(
                srcType = StorageType.parse(item.sourceType),
                srcPath = item.sourcePath,
                destType = StorageType.parse(item.destType),
                destDirPath = item.destPath,
                action = RuleAction.parse(item.action),
                conflict = if (retryAction == RuleAction.COPY && ConflictPolicy.parse(item.conflictPolicy) == ConflictPolicy.RENAME)
                    ConflictPolicy.SKIP else ConflictPolicy.parse(item.conflictPolicy),
            )
            sink.resolveFailure(item.id)
            val status = when (outcome) {
                is TransferOutcome.Skipped -> AuditStatus.SKIPPED
                is TransferOutcome.Completed -> if (RuleAction.parse(item.action) == RuleAction.MOVE) AuditStatus.MOVED else AuditStatus.COPIED
            }
            val dest = (outcome as? TransferOutcome.Completed)?.destPath ?: item.destPath
            log(
                AuditLogEntity(
                    ruleId = item.ruleId,
                    ruleName = item.ruleName,
                    sourcePath = item.sourcePath,
                    destPath = dest,
                    fileName = item.fileName,
                    fileSize = item.fileSize,
                    action = item.action,
                    status = status.name,
                    detail = "Retry succeeded",
                )
            )
            if (status == AuditStatus.MOVED || status == AuditStatus.COPIED) {
                sink.recordRuleRun(item.ruleId, 1)
            }
            true
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val msg = e.message ?: e.javaClass.simpleName
            sink.enqueueFailure(
                item.copy(
                    retryCount = item.retryCount.coerceIn(0, 7) + 1,
                    lastAttemptAt = System.currentTimeMillis(),
                    errorMessage = msg,
                    status = QueueStatus.QUEUED.name,
                )
            )
            false
        }
    }
}
