package com.shigarui.sorted.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.DriveTrashWarning
import com.shigarui.sorted.storage.DuplicateTicks
import com.shigarui.sorted.storage.Duplicates
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.FilePaths.humanSize
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.ShizukuBridge
import com.shigarui.sorted.storage.StorageVolumes
import com.shigarui.sorted.storage.Trash
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** The last scan and what is ticked. Lives outside the screen, so closing it does not lose a long scan. */
internal object DuplicateFinder {
    enum class Phase { IDLE, SCANNING, REMOVING }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    var phase by mutableStateOf(Phase.IDLE)
        private set
    var progress by mutableStateOf(Duplicates.Progress(""))
        private set
    var places by mutableStateOf<Set<String>>(emptySet())
    var report by mutableStateOf<Duplicates.Report?>(null)
        private set
    var ticked by mutableStateOf<Set<String>>(emptySet())
    var message by mutableStateOf("")
        private set
    /** Copies that were not removed, each with the reason. */
    var kept by mutableStateOf<List<String>>(emptyList())
        private set

    private fun run(next: Phase, work: suspend () -> Unit) {
        if (phase != Phase.IDLE) return
        phase = next
        message = ""
        kept = emptyList()
        progress = Duplicates.Progress(if (next == Phase.SCANNING) "Looking through folders" else "Comparing")
        job = scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                message = if (next == Phase.SCANNING) "Scan stopped. Nothing was changed." else message
            } catch (e: Exception) {
                AppLog.e("Duplicates", "Failed", e)
                message = "Couldn't finish: ${e.message ?: "unknown error"}"
            } finally {
                phase = Phase.IDLE
            }
        }
    }

    fun stop() { job?.cancel() }

    fun scan() = run(Phase.SCANNING) {
        report = null
        ticked = emptySet()
        // Android/data and Android/obb belong to apps, on phone storage and on every drive.
        val tops = listOf(LocalStorage.defaultRoot()) + StorageVolumes.volumes.value.map { it.path }
        val skip = tops.flatMap { listOf("$it/Android/data", "$it/Android/obb") }
        val chosen = places
        var shown = 0L
        val found = withContext(Dispatchers.IO) {
            Duplicates.scan(chosen, skip) { p ->
                val now = System.nanoTime()
                if (now - shown > 100_000_000L) { shown = now; progress = p }
            }
        }
        report = found
        AppLog.i("Duplicates", "Checked ${found.files} files, ${found.groups.size} set(s) of copies")
    }

    /** [trash] lists the copies the person was told would go to the trash. The rest are deleted for good. */
    fun remove(trash: Set<String>, permanent: Boolean) = run(Phase.REMOVING) {
        val groups = report?.groups.orEmpty()
        val chosen = ticked
        val total = groups.sumOf { g -> g.size * g.copies.count { it.path in chosen } }
        val gone = HashSet<String>()
        val failed = ArrayList<String>()
        var trashed = 0
        var done = 0L
        try {
            for (group in groups) {
                val keepers = group.copies.filter { it.path !in chosen }
                for (copy in group.copies) if (copy.path in chosen) {
                    val start = done
                    var shown = 0L
                    try {
                        withContext(Dispatchers.IO) {
                            Duplicates.remove(copy, keepers, { n ->
                                done += n
                                val now = System.nanoTime()
                                if (now - shown > 100_000_000L) { shown = now; progress = Duplicates.Progress(copy.name, bytesDone = done, bytesTotal = total) }
                            }) { file ->
                                val toTrash = !permanent && copy.path in trash
                                // Never fall back to deleting for good when the trash was promised.
                                if (toTrash && !App.storage.canTrash(copy.path)) throw IOException("its trash isn't available any more")
                                val entry = FileEntry(StorageType.LOCAL, file.path, file.name, false, file.length(), file.lastModified())
                                if (App.storage.delete(entry, permanent = !toTrash) != null) trashed++
                                gone += copy.path
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed += "${shortPath(copy.path)}: ${e.message ?: "couldn't be removed"}"
                    }
                    done = start + group.size
                }
            }
        } finally {
            report = report?.let { it.copy(groups = DuplicateTicks.without(it.groups, gone)) }
            ticked = ticked - gone
            kept = failed
            message = listOfNotNull(
                if (trashed > 0) "Moved ${copies(trashed)} to the trash. The space is freed when the trash is emptied." else null,
                if (gone.size > trashed) "Deleted ${copies(gone.size - trashed)} for good." else null,
                if (failed.isNotEmpty()) "${copies(failed.size)} stayed:" else null,
            ).joinToString(" ").ifEmpty { "Nothing was removed." }
            gone.mapNotNullTo(HashSet()) { File(it).parent }.forEach { App.folderIndex.invalidate(StorageType.LOCAL, it) }
            App.leftPane.refresh()
            App.rightPane.refresh()
        }
    }
}

private fun copies(n: Int) = if (n == 1) "1 copy" else "$n copies"

/** What the confirmation says before anything is removed. */
private data class Removal(val count: Int, val bytes: Long, val trash: Set<String>, val low: DriveTrashWarning?)

/** Find duplicates: files of any type on phone storage, SD cards and USB drives. [here] is the folder open in Files. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DuplicatesDialog(here: String?, onDismiss: () -> Unit) {
    val finder = DuplicateFinder
    val busy = finder.phase != DuplicateFinder.Phase.IDLE
    val drives by StorageVolumes.volumes.collectAsState()
    val phone = LocalStorage.defaultRoot()
    var picking by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<Removal?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf<FileKind?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (finder.places.isEmpty() && !busy) finder.places = setOf(here ?: phone)
    }
    LaunchedEffect(drives) { // a drive that was pulled out can't be scanned
        if (!busy) finder.places = finder.places.filterTo(LinkedHashSet()) { p -> p == phone || p.startsWith("$phone/") || drives.any { p == it.path || p.startsWith(it.path + "/") } }
    }
    fun close() { if (busy) leaving = true else onDismiss() }

    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FullScreenDialogWindow()
        val view = LocalView.current
        DisposableEffect(busy) {
            view.keepScreenOn = busy // Android may pause a long scan once the screen is off
            onDispose { view.keepScreenOn = false }
        }
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp).clip(RoundedCornerShape(16.dp)).background(Pal.Sheet)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            val groups = finder.report?.groups.orEmpty()
            val kinds = remember(groups) { groups.map { FileKind.ofName(it.copies.first().name) }.distinct().sorted() }
            val wanted = kind.takeIf { it in kinds }
            val shown = remember(groups, wanted) { if (wanted == null) groups else groups.filter { FileKind.ofName(it.copies.first().name) == wanted } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Find duplicates", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = Pal.Text)
                TextButton(onClick = ::close) { Text("Close") }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item(key = "top") {
                    Text("Finds files with identical contents, whatever they are called. Scanning only reads.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val named = listOfNotNull(here?.takeIf { it != phone && drives.none { d -> d.path == it } }?.let { it to "This folder: ${FilePaths.name(it)}" }) +
                            (phone to "Phone storage") + drives.filter { !it.readOnly }.map { it.path to it.label }
                        val picked = finder.places.filter { p -> named.none { it.first == p } }.map { it to placeName(it) }
                        (named + picked).forEach { (path, label) ->
                            FilterChip(path in finder.places, { if (!busy) finder.places = if (path in finder.places) finder.places - path else finder.places + path },
                                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                        }
                        TextButton(onClick = { if (!busy) picking = true }) { Text("Choose folder…") }
                    }
                }
                if (busy) item(key = "busy") {
                    val p = finder.progress
                    if (p.bytesTotal > 0) LinearProgressIndicator(progress = { (p.bytesDone.toFloat() / p.bytesTotal).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(when {
                        p.bytesTotal > 0 -> "Comparing ${humanSize(p.bytesDone)} of ${humanSize(p.bytesTotal)} · ${p.label}"
                        p.files > 0 -> "${p.label} · ${p.files} files"
                        else -> p.label
                    }, style = MaterialTheme.typography.labelSmall, color = Pal.Silver, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (finder.message.isNotEmpty()) item(key = "message") {
                    Text(finder.message, color = Pal.Gold)
                    finder.kept.take(20).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Pal.Silver) }
                    if (finder.kept.size > 20) Text("…and ${finder.kept.size - 20} more", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
                }
                finder.report?.let { report ->
                    item(key = "summary") {
                        Text(if (groups.isEmpty()) "No duplicates left in the ${report.files} files checked."
                            else "${groups.size} set${if (groups.size == 1) "" else "s"} of copies · ${humanSize(groups.sumOf { it.extra })} in extra copies · ${report.files} files checked",
                            color = Pal.Text)
                        if (report.unreadable > 0) Text("${report.unreadable} file(s) or folder(s) couldn't be read, so they weren't compared.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
                        if (kinds.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(wanted == null, { kind = null }, label = { Text("All") })
                            kinds.forEach { k -> FilterChip(wanted == k, { kind = k }, label = { Text(k.label) }) }
                        }
                    }
                }
                items(shown, key = { it.copies.first().path }) { g -> GroupCard(g, finder.ticked, busy) { path ->
                    val next = DuplicateTicks.toggle(finder.ticked, g, path)
                    if (next == null) toast(ctx, "One copy has to stay. Untick another one first.")
                    else finder.ticked = next
                } }
            }
            FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // One button that changes its label: removing or disabling a focused button drops the controller cursor.
                AccentButton(if (busy) "Stop" else if (finder.report == null) "Scan" else "Scan again", Modifier.focusRequester(focus)) {
                    when {
                        busy -> finder.stop()
                        finder.places.isEmpty() -> toast(ctx, "Choose at least one place to scan.")
                        finder.places.any { ShizukuBridge.isProtectedAndroidDir(it) } -> toast(ctx, "Android/data and Android/obb can't be scanned.")
                        else -> finder.scan()
                    }
                }
                if (groups.isNotEmpty() && !busy) {
                    FrostButton("Tick suggested") { finder.ticked = DuplicateTicks.suggested(finder.ticked, shown) }
                    // Always shown: a button that disappears when pressed would take the controller cursor with it.
                    FrostButton("Untick all") { finder.ticked = emptySet() }
                    FrostButton(if (finder.ticked.isEmpty()) "Remove…" else "Remove ${finder.ticked.size}…") {
                        val chosen = groups.flatMap { it.copies }.filter { it.path in finder.ticked }
                        if (chosen.isEmpty()) toast(ctx, "Tick the copies you want to remove first.")
                        else scope.launch {
                            asking = withContext(Dispatchers.IO) {
                                val trash = chosen.map { it.path }.filterTo(HashSet()) { App.storage.canTrash(it) }
                                Removal(chosen.size, chosen.sumOf { it.size }, trash, App.storage.lowSpaceDriveWarning(trash))
                            }
                        }
                    }
                }
            }
        }
        FocusOnOpen(focus)
        // The other buttons go away while a scan or removal runs, so the cursor moves to Stop.
        LaunchedEffect(busy) { if (busy) runCatching { focus.requestFocus() } }
        if (picking) RuleFolderPicker(RuleFolderField.SCAN, StorageType.LOCAL, here ?: phone, emptyList(), true, { picking = false }) { folder ->
            finder.places = finder.places + folder.path
            picking = false
        }
        if (leaving) ConfirmDialog(
            if (finder.phase == DuplicateFinder.Phase.REMOVING) "Stop removing?" else "Stop the scan?",
            if (finder.phase == DuplicateFinder.Phase.REMOVING) "Copies already removed stay removed. The rest are left alone." else "Nothing has been changed. You would have to scan again.",
            "Stop", { leaving = false },
        ) { leaving = false; finder.stop(); onDismiss() }
        asking?.let { r -> RemoveDialog(r, { asking = null }) { permanent -> asking = null; finder.remove(r.trash, permanent) } }
    }
}

private fun placeName(path: String): String = FilePaths.name(path).ifEmpty { path }

@Composable
private fun RemoveDialog(r: Removal, onDismiss: () -> Unit, onRemove: (permanent: Boolean) -> Unit) {
    val cancel = remember { FocusRequester() }
    val gone = r.count - r.trash.size
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text("Remove ${copies(r.count)}? (${humanSize(r.bytes)})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (r.trash.isNotEmpty()) Text((if (gone == 0) "They go" else "${copies(r.trash.size)} go${if (r.trash.size == 1) "es" else ""}") +
                    " to Sorted's trash for ${Trash.KEEP_DAYS} days. The space is freed when the trash is emptied.")
                if (gone > 0) Text((if (r.trash.isEmpty()) "They" else copies(gone)) + " will be deleted for good, because the trash is off or can't be used there.", color = Pal.Coral)
                r.low?.let { Text(it.beforeDeleteMessage(), style = MaterialTheme.typography.bodySmall, color = Pal.RustLight) }
                Text("Every file is compared again first, and one copy always stays.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
            }
            FocusOnOpen(cancel)
        },
        confirmButton = {
            Row {
                if (r.low != null) TextButton(onClick = { onRemove(true) }) { Text("Delete for good", color = Pal.Coral) }
                TextButton(onClick = { onRemove(false) }) {
                    Text(if (gone == 0) "Move to trash" else if (r.trash.isEmpty()) "Delete for good" else "Remove", color = if (gone == 0) Color.Unspecified else Pal.Coral)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") } },
    )
}

@Composable
private fun GroupCard(g: Duplicates.Group, ticked: Set<String>, busy: Boolean, onToggle: (String) -> Unit) {
    val first = g.copies.first()
    val kind = FileKind.ofName(first.name)
    val dates = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.04f)).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilePreview(first.path, kind)
            Column(Modifier.weight(1f)) {
                Text(first.name, color = Pal.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${g.copies.size} copies · ${humanSize(g.size)} each", style = MaterialTheme.typography.labelSmall, color = Pal.Silver)
            }
        }
        g.copies.forEachIndexed { i, c ->
            val on = c.path in ticked
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = !busy) { onToggle(c.path) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(on, null, Modifier.padding(horizontal = 8.dp))
                Column(Modifier.weight(1f)) {
                    Text(shortPath(c.path), style = MaterialTheme.typography.bodySmall, color = if (on) Pal.Coral else Pal.Text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(dates.format(Date(c.modified)) + when {
                        on -> " · will be removed"
                        i == 0 -> " · suggested to keep: ${g.reason}"
                        else -> ""
                    }, style = MaterialTheme.typography.labelSmall, color = if (i == 0 && !on) Pal.Mint else Pal.Dim)
                    if (c.careful != null) Text("Check first: ${c.careful}", style = MaterialTheme.typography.labelSmall, color = Pal.Gold)
                }
            }
        }
    }
}

/** `Phone storage/Download/a.jpg` instead of Android's own path. */
internal fun shortPath(path: String): String {
    val phone = LocalStorage.defaultRoot()
    if (path == phone || path.startsWith("$phone/")) return "Phone storage" + path.removePrefix(phone)
    val drive = StorageVolumes.volumes.value.firstOrNull { path == it.path || path.startsWith(it.path + "/") } ?: return path
    return drive.label + path.removePrefix(drive.path)
}

/** A picture's thumbnail, or the icon of its type. */
@Composable
internal fun FilePreview(path: String, kind: FileKind, onDevice: Boolean = true) {
    val picture by produceState<ImageBitmap?>(null, path) {
        value = if (kind != FileKind.IMAGE || !onDevice) null else withContext(Dispatchers.IO) { runCatching { thumbnail(path)?.asImageBitmap() }.getOrNull() }
    }
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
        val bitmap = picture
        if (bitmap != null) Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(fileKindIcon(kind), null, tint = fileKindColor(kind))
    }
}

private fun thumbnail(path: String): android.graphics.Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    options.inSampleSize = (minOf(options.outWidth, options.outHeight) / 144).coerceAtLeast(1).takeHighestOneBit()
    options.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(path, options)
}
