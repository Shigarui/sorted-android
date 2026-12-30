package com.shigarui.sorted.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.CategoryFiles
import com.shigarui.sorted.storage.DriveTrashWarning
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.FilePaths.humanSize
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.RemotePaths
import com.shigarui.sorted.storage.Trash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** One tapped category in Storage overview. [onRemoved] gets the paths that were deleted and their total size. */
internal class CategoryRequest(
    val kind: FileKind,
    val place: String,
    val load: suspend () -> CategoryFiles,
    val onRemoved: (Set<String>, Long) -> Unit,
)

private fun files(n: Int) = if (n == 1) "1 file" else "%,d files".format(n)

/** What the confirmation says before anything is deleted. [trash] holds the phone and drive files that can go to Sorted's trash. */
private class Prune(val files: List<FileEntry>, val trash: Set<String>, val serviceTrash: String?, val low: DriveTrashWarning?) {
    val bytes = files.sumOf { it.size }
    val forGood = if (serviceTrash != null) 0 else files.size - trash.size
}

private suspend fun prune(files: List<FileEntry>) = withContext(Dispatchers.IO) {
    val trash = files.filter { it.storage == StorageType.LOCAL && App.storage.canTrash(it.path) }.mapTo(HashSet()) { it.path }
    val service = files.first().takeIf { it.storage == StorageType.REMOTE }
        ?.let { App.connections.get(RemotePaths.split(it.path).first)?.protocol?.trashName }
    Prune(files, trash, service, if (trash.isEmpty()) null else App.storage.lowSpaceDriveWarning(trash))
}

