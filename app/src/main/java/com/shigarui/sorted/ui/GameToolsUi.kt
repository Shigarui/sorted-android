package com.shigarui.sorted.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.heightIn
import kotlinx.coroutines.ensureActive
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.TriggerMode
import com.shigarui.sorted.games.CueSheet
import com.shigarui.sorted.games.GameCollection
import com.shigarui.sorted.games.GameCompress
import com.shigarui.sorted.games.GameDupes
import com.shigarui.sorted.games.GameRename
import com.shigarui.sorted.games.GameSort
import com.shigarui.sorted.games.RetroAchievements
import com.shigarui.sorted.games.RomTools
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.LocalStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class GameTool(val title: String, val blurb: String, val icon: ImageVector, val tint: Color) {
    RENAME("Rename to official names", "No-Intro names for cartridges, Redump for discs (cue, ISO or CHD), matched by fingerprint. Saves, states and playlists follow.", Icons.Filled.Badge, Color(0xFFE5B567)),
    SORT("Sort into console folders", "Make a rule that files games into snes/, psx/, gba/… folders.", Icons.AutoMirrored.Filled.DriveFileMove, Color(0xFF6FB3E8)),
    DUPES("Duplicates & one version per game", "Find copies, and keep one version of each game by your regions.", Icons.Filled.ContentCopy, Color(0xFFB79AF0)),
    DISC("Disc tools · CHD", "Convert ISO or BIN/CUE to CHD, or verify and extract a CHD.", Icons.Filled.Album, Color(0xFF7EC4B4)),
    COMPRESS("Compress all", "One verified ZIP or 7z per cartridge. Disc images are skipped.", Icons.Filled.Archive, Color(0xFFE8915B)),
    FIXUPS("ROM fix-ups & header checks", "N64 → .z64, .smd → .md, copier headers, DS trim, header checksums.", Icons.Filled.Build, Color(0xFFA9C46C)),
    RA("RetroAchievements check", "Does your version of each game have achievements?", Icons.Filled.EmojiEvents, Color(0xFFF2CF4A)),
    UPDATES("App Updates", "Track emulators and public app releases.", Icons.Filled.SystemUpdate, Color(0xFF5FC9D8)),
    REPORT("Collection report", "A searchable page of the games in this folder's console folders.", Icons.Filled.TableChart, Color(0xFFF08FA8)),
}

