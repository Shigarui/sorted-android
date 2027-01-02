package com.shigarui.sorted.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.rules.RuleSchedule
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Mirrors Room auto-sort rules & per-folder toggles to a human-editable Markdown file
 * (`filesDir/workspace/sorted-rules.md` + optional SAF folder for Syncthing/Git/PC editing).
 * Skips rewriting identical files so Syncthing stays conflict-free. Never writes NAS credentials.
 */
object RulesMarkdownSync {
    const val FILE_NAME = "sorted-rules.md"

    data class ParsedWorkspace(
        val rules: List<SortRuleEntity>,
        val folderConfigs: List<FolderSortConfigEntity>,
        /** Names of rules left out because their match mode no longer exists (e.g. Empty Folders). */
        val skippedRules: List<String> = emptyList(),
    )

    fun render(rules: List<SortRuleEntity>, folderConfigs: List<FolderSortConfigEntity>, nowMs: Long = System.currentTimeMillis()): String {
        val ts = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(nowMs))
        val sb = StringBuilder()
        sb.appendLine("---")
        sb.appendLine("type: sorted_rules")
        sb.appendLine("version: 1")
        sb.appendLine("updated: $ts")
        sb.appendLine("rule_count: ${rules.size}")
        sb.appendLine("---")
        sb.appendLine()
        sb.appendLine("# Sorted Auto-Sort Rules")
        sb.appendLine()
        sb.appendLine("> Human-editable mirror of Sorted's Room DB. Edit on PC and tap **Pull .md edits** in Sorted.")
        sb.appendLine()
        sb.appendLine("> Optional on a folder line or a rule's action line: `| schedule: every 6h` (m, h or d) or `| schedule: daily 02:00`.")
        sb.appendLine()
        sb.appendLine("## Folder Toggles")
        if (folderConfigs.isEmpty()) {
            sb.appendLine("_No folder overrides configured yet._")
        } else {
            folderConfigs.sortedBy { it.folderKey }.forEach { cfg ->
                sb.appendLine("- `${cfg.folderKey}` | label: ${cfg.folderLabel} | autoSort: ${cfg.autoSortEnabled} | instant: ${cfg.watchInstant}" +
                    if (cfg.schedule.isBlank()) "" else " | schedule: ${cfg.schedule}")
            }
        }
        sb.appendLine()
        sb.appendLine("## Rules (Priority Order)")
        if (rules.isEmpty()) {
            sb.appendLine("_No rules yet._")
        } else {
            rules.sortedWith(compareBy<SortRuleEntity> { it.priority }.thenBy { it.createdAt }).forEach { r ->
                sb.appendLine()
                sb.appendLine("### ${r.name}")
                sb.appendLine("- id: `${r.id}`")
                sb.appendLine("- priority: `${r.priority}`")
                sb.appendLine("- enabled: `${r.enabled}`")
                sb.appendLine("- source: `${r.sourceType}` | `${r.sourcePath}` | label: `${r.sourceLabel}` | subfolders: `${r.includeSubfolders}`")
                sb.appendLine("- match: `${r.backupMatchMode()}` | `${r.matchPattern}` | minBytes: `${r.minSizeBytes}` | maxBytes: `${r.maxSizeBytes}` | olderThanHours: `${r.olderThanHours}`")
                sb.appendLine("- action: `${r.action}` | conflict: `${r.conflictPolicy}` | trigger: `${r.triggerMode}` | deleteAfterExtract: `${r.deleteAfterExtract}`" +
                    if (r.schedule.isBlank()) "" else " | schedule: `${r.schedule}`")
                sb.appendLine("- dest: `${r.destType}` | `${r.destPath}` | label: `${r.destLabel}`")
            }
        }
        return sb.toString()
    }

    fun parse(markdown: String, nowMs: Long = System.currentTimeMillis()): ParsedWorkspace {
        val configs = mutableListOf<FolderSortConfigEntity>()
        val rules = mutableListOf<SortRuleEntity>()
        val skippedRules = mutableListOf<String>()
        val lines = markdown.lines()

        var section = ""
        var curName: String? = null
        val fields = mutableMapOf<String, String>()

        fun flushRule() {
            val name = curName ?: return
            val srcParts = splitPipe(fields["source"])
            val matchParts = splitPipe(fields["match"])
            val actParts = splitPipe(fields["action"])
            val dstParts = splitPipe(fields["dest"])
            val srcType = StorageType.parse(unquote(srcParts.getOrNull(0) ?: "LOCAL"))
            val srcPath = unquote(srcParts.getOrNull(1) ?: "")
            val dstType = StorageType.parse(unquote(dstParts.getOrNull(0) ?: "LOCAL"))
            val dstPath = unquote(dstParts.getOrNull(1) ?: "")
            val rawMode = unquote(matchParts.getOrNull(0) ?: "EXTENSIONS")
            // Unknown / retired modes (e.g. EMPTY_FOLDERS, removed in 0.4.0) are dropped, never read as EXTENSIONS.
            val pattern = unquote(matchParts.getOrNull(1) ?: "")
            val action = RuleAction.parse(unquote(actParts.getOrNull(0) ?: "MOVE"))
            val matchMode = MatchMode.fromBackup(rawMode, action)
            val destOk = dstPath.isNotBlank() || !action.needsDestination
            if (matchMode == null) skippedRules += name.trim()
            if (matchMode != null && srcPath.isNotBlank() && destOk && pattern.isNotBlank()) {
                rules += SortRuleEntity(
                    id = unquote(fields["id"] ?: "").ifBlank { java.util.UUID.randomUUID().toString() },
                    name = name.trim(),
                    priority = unquote(fields["priority"] ?: "100").toIntOrNull() ?: 100,
                    enabled = unquote(fields["enabled"] ?: "true").equals("true", ignoreCase = true),
                    sourceType = srcType.name,
                    sourcePath = srcPath,
                    sourceLabel = extractKv(srcParts, "label").ifBlank { srcPath.substringAfterLast('/') },
                    includeSubfolders = extractKv(srcParts, "subfolders").equals("true", ignoreCase = true),
                    matchMode = matchMode.name,
                    matchPattern = pattern,
                    minSizeBytes = extractKv(matchParts, "minBytes").toLongOrNull() ?: 0L,
                    maxSizeBytes = extractKv(matchParts, "maxBytes").toLongOrNull() ?: 0L,
                    olderThanHours = extractKv(matchParts, "olderThanHours").toIntOrNull()?.coerceAtLeast(0) ?: 0,
                    action = action.name,
                    deleteAfterExtract = extractKv(actParts, "deleteAfterExtract").equals("true", ignoreCase = true),
                    conflictPolicy = ConflictPolicy.parse(extractKv(actParts, "conflict").ifBlank { "RENAME" }).name,
                    triggerMode = TriggerMode.parse(extractKv(actParts, "trigger").ifBlank { "INSTANT" }).name,
                    schedule = RuleSchedule.clean(extractKv(actParts, "schedule")),
                    destType = dstType.name,
                    destPath = dstPath,
                    destLabel = extractKv(dstParts, "label").ifBlank { dstPath.substringAfterLast('/') },
                    updatedAt = nowMs,
                )
            }
            curName = null
            fields.clear()
        }

        for (rawLine in lines) {
            val line = rawLine.trim()
            when {
                line.startsWith("## Folder Toggles") -> {
                    flushRule()
                    section = "folders"
                }
                line.startsWith("## Rules") -> {
                    flushRule()
                    section = "rules"
                }
                section == "folders" && line.startsWith("- `") -> {
                    val parts = line.removePrefix("- ").split('|').map { it.trim() }
                    val key = unquote(parts.getOrNull(0) ?: "")
                    if (key.contains(':')) {
                        val typeStr = key.substringBefore(':')
                        val path = key.substringAfter(':')
                        val label = extractKv(parts, "label").ifBlank { path.substringAfterLast('/') }
                        val autoSort = extractKv(parts, "autoSort").ifBlank { "true" }.equals("true", ignoreCase = true)
                        val instant = extractKv(parts, "instant").ifBlank { "true" }.equals("true", ignoreCase = true)
                        configs += FolderSortConfigEntity(
                            folderKey = key,
                            folderType = StorageType.parse(typeStr).name,
                            folderPath = path,
                            folderLabel = label,
                            autoSortEnabled = autoSort,
                            watchInstant = instant,
                            updatedAt = nowMs,
                            schedule = RuleSchedule.clean(extractKv(parts, "schedule")),
                        )
                    }
                }
                section == "rules" && line.startsWith("### ") -> {
                    flushRule()
                    curName = line.removePrefix("### ").trim()
                }
                section == "rules" && curName != null && line.startsWith("- ") -> {
                    val body = line.removePrefix("- ")
                    val idx = body.indexOf(':')
                    if (idx > 0) {
                        val k = body.substring(0, idx).trim().lowercase(Locale.US)
                        val v = body.substring(idx + 1).trim()
                        fields[k] = v
                    }
                }
            }
        }
        flushRule()
        return ParsedWorkspace(rules = rules, folderConfigs = configs, skippedRules = skippedRules)
    }

    /** Splits on `|`, but not inside backticks: a regex like `^(IMG|VID)_` stays one value. */
    internal fun splitPipe(raw: String?): List<String> {
        if (raw == null) return emptyList()
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inTicks = false
        for (ch in raw) {
            when {
                ch == '`' -> { inTicks = !inTicks; cur.append(ch) }
                ch == '|' && !inTicks -> { out += cur.toString().trim(); cur.clear() }
                else -> cur.append(ch)
            }
        }
        out += cur.toString().trim()
        return out
    }

    private fun unquote(raw: String): String =
        raw.trim().removeSurrounding("`").trim()

    private fun extractKv(parts: List<String>, key: String): String {
        val prefix = "$key:"
        val hit = parts.firstOrNull { it.startsWith(prefix, ignoreCase = true) } ?: return ""
        return unquote(hit.substring(prefix.length))
    }

    /** What a workspace write did: [ok] is false whenever the SAF copy wasn't written and verified. */
    data class WriteResult(val ok: Boolean, val message: String)

    /** Writes local mirror under filesDir/workspace/ and mirrors to SAF tree if set, skipping unchanged writes. */
    fun writeToWorkspaceAndSaf(
        ctx: Context,
        safTreeUri: String,
        rules: List<SortRuleEntity>,
        configs: List<FolderSortConfigEntity>,
    ): String = writeWorkspace(ctx, safTreeUri, rules, configs).message

    fun writeWorkspace(
        ctx: Context,
        safTreeUri: String,
        rules: List<SortRuleEntity>,
        configs: List<FolderSortConfigEntity>,
    ): WriteResult {
        val content = render(rules, configs)
        val localDir = File(ctx.filesDir, "workspace").apply { mkdirs() }
        val localFile = File(localDir, FILE_NAME)
        val localChanged = !localFile.exists() || stripUpdatedLine(localFile.readText()) != stripUpdatedLine(content)
        if (localChanged) {
            val tmp = java.io.File.createTempFile(".rules-", ".tmp", localFile.parentFile)
            try {
                tmp.writeText(content)
                java.nio.file.Files.move(tmp.toPath(), localFile.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } finally { tmp.delete() }
        }

        if (safTreeUri.isBlank()) {
            return WriteResult(true, "Saved local workspace (${rules.size} rules)")
        }
        return try {
            val tree = DocumentFile.fromTreeUri(ctx, Uri.parse(safTreeUri))
                ?: return WriteResult(false, "SAF folder unavailable")
            val existing = tree.findFile(FILE_NAME)
            val existingText = existing?.let { readDoc(ctx, it.uri) }
            if (existingText != null && stripUpdatedLine(existingText) == stripUpdatedLine(content)) {
                return WriteResult(true, "SAF up to date (${rules.size} rules)")
            }
            if (existing == null) {
                val created = tree.createFile("text/markdown", FILE_NAME)
                    ?: return WriteResult(false, "Could not create $FILE_NAME in SAF folder")
                if (writeDoc(ctx, created.uri, content) && readDoc(ctx, created.uri) == content) {
                    return WriteResult(true, "Synced ${rules.size} rules to SAF")
                }
                runCatching { created.delete() }
                return WriteResult(false, "SAF sync failed: the folder didn't accept the file")
            }
            // Write a hidden copy first and read it back, so the full new version is safe before the real file is touched
        val stageName = PART_NAME + "-" + java.util.UUID.randomUUID()
            val staged = tree.createFile("application/octet-stream", stageName)
                ?: return WriteResult(false, "SAF sync failed: couldn't write in that folder (nothing changed)")
            if (!writeDoc(ctx, staged.uri, content) || readDoc(ctx, staged.uri) != content) {
                runCatching { staged.delete() }
                return WriteResult(false, "SAF sync failed: the folder didn't keep the file (nothing changed)")
            }
            if (writeDoc(ctx, existing.uri, content) && readDoc(ctx, existing.uri) == content) {
                runCatching { staged.delete() }
                WriteResult(true, "Synced ${rules.size} rules to SAF")
            } else {
                WriteResult(false, "SAF sync failed while replacing $FILE_NAME; the new version is kept as $stageName")
            }
        } catch (e: Exception) {
            AppLog.e("MdSync", "SAF mirror failed", e)
            WriteResult(false, "SAF sync failed: ${e.message}")
        }
    }

    private const val PART_NAME = ".$FILE_NAME.part"

    /** False when the provider gives no stream to write to (that used to count as a successful sync). */
    private fun writeDoc(ctx: Context, uri: Uri, text: String): Boolean {
        val out = ctx.contentResolver.openOutputStream(uri, "wt") ?: return false
        out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return true
    }

    private fun readDoc(ctx: Context, uri: Uri): String? =
        runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()

    /** Reads `sorted-rules.md` from SAF tree (or local workspace fallback) for pulling external PC edits. */
    fun readFromSaf(ctx: Context, safTreeUri: String): ParsedWorkspace? {
        if (safTreeUri.isBlank()) return null
        val tree = DocumentFile.fromTreeUri(ctx, Uri.parse(safTreeUri)) ?: return null
        val file = tree.findFile(FILE_NAME) ?: return null
        val text = ctx.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readText() } ?: return null
        return parse(text)
    }

    private fun stripUpdatedLine(md: String): String =
        md.lines().filterNot { it.startsWith("updated:") }.joinToString("\n")
}
