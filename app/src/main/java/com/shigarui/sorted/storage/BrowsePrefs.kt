package com.shigarui.sorted.storage

import com.shigarui.sorted.data.StorageType

/**
 * The folder a pane opens to when Sorted starts fresh (after it was closed), saved as `TYPE<tab>path`.
 * Blank means "where you left off".
 */
object StartFolders {
    fun format(type: StorageType, path: String): String = "${type.name}\t${path.replace('\n', ' ')}"

    fun parse(raw: String): Pair<StorageType, String>? {
        val tab = raw.indexOf('\t')
        if (tab <= 0) return null
        val path = raw.substring(tab + 1).trim()
        if (path.isEmpty()) return null
        val type = StorageType.entries.firstOrNull { it.name == raw.substring(0, tab) } ?: return null
        return type to path
    }
}

/**
 * Sort order chosen for single folders (Name, Newest, Largest…), kept across restarts. Saved as lines of
 * `folderKey<tab>sortIndex`; folders without a line use the default sort.
 */
object FolderSorts {
    /** Oldest choices are dropped past this many folders. */
    const val MAX_FOLDERS = 500

    fun parse(raw: String): LinkedHashMap<String, Int> {
        val out = LinkedHashMap<String, Int>()
        raw.lineSequence().forEach { line ->
            val tab = line.lastIndexOf('\t')
            if (tab > 0) line.substring(tab + 1).toIntOrNull()?.let { out[line.substring(0, tab)] = it }
        }
        return out
    }

    fun format(map: Map<String, Int>): String = map.entries.joinToString("\n") { "${it.key.replace('\n', ' ')}\t${it.value}" }

    /** [map] with [key] set to [sortIndex] (moved to newest), or removed when [sortIndex] is null. */
    fun with(map: Map<String, Int>, key: String, sortIndex: Int?): LinkedHashMap<String, Int> {
        val out = LinkedHashMap(map)
        out.remove(key)
        if (sortIndex != null) out[key] = sortIndex
        while (out.size > MAX_FOLDERS) out.remove(out.keys.first())
        return out
    }
}
