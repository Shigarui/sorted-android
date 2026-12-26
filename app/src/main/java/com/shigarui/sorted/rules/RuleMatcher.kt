package com.shigarui.sorted.rules

import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.MatchMode
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.ArchiveFs
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FilePaths
import java.util.Locale

/**
 * Pure priority-ordered auto-sort rule matcher.
 * - Evaluates enabled rules in strict `(priority ASC, createdAt ASC)` order; first match wins.
 * - Honors per-folder `FolderSortConfigEntity.autoSortEnabled` switches.
 * - Skips hidden/partial download files (`.part`, `.crdownload`, `.tmp`, `.download`).
 */
object RuleMatcher {
    private val PARTIAL_EXTENSIONS = setOf("part", "crdownload", "tmp", "download", "partial", "!ut", "opdownload")

    fun isTemporaryDownload(name: String): Boolean {
        if (name.startsWith(".")) return true
        val ext = FilePaths.ext(name)
        return ext in PARTIAL_EXTENSIONS
    }

    fun isFolderAutoSortEnabled(
        type: StorageType,
        folderPath: String,
        folderConfigs: Map<String, FolderSortConfigEntity>,
    ): Boolean {
        val key = SortRuleEntity.folderKeyOf(type, folderPath)
        return folderConfigs[key]?.autoSortEnabled ?: true
    }

    /**
     * Returns the first (highest-priority) enabled rule that matches [file], or null.
     * Folders never match: rules act on files only.
     */
    fun findFirstMatch(
        file: FileEntry,
        rules: List<SortRuleEntity>,
        folderConfigs: Map<String, FolderSortConfigEntity> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
    ): SortRuleEntity? = firstPreparedMatch(file, prepare(rules, folderConfigs), nowMs)

    internal class PreparedRule(val rule: SortRuleEntity) {
        val source = SortRuleEntity.normalizeKeyPath(rule.srcStorage, rule.sourcePath)
        val test = preparePattern(rule.mode, rule.matchPattern)
        val needsPath = '/' in rule.matchPattern && (rule.mode == MatchMode.REGEX || rule.mode == MatchMode.NAME_GLOB)
    }

    /** One snapshot per run. A rule edit or a folder toggle takes effect on the next run. */
    internal fun prepare(rules: List<SortRuleEntity>, folderConfigs: Map<String, FolderSortConfigEntity>) =
        rules.filter { it.enabled && it.hasSupportedMode && RuleSafety.problem(it) == null &&
            isFolderAutoSortEnabled(it.srcStorage, it.sourcePath, folderConfigs) &&
            (it.ruleAction != RuleAction.SYNC_TWO || isFolderAutoSortEnabled(it.dstStorage, it.destPath, folderConfigs)) }
            .sortedWith(compareBy<SortRuleEntity> { it.priority }.thenBy { it.createdAt })
            .flatMap { r ->
                if (r.ruleAction != RuleAction.SYNC_TWO) listOf(r)
                else listOf(r, r.copy(sourcePath = r.destPath, sourceLabel = r.destLabel,
                    destPath = r.sourcePath, destLabel = r.sourceLabel))
            }
            .map(::PreparedRule)

    internal fun firstPreparedMatch(file: FileEntry, rules: List<PreparedRule>, nowMs: Long): SortRuleEntity? {
        if (file.isDir || isTemporaryDownload(file.name)) return null
        return rules.firstOrNull { matchesPrepared(file, it, nowMs) }?.rule
    }

