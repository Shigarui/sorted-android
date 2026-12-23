package com.shigarui.sorted.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.Trash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lists Sorted's trash: restore an item, delete it for good, or empty the trash. */
@Composable
fun TrashDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<Trash.Item>?>(null) }
    var lowWarnings by remember { mutableStateOf<List<com.shigarui.sorted.storage.DriveTrashWarning>>(emptyList()) }
    var nonce by remember { mutableIntStateOf(0) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var forever by remember { mutableStateOf<Trash.Item?>(null) }

    LaunchedEffect(nonce) {
        val loaded = withContext(Dispatchers.IO) {
            val list = App.storage.listTrash()
            list to App.storage.lowSpaceTrashWarnings(list)
        }
        items = loaded.first
        lowWarnings = loaded.second
    }

    var busy by remember { mutableStateOf(false) }
    fun act(block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
            val msg = runCatching { withContext(Dispatchers.IO) { block() } }.getOrElse { "Failed: ${it.message}" }
            toast(ctx, msg)
            nonce++
            App.leftPane.refresh(); App.rightPane.refresh()
            } finally { busy = false }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text("Trash") },
        text = {
            Column {
                Text(
                    "Deleted items from phone storage, SD cards and USB drives stay here for ${Trash.KEEP_DAYS} days, then go for good. " +
                        "Items from a drive live on that drive and show up here while it's plugged in. " +
                        "Google Drive and OneDrive use their own trash. /Android/data, NAS and other connections delete straight away.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Pal.Silver,
                )
                lowWarnings.forEach { warn ->
                    Text(
                        warn.inTrashMessage(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Pal.RustLight,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                val list = items
                when {
                    list == null -> Text("Loading…", modifier = Modifier.padding(top = 12.dp))
                    list.isEmpty() -> Text("The trash is empty.", modifier = Modifier.padding(top = 12.dp))
                    else -> LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(list, key = { it.id }) { item ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val kind = FileKind.ofName(item.name, item.isDir)
                                Icon(fileKindIcon(kind), null, tint = fileKindColor(kind), modifier = Modifier.size(20.dp))
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${FilePaths.formatDate(item.deletedAtMs)} · ${FilePaths.humanSize(item.size)} · ${FilePaths.parent(item.originalPath)}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Pal.Dim,
                                    )
                                }
                                IconButton(onClick = {
                                    act {
                                        val back = App.storage.restoreFromTrash(item)
                                        App.fileIndex.touch(back)
                                        "Restored ${item.name}"
                                    }
                                }) { Icon(Icons.Filled.Restore, "Restore", tint = Pal.Mint) }
                                IconButton(onClick = { forever = item }) {
                                    Icon(Icons.Filled.DeleteForever, "Delete for good", tint = Pal.Coral)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            if (!items.isNullOrEmpty()) TextButton(onClick = { confirmEmpty = true }) { Text("Empty trash", color = Pal.Coral) }
        },
    )

    if (confirmEmpty) {
        ConfirmDialog(
            title = "Empty the trash?",
            body = "This deletes ${items?.size ?: 0} item(s) for good. It can't be undone.",
            onDismiss = { confirmEmpty = false },
            onConfirm = {
                confirmEmpty = false
                act { "Deleted ${App.storage.emptyAllTrash()} item(s) for good" }
            },
        )
    }
    forever?.let { item ->
        ConfirmDialog(
            title = "Delete ${item.name} for good?",
            body = "It can't be restored afterwards.",
            onDismiss = { forever = null },
            onConfirm = {
                forever = null
                act { App.storage.deleteFromTrashForever(item); "Deleted ${item.name} for good" }
            },
        )
    }
}

/** Settings card: search index status and rebuild, trash on/off and open. */
@Composable
fun SearchAndTrashCard() {
    val status by App.fileIndex.status.collectAsState()
    var useTrash by remember { mutableStateOf(App.prefs.useTrash) }
    var driveTrash by remember { mutableStateOf(App.prefs.useDriveTrash) }
    var showTrash by remember { mutableStateOf(false) }

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Search, null, tint = Pal.BlueLight)
            Text("  Search index & Trash", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            when {
                status.building && !status.ready -> "Indexing phone storage…"
                !status.ready -> "Not built yet (needs All files access)."
                else -> "${status.count} files and folders indexed" +
                    (if (status.builtAtMs > 0) ", full scan ${FilePaths.formatDate(status.builtAtMs)}" else "") +
                    (if (status.building) " · rescanning…" else "")
            },
            style = MaterialTheme.typography.bodySmall,
            color = Pal.Silver,
            modifier = Modifier.padding(top = 6.dp),
        )
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrostButton("Rebuild index", enabled = !status.building) { App.fileIndex.rebuildAsync() }
            FrostButton("Open trash") { showTrash = true }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use trash", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Deletes on phone storage (yours and Delete rules) can be restored for ${Trash.KEEP_DAYS} days",
                    style = MaterialTheme.typography.labelSmall,
                    color = Pal.Dim,
                )
            }
            Switch(checked = useTrash, onCheckedChange = { useTrash = it; App.prefs.useTrash = it })
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Trash on SD cards and USB drives", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Keeps deleted items in a hidden .SortedTrash on the same drive (it uses space there until it empties). " +
                        "Off = deletes on a drive are permanent. Needs \"Use trash\" on.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Pal.Dim,
                )
            }
            Switch(checked = driveTrash, onCheckedChange = { driveTrash = it; App.prefs.useDriveTrash = it }, enabled = useTrash)
        }
    }
    if (showTrash) TrashDialog(onDismiss = { showTrash = false })
}
