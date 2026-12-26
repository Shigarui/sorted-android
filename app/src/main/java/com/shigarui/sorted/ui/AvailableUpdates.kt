package com.shigarui.sorted.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.UpdateJob
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
internal fun UpdatesTab() {
    var managing by rememberSaveable { mutableStateOf(false) }
    var collapsed by rememberMainBarCollapsed(CollapsedBars.UPDATES)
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
    val install: InstallChoice?, val error: String?, val pkg: String = "", val job: UpdateJob? = null,
    val notes: String = ""
)

/** What to install, and whether to skip the list because the person already pressed Install on that one app. */
internal class Installing(val choices: List<InstallChoice>, val now: Boolean)

/** Downloads started from the Updates tab. Its install list opens once all of them have ended. */
internal val updateRun = MutableStateFlow<Set<String>>(emptySet())

internal fun updateTitle(id: String) = "App update · $id"

internal enum class UpdateMark { UPDATE, UNCONFIRMED }

/** [available]: a newer version Sorted may offer. Otherwise a changed release whose version can't be compared. */
internal fun updateMark(available: Boolean, installed: Boolean, comparison: Int?, changed: Boolean, held: Boolean): UpdateMark? = when {
    available -> UpdateMark.UPDATE
    installed && comparison == null && changed && !held -> UpdateMark.UNCONFIRMED
    else -> null
}

