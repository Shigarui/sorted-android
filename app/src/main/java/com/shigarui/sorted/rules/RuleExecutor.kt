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
        "Dry run: $matchedCount match(es) across $scannedFiles file(s)"
    } else {
        val done = movedCount + copiedCount
        buildString {
            append("$done sorted")
            if (extractedCount > 0) append(", $extractedCount extracted")
            if (deletedCount > 0) append(", $deletedCount deleted")
            if (skippedCount > 0) append(", $skippedCount skipped")
            if (failedCount > 0) append(", $failedCount failed (queued)")
        }
    }
}

/** Persistence hooks for [RuleExecutor] so JVM tests can run without Android Room. */
interface ExecutionSink {
    suspend fun getRules(): List<SortRuleEntity>
    suspend fun getFolderConfigs(): List<FolderSortConfigEntity>
    suspend fun logAudit(entry: AuditLogEntity)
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

    suspend fun runAll(
        triggerFilter: Set<TriggerMode>? = null,
        onlyFolderKey: String? = null,
        onlyRuleId: String? = null,
        dryRun: Boolean = false,
    ): ExecutionSummary {
        val allRules = sink.getRules()
        val folderConfigs = sink.getFolderConfigs().associateBy { it.folderKey }

        val candidates = allRules
            .filter { r ->
                r.enabled &&
                    (triggerFilter == null || r.trigger in triggerFilter) &&
                    (onlyFolderKey == null || r.folderKey() == onlyFolderKey) &&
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
        val sourceScopes = candidateRules
            .map { Triple(it.rule.srcStorage, it.source, it.rule.includeSubfolders) }
            .distinct()
            // Visit direct SAF children before recursive listings so both kinds of rule compete for them.
            .sortedBy { it.first == StorageType.SAF && it.third }

        val nowMs = System.currentTimeMillis()
        val seenFilePaths = HashSet<String>()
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
                AppLog.w("Rules", "Could not list $srcType:$srcPath: ${e.message}")
                continue
            }

            for (file in entries) {
                if (file.isDir || isHeldBack(file.path)) continue
                val uniqueKey = "${file.storage.name}:${file.path}"
                if (!seenFilePaths.add(uniqueKey)) continue
                scanned++

                val winningRule = RuleMatcher.firstPreparedMatch(file, scopedRules, nowMs) ?: continue
                matched++
                planned += PlannedAction(winningRule, file, winningRule.destPath)

                if (dryRun) {
                    sink.logAudit(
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
    suspend fun handleLandedFile(file: FileEntry): AuditStatus? {
        if (file.isDir || RuleMatcher.isTemporaryDownload(file.name) || isHeldBack(file.path)) return null
        val rules = sink.getRules().filter { it.enabled && it.trigger == TriggerMode.INSTANT && !waitsForDrive(it) }
        val configs = sink.getFolderConfigs().associateBy { it.folderKey }
        val match = RuleMatcher.findFirstMatch(file, rules, configs) ?: return null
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
        RuleAction.DELETE -> executeDelete(rule, file)
        RuleAction.EXTRACT -> executeExtract(rule, file)
        RuleAction.SORT_GAMES -> executeSortGame(rule, file)
        RuleAction.MOVE, RuleAction.COPY -> executeTransfer(rule, file)
    }

    private suspend fun executeDelete(rule: SortRuleEntity, file: FileEntry): AuditStatus = try {
        val trashPath = backend.deleteEntry(file)
        sink.logAudit(
            audit(rule, file, AuditStatus.DELETED, trashPath.orEmpty(), if (trashPath != null) "Moved to trash" else "Deleted")
        )
        AuditStatus.DELETED
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        // Not queued for retry: the item is still there, so the next pass tries again.
        val msg = e.message ?: e.javaClass.simpleName
        AppLog.e("Rules", "Delete rule '${rule.name}' failed on ${file.name}: $msg", e)
        sink.logAudit(audit(rule, file, AuditStatus.FAILED, "", msg))
        AuditStatus.FAILED
    }

    private suspend fun executeExtract(rule: SortRuleEntity, file: FileEntry): AuditStatus = try {
        val overwrite = rule.conflict == ConflictPolicy.OVERWRITE
        when (val outcome = backend.extractArchive(file, rule.destPath, overwrite)) {
            is TransferOutcome.Skipped -> {
                sink.logAudit(audit(rule, file, AuditStatus.SKIPPED, rule.destPath, outcome.reason))
                AuditStatus.SKIPPED
            }
            is TransferOutcome.Completed -> {
                var detail = "Extracted ${outcome.itemCount} file(s)"
                if (rule.deleteAfterExtract) {
                    detail += try {
                        backend.deleteEntry(file)
                        deleteOtherRarVolumes(file)
                        ", archive deleted"
                    } catch (e: Exception) {
                        AppLog.w("Rules", "Extracted ${file.name} but could not delete it: ${e.message}")
                        ", could not delete archive: ${e.message}"
                    }
                }
                sink.logAudit(audit(rule, file, AuditStatus.EXTRACTED, outcome.destPath, detail))
                AuditStatus.EXTRACTED
            }
        }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        val msg = e.message ?: e.javaClass.simpleName
        AppLog.e("Rules", "Extract rule '${rule.name}' failed on ${file.name}: $msg", e)
        sink.logAudit(audit(rule, file, AuditStatus.FAILED, rule.destPath, msg))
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
            ?: return AuditStatus.SKIPPED.also { sink.logAudit(audit(rule, file, AuditStatus.SKIPPED, "", "Not a game Sorted recognises")) }
        val destDir = com.shigarui.sorted.games.GameSort.destFolder(rule.destPath, console)
        val companions = com.shigarui.sorted.games.GameSort.companions(file) + com.shigarui.sorted.games.GameSort.saves(file)
        val status = executeTransfer(rule.copy(destPath = destDir, action = RuleAction.MOVE.name, destLabel = console.label), file)
        if (status == AuditStatus.MOVED) {
            for (t in companions) {
                runCatching { backend.transferFile(t.storage, t.path, rule.dstStorage, destDir, RuleAction.MOVE, rule.conflict) }
                    .onFailure { AppLog.w("Rules", "Moved ${file.name} but not ${t.name}: ${it.message}") }
            }
        }
        return status
    }

    private suspend fun executeTransfer(rule: SortRuleEntity, file: FileEntry): AuditStatus {
        return try {
            val outcome = backend.transferFile(
                srcType = file.storage,
                srcPath = file.path,
                destType = rule.dstStorage,
                destDirPath = rule.destPath,
                action = rule.ruleAction,
                conflict = rule.conflict,
            )
            when (outcome) {
                is TransferOutcome.Completed -> {
                    val status = if (rule.ruleAction == RuleAction.MOVE) AuditStatus.MOVED else AuditStatus.COPIED
                    sink.logAudit(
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
                    sink.logAudit(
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
            val msg = e.message ?: e.javaClass.simpleName
            AppLog.e("Rules", "Rule '${rule.name}' failed on ${file.name}: $msg", e)
            sink.logAudit(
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
                    ruleId = rule.id,
                    ruleName = rule.name,
                    sourceType = file.storage.name,
                    sourcePath = file.path,
                    destType = rule.destType,
                    destPath = rule.destPath,
                    fileName = file.name,
                    fileSize = file.size,
                    action = rule.action,
                    conflictPolicy = rule.conflictPolicy,
                    errorMessage = msg,
                    retryCount = 0,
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

    suspend fun retryOne(item: FailedTransferEntity): Boolean {
        val retryAction = RuleAction.parse(item.action)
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
                conflict = ConflictPolicy.parse(item.conflictPolicy),
            )
            sink.resolveFailure(item.id)
            val status = when (outcome) {
                is TransferOutcome.Skipped -> AuditStatus.SKIPPED
                is TransferOutcome.Completed -> if (RuleAction.parse(item.action) == RuleAction.MOVE) AuditStatus.MOVED else AuditStatus.COPIED
            }
            val dest = (outcome as? TransferOutcome.Completed)?.destPath ?: item.destPath
            sink.logAudit(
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
            val msg = e.message ?: e.javaClass.simpleName
            sink.enqueueFailure(
                item.copy(
                    retryCount = item.retryCount + 1,
                    lastAttemptAt = System.currentTimeMillis(),
                    errorMessage = msg,
                    status = QueueStatus.QUEUED.name,
                )
            )
            false
        }
    }
}
