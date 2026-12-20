package com.shigarui.sorted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.storage.BulkRename
import com.shigarui.sorted.storage.BulkRename.Match
import com.shigarui.sorted.storage.BulkRename.Rule
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BulkRenameDialog(files: List<File>, close: () -> Unit, changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    var batch by remember { mutableStateOf<BulkRename.Batch?>(null) }
    var rule by remember { mutableStateOf(Rule()) }
    var omitted by remember { mutableStateOf(emptySet<File>()) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BulkRename.Result?>(null) }
    var undoing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(files) {
        try { batch = withContext(Dispatchers.IO) { BulkRename.scan(files) } }
        catch (e: Exception) { error = e.message ?: "Could not read files" }
    }
    val data = batch
    // Never enable the action for a stale preview while an edit is being recomputed.
    var preview by remember(data, rule) { mutableStateOf<List<BulkRename.Row>?>(null) }
    var computing by remember(data, rule, omitted) { mutableStateOf(true) }
    LaunchedEffect(data, rule, omitted) {
        val edit = rule
        val excluded = omitted
        if (data != null) {
            delay(80)
            preview = withContext(Dispatchers.Default) { BulkRename.preview(data, edit, excluded) }
            computing = false
        }
    }
    val rows = preview.orEmpty()
    val count = rows.count { it.changes }
    val conflicts = rows.count { it.issue != null }
    fun execute(plan: List<BulkRename.Row>, undo: Boolean) {
        if (busy) return
        busy = true
        confirm = false
        undoing = undo
        scope.launch {
            try {
                result = withContext(Dispatchers.IO) { BulkRename.apply(plan) }
                changed()
            } finally { busy = false }
        }
    }
    fun back() {
        if (busy) return
        if (confirm) confirm = false else close()
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FullScreenDialogWindow()
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                .background(Pal.Sheet).padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            val outcome = result
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Bulk rename", style = MaterialTheme.typography.titleMedium, color = Pal.Text)
                Spacer(Modifier.weight(1f))
                if (!busy) TextButton(onClick = ::back) { Text(if (outcome == null) "Cancel" else "Done") }
                if (outcome == null && error == null) {
                    Button(onClick = { confirm = true }, enabled = !busy && !computing && count > 0 && conflicts == 0) {
                        Text("Review $count")
                    }
                }
            }
            when {
                busy -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(if (undoing) "Restoring names…" else "Renaming…", color = Pal.Text)
                }
                error != null -> Text(error!!, color = Pal.Coral)
                outcome != null -> {
                    val n = outcome.undo.size
                    Text(if (undoing) "Restored $n" else "Renamed $n of " + files.size, color = Pal.Text)
                    outcome.error?.let { Text("Stopped · $it", color = Pal.Coral) }
                    if (!undoing && n > 0) {
                        Button(onClick = { execute(outcome.undo, true) }) { Text("Undo $n renames") }
                        Text("Undo is available until you close this screen.", color = Pal.Silver)
                    }
                    LazyColumn {
                        items(outcome.undo) { Text(it.item.name, color = Pal.Text, modifier = Modifier.padding(4.dp)) }
                    }
                }
                data == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> {
                    val edit: @Composable (Modifier) -> Unit = { modifier ->
                        RenameControls(modifier, data, rule, { rule = it }, { rule = Rule(); omitted = emptySet() })
                    }
                    val list: @Composable (Modifier) -> Unit = { modifier ->
                        Column(modifier) {
                            Text(when {
                                computing -> "Updating preview…"
                                conflicts > 0 -> "$conflicts blocked · fix or uncheck highlighted rows"
                                else -> "$count of " + files.size + " will change · select a row to skip"
                            }, color = if (conflicts > 0) Pal.Coral else Pal.Silver, style = MaterialTheme.typography.bodySmall)
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(rows, key = { it.item.file.path }) { row ->
                                    var focused by remember { mutableStateOf(false) }
                                    val shape = RoundedCornerShape(8.dp)
                                    Row(
                                        Modifier.fillMaxWidth().background(Pal.Graphite, shape)
                                            .border(2.dp, if (focused) Pal.Gold else if (row.issue != null) Pal.Coral else Pal.Graphite, shape)
                                            .onFocusChanged { focused = it.isFocused }
                                            .clickable {
                                                val file = row.item.file
                                                omitted = if (file in omitted) omitted - file else omitted + file
                                            }.padding(8.dp),
                                    ) {
                                        Checkbox(checked = !row.excluded, onCheckedChange = null)
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(row.item.name, color = Pal.Silver, style = MaterialTheme.typography.bodySmall)
                                            Text(when {
                                                row.excluded -> "Skipped"
                                                row.changes -> "→ " + row.proposed
                                                else -> "Unchanged"
                                            }, color = if (row.changes) Pal.Text else Pal.Dim, fontWeight = FontWeight.Medium)
                                            row.issue?.let { Text(it, color = Pal.Coral) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    BoxWithConstraints(Modifier.weight(1f)) {
                        if (maxWidth >= 540.dp) {
                            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                edit(Modifier.weight(1f))
                                list(Modifier.weight(1f))
                            }
                        } else {
                            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                edit(Modifier.weight(1f))
                                list(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirm) {
        val cancel = remember { FocusRequester() }
        AlertDialog(
            onDismissRequest = { confirm = false }, containerColor = Pal.Sheet,
            title = { Text("Rename $count items?") },
            text = {
                Column {
                    LaunchedEffect(Unit) { delay(100); runCatching { cancel.requestFocus() } }
                    Text("Extensions stay the same. Playlists, saves and other references are not updated.")
                    LazyColumn(Modifier.heightIn(max = 150.dp)) {
                        items(rows.filter { it.changes }) {
                            Text(it.item.name + " → " + it.proposed, color = Pal.Text, modifier = Modifier.padding(vertical = 3.dp))
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }, modifier = Modifier.focusRequester(cancel)) { Text("Back") } },
            confirmButton = { Button(onClick = { execute(rows, false) }, enabled = count > 0 && conflicts == 0 && !busy) { Text("Rename $count") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RenameControls(modifier: Modifier, data: BulkRename.Batch, rule: Rule, update: (Rule) -> Unit, reset: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var more by remember { mutableStateOf(false) }
    var copyName by remember { mutableStateOf(false) }
    var regex by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val colors = FilterChipDefaults.filterChipColors(
        labelColor = Pal.Silver, selectedLabelColor = Pal.Text,
        selectedContainerColor = Pal.Rust.copy(alpha = 0.42f),
    )
    val first = remember { FocusRequester() }
    fun sample(text: String) {
        update(rule.copy(find = text.take(255), match = Match.EXACT,
            replace = if (rule.match == Match.SEPARATORS && rule.replace == " ") "" else rule.replace))
    }
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("Pick a piece or paste text to remove", color = Pal.Text, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            data.examples.take(if (expanded) 12 else 3).forEachIndexed { i, example ->
                FilterChip(
                    colors = colors,
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                    selected = rule.find == example && rule.match == Match.EXACT,
                    onClick = { sample(example) },
                    label = { Text(example, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp)) },
                )
            }
            if (data.examples.size > 3) {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Less" else "More pieces") }
            }
        }
        OutlinedTextField(
            value = rule.find, onValueChange = ::sample, singleLine = true,
            label = { Text("Find text or symbols") }, modifier = Modifier.stickField().fillMaxWidth(),
            trailingIcon = { TextButton(onClick = { clipboard.getText()?.text?.let(::sample) }) { Text("Paste") } },
        )
        val choices = buildList {
            add(Match.EXACT)
            if (rule.find.any { it in '0'..'9' }) add(Match.DIGITS)
            addAll(listOf(Match.ROUND, Match.SQUARE, Match.LEADING, Match.TRAILING, Match.SEPARATORS))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEachIndexed { i, mode ->
                FilterChip(
                    colors = colors,
                    modifier = if (data.examples.isEmpty() && i == 0) Modifier.focusRequester(first) else Modifier,
                    selected = mode == rule.match,
                    label = { Text(if (mode == rule.match) "✓ " + mode.label else mode.label) },
                    onClick = {
                        update(rule.copy(match = mode, replace = when {
                            mode == Match.SEPARATORS && rule.replace.isEmpty() -> " "
                            rule.match == Match.SEPARATORS && rule.replace == " " -> ""
                            else -> rule.replace
                        }))
                    },
                )
            }
        }
        OutlinedTextField(rule.replace, { update(rule.copy(replace = it.take(255))) },
            label = { Text("Replace with · blank removes") }, singleLine = true, modifier = Modifier.stickField().fillMaxWidth())
        FlowRow {
            TextButton(onClick = { more = !more }) { Text(if (more) "Fewer options" else "More options") }
            TextButton(onClick = { copyName = true }) { Text("Copy from name") }
            TextButton(onClick = { regex = !regex }) { Text(if (regex) "Hide pattern" else "Show pattern") }
            TextButton(onClick = reset) { Text("Reset") }
        }
        if (regex) SelectionContainer {
            Text(rule.pattern.ifEmpty { "Pick a pattern above" }, color = Pal.Silver)
        }
        if (more) {
            FilterChip(colors = colors, selected = rule.caseSensitive, onClick = { update(rule.copy(caseSensitive = !rule.caseSensitive)) }, label = { Text("Match case") })
            FilterChip(colors = colors, selected = rule.firstOnly, onClick = { update(rule.copy(firstOnly = !rule.firstOnly)) }, label = { Text("First match only") })
            FilterChip(colors = colors, selected = rule.tidy, onClick = { update(rule.copy(tidy = !rule.tidy)) }, label = { Text("Tidy extra spaces") })
            FilterChip(colors = colors, selected = rule.number, onClick = { update(rule.copy(number = !rule.number)) }, label = { Text("Number in list order") })
            OutlinedTextField(rule.prefix, { update(rule.copy(prefix = it.take(255))) }, label = { Text("Add at start") },
                singleLine = true, modifier = Modifier.stickField().fillMaxWidth())
            OutlinedTextField(rule.suffix, { update(rule.copy(suffix = it.take(255))) }, label = { Text("Add at end") },
                singleLine = true, modifier = Modifier.stickField().fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
    }
    LaunchedEffect(Unit) { delay(120); runCatching { first.requestFocus() } }
    if (copyName) {
        AlertDialog(
            onDismissRequest = { copyName = false }, containerColor = Pal.Sheet,
            title = { Text("Copy from a name") },
            text = {
                Column {
                    Text("Hold a name, select the part you want to remove, then tap Copy.", color = Pal.Silver)
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(data.items, key = { it.file.path }) { item ->
                            SelectionContainer {
                                Text(item.stem, color = Pal.Text, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { copyName = false }) { Text("Back") } },
            confirmButton = {
                Button(onClick = {
                    clipboard.getText()?.text?.let(::sample)
                    copyName = false
                }) { Text("Paste into Find") }
            },
        )
    }
}
