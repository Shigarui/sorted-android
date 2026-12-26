package com.shigarui.sorted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shigarui.sorted.App
import kotlinx.coroutines.delay

/** Slim strip under the active pane: position, what's off screen, marks, and what each button does. */
@Composable
fun ControllerHintStrip(position: String, moreAbove: Boolean, moreBelow: Boolean, marked: Int, modifier: Modifier = Modifier) {
    val ab = if (App.prefs.swapAB) "B" else "A"
    val bb = if (App.prefs.swapAB) "A" else "B"
    val xb = if (App.prefs.swapXY) "Y" else "X"
    val yb = if (App.prefs.swapXY) "X" else "Y"
    val where = buildList {
        add(position)
        if (moreAbove) add("↑ More above")
        if (moreBelow) add("↓ More below")
        if (marked > 0) add("$marked marked")
    }.joinToString(" · ")
    val keys = if (marked > 0) "$ab Mark · $xb Mark · $yb Actions · $bb Clear marks · Select Menu"
    else "$ab Open · $xb Mark · $yb Actions · $bb Up · L/R Pane · L2 Places · R2 Tools · R-stick Letters · Select Menu"
    Column(
        modifier.fillMaxWidth().padding(end = 64.dp, bottom = 4.dp)
            .background(Pal.Sheet.copy(alpha = 0.92f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(where, fontSize = 11.sp, color = Pal.Gold, maxLines = 1)
        Text(keys, fontSize = 10.5.sp, color = Pal.Silver, maxLines = 2)
    }
}

/** A dialog row that the D-pad lands on. */
@Composable
private fun MenuRow(label: String, enabled: Boolean = true, focus: FocusRequester? = null, onClick: () -> Unit) {
    TextButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier),
    ) { Text(label, modifier = Modifier.fillMaxWidth()) }
}

/** Puts focus on [fr] once the dialog window is up, so the D-pad starts there. */
@Composable
internal fun FocusOnOpen(fr: FocusRequester) {
    LaunchedEffect(Unit) { repeat(5) { delay(60); if (runCatching { fr.requestFocus() }.isSuccess) return@LaunchedEffect } }
}