    fun matches(
        file: FileEntry,
        rule: SortRuleEntity,
        folderConfigs: Map<String, FolderSortConfigEntity> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = findFirstMatch(file, listOf(rule), folderConfigs, nowMs) != null

    private fun matchesPrepared(file: FileEntry, prepared: PreparedRule, nowMs: Long): Boolean {
        val rule = prepared.rule
        if (file.storage != rule.srcStorage) return false
        if (!inScope(file, rule, prepared.source)) return false
        if (rule.minSizeBytes > 0L && file.size < rule.minSizeBytes) return false
        if (rule.maxSizeBytes > 0L && file.size > rule.maxSizeBytes) return false
        if (!oldEnough(file, rule.olderThanHours, nowMs)) return false
        when (rule.ruleAction) {
            RuleAction.SYNC_ONE, RuleAction.SYNC_TWO, RuleAction.SYNC_MOVE,
            RuleAction.MOVE, RuleAction.COPY -> if (sameFolder(file, rule)) return false
            RuleAction.EXTRACT -> if (!isExtractableArchive(file.name)) return false
            RuleAction.DELETE -> {}
            RuleAction.SORT_GAMES -> {
                val console = com.shigarui.sorted.games.GameSort.consoleFor(file) ?: return false
                if (file.storage == rule.dstStorage && com.shigarui.sorted.games.GameSort.alreadySorted(file, rule.destPath, console)) return false
            }
        }
        return prepared.test(file, if (prepared.needsPath) relativePath(file, rule) else null)
    }

    /**
     * [file]'s path inside the rule's folder (`Camera/2024/IMG_1.jpg`), or null when it can't be worked out
     * (picked SAF folders, whose paths are content URIs).
     */
    fun relativePath(file: FileEntry, rule: SortRuleEntity): String? {
        if (rule.srcStorage == StorageType.SAF || file.storage == StorageType.SAF) return null
        val ruleDir = SortRuleEntity.normalizeKeyPath(rule.srcStorage, rule.sourcePath)
        val path = SortRuleEntity.normalizeKeyPath(file.storage, file.path)
        val prefix = if (ruleDir == "/") "/" else "$ruleDir/"
        return if (path.startsWith(prefix)) path.removePrefix(prefix) else null
    }

    /** True when [olderThanHours] is 0, or the item's modified time is known and at least that old. */
    fun oldEnough(file: FileEntry, olderThanHours: Int, nowMs: Long): Boolean {
        if (olderThanHours <= 0) return true
        if (file.modifiedMs <= 0L) return false // unknown age: never auto-delete on a guess
        return nowMs - file.modifiedMs >= olderThanHours * 3_600_000L
    }

    private val RAR_PART = Regex("""^(.*)\.part(\d+)\.rar$""", RegexOption.IGNORE_CASE)

    /** Archives Sorted can extract, minus the 2nd+ volumes of a multi-part RAR (part1 extracts them all). */
    fun isExtractableArchive(name: String): Boolean {
        if (!ArchiveFs.isBrowsableArchive(name)) return false
        val m = RAR_PART.matchEntire(name) ?: return true
        return m.groupValues[2].toIntOrNull() == 1
    }

    /** For `game.part1.rar`, the names in [siblings] that are its other volumes (`game.part2.rar`, ...). */
    fun otherRarVolumes(name: String, siblings: List<String>): List<String> {
        val m = RAR_PART.matchEntire(name) ?: return emptyList()
        val base = m.groupValues[1]
        return siblings.filter { sib ->
            val sm = RAR_PART.matchEntire(sib)
            sm != null && sib != name && sm.groupValues[1].equals(base, ignoreCase = true)
        }
    }

    private fun inScope(file: FileEntry, rule: SortRuleEntity, ruleDir: String): Boolean {
        if (rule.srcStorage == StorageType.SAF) {
            // For SAF entries listed directly from a tree URI, caller passes scoped files.
            return true
        }
        val fileParent = SortRuleEntity.normalizeKeyPath(file.storage, FilePaths.parent(file.path))
        if (fileParent == ruleDir) return true
        if (!rule.includeSubfolders) return false
        val prefix = if (ruleDir == "/") "/" else "$ruleDir/"
        return fileParent.startsWith(prefix)
    }

    private fun sameFolder(file: FileEntry, rule: SortRuleEntity): Boolean {
        if (file.storage != rule.dstStorage) return false
        val fileParent = SortRuleEntity.normalizeKeyPath(file.storage, FilePaths.parent(file.path))
        val destDir = SortRuleEntity.normalizeKeyPath(rule.dstStorage, rule.destPath)
        return fileParent == destDir
    }

    /**
     * Name Pattern and Regex test the file name. When the pattern has a `/` and [relativePath] is known, they test
     * the path inside the rule's folder instead (`^Camera/.*\.jpg$`, `Screenshots/IMG_*`), useful with Include subfolders.
     */
    fun matchesPattern(file: FileEntry, mode: MatchMode, rawPattern: String, relativePath: String? = null): Boolean =
        preparePattern(mode, rawPattern)(file, relativePath)

    private fun preparePattern(mode: MatchMode, rawPattern: String): (FileEntry, String?) -> Boolean {
        val pattern = rawPattern.trim()
        if (pattern.isEmpty()) return { _, _ -> false }
        when (mode) {
            MatchMode.EXTENSIONS -> {
                val allowed = parseExtensions(pattern)
                return { file, _ -> "*" in allowed || file.ext in allowed }
            }
            MatchMode.MIME_GROUP -> {
                val wanted = pattern.split(',', ';', ' ')
                    .map { it.trim().uppercase(Locale.US) }
                    .filter { it.isNotEmpty() }
                return { file, _ ->
                    val kind = file.kind
                    "ALL" in wanted || kind.name in wanted ||
                        ("MEDIA" in wanted && (kind == FileKind.IMAGE || kind == FileKind.VIDEO))
                }
            }
            MatchMode.NAME_GLOB -> {
                return { file, path -> wildcard(pattern, subject(file, pattern, path)) }
            }
            MatchMode.REGEX -> {
                val regex = compiledRegex(pattern)
                return { file, path ->
                    try { regex?.containsMatchIn(Bounded(subject(file, pattern, path))) ?: false }
                    catch (_: MatchLimit) { false }
                    catch (_: StackOverflowError) { false }
                }
            }
        }
    }

    private fun subject(file: FileEntry, pattern: String, relativePath: String?): String =
        if ('/' in pattern && relativePath != null) relativePath else file.name

    private val regexCache = java.util.concurrent.ConcurrentHashMap<String, Result<Regex>>()

    /** Case-insensitive regex, compiled once per pattern; null when the pattern isn't valid. */
    fun compiledRegex(pattern: String): Regex? {
        if (regexCache.size > 256) regexCache.clear()
        return regexCache.getOrPut(pattern) { runCatching { Regex(pattern, RegexOption.IGNORE_CASE) } }.getOrNull()
    }

    /** Plain-words reason a regex won't compile (shown in the rule editor), or null when it's valid. */
    fun regexError(pattern: String): String? {
        if (pattern.isBlank()) return null
        return try {
            Regex(pattern)
            null
        } catch (e: Exception) {
            (e.message ?: "Not a valid regex").lineSequence().first().take(120)
        }
    }

    fun parseExtensions(raw: String): Set<String> =
        raw.split(',', ';', ' ', '\n')
            .map { it.trim().removePrefix("*.").removePrefix(".").lowercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()

    private class MatchLimit : RuntimeException()
    private class Bounded(private val raw: String) : CharSequence by raw {
        private var budget = 250000
        override fun get(index: Int): Char {
            if (--budget < 0) throw MatchLimit()
            return raw[index]
        }
        override fun toString() = raw
    }

    private fun wildcard(pattern: String, name: String): Boolean {
        var p = 0
        var n = 0
        var star = -1
        var restart = 0
        while (n < name.length) {
            when {
                pattern.getOrNull(p) == '*' -> { star = p++; restart = n }
                p < pattern.length && (pattern[p] == '?' || pattern[p].equals(name[n], true)) -> { p++; n++ }
                star >= 0 -> { p = star + 1; n = ++restart }
                else -> return false
            }
        }
        return pattern.drop(p).all { it == '*' }
    }

    fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        for (ch in glob) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}', '\\' -> sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }
}
