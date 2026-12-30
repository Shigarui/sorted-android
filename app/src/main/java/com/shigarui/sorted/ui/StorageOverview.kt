package com.shigarui.sorted.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.App
import com.shigarui.sorted.data.BookmarkEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.CategoryFiles
import com.shigarui.sorted.storage.DriveSpace
import com.shigarui.sorted.storage.ExternalVolume
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FilePaths.humanSize
import com.shigarui.sorted.storage.FileUsage
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.StorageQuota
import com.shigarui.sorted.storage.StorageUsage
import com.shigarui.sorted.storage.StorageVolumes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun StorageOverview(
    volumes: List<ExternalVolume>,
    connections: List<RemoteConnection>,
    bookmarks: List<BookmarkEntity>,
    onDismiss: () -> Unit,
    onTrash: () -> Unit,
    onShowInFolder: (FileEntry) -> Unit,
) {
    var refresh by remember { mutableIntStateOf(0) }
    var category by remember { mutableStateOf<CategoryRequest?>(null) }
    var pruned by remember { mutableStateOf(false) }
    val folders = bookmarks.filter { it.storage == StorageType.SAF }.distinctBy { it.path }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.safeDrawingPadding().padding(12.dp).widthIn(max = 560.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp), color = Pal.Sheet, contentColor = Pal.Text,
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Storage overview", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh storage") }
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Close") }
                }
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    key(volumes, refresh) { MountedStorage(volumes, onTrash, onPruned = { pruned = true }) { category = it } }
                    if (App.prefs.nasConfigured || connections.isNotEmpty() || folders.isNotEmpty()) {
                        SectionTitle("Connections & picked folders")
                        Hint("Scan a location to check its quota and count visible files. These locations may overlap, so they’re separate from device totals. Network scans can take time and use data.")
                        if (App.prefs.nasConfigured) {
                            LocationCard("NAS (WebDAV)", StorageType.NAS_WEBDAV, "/") { category = it }
                        }
                        connections.forEach { connection ->
                            key(connection.id) {
                                LocationCard("${connection.name} · ${connection.protocol.label}", StorageType.REMOTE, "/${connection.id}") { category = it }
                            }
                        }
                        folders.forEach { folder ->
                            key(folder.path) { LocationCard(folder.label, StorageType.SAF, folder.path) { category = it } }
                        }
                    }
                }
            }
        }
        category?.let { request ->
            CategoryFilesDialog(request, onShowInFolder) {
                category = null
                if (pruned) refresh++ // space, trash and every drive's totals have changed
                pruned = false
            }
        }
    }
}

@Composable
private fun MountedStorage(volumes: List<ExternalVolume>, onTrash: () -> Unit, onPruned: () -> Unit, onOpen: (CategoryRequest) -> Unit) {
    fun open(place: String, paths: List<String>, kind: FileKind) = onOpen(
        CategoryRequest(kind, place, { CategoryFiles.local(paths.map { File(it).toPath() }, kind) }) { _, _ -> onPruned() },
    )
    val drives = remember { listOf(ExternalVolume(LocalStorage.defaultRoot(), "Phone storage", false)) + volumes }
    val spaces = remember { mutableStateMapOf<String, DriveSpace?>() }
    val results = remember { mutableStateMapOf<String, FileUsage?>() }
    LaunchedEffect(Unit) {
        for (drive in drives) launch {
            val path = drive.path
            spaces[path] = readOrNull { StorageVolumes.spaceOf(path) }
            results[path] = readOrNull { StorageUsage.local(File(path).toPath()) }
        }
    }

    val available = spaces.values.filterNotNull()
    val measured = results.values.filterNotNull()
    val single = drives.size == 1
    val everywhere = if (single) "Phone storage" else "Phone + ${volumes.size} connected drive" + if (volumes.size == 1) "" else "s"
    GlassCard {
        SectionTitle(everywhere)
        if (spaces.size == drives.size) {
            val quota = StorageQuota.mounted(available)
            if (available.size < drives.size) Hint("Capacity available for ${available.size} of ${drives.size} locations.")
            Capacity(quota)
            if (results.size == drives.size) {
                if (measured.isNotEmpty()) {
                    val all = FileUsage.combine(measured)
                    val used = quota?.used?.takeIf { available.size == drives.size }
                    Breakdown(all, used, onTrash) { open(everywhere, drives.map { it.path }, it) }
                }
                if (measured.size < drives.size) Hint("Some folders could not be read. Check All files access.")
            }
        }
        if (results.size < drives.size) Scanning("Scanning files · ${results.size} of ${drives.size} complete")
        TextButton(onClick = onTrash) { Text("Open Sorted’s trash") }
    }
    if (!single) for (drive in drives) {
        var expanded by remember(drive.path) { mutableStateOf(false) }
        GlassCard {
            SectionTitle(drive.label + if (drive.readOnly) " (read-only)" else "")
            val quota = spaces[drive.path]?.let { StorageQuota.mounted(listOf(it)) }
            if (drive.path in spaces) Capacity(quota)
            val usage = results[drive.path]
            when {
                drive.path !in results -> Scanning("Scanning files…")
                usage == null -> Hint("Couldn’t read this storage.")
                else -> {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Hide categories" else "Show categories")
                    }
                    if (expanded) Breakdown(usage, quota?.used, onTrash) { open(drive.label, listOf(drive.path), it) }
                }
            }
        }
    }
}