/** Solid pill for a confirmed update, outline for a new release Sorted can't confirm is newer. */
@Composable
internal fun UpdatePill(mark: UpdateMark) {
    val solid = mark == UpdateMark.UPDATE
    Surface(shape = CircleShape, color = if (solid) Pal.Mint else androidx.compose.ui.graphics.Color.Transparent,
        border = if (solid) null else androidx.compose.foundation.BorderStroke(1.dp, Pal.Gold)) {
        Text(if (solid) "↑ UPDATE AVAILABLE" else "NEW RELEASE", Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            color = if (solid) androidx.compose.ui.graphics.Color(0xFF0B1F1B) else Pal.Gold,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun WhatsNew(notes: String) {
    val lines = remember(notes) { com.shigarui.sorted.games.ReleaseSummary.of(notes) }
    if (lines.isNotEmpty()) Text("What's new · " + lines.joinToString(" · "), color = Pal.Silver,
        style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
}

internal enum class RowAction { DOWNLOADING, INSTALL, UPDATE, CHOOSE }

internal fun rowAction(row: AvailableUpdate, downloading: Boolean) = when {
    downloading -> RowAction.DOWNLOADING
    row.install != null -> RowAction.INSTALL
    row.job != null -> RowAction.UPDATE
    else -> RowAction.CHOOSE
}

/** Downloads "Update all" may start alone. Two channels of one app are left for the person to pick between. */
internal fun updateAll(rows: List<AvailableUpdate>, downloading: Set<String>): List<UpdateJob> =
    rows.groupBy { it.pkg }.values.mapNotNull { it.singleOrNull() }
        .filter { rowAction(it, it.id in downloading) == RowAction.UPDATE }.mapNotNull { it.job }

/** Material's own focus tint is hard to see on a handheld. */
private fun Modifier.focusRing() = composed {
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.isFocused }.then(if (focused) Modifier.border(3.dp, Pal.Gold, CircleShape) else Modifier)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AvailableUpdates(
    rows: List<AvailableUpdate>, progress: Map<String, String>, tracked: Int, failed: Int, otherStaged: Int,
    busy: Boolean, message: String, check: () -> Unit, review: (String?) -> Unit,
    download: (List<UpdateJob>) -> Unit, install: (Installing) -> Unit
) {
    fun pending(row: AvailableUpdate) = progress[updateTitle(row.id)]
    val ready = rows.filter { pending(it) == null }.mapNotNull { it.install }
    val downloads = rows.count { it.install == null && pending(it) == null }
    val downloading = rows.filter { pending(it) != null }.map { it.id }.toSet()
    val all = updateAll(rows, downloading)
    // Arriving with a controller: start on Check all instead of making the person hunt for the cursor.
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (Controller.inUse && tracked > 0) runCatching { first.requestFocus() } }
    val left = remember(busy) { AppFeeds.gate?.left() }
    // A focused button that disappears or turns grey drops the controller's cursor. So buttons stay where they are,
    // change their label, and ignore a press that has nothing to do.
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            if (tracked == 0) {
                Text("No apps tracked yet. Choose Manage watches to add or import apps.", color = Pal.Silver)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(modifier = Modifier.focusRequester(first).focusRing(), onClick = { if (!busy) check() }) { Text(if (busy) "Checking…" else "Check all") }
                    if (all.isNotEmpty() || downloading.isNotEmpty()) Button(modifier = Modifier.focusRing(), onClick = { if (!busy && all.isNotEmpty()) download(all) }) {
                        Text(if (all.isEmpty()) "Downloading ${downloading.size}"
                            else "Update all (${all.size} · ${FilePaths.humanSize(all.sumOf { it.asset.size })})")
                    }
                    if (ready.isNotEmpty()) Button(modifier = Modifier.focusRing(), onClick = { if (!busy) install(Installing(ready, false)) }) {
                        Text("Queue installs (${ready.distinctBy { it.pkg }.size})")
                    }
                    if (downloads > 0) TextButton(modifier = Modifier.focusRing(), onClick = { if (!busy) review(null) }) { Text("Review updates ($downloads)") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotBlank()) Text(message, color = Pal.Text)
                if (AppFeeds.gate?.keyRejected == true)
                    Text("GitHub no longer accepts your key, so Sorted is using public access. Replace it in Manage watches.", color = Pal.Gold)
                if (left != null) Text("GitHub checks left this hour · $left", color = Pal.Dim)
                if (failed > 0) Text("$failed checks failed. Open Manage watches for details.", color = Pal.Gold)
                if (otherStaged > 0) Text("$otherStaged other downloaded APK${if (otherStaged == 1) "" else "s"} need review in Manage watches.", color = Pal.Silver)
                if (!busy && rows.isEmpty()) Text("No confirmed updates. Check all to refresh $tracked watched apps.",
                    color = Pal.Silver)
            }
        }
        items(rows, key = { it.id }) { row ->
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppIcon(row.id, row.pkg.ifEmpty { null }, size = 36.dp)
                Column(Modifier.weight(1f)) {
                    Text(row.label, style = MaterialTheme.typography.titleMedium, color = Pal.Text)
                    Text("${row.installed} → ${row.target}", color = Pal.Mint)
                    WhatsNew(row.notes)
                    when {
                        pending(row) != null -> Text(pending(row).orEmpty(), color = Pal.Mint)
                        row.install != null -> Text("Ready to install · ${row.install.ready.asset.name}", color = Pal.Mint)
                        row.error != null -> Text(row.error, color = Pal.Coral)
                    }
                }
                val action = rowAction(row, row.id in downloading)
                OutlinedButton(modifier = Modifier.focusRing(), onClick = {
                    if (!busy) when (action) {
                        RowAction.DOWNLOADING -> Unit
                        RowAction.INSTALL -> row.install?.let { install(Installing(listOf(it), true)) }
                        RowAction.UPDATE -> row.job?.let { download(listOf(it)) }
                        RowAction.CHOOSE -> review(row.id)
                    }
                }) {
                    Text(when (action) {
                        RowAction.DOWNLOADING -> "Downloading"
                        RowAction.INSTALL -> "Install"
                        RowAction.UPDATE -> "Update · " + FilePaths.humanSize(row.job?.asset?.size ?: 0L)
                        RowAction.CHOOSE -> "Choose build"
                    })
                }
            }
        }
    }
}
