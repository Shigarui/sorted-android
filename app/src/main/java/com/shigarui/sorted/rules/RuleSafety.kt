package com.shigarui.sorted.rules

import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType

/**
 * Guards for rules that could wipe a whole drive. A Delete rule that includes subfolders may not start at
 * the top of a storage (phone storage, an SD card / USB drive, `/`, the NAS root or a connection's root):
 * "delete all files, keep folders" there would empty the phone. Point it at a real folder instead.
 */
object RuleSafety {
    private val LOCAL_ROOT = Regex("""^(/|/sdcard|/storage|/storage/emulated|/storage/emulated/\d+|/storage/[^/]+|/mnt/media_rw/[^/]+)$""")

    fun isStorageRoot(type: StorageType, path: String): Boolean {
        val raw = SortRuleEntity.normalizeKeyPath(type, path)
        if (type == StorageType.SAF) return raw.substringAfterLast(':').isBlank() || raw.endsWith("%3A", true)
        val parts = mutableListOf<String>()
        for (part in raw.split('/')) when (part) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
            else -> parts.add(part)
        }
        val p = "/" + parts.joinToString("/")
        return when (type) {
            StorageType.LOCAL -> LOCAL_ROOT.matches(p) || p == "/storage/self/primary"
            StorageType.NAS_WEBDAV -> p == "/"
            StorageType.REMOTE -> p.trim('/').split('/').filter { it.isNotEmpty() }.size <= 1 // "/" or "/<connection>"
            StorageType.SAF -> false // a picked folder: can't tell, and it is the user's own pick
        }
    }

    /** Why this rule may not be saved or run, or null when it's fine. */
    fun problem(rule: SortRuleEntity): String? =
        if (rule.ruleAction.isSync) {
            when {
                rule.srcStorage != StorageType.LOCAL || rule.dstStorage != StorageType.LOCAL ->
                    "Sync needs two local folders (phone, SD or USB)."
                listOf(rule.sourcePath, rule.destPath).any {
                    !java.io.File(it.trim()).isAbsolute || ".." in it.split('/') || isStorageRoot(StorageType.LOCAL, it)
                } -> "Choose two folders inside a drive, not a drive root."
                FolderSync.overlap(rule.sourcePath.trim(), rule.destPath.trim()) ->
                    "Sync folders must be separate, not inside each other."
                else -> null
            }
        } else if ((rule.dstStorage == StorageType.SAF && rule.ruleAction.needsDestination &&
                (rule.srcStorage != StorageType.LOCAL || rule.ruleAction == RuleAction.SORT_GAMES)) ||
            (rule.srcStorage == StorageType.SAF && rule.ruleAction in setOf(RuleAction.EXTRACT, RuleAction.SORT_GAMES))) {
            "Choose a local folder or connection for this rule. Android document folders cannot perform this operation."
        } else if (rule.ruleAction == RuleAction.DELETE && rule.includeSubfolders && isStorageRoot(rule.srcStorage, rule.sourcePath)) {
            "A Delete rule with subfolders can't start at the top of a drive. Pick a folder inside it."
        } else {
            null
        }
}
