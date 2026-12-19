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
        val p = SortRuleEntity.normalizeKeyPath(type, path).ifEmpty { "/" }
        return when (type) {
            StorageType.LOCAL -> LOCAL_ROOT.matches(p)
            StorageType.NAS_WEBDAV -> p == "/"
            StorageType.REMOTE -> p.trim('/').split('/').filter { it.isNotEmpty() }.size <= 1 // "/" or "/<connection>"
            StorageType.SAF -> false // a picked folder: can't tell, and it is the user's own pick
        }
    }

    /** Why this rule may not be saved or run, or null when it's fine. */
    fun problem(rule: SortRuleEntity): String? =
        if (rule.ruleAction == RuleAction.DELETE && rule.includeSubfolders && isStorageRoot(rule.srcStorage, rule.sourcePath)) {
            "A Delete rule with subfolders can't start at the top of a drive. Pick a folder inside it."
        } else {
            null
        }
}