/** Select: quick access to the guide, search, sort, the other pane, Places, the other tabs and Trash. */
@Composable
fun QuickAccessDialog(
    onQueue: (() -> Unit)?,
    onGameTools: () -> Unit,
    onDuplicates: () -> Unit,
    onPowerRename: (() -> Unit)?,
    onCreateFolder: (() -> Unit)?,
    otherPaneNumber: Int,
    onGuide: () -> Unit, onSearch: () -> Unit, onSort: () -> Unit, onSwitchPane: () -> Unit, onPlaces: () -> Unit,
    onTab: (String) -> Unit, onTrash: () -> Unit, onExitApp: () -> Unit, onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text("Quick access") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                MenuRow("Controller guide", focus = first, onClick = onGuide)
                if (onQueue != null) MenuRow("Transfer queue", onClick = onQueue)
                MenuRow("Search this folder", onClick = onSearch)
                if (onCreateFolder != null) MenuRow("Create folder", onClick = onCreateFolder)
                MenuRow("Game Tools", onClick = onGameTools)
                MenuRow("Find duplicates", onClick = onDuplicates)
                if (onPowerRename != null) MenuRow("Power Rename", onClick = onPowerRename)
                MenuRow("Sort & folder tools", onClick = onSort)
                MenuRow("Switch to pane $otherPaneNumber", onClick = onSwitchPane)
                MenuRow("Places (storage, bookmarks)", onClick = onPlaces)
                MenuRow("Rules", onClick = { onTab("RULES") })
                MenuRow("Activity", onClick = { onTab("ACTIVITY") })
                MenuRow("Updates", onClick = { onTab("UPDATES") })
                MenuRow("Settings", onClick = { onTab("SETTINGS") })
                MenuRow("Trash", onClick = onTrash)
                MenuRow("Exit Sorted", onClick = onExitApp)
            }
            FocusOnOpen(first)
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Y with files marked: what to do with all of them. Copy and Move go through [ReviewTransferDialog]. */
@Composable
fun SelectionActionsDialog(
    count: Int, otherPaneNumber: Int, canZip: Boolean, allSelected: Boolean,
    onRename: (() -> Unit)?,
    /** Archives among the marked files, and what to do with them (null hides the row). */
    archiveCount: Int = 0, onExtractHere: (() -> Unit)? = null, onExtractToOther: (() -> Unit)? = null,
    onCopy: () -> Unit, onMove: () -> Unit, onCut: () -> Unit, onZip: () -> Unit, onDelete: () -> Unit,
    onToggleAll: () -> Unit, onClear: () -> Unit, onDismiss: () -> Unit,
    /** With one file marked: its own menu, which has more than fits here. */
    onActions: (() -> Unit)? = null,
) {
    val first = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text("$count marked") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                MenuRow("Copy to pane $otherPaneNumber…", focus = first, onClick = onCopy)
                MenuRow("Move to pane $otherPaneNumber…", onClick = onMove)
                MenuRow("Cut (paste anywhere)", onClick = onCut)
                if (onRename != null) MenuRow(if (count == 1) "Rename…" else "Bulk rename…", onClick = onRename)
                if (canZip) MenuRow("ZIP here", onClick = onZip)
                val archives = if (archiveCount == 1) "1 archive" else "$archiveCount archives"
                if (onExtractHere != null) MenuRow("Extract $archives here", onClick = onExtractHere)
                if (onExtractToOther != null) MenuRow("Extract $archives to pane $otherPaneNumber", onClick = onExtractToOther)
                MenuRow("Delete…", onClick = onDelete)
                if (onActions != null) MenuRow("More actions for this item…", onClick = onActions)
                MenuRow(if (allSelected) "Select none" else "Select all", onClick = onToggleAll)
                MenuRow("Clear marks", onClick = onClear)
            }
            FocusOnOpen(first)
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Extract from the selection bar: one folder per archive, here or in the other pane. */
@Composable
internal fun ExtractDialog(names: List<String>, here: String, other: String?, onHere: () -> Unit, onOther: () -> Unit, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text(names.singleOrNull()?.let { "Extract $it" } ?: "Extract ${names.size} archives") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (names.size == 1) "It gets its own folder. Existing files are kept." else "Each archive gets its own folder. Other marked files are left alone. Existing files are kept.",
                    style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
                MenuRow("Here: $here", focus = first, onClick = onHere)
                if (other != null) MenuRow(other, onClick = onOther)
            }
            FocusOnOpen(first)
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Check before a copy or move: count, destination and conflict handling. Cancel has focus. */
@Composable
fun ReviewTransferDialog(verb: String, count: Int, destLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cancel = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text("$verb $count item${if (count == 1) "" else "s"}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("To: $destLabel", color = Pal.Text)
                Text("Names that already exist there get a number, e.g. name (1). Nothing is overwritten.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
            }
            FocusOnOpen(cancel)
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = onConfirm) { Text(verb) } },
    )
}

/** What each button does. Reachable from Select and Settings → Handheld controls. */
@Composable
fun ControllerGuideDialog(onDismiss: () -> Unit) {
    val close = remember { FocusRequester() }
    val rows = listOf(
        "D-pad / left stick" to "Move inside the list or panel (hold to repeat)",
        "Right stick in forms" to "Left/right selects the previous/next field. Up/down scrolls.",
        "Right stick ↑ ↓" to "Jump letter by letter, like the A–Z scroller (hold to keep going)",
        "L2" to "Left panel: Places (storage, drives, NAS, bookmarks). L2 again closes it",
        "R2" to "Right panel: Sort & folder tools",
        "L / R" to "Pane 1 / pane 2 (in Files); other tabs elsewhere",
        "A" to "Open (with marks: mark / unmark). Packages show their actions, never install at once",
        "B" to "Close search, clear marks, then up one folder",
        "X" to "Mark / unmark without opening",
        "Y" to "Actions for this file, or for everything marked",
        "L3" to "Press the left stick to shrink or restore the header and bottom tabs",
        "Select / Start" to "Quick access: Create folder, Game Tools, search, tabs, Exit Sorted",
        "In menus and dialogs" to "D-pad moves, A picks, B closes",
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        icon = { Icon(Icons.Filled.SportsEsports, null, tint = Pal.Gold) },
        title = { Text("Controller guide") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { (k, v) ->
                    Row {
                        Text(k, color = Pal.Gold, fontSize = 12.sp, modifier = Modifier.weight(0.38f))
                        Text(v, color = Pal.Text, fontSize = 12.sp, modifier = Modifier.weight(0.62f))
                    }
                }
                Text("Nothing is deleted, installed, overwritten or run by a single button: there's always a check first.", fontSize = 11.sp, color = Pal.Silver)
            }
            FocusOnOpen(close)
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusRequester(close)) { Text("Close") } },
    )
}

