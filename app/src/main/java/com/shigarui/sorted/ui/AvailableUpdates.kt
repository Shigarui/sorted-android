package com.shigarui.sorted.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun UpdatesTab() {
    var managing by rememberSaveable { mutableStateOf(false) }
    var collapsed by rememberBarCollapsed(CollapsedBars.UPDATES)
    BackHandler(managing) { managing = false }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = if (collapsed) 0.dp else 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (managing) "App watches" else "App updates", Modifier.weight(1f),
                style = if (collapsed) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = { managing = !managing }) { Text(if (managing) "Back to updates" else "Manage watches") }
            BarToggle(collapsed, "updates header") { collapsed = !collapsed }
        }
        if (!collapsed && !managing) Text("Check tracked apps, download updates, then approve each install in Android.",
            color = Pal.Silver, modifier = Modifier.padding(bottom = 8.dp))
        Box(Modifier.weight(1f)) {
            key(managing) { AppUpdatesTool(availableOnly = !managing) }
        }
    }
}

internal fun newerInstalledApp(comparison: Int?) = comparison != null && comparison > 0

internal data class AvailableUpdate(
    val id: String, val label: String, val installed: String, val target: String,
    val install: InstallChoice?, val error: String?
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AvailableUpdates(
    rows: List<AvailableUpdate>, progress: Map<String, String>, tracked: Int, failed: Int, otherStaged: Int,
    busy: Boolean, message: String, check: () -> Unit, review: () -> Unit, completed: (String) -> Unit
) {
    var choices by remember { mutableStateOf<List<InstallChoice>?>(null) }
    choices?.let { selected ->
        UpdateInstallQueue(selected) { result ->
            choices = null
            completed(result)
        }
    }
    fun pending(row: AvailableUpdate) = progress["App update · " + row.id]
    val ready = rows.filter { pending(it) == null }.mapNotNull { it.install }
    val downloads = rows.count { it.install == null && pending(it) == null }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            if (tracked == 0) {
                Text("No apps tracked yet. Choose Manage watches to add or import apps.", color = Pal.Silver)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !busy, onClick = check) { Text("Check all") }
                    if (downloads > 0) Button(enabled = !busy, onClick = review) { Text("Review updates ($downloads)") }
                    if (ready.isNotEmpty()) Button(enabled = !busy, onClick = { choices = ready }) {
                        Text("Queue installs (${ready.distinctBy { it.pkg }.size})")
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotBlank()) Text(message, color = Pal.Text)
                if (failed > 0) Text("$failed checks failed. Open Manage watches for details.", color = Pal.Gold)
                if (otherStaged > 0) Text("$otherStaged other downloaded APK${if (otherStaged == 1) "" else "s"} need review in Manage watches.", color = Pal.Silver)
                if (!busy && rows.isEmpty()) Text("No confirmed updates. Check all to refresh $tracked watched apps.",
                    color = Pal.Silver)
            }
        }
        items(rows, key = { it.id }) { row ->
            HorizontalDivider()
            Text(row.label, style = MaterialTheme.typography.titleMedium, color = Pal.Text)
            Text("${row.installed} → ${row.target}", color = Pal.Silver)
            when {
                pending(row) != null -> Text(pending(row).orEmpty(), color = Pal.Mint)
                row.install != null -> Text("Ready to install · ${row.install.ready.asset.name}", color = Pal.Mint)
                row.error != null -> Text(row.error, color = Pal.Coral)
            }
        }
    }
}
