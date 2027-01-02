package com.shigarui.sorted.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.rules.ExecutionSummary
import com.shigarui.sorted.rules.RuleFactory
import com.shigarui.sorted.rules.RuleSchedule
import com.shigarui.sorted.rules.RuleTimes
import com.shigarui.sorted.storage.LocalStorage
import kotlinx.coroutines.launch
import java.io.File

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun RulesScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rules by App.repo.rulesFlow.collectAsState(initial = emptyList())
    val folderConfigs by App.repo.folderConfigsFlow.collectAsState(initial = emptyList())
    val bookmarks by App.repo.bookmarksFlow.collectAsState(initial = emptyList())

    var subTab by remember { mutableIntStateOf(0) } // 0 = Rules, 1 = Folder Toggles
    var collapsed by rememberMainBarCollapsed(CollapsedBars.RULES)
    var editingRule by remember { mutableStateOf<Pair<SortRuleEntity, Boolean>?>(null) }
    var folderSchedule by remember { mutableStateOf<com.shigarui.sorted.data.FolderSortConfigEntity?>(null) }
    val configsByKey = remember(folderConfigs) { folderConfigs.associateBy { it.folderKey } }
    val is24 = is24Hour()
    var deleteRule by remember { mutableStateOf<SortRuleEntity?>(null) }
    var dryRunPreview by remember { mutableStateOf<ExecutionSummary?>(null) }
    var previewRule by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (collapsed) {
                Text(if (subTab == 0) "Auto-Sort Rules" else "Folder Toggles",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else Column(Modifier.weight(1f)) {
                Text("Auto-Sort Rules", style = MaterialTheme.typography.titleLarge)
                Text("Priority order · first matching rule wins", style = MaterialTheme.typography.bodySmall)
            }
            if (!collapsed) AccentButton("New Rule", icon = Icons.Filled.Add) {
                val root = LocalStorage.defaultRoot()
                val dl = File(root, "Download").absolutePath
                val docs = File(root, "Documents").absolutePath
                val nextPrio = (rules.maxOfOrNull { it.priority } ?: 0) + 10
                editingRule = RuleFactory.blankRule(StorageType.LOCAL, dl, StorageType.LOCAL, docs, nextPrio) to true
            }
            BarToggle(collapsed, "rules header") { collapsed = !collapsed }
        }

        if (!collapsed) androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(selected = subTab == 0, onClick = { subTab = 0 }, label = { Text("Rules (${rules.size})") })
            FilterChip(selected = subTab == 1, onClick = { subTab = 1 }, label = { Text("Folder Toggles (${folderConfigs.size})") })
            FrostButton("Dry Run", icon = Icons.Filled.Visibility, enabled = !running && rules.isNotEmpty()) {
                scope.launch {
                    running = true
                        val res = try { App.executor.runAll(dryRun = true) } finally { running = false }
                    previewRule = null
                    dryRunPreview = res
                }
            }
            FrostButton("Run All", icon = Icons.Filled.PlayArrow, enabled = !running && rules.isNotEmpty()) {
                scope.launch {
                    running = true
                    val res = try { App.executor.runAll(dryRun = false) } finally { running = false }
                    App.prefs.lastRuleRunMs = System.currentTimeMillis()
                    App.prefs.lastRuleRunSummary = res.shortText()
                    toast(ctx, res.shortText())
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (subTab == 0) {
            if (rules.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.AutoFixHigh,
                    title = "No auto-sort rules yet",
                    body = "Tap ⋮ on a file in Files to build a rule, or " +
                        if (collapsed) "expand the header to add a new rule." else "tap New Rule above.",
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(rules, key = { _, r -> r.id }) { idx, rule ->
                        GlassCard(selected = rule.enabled) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PillTag("#${idx + 1}", if (rule.enabled) Pal.RustLight else Pal.Dim)
                                Text(
                                    "  ${rule.name}",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = rule.enabled,
                                    onCheckedChange = { on -> scope.launch { App.repo.saveRule(rule.copy(enabled = on)) } },
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                ruleIfText(rule),
                                style = MaterialTheme.typography.bodySmall,
                                color = Pal.Text,
                            )
                            Text(
                                ruleThenText(rule),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (rule.ruleAction == com.shigarui.sorted.data.RuleAction.DELETE) Pal.Coral else Pal.BlueLight,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                PillTag(
                                    RuleTimes.effective(rule, configsByKey)?.label(is24) ?: rule.trigger.label,
                                    when (rule.trigger) {
                                        TriggerMode.INSTANT -> Pal.Mint
                                        TriggerMode.SCHEDULED -> Pal.BlueLight
                                        TriggerMode.MANUAL -> Pal.Silver
                                    },
                                )
                                if (rule.totalMoved > 0) {
                                    PillTag("${rule.totalMoved} done", Pal.Gold)
                                }
                                Spacer(Modifier.weight(1f))
                                IconButton(
                                    onClick = { scope.launch { App.repo.moveRulePriority(rule.id, -1) } },
                                    enabled = idx > 0,
                                    modifier = Modifier.size(32.dp),
                                ) { Icon(Icons.Filled.ArrowUpward, "Higher priority", tint = if (idx > 0) Pal.Silver else Pal.Dim, modifier = Modifier.size(18.dp)) }
                                IconButton(
                                    onClick = { scope.launch { App.repo.moveRulePriority(rule.id, 1) } },
                                    enabled = idx < rules.lastIndex,
                                    modifier = Modifier.size(32.dp),
                                ) { Icon(Icons.Filled.ArrowDownward, "Lower priority", tint = if (idx < rules.lastIndex) Pal.Silver else Pal.Dim, modifier = Modifier.size(18.dp)) }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            val res = App.executor.runAll(onlyRuleId = rule.id, dryRun = true)
                                previewRule = rule.id
                                            dryRunPreview = res
                                        }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) { Icon(Icons.Filled.Visibility, "Dry run", tint = Pal.Silver, modifier = Modifier.size(18.dp)) }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            val res = App.executor.runAll(onlyRuleId = rule.id, dryRun = false)
                                            toast(ctx, res.shortText())
                                        }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) { Icon(Icons.Filled.PlayArrow, "Run now", tint = Pal.Mint, modifier = Modifier.size(18.dp)) }
                                IconButton(onClick = { editingRule = rule to false }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Filled.Edit, "Edit", tint = Pal.BlueLight, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { deleteRule = rule }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Filled.Delete, "Delete", tint = Pal.Coral, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        } else {
            if (folderConfigs.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.Folder,
                    title = "No folder toggles yet",
                    body = "Create a rule or tap the Auto-Sort pill inside any folder in Files to toggle sorting per folder.",
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(folderConfigs, key = { _, c -> c.folderKey }) { _, cfg ->
                        val count = rules.count { it.folderKey() == cfg.folderKey && it.enabled }
                        GlassCard(selected = cfg.autoSortEnabled) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Folder, null, tint = Pal.Gold)
                                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                    Text(cfg.folderLabel, style = MaterialTheme.typography.titleSmall)
                                    Text("${cfg.storage.label} · ${cfg.folderPath}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("$count active rule(s)", style = MaterialTheme.typography.labelSmall, color = Pal.RustLight)
                                }
                                Switch(
                                    checked = cfg.autoSortEnabled,
                                    onCheckedChange = { on ->
                                        scope.launch {
                                            App.repo.setFolderAutoSort(cfg.storage, cfg.folderPath, cfg.folderLabel, on, cfg.watchInstant)
                                        }
                                    },
                                )
                            }
                            if (cfg.autoSortEnabled) {
                                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "Scheduled rules: " + (RuleSchedule.parse(cfg.schedule)?.label(is24) ?: "app-wide (${appWideScheduleLabel()})"),
                                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                                    )
                                    TextButton(onClick = { folderSchedule = cfg }) { Text("Change") }
                                }
                            }
                            if (cfg.storage == StorageType.LOCAL && cfg.autoSortEnabled) {
                                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Instant watch (FileObserver)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    Switch(
                                        checked = cfg.watchInstant,
                                        onCheckedChange = { inst ->
                                            scope.launch {
                                                App.repo.setFolderAutoSort(cfg.storage, cfg.folderPath, cfg.folderLabel, cfg.autoSortEnabled, inst)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingRule?.let { (rule, isNew) ->
        RuleEditorDialog(
            initial = rule,
            bookmarks = bookmarks,
            isNew = isNew,
            onDismiss = { editingRule = null },
            onSave = { saved ->
                editingRule = null
                scope.launch {
                    App.repo.saveRule(saved)
                    toast(ctx, "Saved '${saved.name}'")
                }
            },
        )
    }

    folderSchedule?.let { cfg ->
        FolderScheduleDialog(cfg, { folderSchedule = null }) { picked ->
            folderSchedule = null
            scope.launch { App.repo.setFolderSchedule(cfg.folderKey, picked) }
        }
    }

    deleteRule?.let { r ->
        ConfirmDialog(
            title = "Delete rule '${r.name}'?",
            body = "Existing files won't be moved back; future files won't match this rule.",
            onDismiss = { deleteRule = null },
            onConfirm = {
                deleteRule = null
                scope.launch { App.repo.deleteRule(r.id); toast(ctx, "Deleted rule") }
            },
        )
    }

    dryRunPreview?.let { summary ->
        AlertDialog(
            onDismissRequest = { dryRunPreview = null },
            containerColor = Pal.Sheet,
            title = { Text("Dry Run Preview") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(summary.shortText(), style = MaterialTheme.typography.titleSmall, color = Pal.RustLight)
                    if (summary.planned.isEmpty()) {
                        Text("No files currently match active rules.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        summary.planned.take(20).forEach { p ->
                            Text(
                                when (p.rule.ruleAction) {
                                    com.shigarui.sorted.data.RuleAction.SYNC_ONE,
                                    com.shigarui.sorted.data.RuleAction.SYNC_TWO,
                                    com.shigarui.sorted.data.RuleAction.SYNC_MOVE ->
                                        "${p.rule.ruleAction.label}: ${p.file.path} → ${p.destDir}"
                                    com.shigarui.sorted.data.RuleAction.DELETE -> "• DELETE ${p.file.name}${if (p.file.isDir) "/" else ""} (${p.rule.name})"
                                    com.shigarui.sorted.data.RuleAction.SORT_GAMES -> "• ${p.file.name} → ${com.shigarui.sorted.games.GameSort.consoleFor(p.file)?.folder ?: "?"}/ under ${p.destDir} (${p.rule.name})"
                                    com.shigarui.sorted.data.RuleAction.EXTRACT -> "• Extract ${p.file.name} → ${p.rule.destLabel.ifBlank { p.destDir }} (${p.rule.name})"
                                    else -> "• ${p.file.name} → ${p.rule.destLabel.ifBlank { p.destDir }} (${p.rule.name})"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (summary.planned.size > 20) {
                            Text("…and ${summary.planned.size - 20} more", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            },
            confirmButton = {
                if (summary.planned.isNotEmpty()) {
                    TextButton(onClick = {
                        val selected = previewRule
                        dryRunPreview = null
                        scope.launch {
                            val res = App.executor.runAll(onlyRuleId = selected, dryRun = false)
                            toast(ctx, res.shortText())
                        }
                    }) { Text("Execute Now") }
                }
            },
            dismissButton = { TextButton(onClick = { dryRunPreview = null }) { Text("Close") } },
        )
    }
}

/** "IF ..." line on a rule card. */
internal fun ruleIfText(rule: com.shigarui.sorted.data.SortRuleEntity): String {
    val what = "[${rule.mode.label}: ${rule.matchPattern}]"
    val age = if (rule.olderThanHours > 0) " older than ${com.shigarui.sorted.rules.RuleExecutor.ageLabel(rule.olderThanHours)}" else ""
    return "IF $what$age in ${rule.sourceLabel.ifBlank { rule.sourcePath }} (${rule.srcStorage.label})"
}

/** "THEN ..." line on a rule card. */
internal fun ruleThenText(rule: com.shigarui.sorted.data.SortRuleEntity): String {
    val dest = "${rule.destLabel.ifBlank { rule.destPath }} (${rule.dstStorage.label})"
    return when (rule.ruleAction) {
        com.shigarui.sorted.data.RuleAction.SYNC_TWO -> "THEN Two-way sync ↔ ${rule.destPath}"
        com.shigarui.sorted.data.RuleAction.SYNC_ONE,
        com.shigarui.sorted.data.RuleAction.SYNC_MOVE -> "THEN ${rule.ruleAction.label} → ${rule.destPath}"
        com.shigarui.sorted.data.RuleAction.DELETE -> "THEN Delete (trash on phone storage)"
        com.shigarui.sorted.data.RuleAction.SORT_GAMES -> "THEN Sort games → $dest/<console> · ${rule.conflict.label}"
        com.shigarui.sorted.data.RuleAction.EXTRACT ->
            "THEN Extract → $dest" + if (rule.deleteAfterExtract) " · delete archive after" else ""
        else -> "THEN ${rule.ruleAction.label} → $dest · ${rule.conflict.label}"
    }
}