/** Game tools for one folder on phone storage, an SD card or a USB drive (opened from the + menu). */
@Composable
fun GameToolsDialog(folder: String, onDisc: (File) -> Unit, onDismiss: () -> Unit) {
    var collapsed by rememberBarCollapsed(CollapsedBars.GAME_TOOLS)
    var tool by remember { mutableStateOf<GameTool?>(null) }
    var lastTool by remember { mutableStateOf(GameTool.entries.first()) }
    val focus = remember { FocusRequester() }
    var asList by remember { mutableStateOf(App.prefs.gameToolsList) }
    Dialog(onDismissRequest = { if (tool == null) onDismiss() else tool = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FullScreenDialogWindow()
        Column(
            Modifier.fillMaxSize().onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                if (key.keyCode != android.view.KeyEvent.KEYCODE_BUTTON_THUMBL) return@onPreviewKeyEvent false
                if (key.action == android.view.KeyEvent.ACTION_DOWN && key.repeatCount == 0) collapsed = !collapsed
                true
            }.safeDrawingPadding().padding(horizontal = 12.dp, vertical = if (collapsed) 0.dp else 12.dp)
                .clip(RoundedCornerShape(16.dp)).background(Pal.Sheet).padding(horizontal = 14.dp, vertical = if (collapsed) 0.dp else 14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (tool != null) IconButton(onClick = { tool = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                if (collapsed) {
                    Text(tool?.title ?: "Game tools", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else Column(Modifier.weight(1f)) {
                    Text(tool?.title ?: "Game tools", style = MaterialTheme.typography.titleLarge)
                    Text(if (tool == GameTool.UPDATES) "Emulators · GitHub · GitLab · Codeberg" else folder, style = MaterialTheme.typography.labelSmall, color = Pal.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (tool == null) IconButton(onClick = { asList = !asList; App.prefs.gameToolsList = asList }) {
                    Icon(if (asList) Icons.Filled.ViewCarousel else Icons.AutoMirrored.Filled.ViewList, if (asList) "Show as cards" else "Show as a list", tint = Pal.Silver)
                }
                BarToggle(collapsed, "game tools header") { collapsed = !collapsed }
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Close") }
            }
            if (!collapsed) Spacer(Modifier.height(8.dp))
            val dir = File(folder)
            when (tool) {
                null -> {
                    FocusOnOpen(focus)
                    if (asList) ToolList(lastTool, focus) { lastTool = it; tool = it }
                    else ToolCards(lastTool, focus) { lastTool = it; tool = it }
                }
                GameTool.UPDATES -> AppUpdatesTool()
                GameTool.RENAME -> RenameTool(dir)
                GameTool.SORT -> Column(Modifier.imePadding().verticalScroll(rememberScrollState())) {
                    SortTool(folder, onDone = onDismiss)
                }
                GameTool.DUPES -> DupesTool(dir)
                GameTool.DISC -> DiscPicker(dir, onDisc)
                GameTool.COMPRESS -> CompressTool(dir)
                GameTool.FIXUPS -> FixupsTool(dir)
                GameTool.RA -> RaTool(dir)
                GameTool.REPORT -> Column(Modifier.verticalScroll(rememberScrollState())) { ReportTool(dir) }
            }
        }
    }
}

@Composable
private fun DiscPicker(dir: File, onDisc: (File) -> Unit) {
    val images by produceState<Result<List<File>>?>(null, dir) {
        value = withContext(Dispatchers.IO) {
            val extensions = setOf("iso", "cue", "chd")
            runCatching { checkNotNull(dir.listFiles { file ->
                file.extension.lowercase() in extensions && file.isFile
            }).sortedBy { it.name.lowercase() } }
        }
    }
    val files = images?.getOrNull()
    when {
        images?.isFailure == true -> Text("Cannot read this folder.", color = Pal.Text)
        files == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        files.isEmpty() -> Text("Open the folder containing an ISO, CUE or CHD in Files. BIN tracks need their CUE sheet.", color = Pal.Text)
        else -> {
            Text("Choose a disc in this folder. For BIN tracks, choose the CUE sheet.", color = Pal.Silver)
            LazyColumn {
                items(files, key = { it.path }) { file ->
                    Text(file.name, color = Pal.Text, modifier = Modifier.fillMaxWidth()
                        .clickable { onDisc(file) }.padding(14.dp))
                }
            }
        }
    }
}

/** Shared progress + cancel state for a long tool run. */
private class Run {
    private var current by mutableStateOf<Job?>(null)
    /** Setting a job shows the bar; it hides itself when the job ends (Job.isActive isn't observable). */
    var job: Job?
        get() = current
        set(v) {
            current = v
            v?.invokeOnCompletion { if (current === v) current = null }
        }
    var progress by mutableFloatStateOf(0f)
    var label by mutableStateOf("")
    val busy: Boolean get() = current != null
    fun cancelled() = job?.isActive != true
}

@Composable
private fun RunBar(run: Run) {
    if (!run.busy) return
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        LinearProgressIndicator(progress = { run.progress }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(run.label, style = MaterialTheme.typography.labelSmall, color = Pal.Silver, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = { run.job?.cancel() }) { Text("Cancel") }
        }
    }
}

private fun refreshPanes() { App.leftPane.refresh(); App.rightPane.refresh() }

/** Sends files to Sorted's trash (or deletes permanently when [permanent] is true). A cue goes with its tracks. */
private suspend fun trashFiles(files: List<File>, permanent: Boolean = false): Int = withContext(Dispatchers.IO) {
    var n = 0
    for (f in files) {
        val entry = FileEntry(StorageType.LOCAL, f.absolutePath, f.name, f.isDirectory, f.length(), f.lastModified())
        val companions = GameSort.companions(entry)
        if (runCatching { App.storage.delete(entry, permanent = permanent) }.isFailure) continue
        n++
        if (companions.isEmpty()) continue
        val retained = f.parentFile?.listFiles()?.filter { it.extension.equals("cue", true) } ?: continue
        val references = retained.map { CueSheet.files(it) }
        if (references.any { it.isEmpty() }) continue
        val protected = references.flatten().map { it.lowercase() }.toSet()
        for (e in companions) if (e.name.lowercase() !in protected) runCatching { App.storage.delete(e, permanent = permanent) }
    }
    n
}

// ---------------------------------------------------------------- 1. Rename

@Composable
private fun RenameTool(dir: File) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val run = remember { Run() }
    var items by remember { mutableStateOf<List<GameRename.Item>?>(null) }
    var picked by remember { mutableStateOf<Set<File>>(emptySet()) }

    Text("Each game is fingerprinted and looked up in its console's list; the name in the list replaces the file name. Nothing is renamed until you press Rename, and nothing is ever written over.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        AccentButton("Find names", enabled = !run.busy) {
            run.job = scope.launch {
            val ra = withContext(Dispatchers.IO) { File(App.prefs.retroArchDir).takeIf { it.isDirectory } }
                val r = runCatching {
                    withContext(Dispatchers.IO) {
                        GameRename.plan(dir, App.gameDats, ra, progress = { d, t, n -> run.progress = if (t == 0) 0f else d / t.toFloat(); run.label = n }, cancelled = { run.cancelled() })
                    }
                }
                r.onSuccess { list -> items = list; picked = list.filter { it.status == GameRename.Status.RENAME }.map { it.file }.toSet() }
                    .onFailure { toast(ctx, it.message ?: "Failed") }
            }
        }
        val toDo = items?.filter { it.file in picked && it.status == GameRename.Status.RENAME }.orEmpty()
        if (toDo.isNotEmpty()) FrostButton("Rename ${toDo.size}", enabled = !run.busy) {
            if (!run.busy) run.job = scope.launch {
                val res = withContext(Dispatchers.IO) { GameRename.apply(toDo) { from, to -> App.fileIndex.touch(from.absolutePath); App.fileIndex.touch(to.absolutePath) } }
                toast(ctx, "Renamed ${res.renamed}" + if (res.failed.isNotEmpty()) ", ${res.failed.size} failed" else "")
                res.failed.forEach { AppLog.w("GameRename", it) }
                items = null; picked = emptySet(); refreshPanes()
            }
        }
    }
    RunBar(run)
    val list = items ?: return
    Text(list.groupingBy { it.status.label }.eachCount().entries.joinToString(" · ") { "${it.value} ${it.key.lowercase()}" }, style = MaterialTheme.typography.labelSmall, color = Pal.Dim)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items(list, key = { it.file.absolutePath }) { it ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (it.status == GameRename.Status.RENAME) {
                    Checkbox(checked = it.file in picked, onCheckedChange = { c -> picked = if (c) picked + it.file else picked - it.file })
                } else Spacer(Modifier.size(48.dp))
                Column(Modifier.weight(1f)) {
                    Text(it.file.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val second = when (it.status) {
                        GameRename.Status.RENAME -> "→ ${it.newName}" + (if (it.tracks.isNotEmpty()) " (+${it.tracks.size} tracks)" else "") + (if (it.sidecars.isNotEmpty()) " (+${it.sidecars.size} saves/states)" else "")
                        else -> it.status.label + (it.console?.let { c -> " · ${c.label}" } ?: "") + (if (it.detail.isNotBlank()) " · ${it.detail}" else "")
                    }
                    Text(second, style = MaterialTheme.typography.labelSmall, color = if (it.status == GameRename.Status.RENAME) Pal.Mint else Pal.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 3. Sort rule

@Composable
private fun SortTool(folder: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var dest by remember { mutableStateOf(folder) }
    var instant by remember { mutableStateOf(true) }
    Text("Makes a \"Sort games\" rule: games landing in this folder go to <destination>/<console>, e.g. ROMs/snes, ROMs/psx. A .cue moves with its tracks; Switch files (.nsp, .nsz, .xci, .xcz) go to switch/ unchanged; files that aren't games stay where they are. You can edit or turn it off on the Rules screen.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    androidx.compose.material3.OutlinedTextField(dest, { dest = it }, label = { Text("Destination folder") }, singleLine = true, modifier = Modifier.stickField().fillMaxWidth().padding(top = 8.dp))
    Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AssistChipLike("This folder") { dest = folder }
        AssistChipLike("Phone: ROMs") { dest = "${LocalStorage.defaultRoot()}/ROMs" }
        // Handhelds usually keep their games on the SD card: one shortcut per drive that is plugged in.
        val drives by com.shigarui.sorted.storage.StorageVolumes.volumes.collectAsState()
        drives.filter { !it.readOnly }.forEach { v -> AssistChipLike("${v.label}: ROMs") { dest = "${v.path}/ROMs" } }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        Text("Sort new games as they land (instant)", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Switch(checked = instant, onCheckedChange = { instant = it })
    }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AccentButton("Create rule") {
            scope.launch {
                App.repo.saveRule(
                    SortRuleEntity(
                        name = "Sort games in ${FilePaths.name(folder)}",
                        sourcePath = folder,
                        matchPattern = "*",
                        action = RuleAction.SORT_GAMES.name,
                        destPath = dest.trim().trimEnd('/'),
                        triggerMode = (if (instant) TriggerMode.INSTANT else TriggerMode.SCHEDULED).name,
                    )
                )
                toast(ctx, "Rule created. Rules → Run now sorts what's already here.")
                onDone()
            }
        }
    }
}

@Composable
private fun AssistChipLike(label: String, onClick: () -> Unit) {
    Text(label, style = MaterialTheme.typography.labelSmall, color = Pal.Silver, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.08f)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp))
}

// ---------------------------------------------------------------- 2. Duplicates / 1G1R

@Composable
private fun DupesTool(dir: File) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val run = remember { Run() }
    var subfolders by remember { mutableStateOf(true) }
    var exact by remember { mutableStateOf(true) }
    var oneG1R by remember { mutableStateOf(true) }
    var groups by remember { mutableStateOf<List<GameDupes.Group>?>(null) }
    var picked by remember { mutableStateOf<Set<File>>(emptySet()) }
    var lowSpaceConfirm by remember { mutableStateOf<com.shigarui.sorted.storage.DriveTrashWarning?>(null) }
    val lowSpaceWarn by produceState<com.shigarui.sorted.storage.DriveTrashWarning?>(null, dir, groups) {
        value = withContext(Dispatchers.IO) {
            App.storage.lowSpaceDriveWarning(listOf(dir.absolutePath.trimEnd('/') + "/_"))
        }
    }

    fun executeRemove(permanent: Boolean) {
        val list = picked.toList()
        if (!run.busy) run.job = scope.launch {
            val n = trashFiles(list, permanent = permanent)
            toast(ctx, if (permanent) "Deleted $n file(s) for good" else "Moved $n file(s) to the trash")
            groups = null; picked = emptySet(); refreshPanes()
        }
    }

    Text("Preferred regions: ${App.prefs.gameRegions} (Settings → Games). Multi-disc games keep every disc, and the same game for two consoles is never touched. Removed files go to the trash.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    lowSpaceWarn?.let { warn ->
        Text(
            warn.beforeDeleteMessage(),
            style = MaterialTheme.typography.labelSmall,
            color = Pal.RustLight,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
        FilterChip(selected = exact, onClick = { exact = !exact }, label = { Text("Same content") })
        FilterChip(selected = oneG1R, onClick = { oneG1R = !oneG1R }, label = { Text("One version per game") })
        FilterChip(selected = subfolders, onClick = { subfolders = !subfolders }, label = { Text("Subfolders") })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        AccentButton("Find", enabled = !run.busy && (exact || oneG1R)) {
            run.job = scope.launch {
                val found = withContext(Dispatchers.IO) {
                    val files = GameDupes.gameFiles(dir, subfolders)
                    val ex = if (exact) GameDupes.exactDuplicates(files, { d, t -> run.progress = if (t == 0) 0f else d / t.toFloat(); run.label = "Comparing $d of $t" }, { run.cancelled() }) else emptyList()
                    if (run.cancelled()) throw kotlinx.coroutines.CancellationException()
                    val regions = App.prefs.gameRegions.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    val g = if (oneG1R) GameDupes.oneGameOneRom(files, regions, ex.flatMap { it.remove }.toSet()) else emptyList()
                    ex + g
                }
                groups = found
                picked = found.flatMap { it.remove }.toSet()
            }
        }
        if (picked.isNotEmpty()) FrostButton("Trash ${picked.size}", enabled = !run.busy) {
            val warn = lowSpaceWarn
            if (warn != null) lowSpaceConfirm = warn else executeRemove(permanent = false)
        }
    }
    lowSpaceConfirm?.let { warn ->
        AlertDialog(
            onDismissRequest = { lowSpaceConfirm = null },
            containerColor = Pal.Sheet,
            title = { Text("Low space on ${warn.volume.label}") },
            text = { Text(warn.beforeDeleteMessage(), style = MaterialTheme.typography.bodySmall, color = Pal.RustLight) },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { lowSpaceConfirm = null; executeRemove(permanent = true) }) { Text("Delete for good", color = Pal.Coral) }
                    TextButton(onClick = { lowSpaceConfirm = null; executeRemove(permanent = false) }) { Text("Move to trash") }
                }
            },
            dismissButton = { TextButton(onClick = { lowSpaceConfirm = null }) { Text("Cancel") } },
        )
    }
    RunBar(run)
    val list = groups ?: return
    if (list.isEmpty()) { Text("Nothing to remove.", color = Pal.Silver); return }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(list, key = { it.keep.absolutePath + it.reason }) { g ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.04f)).padding(8.dp)) {
                Text(g.reason, style = MaterialTheme.typography.labelSmall, color = Pal.Dim)
                Text("Keep: ${g.keep.name}", style = MaterialTheme.typography.bodySmall, color = Pal.Mint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                g.remove.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = f in picked, onCheckedChange = { c -> picked = if (c) picked + f else picked - f })
                        Text(f.relativeTo(dir).path, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 4. Compress

@Composable
private fun CompressTool(dir: File, scan: List<File>? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val run = remember { Run() }
    var format by remember { mutableStateOf(GameCompress.Format.ZIP) }
    var removeOriginals by remember { mutableStateOf(false) }
    var revision by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var report by remember { mutableStateOf("") }
    val pending by produceState<List<GameCompress.Job>?>(null, dir, format, revision, scan) {
        value = null
        val selected = format
        value = withContext(Dispatchers.IO) {
            GameCompress.cartridgeJobs(scan ?: dir.listFiles()?.toList().orEmpty(), selected)
        }
    }
    val jobs = pending
    if (jobs == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Text("One archive per cartridge. Skips discs, archives and existing outputs.", color = Pal.Silver)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GameCompress.Format.entries.forEach { f ->
                    FilterChip(selected = format == f, enabled = !run.busy, onClick = { format = f; report = "" },
                        label = { Text(f.ext.uppercase()) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Trash verified originals (keep saves)", modifier = Modifier.weight(1f))
                Switch(checked = removeOriginals, enabled = !run.busy, onCheckedChange = { removeOriginals = it })
            }
            AccentButton("Compress all (${jobs.size})", enabled = !run.busy && jobs.isNotEmpty()) {
                val selected = format
                val trash = removeOriginals
                report = ""
                run.job = scope.launch {
                    var ok = 0
                    var failed = 0
                    val total = jobs.sumOf { it.totalBytes }.coerceAtLeast(1)
                    var before = 0L
                    try {
                        for ((index, j) in jobs.withIndex()) {
                            if (!isActive) break
                            run.label = "${index + 1}/${jobs.size}  ${j.main.name}"
                            try {
                                withContext(Dispatchers.IO) {
                                    val out = GameCompress.compress(j, selected,
                                        { b -> run.progress = (before + b) / total.toFloat() }, { run.cancelled() })
                                    App.fileIndex.touch(out.absolutePath)
                                    if (trash && isActive) {
                                        val path = j.main.absolutePath
                                        App.storage.trashFor(path)?.moveToTrash(path)
                                            ?: throw java.io.IOException("Archive verified, original kept (no trash)")
                                    }
                                }
                                ok++
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (e: Exception) {
                                failed++
                                AppLog.w("GameCompress", "${j.main.name}: ${e.message}")
                            }
                            before += j.totalBytes
                        }
                    } finally {
                        report = (if (!isActive) "Stopped. " else "") + "Completed $ok" +
                            if (failed > 0) ", $failed errors (see Activity)" else ""
                        toast(ctx, report)
                        revision++
                        refreshPanes()
                    }
                }
            }
            RunBar(run)
            if (report.isNotEmpty()) Text(report, color = Pal.Silver)
        }
        items(jobs, key = { it.main.absolutePath }) { j ->
            Text("${j.main.name} · ${FilePaths.humanSize(j.totalBytes)}", style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------------------------------------------------------------- 5. Fix-ups

@Composable
private fun ReviewTrims(items: List<RomTools.TrimCandidate>, close: () -> Unit, confirm: () -> Unit) {
    val cancel = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = close, containerColor = Pal.Sheet,
        title = { Text("Trim ${items.size} DS games?") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("Up to ${FilePaths.humanSize(items.sumOf { it.reduction })} less ROM data. Sorted skips changed files and non-padding data.")
                    Text("Originals go to Trash or stay beside the game as .untrimmed if Trash is off. Space is freed only after removing backups. Keep them until you test the games.", color = Pal.Silver)
                }
                items(items, key = { it.file.path }) {
                    Text("${it.file.name}  ·  −${FilePaths.humanSize(it.reduction)}", style = MaterialTheme.typography.bodySmall)
                }
            }
            FocusOnOpen(cancel)
        },
        dismissButton = { TextButton(onClick = close, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = confirm) { Text("Trim all") } },
    )
}

@Composable
private fun FixupsTool(dir: File) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val run = remember { Run() }
    var rows by remember { mutableStateOf<List<Triple<File, List<RomTools.Fix>, RomTools.Check?>>?>(null) }

    if (rows == null) Text("Scan checks headers without changing files. Fix-ups replace the original after verification.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    var scanned by remember { mutableStateOf<List<File>?>(null) }
    var trims by remember { mutableStateOf<List<RomTools.TrimCandidate>>(emptyList()) }
    var review by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf("") }
    var compress by remember { mutableStateOf(false) }
    if (compress) {
        androidx.activity.compose.BackHandler { compress = false }
        TextButton(onClick = { compress = false }) { Text("Back to scan") }
        CompressTool(dir, scanned)
        return
    }
    fun scan() {
        report = ""
        run.job = scope.launch {
            val candidates = mutableListOf<RomTools.TrimCandidate>()
            val files = withContext(Dispatchers.IO) {
                GameDupes.gameFiles(dir, false).filter { it.extension.lowercase() !in setOf("zip", "7z") }
            }
            rows = withContext(Dispatchers.IO) {
                files.mapIndexed { i, f ->
                    ensureActive()
                    run.progress = i / files.size.coerceAtLeast(1).toFloat(); run.label = f.name
                    val fixes = RomTools.applicable(f)
                    if (RomTools.Fix.TRIM_NDS in fixes) RomTools.previewTrim(f)?.let { candidates.add(it) }
                    Triple(f, fixes, runCatching { RomTools.checkHeader(f) }.getOrNull())
                }.filter { it.second.isNotEmpty() || it.third != null }
            }
            scanned = files
            trims = candidates.sortedBy { it.file.name.lowercase() }
        }
    }
    if (review) ReviewTrims(trims, close = { review = false }) {
        review = false
        val batch = trims
        report = ""
        run.job = scope.launch {
            val completed = mutableSetOf<File>()
            var reduced = 0L
            var failed = 0
            try {
                withContext(Dispatchers.IO) {
                    for ((index, item) in batch.withIndex()) {
                        ensureActive()
                        run.label = "${index + 1}/${batch.size}  ${item.file.name}"
                        run.progress = index.toFloat() / batch.size
                        try {
                            RomTools.trimReviewed(item, { ensureActive() }) { original ->
                                val trash = App.storage.trashFor(original.absolutePath)
                                if (trash != null) trash.moveToTrash(original.absolutePath)
                                else {
                                    val backup = File(original.parentFile, original.name + ".untrimmed")
                                    java.nio.file.Files.move(original.toPath(), backup.toPath())
                                }
                            }
                            completed.add(item.file)
                            reduced += item.reduction
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: Exception) {
                            failed++
                            AppLog.w("Trim", "${item.file.name}: ${e.message}")
                        }
                    }
                }
            } finally {
                trims = batch.filterNot { it.file in completed }
                rows = rows?.map { row ->
                    if (row.first in completed) row.copy(second = row.second - RomTools.Fix.TRIM_NDS) else row
                }
                report = (if (!isActive) "Stopped. " else "") +
                    "Trimmed ${completed.size} · ${FilePaths.humanSize(reduced)} smaller" +
                    if (failed > 0) " · $failed skipped or failed (see log)" else ""
                refreshPanes()
                toast(ctx, report)
            }
        }
    }
    Row(Modifier.padding(vertical = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AccentButton("Scan", enabled = !run.busy) { scan() }
        if (scanned != null) {
            TextButton(enabled = !run.busy && trims.isNotEmpty(), onClick = { review = true }) { Text("Trim all (${trims.size})") }
            TextButton(enabled = !run.busy, onClick = { compress = true }) { Text("Compress all…") }
        }
    }
    if (report.isNotEmpty()) Text(report, color = Pal.Silver, style = MaterialTheme.typography.bodySmall)
    RunBar(run)
    val list = rows ?: return
    if (list.isEmpty()) { Text("Nothing to fix or check here (N64, SNES, Mega Drive, DS and PC Engine ROMs, not inside archives).", color = Pal.Silver); return }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(list, key = { it.first.absolutePath }) { (f, fixes, check) ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.04f)).padding(8.dp)) {
                Text(f.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                check?.let { c ->
                    Text("${c.console}: ${c.detail}", style = MaterialTheme.typography.labelSmall, color = when (c.ok) { true -> Pal.Mint; false -> Pal.Coral; null -> Pal.Dim })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    fixes.forEach { fix ->
                        TextButton(enabled = !run.busy, onClick = {
                            run.job = scope.launch {
                                val r = runCatching {
                                    withContext(Dispatchers.IO) {
                                        RomTools.apply(f, fix) { orig ->
                                            App.storage.trashFor(orig.absolutePath)?.moveToTrash(orig.absolutePath) ?: if (fix == RomTools.Fix.TRIM_NDS) java.nio.file.Files.move(orig.toPath(), File(orig.parent, orig.name + ".untrimmed").toPath()) else orig.delete()
                                        }
                                    }
                                }
                                toast(ctx, r.fold({ "Done: ${it.name}" }, { "Failed: ${it.message}" }))
                                refreshPanes(); scan()
                            }
                        }) { Text(fix.label) }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 6. RetroAchievements

@Composable
private fun RaTool(dir: File) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val run = remember { Run() }
    var results by remember { mutableStateOf<List<RetroAchievements.Result>?>(null) }
    var subfolders by remember { mutableStateOf(true) }
    val ra = App.retroAchievements

    if (!ra.configured) {
        Text("Add your RetroAchievements username and web API key in Settings → Games first (find the key at retroachievements.org/settings, under Keys). The key is stored encrypted on this phone.", style = MaterialTheme.typography.bodySmall, color = Pal.Coral)
        return
    }
    Text("Checks games the way RetroArch hashes them: cartridges, plus PlayStation, PS2, Saturn and Sega CD discs (.cue/.bin/.iso or .chd). PSP, Dreamcast and GameCube discs aren't checked. Lists are downloaded once a week per console.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(selected = subfolders, onClick = { subfolders = !subfolders }, label = { Text("Subfolders") })
        AccentButton("Check", enabled = !run.busy) {
            run.job = scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) { ra.checkCancellable(dir, subfolders, { d, t, n -> run.progress = if (t == 0) 0f else d / t.toFloat(); run.label = n }, { run.cancelled() }) }
                }.onSuccess { results = it }.onFailure { com.shigarui.sorted.AppLog.e("RA", "Check failed", it); toast(ctx, it.message ?: it.javaClass.simpleName) }
            }
        }
        if (!results.isNullOrEmpty()) FrostButton("Save report") {
            scope.launch {
                val f = runCatching { withContext(Dispatchers.IO) { saveHtml("retroachievements", raHtml(dir.name, results!!)) } }.getOrElse { toast(ctx, "Could not save report"); return@launch }
                toast(ctx, "Saved ${f.name} in Download/Sorted")
                runCatching { LocalStorage.openLocalFile(ctx, FileEntry(StorageType.LOCAL, f.absolutePath, f.name, false, f.length(), f.lastModified())) }
            }
        }
    }
    RunBar(run)
    val list = results ?: return
    if (list.isEmpty()) {
        Text("No games found in ${dir.name}" + if (subfolders) "." else ". Turn on Subfolders if each game sits in its own folder.", style = MaterialTheme.typography.bodySmall, color = Pal.Coral)
        return
    }
    Text(list.groupingBy { it.status.label }.eachCount().entries.joinToString(" · ") { "${it.value} ${it.key.lowercase()}" }, style = MaterialTheme.typography.labelSmall, color = Pal.Dim)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items(list, key = { it.file.absolutePath }) { r ->
            Column(Modifier.fillMaxWidth().clickable(enabled = r.link != null) {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.padding(vertical = 4.dp)) {
                Text(r.file.relativeTo(dir).path, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    r.status.label + (r.game?.let { " · ${it.title}" } ?: "") + (if (r.detail.isNotBlank()) " · ${r.detail}" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = when (r.status) { RetroAchievements.Status.SUPPORTED -> Pal.Mint; RetroAchievements.Status.OTHER_VERSION -> Pal.Gold; else -> Pal.Dim },
                )
            }
        }
    }
}

private fun raHtml(folder: String, results: List<RetroAchievements.Result>): String {
    val rows = results.joinToString("\n") { r ->
        val title = r.game?.let { g -> "<a href=\"${r.link}\">${GameCollection.esc(g.title)}</a>" } ?: ""
        "<tr><td>${GameCollection.esc(r.file.name)}</td><td>${GameCollection.esc(r.console?.label ?: "")}</td><td>${GameCollection.esc(r.status.label)}</td><td>$title</td><td>${GameCollection.esc(r.detail)}</td></tr>"
    }
    return """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>RetroAchievements · ${GameCollection.esc(folder)}</title>
<style>body{font:14px system-ui,sans-serif;margin:16px}table{border-collapse:collapse;width:100%}td,th{padding:6px 8px;border-bottom:1px solid #8884;text-align:left}</style></head>
<body><h1>RetroAchievements · ${GameCollection.esc(folder)}</h1><table><tr><th>File</th><th>Console</th><th>Status</th><th>Game</th><th></th></tr>$rows</table></body></html>"""
}

/** Writes a report to `Download/Sorted/<prefix>-<date>.html`. */
private fun saveHtml(prefix: String, html: String): File {
    val dir = File(LocalStorage.defaultRoot(), "Download/Sorted").apply { mkdirs() }
    val f = File(dir, "$prefix-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".html")
    f.writeText(html)
    App.fileIndex.touch(f.absolutePath)
    return f
}

// ---------------------------------------------------------------- 7. Collection report

@Composable
private fun ReportTool(dir: File) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val run = remember { Run() }
    var summary by remember { mutableStateOf<String?>(null) }
    Text("Treats this folder as your ROMs folder: each subfolder is a console (snes, psx… or any name). The page has a search box, a console filter and a switch for games you have on more than one console. Saved in Download/Sorted.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    Row(Modifier.padding(vertical = 8.dp)) {
        AccentButton("Make report", enabled = !run.busy) {
            run.job = scope.launch {
                run.label = "Scanning…"
                val (f, rep) = runCatching { withContext(Dispatchers.IO) {
                    val rep = GameCollection.scan(dir)
                    saveHtml("collection", GameCollection.html(rep, dir.name)) to rep
                } }.getOrElse { toast(ctx, "Could not save report"); return@launch }
                summary = "${rep.games.size} files · ${rep.consoles.size} consoles · ${rep.multi.size} on more than one console → ${f.name}"
                runCatching { LocalStorage.openLocalFile(ctx, FileEntry(StorageType.LOCAL, f.absolutePath, f.name, false, f.length(), f.lastModified())) }
                    .onFailure { toast(ctx, "Saved ${f.name} in Download/Sorted") }
            }
        }
    }
    RunBar(run)
    summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Pal.Mint) }
}

/** Settings card: regions for one-version-per-game, RetroArch folder, RetroAchievements login, downloaded lists. */
@Composable
fun GamesSettingsCard() {
    val ctx = LocalContext.current
    var regions by remember { mutableStateOf(App.prefs.gameRegions) }
    var raDir by remember { mutableStateOf(App.prefs.retroArchDir) }
    var raUser by remember { mutableStateOf(App.prefs.raUser) }
    var raKey by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(App.prefs.raKey.isNotBlank()) }
    val lists = remember { com.shigarui.sorted.games.Console.entries.filter { App.gameDats.isDownloaded(it) }.map { it.label } }

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.EmojiEvents, null, tint = Pal.Gold)
            Text("  Games", style = MaterialTheme.typography.titleMedium)
        }
        Text("Press Select or R2 → Game Tools, or use the + button in any folder on the phone, an SD card or a USB drive.", style = MaterialTheme.typography.bodySmall, color = Pal.Silver, modifier = Modifier.padding(top = 4.dp))
        androidx.compose.material3.OutlinedTextField(regions, { regions = it }, label = { Text("Preferred regions, best first") }, singleLine = true, modifier = Modifier.stickField().fillMaxWidth().padding(top = 6.dp))
        androidx.compose.material3.OutlinedTextField(raDir, { raDir = it }, label = { Text("RetroArch folder (saves/states renamed with games)") }, singleLine = true, modifier = Modifier.stickField().fillMaxWidth())
        androidx.compose.material3.OutlinedTextField(raUser, { raUser = it }, label = { Text("RetroAchievements username") }, singleLine = true, modifier = Modifier.stickField().fillMaxWidth())
        androidx.compose.material3.OutlinedTextField(
            raKey, { raKey = it },
            label = { Text(if (hasKey) "Web API key (saved; type to replace)" else "RetroAchievements web API key") },
            singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            modifier = Modifier.stickField().fillMaxWidth(),
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AccentButton("Save") {
                App.prefs.gameRegions = regions
                App.prefs.retroArchDir = raDir
                App.prefs.raUser = raUser
                        if (raKey.isNotBlank()) { App.prefs.raKey = raKey; hasKey = true }
                raKey = ""
                toast(ctx, "Saved")
            }
            if (hasKey) FrostButton("Forget key") { App.prefs.raKey = ""; hasKey = false; raKey = ""; toast(ctx, "Key removed") }
        }
        Text(
            if (lists.isEmpty()) "No name lists downloaded yet." else "Name lists on this phone: ${lists.joinToString(", ")}",
            style = MaterialTheme.typography.labelSmall, color = Pal.Dim, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

private const val GAMES_NOTE = "Use these only with games you own. Name lists come from libretro-database on GitHub and are downloaded per console the first time they're needed."

@Composable
private fun ToolCards(initial: GameTool, focus: FocusRequester, choose: (GameTool) -> Unit) {
    val tools = GameTool.entries
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Handhelds held sideways have little height: put the icon beside the text there.
        val wide = maxHeight < 340.dp
        val cardWidth = if (wide) minOf(maxWidth * 0.7f, 440.dp) else minOf(maxWidth * 0.72f, 320.dp)
        val cardHeight = (maxHeight - 72.dp).coerceIn(96.dp, if (wide) 200.dp else 360.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
            CardCarousel(tools.size, cardWidth, cardHeight, Pal.Text, { choose(tools[it]) }, initial = initial.ordinal, focus = focus) { i, lit ->
                ToolCard(tools[i], wide, lit)
            }
            Text(GAMES_NOTE, style = MaterialTheme.typography.labelSmall, color = Pal.Dim, modifier = Modifier.padding(top = 10.dp))
        }
    }
}

@Composable
private fun ToolCard(tool: GameTool, wide: Boolean, lit: Boolean) {
    val shape = RoundedCornerShape(22.dp)
    val fill = Brush.verticalGradient(listOf(tool.tint.copy(alpha = 0.30f).compositeOver(Pal.Sheet), tool.tint.copy(alpha = 0.08f).compositeOver(Pal.Sheet)))
    val frame = Modifier.fillMaxSize().clip(shape).background(fill)
        .border(if (lit) 3.dp else 1.dp, if (lit) Pal.Gold else tool.tint.copy(alpha = 0.45f), shape).padding(if (wide) 14.dp else 20.dp)
    val badge: @Composable () -> Unit = {
        Box(Modifier.size(if (wide) 64.dp else 88.dp).clip(RoundedCornerShape(if (wide) 18.dp else 24.dp)).background(tool.tint.copy(alpha = 0.22f)), contentAlignment = Alignment.Center) {
            Icon(tool.icon, null, tint = tool.tint, modifier = Modifier.size(if (wide) 36.dp else 50.dp))
        }
    }
    val words: @Composable () -> Unit = {
        Text(tool.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(tool.blurb, style = MaterialTheme.typography.bodySmall, color = Pal.Silver, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
    }
    if (wide) Row(frame, verticalAlignment = Alignment.CenterVertically) {
        badge()
        Column(Modifier.padding(start = 14.dp)) { words() }
    } else Column(frame) {
        badge()
        Spacer(Modifier.weight(1f))
        words()
    }
}

@Composable
private fun ToolList(initial: GameTool, focus: FocusRequester, choose: (GameTool) -> Unit) {
    val state = androidx.compose.foundation.lazy.rememberLazyListState(initial.ordinal)
    LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(GameTool.entries.toList()) { t ->
            var focused by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (focused) Pal.BlueLight.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.05f))
                    .then(if (t == initial) Modifier.focusRequester(focus) else Modifier)
                    .onFocusChanged { focused = it.isFocused }
                    .clickable { choose(t) }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(t.icon, null, tint = Pal.Gold, modifier = Modifier.size(24.dp))
                Column(Modifier.padding(start = 12.dp)) {
                    Text(t.title, style = MaterialTheme.typography.titleSmall)
                    Text(t.blurb, style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
                }
            }
        }
        item {
            Text(
                GAMES_NOTE,
                style = MaterialTheme.typography.labelSmall, color = Pal.Dim, modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}
