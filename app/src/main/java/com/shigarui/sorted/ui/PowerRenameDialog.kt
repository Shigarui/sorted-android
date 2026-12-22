package com.shigarui.sorted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.rules.RenamePhrase
import com.shigarui.sorted.storage.BulkRename
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PowerRenameDialog(files: List<File>, close: () -> Unit, changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    var batch by remember { mutableStateOf<BulkRename.Batch?>(null) }
    var phrase by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf(RenamePhrase.Result()) }
    var omitted by remember { mutableStateOf(emptySet<File>()) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BulkRename.Result?>(null) }
    var undoing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showRegex by remember { mutableStateOf(false) }

    LaunchedEffect(files) {
        try { batch = withContext(Dispatchers.IO) { BulkRename.scan(files) } }
        catch (e: Exception) { error = e.message ?: "Could not read files" }
    }

    val data = batch
    val rule = parsed.rule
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

    LaunchedEffect(phrase) {
        delay(80)
        parsed = RenamePhrase.parse(phrase)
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
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Power Rename", style = MaterialTheme.typography.titleMedium, color = Pal.Text)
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
                    Text(if (undoing) "Restored $n" else "Renamed $n of ${files.size}", color = Pal.Text)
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
                    val chipColors = FilterChipDefaults.filterChipColors(
                        containerColor = Pal.Graphite, labelColor = Pal.Silver,
                    )
                    @Composable fun Preset(label: String, fill: String) {
                        FilterChip(
                            selected = phrase == fill,
                            onClick = { phrase = fill; omitted = emptySet() },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                            colors = chipColors,
                        )
                    }
                    val controls: @Composable (Modifier) -> Unit = { modifier ->
                        Column(modifier.padding(vertical = 4.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = phrase,
                                onValueChange = { phrase = it; omitted = emptySet() },
                                modifier = Modifier.fillMaxWidth().stickField(),
                                label = { Text("Describe what to change…") },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Pal.Text, unfocusedTextColor = Pal.Text,
                                    focusedBorderColor = Pal.Gold, unfocusedBorderColor = Pal.Silver,
                                    focusedLabelColor = Pal.Gold, unfocusedLabelColor = Pal.Silver,
                                    cursorColor = Pal.Gold,
                                ),
                            )
                            if (parsed.understood.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    parsed.understood.forEach { line ->
                                        Text("✓ $line", color = Pal.Gold, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            } else if (phrase.isNotBlank()) {
                                Text("Could not parse \u2013 try phrases like \"remove parentheses\" or \"replace dots with spaces\"",
                                    color = Pal.Silver, style = MaterialTheme.typography.bodySmall)
                            }
                            if (showRegex && parsed.understood.isNotEmpty()) {
                                val r = parsed.rule
                                Text("Pattern: ${r.find}", color = Pal.Dim, style = MaterialTheme.typography.bodySmall)
                                Text("Replace: ${r.replace.ifEmpty { "(nothing)" }}", color = Pal.Dim, style = MaterialTheme.typography.bodySmall)
                                Text("Match: ${r.match.label}", color = Pal.Dim, style = MaterialTheme.typography.bodySmall)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = showRegex, onCheckedChange = { showRegex = it },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = Pal.Gold, uncheckedColor = Pal.Silver,
                                        checkmarkColor = Pal.Sheet,
                                    ),
                                )
                                Text("Show regex", color = Pal.Silver, style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.clickable { showRegex = !showRegex })
                            }
                            HorizontalDivider(color = Pal.Graphite)
                            Text("Numbers", style = MaterialTheme.typography.labelMedium, color = Pal.BlueLight)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Preset("Remove all numbers", "remove all numbers")
                                Preset("Remove leading numbers", "remove numbers at the start")
                                Preset("Remove trailing numbers", "remove numbers at the end")
                                Preset("First 4 digits", "remove first 4 digits")
                                Preset("First 6 digits", "remove first 6 digits")
                                Preset("First 8 digits", "remove first 8 digits")
                                Preset("Last 4 digits", "remove last 4 digits")
                                Preset("Add numbers", "number them")
                            }
                            Text("Brackets & groups", style = MaterialTheme.typography.labelMedium, color = Pal.BlueLight)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Preset("Remove (…)", "remove everything in parentheses")
                                Preset("Remove […]", "remove brackets")
                                Preset("Remove {…}", "remove curly braces")
                            }
                            Text("Separators", style = MaterialTheme.typography.labelMedium, color = Pal.BlueLight)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Preset("Dots → spaces", "replace dots with spaces")
                                Preset("Underscores → spaces", "replace underscores with spaces")
                                Preset("Dashes → spaces", "replace dashes with spaces")
                                Preset("Spaces → underscores", "replace spaces with underscores")
                                Preset("Clean up", "clean up")
                            }
                            Text("Cut sections", style = MaterialTheme.typography.labelMedium, color = Pal.BlueLight)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Preset("After the dash", "remove everything after the dash")
                                Preset("Before the dash", "remove everything before the dash")
                                Preset("After underscore", "remove everything after the underscore")
                                Preset("Before underscore", "remove everything before the underscore")
                            }
                            Text("Strip characters", style = MaterialTheme.typography.labelMedium, color = Pal.BlueLight)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Preset("Remove spaces", "remove spaces")
                                Preset("Remove dashes", "remove dashes")
                                Preset("Remove dots", "remove dots")
                                Preset("Remove underscores", "remove underscores")
                                Preset("Remove symbols", "remove special characters")
                                Preset("Collapse spaces", "remove extra spaces")
                            }
                        }
                    }
                    val list: @Composable (Modifier) -> Unit = { modifier ->
                        Column(modifier) {
                            Text(when {
                                computing -> "Updating preview…"
                                parsed.isEmpty && phrase.isBlank() -> "Type a command to see the preview"
                                parsed.isEmpty -> "No changes"
                                conflicts > 0 -> "$conflicts blocked · fix or uncheck highlighted rows"
                                else -> "$count of ${files.size} will change · select a row to skip"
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
                                                row.changes -> "→ ${row.proposed}"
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
                                controls(Modifier.weight(1f))
                                list(Modifier.weight(1f))
                            }
                        } else {
                            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                controls(Modifier.weight(0.55f))
                                list(Modifier.weight(0.45f))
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