@Composable
private fun LocationCard(label: String, type: StorageType, path: String, onOpen: (CategoryRequest) -> Unit) {
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    var quota by remember { mutableStateOf<StorageQuota?>(null) }
    var usage by remember { mutableStateOf<FileUsage?>(null) }
    var files by remember { mutableStateOf<Map<FileKind, CategoryFiles>>(emptyMap()) }
    suspend fun space() = readOrNull {
        when (type) {
            StorageType.NAS_WEBDAV -> App.connections.nasQuota(App.nas)
            StorageType.REMOTE -> App.connections.quota(path)
            else -> null
        }
    }
    LaunchedEffect(scanning) {
        if (!scanning) return@LaunchedEffect
        checked = false
        usage = null
        files = emptyMap()
        quota = space()
        checked = true
        val found = HashMap<FileKind, CategoryFiles.Collector>()
        usage = readOrNull {
            StorageUsage.folder(path, { f, kind ->
                found.getOrPut(kind) { CategoryFiles.Collector(CategoryFiles.REMOTE_LIMIT) }.add(f.size) { f }
            }) { App.storage.list(type, it) }
        }
        files = found.mapValues { it.value.result(usage?.partial == true) }
        scanning = false
    }
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { scanning = !scanning }) { Text(if (scanning) "Stop" else "Scan") }
        }
        if (checked) Capacity(quota)
        if (scanning) Scanning(if (checked) "Counting visible files…" else "Checking space…")
        usage?.let {
            Breakdown(it, null) { kind ->
                files[kind]?.let { list ->
                    onOpen(CategoryRequest(kind, label, { list }) { gone, bytes ->
                        files[kind]?.let { files = files + (kind to it.without(gone)) }
                        usage = usage?.without(kind, bytes)
                        scope.launch { quota = space() }
                    })
                }
            }
            if (quota?.trash == null) Hint("Trash size unavailable for this location.")
        }
        if (checked && !scanning && usage == null) Hint("Scan stopped or location unavailable.")
    }
}

private suspend fun <T> readOrNull(read: suspend () -> T): T? = try {
    withContext(Dispatchers.IO) { read() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

@Composable
private fun Capacity(quota: StorageQuota?) {
    if (quota == null) {
        Hint("Capacity unavailable")
        return
    }
    val total = quota.total
    Text("${humanSize(quota.used)} used" + (total?.let { " of ${humanSize(it)}" } ?: " · capacity unavailable"),
        style = MaterialTheme.typography.titleMedium, color = Pal.BlueLight)
    if (total != null && total > 0) {
        GradientProgress(quota.used.toFloat() / total, Modifier.padding(vertical = 6.dp))
        Hint("${humanSize((total - quota.used).coerceAtLeast(0L))} free")
    }
    quota.trash?.let { SizeRow("Account trash", it, Pal.RustLight) }
}

@Composable
private fun Breakdown(usage: FileUsage, localUsed: Long?, onTrash: (() -> Unit)? = null, onKind: (FileKind) -> Unit) {
    SizeRow("Visible files", usage.bytes, Pal.Mint)
    if (usage.categories.isNotEmpty()) Hint("Tap a type to see its files and delete what you don’t need.")
    usage.categories.entries.sortedByDescending { it.value }.forEach { (kind, size) ->
        SizeRow(kind.label, size, icon = kind) { onKind(kind) }
    }
    if (localUsed != null || usage.trash > 0) SizeRow("Trash", usage.trash, Pal.RustLight, onClick = onTrash)
    if (localUsed != null && localUsed > usage.bytes) SizeRow("System & unscanned", localUsed - usage.bytes, Pal.Silver)
    if (usage.partial) Hint("Partial scan. Some folders were inaccessible or exceeded the scan limits.")
    if (localUsed != null && usage.bytes > localUsed) Hint("File sizes can exceed space used on disk.")
}

@Composable
private fun SizeRow(label: String, size: Long, tint: Color = Pal.Text, icon: FileKind? = null, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().then(
            if (onClick == null) Modifier.padding(vertical = 3.dp)
            else Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp),
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(fileKindIcon(icon), null, Modifier.padding(end = 10.dp).size(20.dp), tint = fileKindColor(icon))
        Text(label, Modifier.weight(1f), color = tint)
        Text(humanSize(size), color = tint)
        if (onClick != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Pal.Silver)
    }
}

@Composable
private fun Scanning(message: String) {
    Hint(message)
    GradientProgress(0f, indeterminate = true)
}

@Composable
private fun Hint(message: String) {
    Text(message, style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
}
