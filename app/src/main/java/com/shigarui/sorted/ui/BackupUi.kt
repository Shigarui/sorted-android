package com.shigarui.sorted.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.BackupData
import com.shigarui.sorted.data.BackupException
import com.shigarui.sorted.data.BackupManager
import com.shigarui.sorted.data.BackupScheduler
import com.shigarui.sorted.data.SettingsBackup
import com.shigarui.sorted.storage.FilePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val INTERVALS = listOf(1 to "Daily", 3 to "Every 3 days", 7 to "Weekly", 14 to "Every 2 weeks", 30 to "Monthly")
private val KEEP_CHOICES = listOf(5 to "Keep 5", 10 to "Keep 10", 30 to "Keep 30", 0 to "Keep all")

/** Settings card: export / import all settings, and the automatic date-stamped backup. */
@Composable
fun BackupCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = App.prefs

    var enabled by remember { mutableStateOf(prefs.backupEnabled && prefs.backupTreeUri.isNotBlank()) }
    var folderLabel by remember { mutableStateOf(prefs.backupTreeLabel) }
    var interval by remember { mutableStateOf(prefs.backupIntervalDays) }
    var keep by remember { mutableStateOf(prefs.backupKeep) }
    var lastSummary by remember { mutableStateOf(prefs.lastBackupSummary) }
    var lastMs by remember { mutableStateOf(prefs.lastBackupMs) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<BackupData?>(null) }

    fun refreshLast() {
        lastSummary = prefs.lastBackupSummary
        lastMs = prefs.lastBackupMs
    }

    fun runBackup() {
        scope.launch {
            busy = true
            BackupManager.runNow(ctx, prefs)
            busy = false
            refreshLast()
            toast(ctx, prefs.lastBackupSummary)
        }
    }

    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            try {
                val text = BackupManager.render()
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: error("Couldn't open the file for writing")
                }
                toast(ctx, "Settings exported (no passwords included)")
            } catch (e: Exception) {
                AppLog.e("Backup", "Export failed", e)
                toast(ctx, "Export failed: ${e.message ?: e.javaClass.simpleName}")
            }
            busy = false
        }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        while (true) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            out.write(chunk, 0, n)
                            if (out.size() > BackupManager.MAX_IMPORT_BYTES) throw BackupException("That file is too big to be a Sorted backup.")
                        }
                        out.toString(Charsets.UTF_8.name())
                    } ?: throw BackupException("Couldn't read that file.")
                }
                pending = SettingsBackup.parse(text)
            } catch (e: BackupException) {
                toast(ctx, e.message ?: "Not a Sorted backup")
            } catch (e: Exception) {
                AppLog.e("Backup", "Import read failed", e)
                toast(ctx, "Couldn't read that file: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val label = DocumentFile.fromTreeUri(ctx, uri)?.name ?: uri.lastPathSegment ?: "Backup folder"
        prefs.backupTreeUri = uri.toString()
        prefs.backupTreeLabel = label
        prefs.backupEnabled = true
        folderLabel = label
        enabled = true
        BackupScheduler.sync(ctx, prefs)
        runBackup()
    }

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Backup, null, tint = Pal.Mint)
            Text("  Backup & Transfer", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            "Save your rules, folder toggles, bookmarks, connections, colors and settings to one file, to move to a new " +
                "phone or keep before an update. Passwords, keys and sign-ins are never included: enter them again after importing.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 6.dp),
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrostButton("Export settings", icon = Icons.Filled.Save, enabled = !busy) {
                exportPicker.launch(SettingsBackup.manualFileName(System.currentTimeMillis()))
            }
            FrostButton("Import settings", icon = Icons.Filled.Restore, enabled = !busy) {
                importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*"))
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Automatic backup", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Writes a date-stamped file (sorted-backup-YYYYMMDD-HHMMSS.json) to a folder you choose, on the schedule below.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = { on ->
                    if (on && prefs.backupTreeUri.isBlank()) {
                        folderPicker.launch(null)
                    } else {
                        enabled = on
                        prefs.backupEnabled = on
                        BackupScheduler.sync(ctx, prefs)
                        if (on) runBackup()
                    }
                },
            )
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrostButton(
                if (folderLabel.isBlank()) "Choose backup folder" else "Folder: $folderLabel",
                icon = Icons.Filled.FolderOpen,
            ) { folderPicker.launch(null) }
        }
        if (enabled) {
            Text("How often", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((days, label) in INTERVALS) {
                    FilterChip(
                        selected = interval == days,
                        onClick = { interval = days; prefs.backupIntervalDays = days; BackupScheduler.sync(ctx, prefs) },
                        label = { Text(label) },
                    )
                }
            }
            Text("How many to keep (older ones are deleted)", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((count, label) in KEEP_CHOICES) {
                    FilterChip(
                        selected = keep == count,
                        onClick = { keep = count; prefs.backupKeep = count },
                        label = { Text(label) },
                    )
                }
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentButton(if (busy) "Backing up…" else "Back up now", enabled = !busy) { runBackup() }
            }
            Text(
                lastSummary + if (lastMs > 0) " · ${FilePaths.formatDate(lastMs)}" else "",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(
                "Only files named sorted-backup-….json in that folder are ever deleted. Android may run the schedule a little late to save battery.",
                style = MaterialTheme.typography.labelSmall,
                color = Pal.Dim,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }

    pending?.let { data ->
        AlertDialog(
            onDismissRequest = { pending = null },
            containerColor = Pal.Sheet,
            title = { Text("Import this backup?") },
            text = {
                Text(
                    BackupManager.describe(data) +
                        "\n\nRules and folder toggles with the same ID are replaced; nothing else is deleted. " +
                        "Sorted will reopen to show the new settings.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    scope.launch {
                        busy = true
                        try {
                            val summary = BackupManager.restore(data)
                            android.widget.Toast.makeText(ctx, summary, android.widget.Toast.LENGTH_LONG).show()
                            (ctx as? Activity)?.recreate()
                        } catch (e: Exception) {
                            AppLog.e("Backup", "Import failed", e)
                            toast(ctx, "Import failed: ${e.message ?: e.javaClass.simpleName}")
                        }
                        busy = false
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}
