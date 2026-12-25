package com.shigarui.sorted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.App
import com.shigarui.sorted.data.BookmarkEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal enum class RuleFolderField(val title: String) {
    SOURCE("Source folder"), DESTINATION("Destination folder"), SCAN("Folder to scan")
}

internal data class RuleFolder(val type: StorageType, val path: String, val label: String)

// Document IDs are opaque. Only use actual visited parents for SAF.
internal fun folderTrail(type: StorageType, path: String, roots: List<RuleFolder>): List<RuleFolder> {
    if (path.isBlank()) return emptyList()
    if (type == StorageType.SAF) {
        if (!path.startsWith("content://")) return emptyList()
        return listOf(roots.find { it.type == type && it.path == path }
            ?: RuleFolder(type, path, "Current document folder"))
    }
    val root = roots.filter { it.type == type && (path == it.path || path.startsWith(it.path.trimEnd('/') + "/")) }
        .maxByOrNull { it.path.length } ?: return emptyList()
    val parts = path.removePrefix(root.path).split('/').filter { it.isNotEmpty() }
    if (parts.any { it == ".." || it == "." }) return emptyList()
    return parts.runningFold(root) { parent, part -> RuleFolder(type, FilePaths.join(parent.path, part), part) }
}

@Composable
internal fun RuleFolderPicker(
    field: RuleFolderField,
    type: StorageType,
    path: String,
    bookmarks: List<BookmarkEntity>,
    localOnly: Boolean,
    onDismiss: () -> Unit,
    onPick: (RuleFolder) -> Unit,
) {
    val drives by StorageVolumes.volumes.collectAsState()
    val connections by App.connections.connections.collectAsState()
    val roots = buildList {
        add(RuleFolder(StorageType.LOCAL, LocalStorage.defaultRoot(), "Phone storage"))
        drives.filterNot { field != RuleFolderField.SOURCE && it.readOnly }.forEach {
            add(RuleFolder(StorageType.LOCAL, it.path, it.label))
        }
        if (!localOnly) {
            if (App.prefs.nasConfigured) add(RuleFolder(StorageType.NAS_WEBDAV, "/", "NAS (WebDAV)"))
            connections.forEach { add(RuleFolder(StorageType.REMOTE, "/" + it.id, it.name + " · " + it.protocol.label)) }
        }
    }
    val locations = roots + bookmarks.filter { !localOnly || it.storage == StorageType.LOCAL }
        .map { RuleFolder(it.storage, it.path, it.label + " · " + it.storage.label) }
    var trail by remember { mutableStateOf(
        if (type == StorageType.SAF && localOnly) emptyList() else folderTrail(type, path, roots)
    ) }
    val current = trail.lastOrNull()
    fun up() { if (current == null) onDismiss() else trail = trail.dropLast(1) }

    Dialog(onDismissRequest = ::up, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FullScreenDialogWindow()
        Surface(Modifier.safeDrawingPadding().widthIn(max = 680.dp).fillMaxWidth(.94f).fillMaxHeight(.92f),
            shape = MaterialTheme.shapes.large, color = Pal.Sheet) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(field.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (current != null) {
                        TextButton(onClick = { trail = emptyList() }) { Text("Locations") }
                        TextButton(onClick = ::up) { Text("Up") }
                    }
                }
                Text(if (current == null) "Choose a location" else trail.joinToString("  /  ") { it.label },
                    color = Pal.Mint, maxLines = 2, overflow = TextOverflow.Ellipsis)
                key(current) {
                    var attempt by remember { mutableIntStateOf(0) }
                    var folders by remember { mutableStateOf<List<RuleFolder>?>(null) }
                    var failed by remember { mutableStateOf(false) }
                    LaunchedEffect(attempt) {
                        if (current == null) return@LaunchedEffect
                        try {
                            folders = withContext(Dispatchers.IO) {
                                if (current.type == StorageType.LOCAL && !ShizukuBridge.isProtectedAndroidDir(current.path)) {
                                    val children = File(current.path).listFiles() ?: error("Cannot open folder")
                                    children.filter { it.isDirectory }.map { RuleFolder(current.type, it.absolutePath, it.name) }
                                } else {
                                    App.storage.list(current.type, current.path).filter { it.isDir }
                                        .map { RuleFolder(current.type, it.path, it.name) }
                                }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        }
                    }
                    val rows = if (current == null) locations else folders
                    var initialFocusSet by remember { mutableStateOf(false) }
                    var focused by remember { mutableIntStateOf(-1) }
                    val use = remember { FocusRequester() }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        when {
                            failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Couldn’t open this folder. Check access or connection.", color = Pal.Coral)
                                TextButton(onClick = { failed = false; attempt++ }) { Text("Retry") }
                            }
                            rows == null -> CircularProgressIndicator()
                            rows.isEmpty() -> Text("No subfolders")
                            else -> LazyColumn(Modifier.fillMaxSize()) {
                                itemsIndexed(rows) { index, folder ->
                                    val focus = remember { FocusRequester() }
                                    if (index == 0 && !initialFocusSet) LaunchedEffect(Unit) {
                                        runCatching { focus.requestFocus() }
                                        initialFocusSet = true
                                    }
                                    Row(Modifier.fillMaxWidth()
                                        .focusRequester(focus)
                                        .focusProperties { if (index == 0 && current != null) up = use }
                                        .onFocusChanged {
                                            if (it.isFocused) focused = index
                                            else if (focused == index) focused = -1
                                        }
                                        .background(if (focused == index) Pal.Mint.copy(alpha = .22f) else Pal.Sheet)
                                        .clickable { trail = trail + folder }
                                        .heightIn(min = 48.dp).padding(horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Folder, null, tint = Pal.RustLight)
                                        Spacer(Modifier.width(12.dp))
                                        Text(folder.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismiss) { Text("Cancel") }
                        if (current != null) Button(
                            onClick = { onPick(current) }, enabled = folders != null,
                            modifier = Modifier.focusRequester(use),
                        ) { Text("Use this folder") }
                    }
                    if (rows != null && rows.isEmpty()) LaunchedEffect(Unit) {
                        runCatching { use.requestFocus() }
                    }
                }
            }
        }
    }
}