/** Every file of one type, to sort, look at and delete. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategoryFilesDialog(request: CategoryRequest, onShowInFolder: (FileEntry) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<CategoryFiles?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var order by remember { mutableStateOf(CategoryFiles.Order.LARGEST) }
    var ticked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var asking by remember { mutableStateOf<Prune?>(null) }
    var message by remember { mutableStateOf("") }
    var kept by remember { mutableStateOf<List<String>>(emptyList()) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var stopping by remember { mutableStateOf(false) }
    val busy = progress != null
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()

    LaunchedEffect(Unit) {
        try {
            found = withContext(Dispatchers.IO) { request.load() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e("Storage", "Couldn't list ${request.kind.label}", e)
            error = "Couldn’t read this storage."
        }
    }

    fun delete(plan: Prune, permanent: Boolean) {
        if (busy) return
        stopping = false
        message = ""
        kept = emptyList()
        progress = 0 to plan.files.size
        scope.launch {
            val gone = HashSet<String>()
            val failed = ArrayList<String>()
            var bytes = 0L
            var trashed = 0
            try {
                for ((i, f) in plan.files.withIndex()) {
                    if (stopping) break
                    try {
                        withContext(Dispatchers.IO) {
                            if (f.storage == StorageType.LOCAL) CategoryFiles.changed(f)?.let { throw IOException(it) }
                            val toTrash = !permanent && f.path in plan.trash
                            // Never fall back to deleting for good when the trash was promised.
                            if (toTrash && !App.storage.canTrash(f.path)) throw IOException("its trash isn’t available any more")
                            if (App.storage.delete(f, permanent = !toTrash) != null) trashed++
                            gone += f.path
                            bytes += f.size
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed += "${f.name}: ${e.message ?: "couldn’t be deleted"}"
                    }
                    progress = i + 1 to plan.files.size
                }
            } finally {
                AppLog.i("Storage", "Pruned ${gone.size} of ${plan.files.size} ${request.kind.label} file(s), ${failed.size} failed")
                found = found?.without(gone)
                ticked = ticked - gone
                kept = failed
                val rest = gone.size - trashed
                message = listOfNotNull(
                    if (trashed > 0) "Moved ${files(trashed)} to the trash. The space is freed when the trash is emptied." else null,
                    if (rest > 0) plan.serviceTrash?.let { "Moved ${files(rest)} to $it." } ?: "Deleted ${files(rest)} for good." else null,
                    if (failed.isNotEmpty()) "${files(failed.size)} stayed:" else null,
                ).joinToString(" ").ifEmpty { "Nothing was deleted." }
                progress = null
                if (gone.isNotEmpty()) {
                    plan.files.filter { it.path in gone }.distinctBy { it.parentPath }.forEach { App.folderIndex.invalidate(it.storage, it.parentPath) }
                    App.leftPane.refresh()
                    App.rightPane.refresh()
                    request.onRemoved(gone, bytes)
                }
                list.requestScrollToItem(0)
            }
        }
    }

    fun close() { if (busy) stopping = true else onDismiss() }

    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FullScreenDialogWindow()
        val view = LocalView.current
        DisposableEffect(busy) {
            view.keepScreenOn = busy
            onDispose { view.keepScreenOn = false }
        }
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp).clip(RoundedCornerShape(16.dp)).background(Pal.Sheet)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            val now = found
            val shown = remember(now, order) { now?.files?.sortedWith(order.comparator).orEmpty() }
            val keys = remember(shown) { CursorMath.stableKeys(shown.map { it.path }) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(fileKindIcon(request.kind), null, tint = fileKindColor(request.kind))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(request.kind.label, style = MaterialTheme.typography.titleLarge, color = Pal.Text)
                    Text(request.place, style = MaterialTheme.typography.labelSmall, color = Pal.Silver, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = ::close, modifier = Modifier.focusRequester(focus)) {
                    Text(if (!busy) "Close" else if (stopping) "Stopping…" else "Stop")
                }
            }
            progress?.let { (done, total) ->
                Text("Deleting… $done of $total", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
                GradientProgress(done.toFloat() / total.coerceAtLeast(1), Modifier.padding(vertical = 6.dp))
            }
            LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item(key = " top") {
                    if (message.isNotEmpty()) {
                        Text(message, color = Pal.Gold)
                        kept.take(20).forEach { Note(it) }
                        if (kept.size > 20) Note("…and ${kept.size - 20} more")
                    }
                    when {
                        error != null -> Text(error.orEmpty(), color = Pal.Text)
                        now == null -> {
                            Note("Finding files…")
                            GradientProgress(0f, Modifier.padding(vertical = 6.dp), indeterminate = true)
                        }
                        now.count == 0 -> Text("No files of this type left.", color = Pal.Text)
                        else -> {
                            Text("${files(now.count)} · ${humanSize(now.bytes)}", color = Pal.Text)
                            if (now.capped) Note("Only the ${files(now.files.size)} that were largest are listed. Sorting and Select all cover just these.")
                            if (now.partial) Note("Some folders couldn’t be read, so files may be missing.")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                CategoryFiles.Order.entries.forEach { o ->
                                    FilterChip(order == o, { order = o; list.requestScrollToItem(0) }, label = { Text(o.label) })
                                }
                            }
                            if (request.kind == FileKind.OTHER || request.kind == FileKind.CODE) {
                                Note("Apps and games may need some of these files. Check the folder before deleting.")
                            }
                        }
                    }
                }
                itemsIndexed(shown, key = { i, _ -> keys[i] }) { _, f ->
                    FileRow(f, f.path in ticked, !busy, { ticked = if (it) ticked + f.path else ticked - f.path }, {
                        scope.launch { openFile(ctx, f) }
                    }, if (f.storage == StorageType.SAF) null else ({ onShowInFolder(f) }))
                }
            }
            if (shown.isNotEmpty()) {
                val chosen = remember(shown, ticked) { shown.filter { it.path in ticked } }
                FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Labels change instead of buttons coming and going, which would drop the controller cursor.
                    FrostButton(if (chosen.size == shown.size) "Untick all" else "Select all") {
                        if (!busy) ticked = if (chosen.size == shown.size) emptySet() else shown.mapTo(HashSet()) { it.path }
                    }
                    FrostButton(if (chosen.isEmpty()) "Delete…" else "Delete ${chosen.size} · ${humanSize(chosen.sumOf { it.size })}…") {
                        when {
                            busy -> Unit
                            chosen.isEmpty() -> toast(ctx, "Tick the files you want to delete first.")
                            else -> scope.launch { asking = prune(chosen) }
                        }
                    }
                }
            }
        }
        FocusOnOpen(focus)
        asking?.let { plan -> PruneDialog(plan, { asking = null }) { permanent -> asking = null; delete(plan, permanent) } }
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Pal.Silver)

@Composable
private fun FileRow(f: FileEntry, on: Boolean, enabled: Boolean, onTick: (Boolean) -> Unit, onOpen: () -> Unit, onFolder: (() -> Unit)?) {
    val dates = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (on) Pal.Rust.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.04f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = onTick).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(on, null, Modifier.padding(horizontal = 10.dp))
            FilePreview(f.path, f.kind, onDevice = f.storage == StorageType.LOCAL)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(f.name, color = Pal.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    humanSize(f.size) + if (f.modifiedMs > 0) " · ${dates.format(Date(f.modifiedMs))}" else "",
                    style = MaterialTheme.typography.labelSmall, color = Pal.Silver,
                )
                Text(folderText(f), style = MaterialTheme.typography.labelSmall, color = Pal.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            IconButton(onClick = { menu = true }, enabled = enabled) { Icon(Icons.Filled.MoreVert, "More for ${f.name}", tint = Pal.Silver) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Open") }, { menu = false; onOpen() })
                if (onFolder != null) DropdownMenuItem({ Text("Show in folder") }, { menu = false; onFolder() })
            }
        }
    }
}

private fun folderText(f: FileEntry): String = when (f.storage) {
    StorageType.LOCAL -> shortPath(f.parentPath)
    StorageType.NAS_WEBDAV -> f.parentPath
    StorageType.REMOTE -> FilePaths.parent(RemotePaths.split(f.path).second)
    StorageType.SAF -> FilePaths.nestingKey(f.path).substringAfter('/').substringBeforeLast('/', "")
}

private suspend fun openFile(ctx: Context, f: FileEntry) {
    try {
        val direct = f.storage == StorageType.LOCAL && !LocalStorage.needsStaging(ctx, f)
        if (f.storage != StorageType.LOCAL) toast(ctx, "Downloading ${f.name}…")
        LocalStorage.openLocalFile(ctx, if (direct) f else f.copy(storage = StorageType.LOCAL, path = App.storage.stageForOpen(f).absolutePath))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        toast(ctx, "Couldn’t open ${f.name}: ${e.message}")
    }
}

@Composable
private fun PruneDialog(plan: Prune, onDismiss: () -> Unit, onDelete: (permanent: Boolean) -> Unit) {
    val cancel = remember { FocusRequester() }
    val total = plan.files.size
    val all = if (total == 1) "It" else "They"
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text("Delete ${files(total)}? (${humanSize(plan.bytes)})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (plan.serviceTrash != null) Text("$all will move to ${plan.serviceTrash}. You can restore from there.")
                if (plan.trash.isNotEmpty()) Text(
                    (if (plan.forGood == 0) all else files(plan.trash.size)) +
                        " will move to Sorted’s trash for ${Trash.KEEP_DAYS} days. The space is freed when the trash is emptied.",
                )
                if (plan.forGood > 0) Text((if (plan.forGood == total) all else files(plan.forGood)) + " will be deleted for good. There’s no trash there, or it’s turned off.", color = Pal.Coral)
                plan.low?.let { Text(it.beforeDeleteMessage(), style = MaterialTheme.typography.bodySmall, color = Pal.RustLight) }
            }
            FocusOnOpen(cancel)
        },
        confirmButton = {
            Row {
                if (plan.low != null) TextButton(onClick = { onDelete(true) }) { Text("Delete for good", color = Pal.Coral) }
                TextButton(onClick = { onDelete(false) }) {
                    Text(
                        if (plan.forGood == 0) "Move to trash" else if (plan.trash.isEmpty()) "Delete for good" else "Delete",
                        color = if (plan.forGood == 0) Color.Unspecified else Pal.Coral,
                    )
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") } },
    )
}
