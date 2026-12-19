package com.shigarui.sorted.ui

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.data.AuditStatus
import com.shigarui.sorted.rules.Undo
import com.shigarui.sorted.storage.FilePaths
import kotlinx.coroutines.launch

@Composable
fun ActivityScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val failures by App.repo.failedTransfersFlow.collectAsState(initial = emptyList())
    val logs by App.repo.auditLogsFlow.collectAsState(initial = emptyList())

    var statusFilter by remember { mutableStateOf<String?>(null) }
    var retrying by remember { mutableStateOf(false) }
    var undoing by remember { mutableStateOf<String?>(null) }

    val filteredLogs = remember(logs, statusFilter) {
        if (statusFilter == null) logs else logs.filter { it.status == statusFilter }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Activity & Queue", style = MaterialTheme.typography.titleLarge)
                    Text("Failure retry queue + 14-day audit log", style = MaterialTheme.typography.bodySmall)
                }
                if (logs.isNotEmpty()) {
                    IconButton(onClick = { scope.launch { App.repo.clearAuditLogs(); toast(ctx, "Cleared audit log") } }) {
                        Icon(Icons.Filled.DeleteSweep, "Clear log", tint = Pal.Silver)
                    }
                }
            }
        }

        // --- Failure Queue Section
        if (failures.isNotEmpty()) {
            item {
                GlassCard(selected = true) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.ErrorOutline, null, tint = Pal.Coral)
                        Text(
                            "  Failure Queue (${failures.size})",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        AccentButton("Retry All", icon = Icons.Filled.Refresh, enabled = !retrying) {
                            scope.launch {
                                retrying = true
                                val (ok, left) = App.executor.retryPendingFailures()
                                retrying = false
                                toast(ctx, "Retried: $ok succeeded, $left remaining")
                            }
                        }
                    }
                }
            }
            items(failures, key = { it.id }) { item ->
                GlassCard(padding = PaddingValues(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Rule: ${item.ruleName} → ${item.destPath}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Error: ${item.errorMessage} (retries: ${item.retryCount})", style = MaterialTheme.typography.labelSmall, color = Pal.Coral)
                        }
                        FrostButton("Retry", enabled = !retrying) {
                            scope.launch {
                                retrying = true
                                val ok = App.executor.retryOne(item)
                                retrying = false
                                toast(ctx, if (ok) "Transfer succeeded" else "Still failing")
                            }
                        }
                        IconButton(onClick = { scope.launch { App.repo.resolveFailure(item.id) } }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Filled.DeleteSweep, "Dismiss", tint = Pal.Dim, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // --- 14-Day Audit Log Section
        item {
            Spacer(Modifier.height(4.dp))
            SectionTitle("14-Day Audit Log (${filteredLogs.size})")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = statusFilter == null, onClick = { statusFilter = null }, label = { Text("All") })
                AuditStatus.entries.forEach { st ->
                    FilterChip(
                        selected = statusFilter == st.name,
                        onClick = { statusFilter = st.name },
                        label = { Text(st.label) },
                    )
                }
            }
        }

        if (filteredLogs.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Filled.History,
                    title = "No audit events yet",
                    body = "Every move, copy, delete, skip, dry-run, and failure from auto-sort rules is recorded here for 14 days. Moves, copies, extracts and trashed deletes on phone storage can be undone.",
                )
            }
        } else {
            items(filteredLogs, key = { it.id }) { entry ->
                val color = when (entry.status) {
                    AuditStatus.MOVED.name -> Pal.Mint
                    AuditStatus.COPIED.name -> Pal.BlueLight
                    AuditStatus.FAILED.name -> Pal.Coral
                    AuditStatus.DRY_RUN.name -> Pal.Gold
                    AuditStatus.EXTRACTED.name -> Pal.Mint
                    AuditStatus.DELETED.name -> Pal.Coral
                    AuditStatus.UNDONE.name -> Pal.Dim
                    else -> Pal.Silver
                }
                GlassCard(padding = PaddingValues(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillTag(entry.status, color)
                        Text(entry.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(FilePaths.formatDate(entry.timestamp), style = MaterialTheme.typography.labelSmall, color = Pal.Dim)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("${entry.ruleName} · ${entry.detail}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("→ ${entry.destPath}", style = MaterialTheme.typography.labelSmall, color = Pal.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (Undo.canUndo(entry)) {
                            FrostButton("Undo", enabled = undoing == null) {
                                scope.launch {
                                    undoing = entry.id
                                    val r = runCatching { Undo.undo(entry) }
                                    undoing = null
                                    toast(ctx, r.getOrElse { "Undo failed: ${it.message}" })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
