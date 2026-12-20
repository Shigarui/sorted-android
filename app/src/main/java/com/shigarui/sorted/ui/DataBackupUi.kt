package com.shigarui.sorted.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.data.BackupRetention
import com.shigarui.sorted.data.DataBackups
import com.shigarui.sorted.data.DataPlan
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FilePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun DataBackupCard() {
    var plan by remember { mutableStateOf(DataBackups.plan()) }
    val connections by App.connections.connections.collectAsState()
    val cloud = connections.firstOrNull(plan::matches)
    val running by DataBackups.running.collectAsState()
    val last by DataBackups.last.collectAsState()
    val idle = running == null
    val editable = idle && plan.days == 0
    var choosing by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf(false) }
    var editingRetention by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        source = uri?.toString()
    }
    fun save(next: DataPlan) {
        DataBackups.save(next)
        plan = next
    }

    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.FolderZip, null, tint = Pal.Mint)
                Text("  Android/data backup", style = MaterialTheme.typography.titleMedium)
            }
            Text("Move shared app files to a new phone in one ZIP. Private app storage and installed apps are excluded.",
                style = MaterialTheme.typography.bodySmall)
            FrostButton("Choose folders · ${plan.selected.size} selected", enabled = editable) { choosing = true }
            Text("Save ZIP to", style = MaterialTheme.typography.titleSmall)
            @Composable
            fun destination(label: String, selected: Boolean, choose: () -> Unit) {
                Row(Modifier.fillMaxWidth().clickable(enabled = editable, onClick = choose).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected, onClick = null, enabled = editable)
                    Text(label, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            destination("Downloads on this phone", plan.cloud.isEmpty()) {
                save(plan.destination("", ""))
            }
            for (conn in connections.filter { it.protocol.isCloud }) {
                destination("${conn.name} · ${conn.protocol.label}", conn == cloud) {
                    save(plan.destination(conn.id, conn.revision))
                }
            }
            if (plan.cloud.isNotEmpty() && cloud == null) {
                Text("Connection changed. Turn off any schedule and reselect a destination.", color = Pal.RustLight)
            } else if (cloud == null) {
                Text("For automatic upload, add Google Drive, Dropbox or OneDrive in Connections and select it here.",
                    style = MaterialTheme.typography.bodySmall, color = Pal.Dim)
            } else {
                Text("Uploads to ${cloud.rootPath.trimEnd('/')}/Sorted Backups. Each run creates a new ZIP.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Text("ZIPs are unencrypted and may contain sensitive files. Use a private destination.",
                style = MaterialTheme.typography.bodySmall, color = Pal.Gold)
            val retention = when (plan.retentionDays) {
                1 -> "After 1 day"
                in BackupRetention.range -> "After ${plan.retentionDays} days"
                else -> "Off"
            }
            FrostButton("Auto-delete · $retention", enabled = idle && (plan.cloud.isEmpty() || cloud != null)) {
                editingRetention = true
            }
            if (cloud != null && plan.retentionDays in BackupRetention.range) {
                Text("Keep at least ${plan.keepNewest} from this installation.", style = MaterialTheme.typography.bodySmall)
            }
            AccentButton(if (cloud == null) "Export ZIP" else "Back up and upload",
                enabled = idle && plan.selected.isNotEmpty() && (plan.cloud.isEmpty() || cloud != null)) {
                DataBackups.run()
            }
            if (cloud != null || plan.days > 0) {
                Text("Scheduled upload", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((days, label) in listOf(0 to "Off", 1 to "Daily", 7 to "Weekly")) {
                        FilterChip(selected = plan.days == days,
                            enabled = idle && (days == 0 || cloud != null && plan.selected.isNotEmpty()),
                            onClick = { save(plan.copy(days = days)) }, label = { Text(label) })
                    }
                }
                Text("Starts after one interval on an unmetered network with enough battery. Turn off to edit the selection.",
                    style = MaterialTheme.typography.bodySmall, color = Pal.Dim)
            }
            HorizontalDivider()
            Text("Restore on this phone", style = MaterialTheme.typography.titleSmall)
            FrostButton("Import ZIP from files", enabled = idle) { picker.launch(arrayOf("*/*")) }
            if (cloud != null) FrostButton("Browse cloud backups", enabled = idle) { browsing = true }
            if (running != null) {
                Text(running.orEmpty(), color = Pal.Mint)
                FrostButton("Cancel") { DataBackups.active?.cancel() }
            } else if (last.isNotEmpty()) Text(last, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (choosing) BackupPicker(plan, folders = true, dismiss = { choosing = false },
        save = { save(plan.copy(selected = it)) })
    if (browsing) BackupPicker(plan, folders = false, dismiss = { browsing = false }, pick = { source = it })
    if (editingRetention) RetentionDialog(plan, idle && (plan.cloud.isEmpty() || cloud != null),
        dismiss = { editingRetention = false }, save = { days, keep ->
            save(plan.copy(retentionDays = days, keepNewest = keep))
        })
    source?.let { file ->
        AlertDialog(
            onDismissRequest = { source = null }, containerColor = Pal.Sheet,
            title = { Text("Restore Android/data?") },
            text = {
                Text((if (DataBackups.isBackup(file)) "$file\n\n" else "") +
                    "Only import your own trusted Sorted ZIP. Install and open the apps once, then close them. Sorted checks the ZIP " +
                    "and adds missing files. Existing files and missing protected app folders are skipped. Cancelling keeps completed files.",
                    Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = { TextButton(enabled = idle, onClick = { source = null; DataBackups.run(file) }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { source = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RetentionDialog(plan: DataPlan, enabled: Boolean, dismiss: () -> Unit, save: (Int, Int) -> Unit) {
    var input by remember { mutableStateOf(plan.retentionDays.takeIf { it in BackupRetention.range }?.toString() ?: "30") }
    var minimum by remember { mutableStateOf(plan.keepNewest.toString()) }
    val cloud = plan.cloud.isNotEmpty()
    val keep = if (cloud) minimum.toIntOrNull() ?: 0 else 1
    val days = input.toIntOrNull() ?: 0
    val valid = days in BackupRetention.range
    AlertDialog(
        onDismissRequest = dismiss, containerColor = Pal.Sheet,
        title = { Text("Auto-delete old backups") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (cloud)
                    "After a verified manual or scheduled upload, delete old ZIPs from this installation only. ZIPs from earlier versions without a tag and from other devices stay."
                else
                    "After each successful export, delete older Android/data ZIPs that Sorted saved in Downloads.")
                OutlinedTextField(input, { input = it }, modifier = Modifier.stickField(), singleLine = true, isError = !valid,
                    label = { Text("Days to keep (1–3650)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                if (cloud) {
                    OutlinedTextField(minimum, { minimum = it }, modifier = Modifier.stickField(), singleLine = true, isError = keep < 1,
                        label = { Text("Keep at least (1 or more)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("Keep this many of the newest ZIPs even past the day limit, including the new upload.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Text("Age is measured from the last change. The new ZIP stays. Changing destinations turns auto-delete off.",
                    style = MaterialTheme.typography.bodySmall)
                if (plan.retentionDays > 0) {
                    TextButton(enabled = enabled, onClick = { save(0, 1); dismiss() }) { Text("Turn off auto-delete") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && valid && keep >= 1, onClick = { save(days, keep); dismiss() }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
private fun BackupPicker(
    plan: DataPlan,
    folders: Boolean,
    dismiss: () -> Unit,
    save: (Set<String>) -> Unit = {},
    pick: (String) -> Unit = {},
) {
    var entries by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var message by remember { mutableStateOf("Loading…") }
    var selected by remember { mutableStateOf(plan.selected) }
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(plan, folders) {
        try {
            entries = withContext(Dispatchers.IO) {
                if (folders) DataBackups.tree().list("").sortedBy { it.name.lowercase() }
                else {
                    DataBackups.requireCloud(plan)
                    App.connections.list(plan.folder()).filter { !it.isDir && DataBackups.isBackup(it.name) }
                        .sortedByDescending { it.name }
                }
            }
            if (folders) selected = selected.intersect(entries.map { it.name }.toSet())
            message = if (entries.isEmpty()) "No items found." else ""
        } catch (_: Exception) {
            message = if (folders) "Check Storage & Deep Access, then try again."
                else "Cannot open Sorted Backups. Check the folder and cloud sign-in."
        }
    }
    AlertDialog(
        onDismissRequest = dismiss, containerColor = Pal.Sheet,
        title = { Text(if (folders) "Android/data" else "Sorted Backups") },
        text = {
            Column {
                if (folders) {
                    Text("Only accessible items appear. Connect the built-in helper or Shizuku for other apps.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (message.isNotEmpty()) Text(message)
                if (entries.isNotEmpty()) {
                    OutlinedTextField(filter, { filter = it }, modifier = Modifier.stickField(), singleLine = true, label = { Text("Search") })
                    val visible = entries.filter { it.name.contains(filter, ignoreCase = true) }
                    if (folders) Row {
                        TextButton(onClick = { selected = selected + visible.map { it.name } }) {
                            Text(if (filter.isEmpty()) "Select all" else "Select shown")
                        }
                        TextButton(onClick = { selected = emptySet() }) { Text("Clear all") }
                    }
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(visible) { entry ->
                            val checked = entry.name in selected
                            Row(Modifier.fillMaxWidth().clickable {
                                if (folders) selected = if (checked) selected - entry.name else selected + entry.name
                                else { dismiss(); pick(entry.name) }
                            }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (folders) Checkbox(checked, null, Modifier.padding(end = 8.dp))
                                Text(entry.name + if (entry.isDir) "" else " · ${FilePaths.humanSize(entry.size)}",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (folders) TextButton(enabled = entries.isNotEmpty(), onClick = { save(selected); dismiss() }) {
                Text("Use ${selected.size} items")
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}
