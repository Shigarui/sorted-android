package com.shigarui.sorted.rules

import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FilePaths

/**
 * Creates pre-filled auto-sort rules from a long-pressed sample file ("If That, Then This")
 * or blank rules scoped to a folder.
 */
object RuleFactory {

    /**
     * Long-press on a file -> pre-populate an "If this file type lands in this folder, move it to dest" rule.
     */
    fun fromSampleFile(
        sample: FileEntry,
        suggestedDestType: StorageType = StorageType.LOCAL,
        suggestedDestPath: String = "",
        suggestedDestLabel: String = "",
        nextPriority: Int = 100,
    ): SortRuleEntity {
        val parentPath = FilePaths.parent(sample.path)
        val parentLabel = FilePaths.name(parentPath).ifBlank { "/" }
        val ext = sample.ext
        val (mode, pattern, typeLabel) = if (ext.isNotEmpty()) {
            Triple(MatchMode.EXTENSIONS, ext, ".$ext")
        } else {
            Triple(MatchMode.NAME_GLOB, "${sample.name}*", sample.name)
        }
        val destPath = suggestedDestPath.ifBlank { parentPath }
        val destLabel = suggestedDestLabel.ifBlank { FilePaths.name(destPath).ifBlank { "/" } }

        return SortRuleEntity(
            name = "Sort $typeLabel from $parentLabel",
            priority = nextPriority,
            enabled = true,
            sourceType = sample.storage.name,
            sourcePath = parentPath,
            sourceLabel = parentLabel,
            includeSubfolders = false,
            matchMode = mode.name,
            matchPattern = pattern,
            action = RuleAction.MOVE.name,
            destType = suggestedDestType.name,
            destPath = destPath,
            destLabel = destLabel,
            conflictPolicy = ConflictPolicy.RENAME.name,
            triggerMode = TriggerMode.INSTANT.name,
        )
    }

    fun blankRule(
        sourceType: StorageType,
        sourcePath: String,
        destType: StorageType = StorageType.LOCAL,
        destPath: String = "",
        nextPriority: Int = 100,
    ): SortRuleEntity {
        val srcLabel = FilePaths.name(sourcePath).ifBlank { "/" }
        val dstLabel = FilePaths.name(destPath).ifBlank { "/" }
        return SortRuleEntity(
            name = "Rule in $srcLabel",
            priority = nextPriority,
            enabled = true,
            sourceType = sourceType.name,
            sourcePath = sourcePath,
            sourceLabel = srcLabel,
            includeSubfolders = false,
            matchMode = MatchMode.EXTENSIONS.name,
            matchPattern = "pdf",
            action = RuleAction.MOVE.name,
            destType = destType.name,
            destPath = destPath,
            destLabel = dstLabel,
            conflictPolicy = ConflictPolicy.RENAME.name,
            triggerMode = TriggerMode.INSTANT.name,
        )
    }
}