/** Shows what Android reports for each press, and what Sorted makes of it. Press Select or tap Finish to leave. */
@Composable
fun ButtonTesterDialog(onDismiss: () -> Unit) {
    val fr = remember { FocusRequester() }
    var last by remember { mutableStateOf("Press any button") }
    var seen by remember { mutableStateOf(listOf<String>()) }
    AlertDialog(
        onDismissRequest = {},
        containerColor = Pal.Sheet,
        title = { Text("Test buttons") },
        text = {
            Column(
                Modifier.focusRequester(fr).focusable().onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                    val code = e.key.nativeKeyCode
                    val cmd = Controller.map(code, App.prefs.swapAB, App.prefs.swapXY)
                    if (cmd == Cmd.SELECT) { onDismiss(); return@onPreviewKeyEvent true }
                    val name = android.view.KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
                    last = "$name → ${cmd?.label ?: "not used"}"
                    if (cmd != null && cmd.label !in seen) seen = seen + cmd.label
                    true
                },
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(last, color = Pal.Gold, style = MaterialTheme.typography.titleMedium)
                Text("Seen: " + seen.joinToString(", ").ifEmpty { "nothing yet" }, color = Pal.Text, fontSize = 12.sp)
                Text("Nothing happens while testing. Press Select (or Start) or tap Finish to leave. Stick movement and analog triggers aren't shown here.", fontSize = 11.sp, color = Pal.Silver)
            }
            FocusOnOpen(fr)
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Finish") } },
    )
}

/** Settings card: hints, A/B and X/Y swaps, guide and button test. */
@Composable
fun HandheldControlsCard() {
    var hints by remember { mutableStateOf(App.prefs.controllerHints) }
    var swapAB by remember { mutableStateOf(App.prefs.swapAB) }
    var swapXY by remember { mutableStateOf(App.prefs.swapXY) }
    var guide by remember { mutableStateOf(false) }
    var tester by remember { mutableStateOf(false) }
    if (guide) ControllerGuideDialog { guide = false }
    if (tester) ButtonTesterDialog { tester = false }
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.SportsEsports, null, tint = Pal.Gold)
            Text("  Handheld controls", style = MaterialTheme.typography.titleMedium)
        }
        Text("Use Files with a D-pad and buttons (Retroid, Odin, Anbernic, Bluetooth pads). Press Select in Files for quick access.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver, modifier = Modifier.padding(top = 4.dp))
        Text("Button hints", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("auto" to "Auto", "always" to "Always", "off" to "Off").forEach { (v, l) ->
                FilterChip(selected = hints == v, onClick = { hints = v; App.prefs.controllerHints = v }, label = { Text(l) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Swap A and B", modifier = Modifier.weight(1f))
            Switch(checked = swapAB, onCheckedChange = { swapAB = it; App.prefs.swapAB = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Swap X and Y", modifier = Modifier.weight(1f))
            Switch(checked = swapXY, onCheckedChange = { swapXY = it; App.prefs.swapXY = it })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            FrostButton("Controller guide") { guide = true }
            FrostButton("Test buttons") { tester = true }
        }
    }
}
