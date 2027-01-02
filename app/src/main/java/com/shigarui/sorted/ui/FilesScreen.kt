package com.shigarui.sorted.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shigarui.sorted.App
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.BookmarkEntity
import com.shigarui.sorted.data.ConflictPolicy
import com.shigarui.sorted.data.FolderSortConfigEntity
import com.shigarui.sorted.data.RuleAction
import com.shigarui.sorted.data.SortRuleEntity
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.rules.RuleFactory
import com.shigarui.sorted.rules.RuleMatcher
import com.shigarui.sorted.storage.ApkInstaller
import com.shigarui.sorted.storage.InstallJob
import com.shigarui.sorted.storage.ArchiveFs
import com.shigarui.sorted.storage.BrowserSort
import com.shigarui.sorted.storage.BuiltInAdbManager
import com.shigarui.sorted.storage.BuiltInAdbStatus
import com.shigarui.sorted.storage.CompressionLevel
import com.shigarui.sorted.storage.DiscJob
import androidx.compose.material.icons.filled.Album
import com.shigarui.sorted.storage.ExtractJobRequest
import com.shigarui.sorted.storage.extractJobsFor
import com.shigarui.sorted.storage.extractableArchives
import com.shigarui.sorted.storage.FileEntry
import com.shigarui.sorted.storage.FileIndex
import com.shigarui.sorted.storage.FileClipboard
import com.shigarui.sorted.storage.FileKind
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.FolderSizeIndex
import com.shigarui.sorted.storage.FolderSizeInfo
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.RemotePaths
import com.shigarui.sorted.storage.SafAndroidOverrides
import com.shigarui.sorted.storage.ShizukuAccessException
import com.shigarui.sorted.storage.ShizukuBridge
import com.shigarui.sorted.storage.ShizukuStatus
import com.shigarui.sorted.storage.TransferJobRequest
import com.shigarui.sorted.storage.TransferManager
import com.shigarui.sorted.storage.ZipJobRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import java.io.File

class PaneState(
    val id: Int,
    initialStorage: StorageType,
    initialPath: String,
) {
    var storage by mutableStateOf(initialStorage)
    var path by mutableStateOf(initialPath)
    var entries by mutableStateOf<List<FileEntry>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var shizukuBlock by mutableStateOf<ShizukuStatus?>(null)
    internal var reading by mutableStateOf<ReaderRequest?>(null)
    var addingConnection by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var searchActive by mutableStateOf(false)
    /** Search all of phone storage (from the file index) instead of the current folder. */
    var searchEverywhere by mutableStateOf(false)
    var selectedPaths by mutableStateOf<Set<String>>(emptySet())
    /** The file marked last. A long press marks everything from here to the pressed file. */
    private var markAnchor: String? = null
    var refreshNonce by mutableIntStateOf(0)
    /** The sort this pane's listing uses right now (its folder's own sort, or the default). */
    var sort by mutableStateOf(BrowserSort.NAME_ASC)

    /**
     * Handheld controls: the highlighted file. [cursorPath] is what counts (it stays on the same file when the list
     * re-sorts or refreshes, and names the folder to land on after going up); [cursor] is its current row.
     */
    var cursor by mutableIntStateOf(0)
    var cursorPath by mutableStateOf<String?>(null)

    /** A file to scroll to and mark once its folder has loaded ("Show in folder"). */
    var revealPath by mutableStateOf<String?>(null)
    /** [generation] when it was asked for. The folder loads again after that, which rebuilds the list at the top. */
    var revealSince = 0L

    fun reveal(entry: FileEntry) {
        navigate(entry.storage, entry.parentPath)
        cursorPath = entry.path
        revealPath = entry.path
        revealSince = generation
    }

    var generation = 0L
    fun moveCursor(row: Int) {
        cursor = row.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        cursorPath = entries.getOrNull(cursor)?.path
    }

    /** The file the cursor is on right now, looked up by identity so A, X and Y never act on a row that moved. */
    fun cursorEntry(): FileEntry? {
        val row = CursorMath.resolve(entries.map { it.path }, cursorPath, cursor)
        return entries.getOrNull(row)
    }

    var archivePath by mutableStateOf<String?>(null)
    var archiveInternalPath by mutableStateOf("")
    val inArchive: Boolean get() = archivePath != null

    fun toggleMark(path: String) {
        if (path in selectedPaths) selectedPaths = selectedPaths - path
        else { selectedPaths = selectedPaths + path; markAnchor = path }
    }

    fun markThrough(path: String) {
        selectedPaths = CursorMath.markThrough(entries.map { it.path }, selectedPaths, markAnchor, path)
        markAnchor = path
    }

    fun navigate(newStorage: StorageType, newPath: String) {
        if (searchActive && searchQuery.isNotBlank()) App.prefs.addRecentSearch(searchQuery)
        storage = newStorage
        path = newPath
        archivePath = null
        archiveInternalPath = ""
        selectedPaths = emptySet()
        searchActive = false
        searchQuery = ""
        cursor = 0
        cursorPath = null
        revealPath = null
        refreshNonce++
    }

    fun navigateIntoArchive(archiveFilePath: String) {
        archivePath = archiveFilePath
        archiveInternalPath = ""
        cursor = 0
        cursorPath = null
        selectedPaths = emptySet()
        searchActive = false
        searchQuery = ""
        refreshNonce++
    }

    fun navigateArchiveDir(internalPath: String) {
        archiveInternalPath = internalPath
        cursor = 0
        cursorPath = null
        selectedPaths = emptySet()
        refreshNonce++
    }

    /** Goes up one level and keeps the folder (or archive) you came from highlighted. */
    fun navigateUp(): Boolean {
        val from = if (inArchive) (archiveInternalPath.ifEmpty { archivePath }) else path
        return navigateUpInner().also { if (it) cursorPath = from }
    }

    private fun navigateUpInner(): Boolean {
        if (inArchive) {
            if (archiveInternalPath.isNotEmpty()) {
                val parent = if (archiveInternalPath.contains('/'))
                    archiveInternalPath.substringBeforeLast('/') else ""
                archiveInternalPath = parent
                cursor = 0
                selectedPaths = emptySet()
                refreshNonce++
                return true
            }
            archivePath = null
            archiveInternalPath = ""
            selectedPaths = emptySet()
            cursor = 0
            refreshNonce++
            return true
        }
        if (storage == StorageType.SAF) return false
        // Phone storage and each USB drive / SD card are their own top folder.
        val root = if (storage == StorageType.LOCAL) {
            com.shigarui.sorted.storage.StorageVolumes.rootFor(
                path, LocalStorage.defaultRoot(), com.shigarui.sorted.storage.StorageVolumes.volumes.value.map { it.path },
            )
        } else {
            "/"
        }
        val cleanCur = path.trimEnd('/').ifEmpty { "/" }
        val cleanRoot = root.trimEnd('/').ifEmpty { "/" }
        if (cleanCur == cleanRoot || cleanCur == "/") return false
        val parent = FilePaths.parent(cleanCur)
        if (storage == StorageType.LOCAL && !parent.startsWith(cleanRoot) && cleanCur.startsWith(cleanRoot)) {
            navigate(storage, cleanRoot)
            return true
        }
        navigate(storage, parent)
        return true
    }

    fun refresh() {
        refreshNonce++
    }
}

@Composable
fun FilesScreen(
    twoPane: Boolean,
    leftPane: PaneState,
    rightPane: PaneState,
    activePaneId: Int,
    onActivePaneChange: (Int) -> Unit,
    onOpenDrawer: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rules by App.repo.rulesFlow.collectAsState(initial = emptyList())
    val folderConfigs by App.repo.folderConfigsFlow.collectAsState(initial = emptyList())
    val bookmarks by App.repo.bookmarksFlow.collectAsState(initial = emptyList())
    val configMap = remember(folderConfigs) { folderConfigs.associateBy { it.folderKey } }

    /** Default sort, for folders that don't have their own. */
    var sortMode by remember { mutableStateOf(BrowserSort.of(App.prefs.sortMode)) }
    /** Bumped whenever a folder's own sort changes, so panes re-sort. */
    var folderSortNonce by remember { mutableIntStateOf(0) }
    fun sortFor(pane: PaneState): BrowserSort {
        if (pane.inArchive) return sortMode
        return App.prefs.folderSort(SortRuleEntity.folderKeyOf(pane.storage, pane.path))?.let { BrowserSort.of(it) } ?: sortMode
    }
    var foldersFirst by remember { mutableStateOf(App.prefs.foldersFirst) }
    var showHidden by remember { mutableStateOf(App.prefs.showHidden) }
    var stackedCompact by remember { mutableStateOf(App.prefs.stackedDualPaneOnCompact) }
    var collapsed by rememberMainBarCollapsed(CollapsedBars.FILES)

    // Dialog / modal states
    var contextEntry by remember { mutableStateOf<Pair<PaneState, FileEntry>?>(null) }
    var discFile by remember { mutableStateOf<File?>(null) }
    var ruleDraft by remember { mutableStateOf<Pair<SortRuleEntity, PaneState>?>(null) }
    var renameTarget by remember { mutableStateOf<Pair<PaneState, FileEntry>?>(null) }
    var deleteTargets by remember { mutableStateOf<Pair<PaneState, List<FileEntry>>?>(null) }
    var deleteProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    /** Files dragged from a source pane and dropped on the other one: ask Copy or Move. */
    var dropAsk by remember { mutableStateOf<Pair<PaneState, List<FileEntry>>?>(null) }
    var gameToolsFolder by remember { mutableStateOf<String?>(null) }
    var propsTarget by remember { mutableStateOf<FileEntry?>(null) }
    var showNewFolderFor by remember { mutableStateOf<PaneState?>(null) }
    var showNewFileFor by remember { mutableStateOf<PaneState?>(null) }
    var showFabMenu by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }

    val queueRows by TransferManager.queue.rows.collectAsState()
    val queueTransfer = queueRows.firstOrNull()
    var showQueue by remember { mutableStateOf(false) }
    LaunchedEffect(queueRows.isEmpty()) { if (queueRows.isEmpty()) showQueue = false }
    val clipboard by FileClipboard.state.collectAsState()
    val folderSizes by App.folderIndex.sizes.collectAsState()
    val folderBytesMap = remember(folderSizes) { folderSizes.mapValues { it.value.bytes } }

    // Refresh panes & toast whenever an App-scoped background transfer batch finishes
    LaunchedEffect(Unit) {
        TransferManager.events.collect { ev ->
            if (ev.message.isNotEmpty()) toast(ctx, ev.message)
            if (ev.affectedPaths.isNotEmpty()) {
                if (ev.message.isEmpty()) kotlinx.coroutines.delay(200)
                leftPane.refresh()
                rightPane.refresh()
            }
        }
    }

    val activePane = if (activePaneId == 0) leftPane else rightPane
    val oppositePane = if (activePaneId == 0) rightPane else leftPane

    val pagerState = rememberPagerState(initialPage = activePaneId.coerceIn(0, 1), pageCount = { 2 })
    LaunchedEffect(activePaneId) {
        val target = activePaneId.coerceIn(0, 1)
        if (pagerState.currentPage != target) {
            pagerState.animateScrollToPage(target)
        }
    }
    LaunchedEffect(twoPane, stackedCompact) {
        if (!twoPane && !stackedCompact) {
            val target = activePaneId.coerceIn(0, 1)
            if (pagerState.currentPage != target) {
                pagerState.scrollToPage(target)
            }
        }
    }
    LaunchedEffect(pagerState.settledPage) {
        if (!twoPane && !stackedCompact && pagerState.settledPage != activePaneId) {
            onActivePaneChange(pagerState.settledPage)
        }
    }

    fun hasFileAccess() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
    var hasAllFilesAccess by remember { mutableStateOf(hasFileAccess()) }
    DisposableEffect(ctx) {
        val lifecycle = (ctx as? androidx.activity.ComponentActivity)?.lifecycle
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && hasAllFilesAccess != hasFileAccess()) {
                hasAllFilesAccess = hasFileAccess()
                leftPane.refresh()
                rightPane.refresh()
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val shizukuStatus by ShizukuBridge.status.collectAsState()
    val builtInAdbStatus by BuiltInAdbManager.status.collectAsState()
    val safGrants by SafAndroidOverrides.grants.collectAsState()

    // Auto-refresh protected panes once Built-in Helper, Shizuku, or a SAF override updates
    LaunchedEffect(shizukuStatus, builtInAdbStatus, safGrants) {
        if (shizukuStatus == ShizukuStatus.READY || builtInAdbStatus == BuiltInAdbStatus.CONNECTED || safGrants.isNotEmpty()) {
            if (leftPane.storage == StorageType.LOCAL && ShizukuBridge.isProtectedAndroidDir(leftPane.path)) leftPane.refresh()
            if (rightPane.storage == StorageType.LOCAL && ShizukuBridge.isProtectedAndroidDir(rightPane.path)) rightPane.refresh()
        }
    }

    // Load panes whenever path/storage/refreshNonce/sort/foldersFirst/hidden changes
    LaunchedEffect(leftPane.storage, leftPane.path, leftPane.refreshNonce, leftPane.searchQuery, leftPane.searchEverywhere, leftPane.searchActive, leftPane.archivePath, leftPane.archiveInternalPath, sortMode, folderSortNonce, foldersFirst, showHidden) {
        leftPane.sort = sortFor(leftPane)
        loadPane(leftPane, leftPane.sort, showHidden, folderBytesMap, foldersFirst)
        if (leftPane.storage == StorageType.LOCAL && !leftPane.inArchive) App.prefs.leftPanePath = leftPane.path
    }
    LaunchedEffect(rightPane.storage, rightPane.path, rightPane.refreshNonce, rightPane.searchQuery, rightPane.searchEverywhere, rightPane.searchActive, rightPane.archivePath, rightPane.archiveInternalPath, sortMode, folderSortNonce, foldersFirst, showHidden) {
        rightPane.sort = sortFor(rightPane)
        loadPane(rightPane, rightPane.sort, showHidden, folderBytesMap, foldersFirst)
        if (rightPane.storage == StorageType.LOCAL && !rightPane.inArchive) App.prefs.rightPanePath = rightPane.path
    }

    // Re-sort panes live when sorting by Largest and folder sizes finish indexing
    // (not while files are marked, so marked rows don't jump around; it catches up once the marks are cleared)
    LaunchedEffect(folderBytesMap, sortMode, folderSortNonce, foldersFirst, leftPane.selectedPaths.isEmpty(), rightPane.selectedPaths.isEmpty()) {
        for (pane in listOf(leftPane, rightPane)) {
            if (pane.sort == BrowserSort.LARGEST && pane.entries.isNotEmpty() && pane.selectedPaths.isEmpty()) {
                pane.entries = FilePaths.sortEntries(pane.entries, pane.sort, showHidden, folderBytesMap, foldersFirst)
            }
        }
    }

    fun installPackage(entry: FileEntry) = TransferManager.enqueue(ctx, InstallJob(entry))

    fun pasteClipboardInto(targetPane: PaneState) {
        if (targetPane.inArchive) return
        val clip = FileClipboard.state.value ?: return
        TransferManager.enqueue(
            ctx = ctx,
            request = TransferJobRequest(
                files = clip.items,
                destStorage = targetPane.storage,
                destPath = targetPane.path,
                action = clip.action,
                conflict = ConflictPolicy.RENAME,
            ),
        )
        if (clip.isCut) FileClipboard.clear()
        toast(ctx, "${if (clip.isCut) "Moving" else "Copying"} ${clip.items.size} item(s) into ${FilePaths.name(targetPane.path)}")
    }

    fun zipSelection(pane: PaneState, files: List<FileEntry>) {
        if (files.isEmpty()) return
        val single = files.singleOrNull()
        val wanted = when {
            single == null -> "archive.zip"
            single.isDir -> "${single.name}.zip"
            else -> "${FilePaths.baseName(single.name)}.zip"
        }
        if (pane.inArchive) return
        val dir = pane.path
        pane.selectedPaths = emptySet()
        scope.launch {
            val zipName = withContext(Dispatchers.IO) { FilePaths.nextAvailableName(wanted) { File(dir, it).exists() } }
            TransferManager.enqueue(ctx, ZipJobRequest(files.map { it.path }, File(dir, zipName).absolutePath))
        }
    }

    fun transferToOtherPane(sourcePane: PaneState, files: List<FileEntry>, action: RuleAction) {
        val targetPane = if (sourcePane.id == 0) rightPane else leftPane
        if (sourcePane.inArchive || targetPane.inArchive) return
        sourcePane.selectedPaths = emptySet()
        TransferManager.enqueue(
            ctx = ctx,
            request = TransferJobRequest(
                files = files,
                destStorage = targetPane.storage,
                destPath = targetPane.path,
                action = action,
                conflict = ConflictPolicy.RENAME,
            ),
        )
    }

    // --- Handheld controls (Files level): panes, Places, tools, actions, quick access and B
    var selectionMenu by remember { mutableStateOf<PaneState?>(null) }
    var extractAsk by remember { mutableStateOf<PaneState?>(null) }
    var bulk by remember { mutableStateOf<Pair<PaneState, List<File>>?>(null) }
    var powerRename by remember { mutableStateOf<Pair<PaneState, List<File>>?>(null) }
    var reviewTransfer by remember { mutableStateOf<ReviewRequest?>(null) }
    var showQuickAccess by remember { mutableStateOf(false) }
    var showControllerGuide by remember { mutableStateOf(false) }
    val curActiveId by rememberUpdatedState(activePaneId)
    val curPaneChange by rememberUpdatedState(onActivePaneChange)
    val curOpenDrawer by rememberUpdatedState(onOpenDrawer)
    LaunchedEffect(Unit) {
        Controller.commands.collect { cmd ->
            val pane = if (curActiveId == 0) leftPane else rightPane
            when (cmd) {
                Cmd.L -> curPaneChange(0)
                Cmd.R -> curPaneChange(1)
                // Side panels are on the triggers; the D-pad and left stick only move inside the panel.
                Cmd.L2 -> curOpenDrawer()
                Cmd.R2 -> showSortMenu = !showSortMenu
                Cmd.SELECT -> showQuickAccess = true
                Cmd.Y -> if (pane.selectedPaths.isNotEmpty()) selectionMenu = pane
                    else pane.cursorEntry()?.let { contextEntry = pane to it }
                Cmd.B -> when {
                    pane.searchActive -> {
                        if (pane.searchQuery.isNotBlank()) App.prefs.addRecentSearch(pane.searchQuery)
                        pane.searchQuery = ""
                        pane.searchActive = false
                    }
                    pane.selectedPaths.isNotEmpty() -> pane.selectedPaths = emptySet()
                    pane.navigateUp() -> {}
                    else -> toast(ctx, "This is the top folder. Press ← for Places.")
                }
                else -> {}
            }
        }
    }
    bulk?.let { (pane, files) ->
        BulkRenameDialog(files, close = { bulk = null }) {
            pane.selectedPaths = emptySet()
            leftPane.refresh()
            rightPane.refresh()
        }
    }
    powerRename?.let { (pane, files) ->
        PowerRenameDialog(files, close = { powerRename = null }) {
            pane.selectedPaths = emptySet()
            leftPane.refresh()
            rightPane.refresh()
        }
    }
    /** One item gets the simple name box, several get Bulk rename. */
    fun renameSelected(pane: PaneState, files: List<FileEntry>) {
        val one = files.singleOrNull()
        if (one != null) renameTarget = pane to one else if (canRename(files)) bulk = pane to files.map { File(it.path) }
    }
    fun extractSelected(pane: PaneState, archives: List<FileEntry>, dest: String) {
        val jobs = extractJobsFor(archives, dest)
        jobs.forEach { TransferManager.enqueue(ctx, it) }
        pane.selectedPaths = emptySet()
        toast(ctx, "Extracting ${jobs.size} archive(s) into ${FilePaths.name(dest)}")
    }
    extractAsk?.let { pane ->
        val archives = extractableArchives(pane.entries.filter { it.path in pane.selectedPaths })
        val otherPane = if (pane.id == 0) rightPane else leftPane
        ExtractDialog(
            names = archives.map { it.name },
            here = FilePaths.name(pane.path),
            other = if (otherPane.storage == StorageType.LOCAL && !otherPane.inArchive && otherPane.path != pane.path)
                "Pane ${otherPane.id + 1}: ${FilePaths.name(otherPane.path)}" else null,
            onHere = { extractAsk = null; extractSelected(pane, archives, pane.path) },
            onOther = { extractAsk = null; extractSelected(pane, archives, otherPane.path) },
            onDismiss = { extractAsk = null },
        )
    }
    selectionMenu?.let { pane ->
        val files = pane.entries.filter { it.path in pane.selectedPaths }
        if (pane.inArchive) {
            AlertDialog(onDismissRequest = { selectionMenu = null },
                title = { Text("Extract marked files") },
                text = { Text("Extract " + files.size + " entries next to the archive? Existing files will be kept.") },
                confirmButton = { TextButton(onClick = {
                    pane.archivePath?.let { path ->
                        TransferManager.enqueue(ctx, ExtractJobRequest(path, File(path).parent!!, entries = files.map { it.path }))
                    }
                    pane.selectedPaths = emptySet()
                    selectionMenu = null
                }) { Text("Extract") } },
                dismissButton = { TextButton(onClick = { selectionMenu = null }) { Text("Cancel") } })
            return@let
        }
        val other = if (pane.id == 0) 2 else 1
        val otherPane = if (pane.id == 0) rightPane else leftPane
        val archives = extractableArchives(files)
        fun extractTo(dest: String) {
            selectionMenu = null
            extractSelected(pane, archives, dest)
        }
        SelectionActionsDialog(
            count = files.size, otherPaneNumber = other,
            archiveCount = archives.size,
            onExtractHere = if (archives.isNotEmpty() && pane.storage == StorageType.LOCAL) ({ extractTo(pane.path) }) else null,
            onExtractToOther = if (archives.isNotEmpty() && otherPane.storage == StorageType.LOCAL && !otherPane.inArchive)
                ({ extractTo(otherPane.path) }) else null,
            canZip = pane.storage == StorageType.LOCAL && !pane.inArchive,
            onRename = if (canRename(files)) ({ selectionMenu = null; renameSelected(pane, files) }) else null,
            allSelected = pane.entries.isNotEmpty() && pane.entries.all { it.path in pane.selectedPaths },
            onCopy = { selectionMenu = null; reviewTransfer = ReviewRequest(pane, files, RuleAction.COPY, if (pane.id == 0) rightPane else leftPane) },
            onMove = { selectionMenu = null; reviewTransfer = ReviewRequest(pane, files, RuleAction.MOVE, if (pane.id == 0) rightPane else leftPane) },
            onCut = { selectionMenu = null; FileClipboard.cut(files); pane.selectedPaths = emptySet(); toast(ctx, "Cut ${files.size} item(s): go to a folder and paste") },
            onZip = { selectionMenu = null; zipSelection(pane, files) },
            onDelete = { selectionMenu = null; deleteTargets = pane to files },
            onToggleAll = {
                val all = pane.entries.isNotEmpty() && pane.entries.all { it.path in pane.selectedPaths }
                pane.selectedPaths = if (all) emptySet() else pane.entries.map { it.path }.toSet()
            },
            onClear = { selectionMenu = null; pane.selectedPaths = emptySet() },
            onActions = files.singleOrNull()?.let { file ->
                ({ selectionMenu = null; pane.selectedPaths = emptySet(); contextEntry = pane to file })
            },
            onDismiss = { selectionMenu = null },
        )
    }
    reviewTransfer?.let { req ->
        ReviewTransferDialog(
            verb = if (req.action == RuleAction.MOVE) "Move" else "Copy",
            count = req.files.size,
            destLabel = "Pane ${req.target.id + 1} · ${req.target.storage.label} · ${req.destPath}",
            onConfirm = {
                reviewTransfer = null
                // Check nothing changed while the review was open
                val paths = req.source.entries.mapTo(hashSetOf()) { it.path }
                val stillThere = !req.source.inArchive && !req.target.inArchive && req.files.all { it.path in paths }
                when {
                    req.target.path != req.destPath || req.target.storage != req.destStorage ->
                        toast(ctx, "Pane ${req.target.id + 1} changed folder, so nothing was copied. Check and try again.")
                    !stillThere -> toast(ctx, "Some files are no longer here, so nothing was copied.")
                    else -> transferToOtherPane(req.source, req.files, req.action)
                }
            },
            onDismiss = { reviewTransfer = null },
        )
    }
    val openGameTools: () -> Unit = {
        showQuickAccess = false
        showSortMenu = false
        showFabMenu = false
        if (activePane.storage == StorageType.LOCAL && !activePane.inArchive) {
            gameToolsFolder = activePane.path
        } else {
            toast(ctx, "Open a folder on this device, SD card or USB drive outside an archive for Game Tools.")
        }
    }
    if (showQuickAccess) {
        QuickAccessDialog(
            onQueue = if (queueRows.isEmpty()) null else ({ showQuickAccess = false; showQueue = true }),
            onGameTools = openGameTools,
            onDuplicates = { showQuickAccess = false; UiRequests.showDuplicates = true },
            onPowerRename = if (activePane.storage == StorageType.LOCAL && !activePane.inArchive &&
                !ShizukuBridge.isProtectedAndroidDir(activePane.path)) ({
                showQuickAccess = false
                val marked = activePane.entries.filter { it.path in activePane.selectedPaths }
                val targets = (if (marked.isNotEmpty()) marked else activePane.entries.filter { !it.isDir })
                    .map { File(it.path) }
                if (targets.isNotEmpty()) powerRename = activePane to targets
            }) else null,
            onCreateFolder = if (!activePane.inArchive) ({
                showQuickAccess = false; showNewFolderFor = activePane
            }) else null,
            otherPaneNumber = if (activePaneId == 0) 2 else 1,
            onGuide = { showQuickAccess = false; showControllerGuide = true },
            onSearch = { showQuickAccess = false; activePane.searchActive = true },
            onSort = { showQuickAccess = false; showSortMenu = true },
            onSwitchPane = { showQuickAccess = false; onActivePaneChange(if (activePaneId == 0) 1 else 0) },
            onPlaces = { showQuickAccess = false; onOpenDrawer() },
            onTab = { showQuickAccess = false; UiRequests.tab = it },
            onTrash = { showQuickAccess = false; UiRequests.showTrash = true },
            onExitApp = { showQuickAccess = false; (ctx as? android.app.Activity)?.finishAffinity() },
            onDismiss = { showQuickAccess = false },
        )
    }
    if (showControllerGuide) ControllerGuideDialog { showControllerGuide = false }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Top bar: Menu (folder tree & tools), title, sort/hidden/dual-pane actions
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = if (collapsed) 0.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(Icons.Filled.Menu, "Folder tree & menu", tint = Pal.Text)
                }
                Column(Modifier.weight(1f)) {
                    if (!collapsed) Text("Sorted", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(
                        if (activePane.inArchive) {
                            val archName = FilePaths.name(activePane.archivePath!!)
                            if (activePane.archiveInternalPath.isEmpty()) "📦 $archName"
                            else "📦 $archName / ${activePane.archiveInternalPath}"
                        } else {
                            "${activePane.storage.label} · ${FilePaths.name(activePane.path)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { activePane.searchActive = !activePane.searchActive }) {
                    Icon(Icons.Filled.Search, "Search", tint = if (activePane.searchActive) Pal.RustLight else Pal.Silver)
                }
                if (!twoPane) {
                    IconButton(onClick = {
                        stackedCompact = !stackedCompact
                        App.prefs.stackedDualPaneOnCompact = stackedCompact
                    }) {
                        Icon(
                            Icons.Filled.ViewAgenda,
                            "Toggle split panes",
                            tint = if (stackedCompact) Pal.RustLight else Pal.Silver,
                        )
                    }
                }
                IconButton(onClick = { showSortMenu = true }) {
                    Icon(Icons.AutoMirrored.Filled.Sort, "Sort & options", tint = Pal.Silver)
                }
                BarToggle(collapsed, "file headers") { collapsed = !collapsed }
            }

            // Sort & tools panel (R2) — rendered as a popup pinned to the top-end corner
            if (showSortMenu) {
                androidx.compose.ui.window.Popup(
                    alignment = Alignment.TopStart,
                    onDismissRequest = { showSortMenu = false },
                ) {
                    Box(Modifier.fillMaxSize().clickable(
                        indication = null,
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    ) { showSortMenu = false }) {
                        Surface(
                            color = Pal.Sheet,
                            shadowElevation = 8.dp,
                            shape = RoundedCornerShape(bottomStart = 12.dp),
                            modifier = Modifier.align(Alignment.TopEnd).widthIn(max = 320.dp)
                                .windowInsetsPadding(WindowInsets.statusBars)
                                .clickable(enabled = false, onClick = {}),
                        ) {
                        var menuCursor by remember { mutableIntStateOf(0) }
                        val menuActions = remember { mutableListOf<() -> Unit>() }
                        val menuScrollState = rememberScrollState()
                        LaunchedEffect(Unit) {
                            Controller.commands.collect { cmd ->
                                when (cmd) {
                                    Cmd.UP -> menuCursor = (menuCursor - 1).coerceAtLeast(0)
                                    Cmd.DOWN -> menuCursor = (menuCursor + 1).coerceAtMost(menuActions.lastIndex.coerceAtLeast(0))
                                    Cmd.A -> menuActions.getOrNull(menuCursor)?.invoke()
                                    Cmd.B, Cmd.R2 -> showSortMenu = false
                                    else -> {}
                                }
                            }
                        }
                        Column(Modifier.verticalScroll(menuScrollState).padding(vertical = 4.dp)) {
                        var idx = 0
                        menuActions.clear()
                        @Composable fun SortItem(
                            label: @Composable () -> Unit,
                            leadingIcon: (@Composable () -> Unit)? = null,
                            enabled: Boolean = true,
                            onClick: () -> Unit,
                        ) {
                            if (!enabled) {
                                DropdownMenuItem(enabled = false, text = label, onClick = {})
                                return
                            }
                            val myIdx = idx++
                            menuActions.add(onClick)
                            val bg = if (menuCursor == myIdx) Pal.BlueLight.copy(alpha = 0.18f) else Color.Transparent
                            DropdownMenuItem(
                                modifier = Modifier.background(bg),
                                leadingIcon = leadingIcon,
                                text = label,
                                onClick = onClick,
                            )
                        }
                            if (!activePane.inArchive) {
                                SortItem(
                                    leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null, tint = Pal.Gold) },
                                    label = { Text("Create folder") },
                                    onClick = { showSortMenu = false; showNewFolderFor = activePane },
                                )
                            }
                            SortItem(
                                leadingIcon = { Icon(Icons.Filled.SportsEsports, null, tint = Pal.BlueLight) },
                                label = { Text("Game Tools") },
                                onClick = { showSortMenu = false; openGameTools() },
                            )
                            SortItem(
                                leadingIcon = { Icon(Icons.Filled.ContentCopy, null, tint = Pal.BlueLight) },
                                label = { Text("Find duplicates") },
                                onClick = { showSortMenu = false; UiRequests.showDuplicates = true },
                            )
                            if (activePane.storage == StorageType.LOCAL && !activePane.inArchive &&
                                !ShizukuBridge.isProtectedAndroidDir(activePane.path)) {
                                SortItem(
                                    leadingIcon = { Icon(Icons.Filled.DriveFileRenameOutline, null, tint = Pal.BlueLight) },
                                    label = { Text("Power Rename") },
                                    onClick = {
                                        showSortMenu = false
                                        val marked = activePane.entries.filter { it.path in activePane.selectedPaths }
                                        val targets = (if (marked.isNotEmpty()) marked else activePane.entries.filter { !it.isDir })
                                            .map { File(it.path) }
                                        if (targets.isNotEmpty()) powerRename = activePane to targets
                                    },
                                )
                            }
                            SortItem(
                                label = { Text(if (collapsed) "Expand file headers" else "Collapse file headers") },
                                onClick = { showSortMenu = false; collapsed = !collapsed },
                            )
                            val activeKey = SortRuleEntity.folderKeyOf(activePane.storage, activePane.path)
                            val ownSort = if (activePane.inArchive) null else App.prefs.folderSort(activeKey)?.let { BrowserSort.of(it) }
                            val shownSort = ownSort ?: sortMode
                            SortItem(
                                enabled = false,
                                label = {
                                    Text(
                                        if (activePane.inArchive) "Sort (default)" else "Sort this folder",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Pal.BlueLight,
                                    )
                                },
                                onClick = {},
                            )
                            BrowserSort.entries.forEach { s ->
                                SortItem(
                                    label = { Text(if (shownSort == s) "✓ ${s.label}" else s.label) },
                                    onClick = {
                                        if (activePane.inArchive) {
                                            sortMode = s
                                            App.prefs.sortMode = s.index
                                        } else {
                                            App.prefs.setFolderSort(activeKey, s.index)
                                            folderSortNonce++
                                        }
                                        showSortMenu = false
                                    },
                                )
                            }
                            if (ownSort != null) {
                                SortItem(
                                    label = { Text("Use the default here (${sortMode.label})") },
                                    onClick = {
                                        App.prefs.setFolderSort(activeKey, null)
                                        folderSortNonce++
                                        showSortMenu = false
                                    },
                                )
                                if (ownSort != sortMode) {
                                    SortItem(
                                        label = { Text("Make ${ownSort.label} the default") },
                                        onClick = {
                                            sortMode = ownSort
                                            App.prefs.sortMode = ownSort.index
                                            App.prefs.setFolderSort(activeKey, null)
                                            folderSortNonce++
                                            showSortMenu = false
                                        },
                                    )
                                }
                            }
                            HorizontalDivider()
                            SortItem(
                                label = { Text(if (foldersFirst) "✓ Folders first" else "Folders first (mixed A–Z)") },
                                onClick = {
                                    foldersFirst = !foldersFirst
                                    App.prefs.foldersFirst = foldersFirst
                                    showSortMenu = false
                                },
                            )
                            SortItem(
                                label = { Text(if (showHidden) "✓ Show hidden files" else "Show hidden files") },
                                onClick = {
                                    showHidden = !showHidden
                                    App.prefs.showHidden = showHidden
                                    showSortMenu = false
                                },
                            )
                            if (!activePane.inArchive) {
                                val isStart = App.prefs.startFolder(activePane.id) == (activePane.storage to activePane.path)
                                SortItem(
                                    label = {
                                        Text(
                                            (if (isStart) "✓ Opens here on start" else "Open here on start") + " (Pane ${activePane.id + 1})"
                                        )
                                    },
                                    onClick = {
                                        showSortMenu = false
                                        if (isStart) {
                                            App.prefs.setStartFolder(activePane.id, null)
                                            toast(ctx, "Pane ${activePane.id + 1} opens where you left off")
                                        } else {
                                            App.prefs.setStartFolder(activePane.id, activePane.storage, activePane.path)
                                            toast(ctx, "Pane ${activePane.id + 1} opens ${FilePaths.name(activePane.path)} when Sorted starts")
                                        }
                                    },
                                )
                            }
                            SortItem(
                                label = { Text("Select all in this pane") },
                                onClick = {
                                    showSortMenu = false
                                    activePane.selectedPaths = activePane.entries.map { it.path }.toSet()
                                },
                            )
                            SortItem(
                                label = { Text("Re-index folder sizes") },
                                onClick = {
                                    showSortMenu = false
                                    App.folderIndex.indexFolders(activePane.entries, force = true)
                                    toast(ctx, "Indexing folder sizes…")
                                },
                            )
                        }
                    }
                    }
                }
            }

            // Live byte-accurate transfer progress banner (survives rotations & tab switches)
            queueTransfer?.let { q ->
                val title = "Queue (${queueRows.size}) · ${q.phase.label} · ${q.title}"
                val prog = q.progress
                val running = q.phase == com.shigarui.sorted.storage.QueuePhase.RUNNING
                val animatedFraction by animateFloatAsState(
                    targetValue = prog.fraction,
                    label = "transfer_progress",
                )
                GlassCard(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    onClick = { showQueue = !showQueue },
                    padding = PaddingValues(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleSmall,
                            color = Pal.RustLight,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            if (prog.isIndeterminate) prog.phase.ifBlank { prog.currentName } else "${prog.percent}%",
                            style = MaterialTheme.typography.titleSmall,
                            color = Pal.BlueLight,
                        )
                        Icon(if (showQueue) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            "Transfer queue", tint = Pal.BlueLight)
                    }
                    Spacer(Modifier.height(6.dp))
                    GradientProgress(
                        fraction = animatedFraction,
                        indeterminate = running && prog.isIndeterminate,
                    )
                    Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            prog.phase.ifBlank { prog.currentName },
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val stats = buildList {
                            if (prog.totalBytes > 0L) {
                                add("${FilePaths.humanSize(prog.bytesDone)} / ${FilePaths.humanSize(prog.totalBytes)}")
                            }
                            if (prog.totalItems > 1) {
                                add("${prog.doneItems}/${prog.totalItems} files")
                            }
                            val spd = FilePaths.humanSpeed(prog.bytesPerSec)
                            if (running && spd.isNotEmpty()) add(spd)
                        }.joinToString(" · ")
                        if (stats.isNotEmpty()) {
                            Text(stats, style = MaterialTheme.typography.labelSmall, color = Pal.Silver, maxLines = 1)
                        }
                    }
                }
            }

            if (showQueue && queueRows.isNotEmpty()) {
                Box(Modifier.fillMaxWidth()) { TransferDropdown(queueRows) { showQueue = false } }
            }

            // Persistent Cut / Copy Clipboard Banner (navigate up or anywhere, then tap Paste Here)
            clipboard?.takeUnless { activePane.inArchive }?.let { clip ->
                GlassCard(
                    selected = true,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    padding = PaddingValues(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            if (clip.isCut) Icons.Filled.ContentCut else Icons.Filled.ContentCopy,
                            null,
                            tint = Pal.RustLight,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                clip.summary,
                                style = MaterialTheme.typography.titleSmall,
                                color = Pal.Text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Navigate to any folder, then paste into ${FilePaths.name(activePane.path)}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        AccentButton("Paste Here", icon = Icons.Filled.ContentPaste) {
                            pasteClipboardInto(activePane)
                        }
                        IconButton(onClick = { FileClipboard.clear() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Filled.Close, "Clear clipboard", tint = Pal.Silver, modifier = Modifier.size(17.dp))
                        }
                    }
                }
            }

            // Permission callout on Android 11+ if All Files Access isn't granted yet
            if (!hasAllFilesAccess && Build.VERSION.SDK_INT >= 30) {
                GlassCard(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    padding = PaddingValues(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("All Files Access needed", style = MaterialTheme.typography.titleSmall, color = Pal.Gold)
                            Text("Grant storage permission so Sorted can browse & auto-sort your folders.", style = MaterialTheme.typography.bodySmall)
                        }
                        AccentButton("Grant") {
                            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                data = Uri.parse("package:${ctx.packageName}")
                            }
                            runCatching { ctx.startActivity(intent) }
                                .onFailure { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                        }
                    }
                }
            }

            // Compact Pane 1 / Pane 2 switcher when not showing both simultaneously
            if (!twoPane && !stackedCompact) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PaneSwitchChip(
                        label = "Pane 1: ${FilePaths.name(leftPane.path)}",
                        storage = leftPane.storage,
                        active = activePaneId == 0,
                        modifier = Modifier.weight(1f),
                        onClick = { onActivePaneChange(0) },
                    )
                    PaneSwitchChip(
                        label = "Pane 2: ${FilePaths.name(rightPane.path)}",
                        storage = rightPane.storage,
                        active = activePaneId == 1,
                        modifier = Modifier.weight(1f),
                        onClick = { onActivePaneChange(1) },
                    )
                }
            }

            // Main browser area: side-by-side (>=720dp), vertical stack (compact split), or single active pane
            if (twoPane) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        FilePaneView(
                            collapsed = collapsed,
                            pane = leftPane,
                            isActive = activePaneId == 0,
                            sortMenuOpen = showSortMenu,
                            rules = rules,
                            configMap = configMap,
                            onFocus = { onActivePaneChange(0) },
                            onActions = { entry -> contextEntry = leftPane to entry },
                            onCopySelectedToOther = { files -> transferToOtherPane(leftPane, files, RuleAction.COPY) },
                            onMoveSelectedToOther = { files -> transferToOtherPane(leftPane, files, RuleAction.MOVE) },
                            onDeleteSelected = { files -> deleteTargets = leftPane to files },
                            onZipSelected = { files -> zipSelection(leftPane, files) },
                            onSelectionMenu = { selectionMenu = leftPane },
                            onRenameSelected = { files -> renameSelected(leftPane, files) },
                            onExtractSelected = { if (leftPane.inArchive) selectionMenu = leftPane else extractAsk = leftPane },
                            dragEnabled = true,
                            onDropFromOther = { files -> dropAsk = rightPane to files },
                            onRunFolderRules = {
                                scope.launch {
                                    val key = SortRuleEntity.folderKeyOf(leftPane.storage, leftPane.path)
                                    val res = App.executor.runAll(onlyFolderKey = key, dryRun = false)
                                    leftPane.refresh()
                                    rightPane.refresh()
                                    toast(ctx, res.shortText())
                                }
                            },
                        )
                    }
                    VerticalDivider(color = Color.White.copy(alpha = 0.10f))
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        FilePaneView(
                            collapsed = collapsed,
                            pane = rightPane,
                            isActive = activePaneId == 1,
                            sortMenuOpen = showSortMenu,
                            rules = rules,
                            configMap = configMap,
                            onFocus = { onActivePaneChange(1) },
                            onActions = { entry -> contextEntry = rightPane to entry },
                            onCopySelectedToOther = { files -> transferToOtherPane(rightPane, files, RuleAction.COPY) },
                            onMoveSelectedToOther = { files -> transferToOtherPane(rightPane, files, RuleAction.MOVE) },
                            onDeleteSelected = { files -> deleteTargets = rightPane to files },
                            onZipSelected = { files -> zipSelection(rightPane, files) },
                            onSelectionMenu = { selectionMenu = rightPane },
                            onRenameSelected = { files -> renameSelected(rightPane, files) },
                            onExtractSelected = { if (rightPane.inArchive) selectionMenu = rightPane else extractAsk = rightPane },
                            dragEnabled = true,
                            onDropFromOther = { files -> dropAsk = leftPane to files },
                            onRunFolderRules = {
                                scope.launch {
                                    val key = SortRuleEntity.folderKeyOf(rightPane.storage, rightPane.path)
                                    val res = App.executor.runAll(onlyFolderKey = key, dryRun = false)
                                    leftPane.refresh()
                                    rightPane.refresh()
                                    toast(ctx, res.shortText())
                                }
                            },
                        )
                    }
                }
            } else if (stackedCompact) {
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        FilePaneView(
                            collapsed = collapsed,
                            pane = leftPane,
                            isActive = activePaneId == 0,
                            sortMenuOpen = showSortMenu,
                            rules = rules,
                            configMap = configMap,
                            onFocus = { onActivePaneChange(0) },
                            onActions = { entry -> contextEntry = leftPane to entry },
                            onCopySelectedToOther = { files -> transferToOtherPane(leftPane, files, RuleAction.COPY) },
                            onMoveSelectedToOther = { files -> transferToOtherPane(leftPane, files, RuleAction.MOVE) },
                            onDeleteSelected = { files -> deleteTargets = leftPane to files },
                            onZipSelected = { files -> zipSelection(leftPane, files) },
                            onSelectionMenu = { selectionMenu = leftPane },
                            onRenameSelected = { files -> renameSelected(leftPane, files) },
                            onExtractSelected = { if (leftPane.inArchive) selectionMenu = leftPane else extractAsk = leftPane },
                            dragEnabled = true,
                            onDropFromOther = { files -> dropAsk = rightPane to files },
                            onRunFolderRules = {
                                scope.launch {
                                    val res = App.executor.runAll(onlyFolderKey = SortRuleEntity.folderKeyOf(leftPane.storage, leftPane.path))
                                    leftPane.refresh(); rightPane.refresh(); toast(ctx, res.shortText())
                                }
                            },
                        )
                    }
                    HorizontalDivider(color = Pal.RustLight.copy(alpha = 0.4f))
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        FilePaneView(
                            collapsed = collapsed,
                            pane = rightPane,
                            isActive = activePaneId == 1,
                            sortMenuOpen = showSortMenu,
                            rules = rules,
                            configMap = configMap,
                            onFocus = { onActivePaneChange(1) },
                            onActions = { entry -> contextEntry = rightPane to entry },
                            onCopySelectedToOther = { files -> transferToOtherPane(rightPane, files, RuleAction.COPY) },
                            onMoveSelectedToOther = { files -> transferToOtherPane(rightPane, files, RuleAction.MOVE) },
                            onDeleteSelected = { files -> deleteTargets = rightPane to files },
                            onZipSelected = { files -> zipSelection(rightPane, files) },
                            onSelectionMenu = { selectionMenu = rightPane },
                            onRenameSelected = { files -> renameSelected(rightPane, files) },
                            onExtractSelected = { if (rightPane.inArchive) selectionMenu = rightPane else extractAsk = rightPane },
                            dragEnabled = true,
                            onDropFromOther = { files -> dropAsk = leftPane to files },
                            onRunFolderRules = {
                                scope.launch {
                                    val res = App.executor.runAll(onlyFolderKey = SortRuleEntity.folderKeyOf(rightPane.storage, rightPane.path))
                                    leftPane.refresh(); rightPane.refresh(); toast(ctx, res.shortText())
                                }
                            },
                        )
                    }
                }
            } else {
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { page ->
                    val pane = if (page == 0) leftPane else rightPane
                    val other = if (page == 0) rightPane else leftPane
                    Box(Modifier.fillMaxSize()) {
                        FilePaneView(
                            collapsed = collapsed,
                            pane = pane,
                            isActive = page == activePaneId,
                            sortMenuOpen = showSortMenu,
                            rules = rules,
                            configMap = configMap,
                            onFocus = { if (activePaneId != page) onActivePaneChange(page) },
                            onActions = { entry -> contextEntry = pane to entry },
                            onCopySelectedToOther = { files -> transferToOtherPane(pane, files, RuleAction.COPY) },
                            onMoveSelectedToOther = { files -> transferToOtherPane(pane, files, RuleAction.MOVE) },
                            onDeleteSelected = { files -> deleteTargets = pane to files },
                            onZipSelected = { files -> zipSelection(pane, files) },
                            onSelectionMenu = { selectionMenu = pane },
                            onRenameSelected = { files -> renameSelected(pane, files) },
                            onExtractSelected = { if (pane.inArchive) selectionMenu = pane else extractAsk = pane },
                            onRunFolderRules = {
                                scope.launch {
                                    val res = App.executor.runAll(onlyFolderKey = SortRuleEntity.folderKeyOf(pane.storage, pane.path))
                                    pane.refresh(); other.refresh(); toast(ctx, res.shortText())
                                }
                            },
                        )
                    }
                }
            }
        }

        // FAB (+) menu for New Folder, New File, New Rule in this folder
        if (!activePane.inArchive) Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            FloatingActionButton(
                onClick = { showFabMenu = true },
                containerColor = Pal.Rust,
                contentColor = Color.White,
            ) {
                Icon(Icons.Filled.Add, "Create")
            }
            DropdownMenu(expanded = showFabMenu, onDismissRequest = { showFabMenu = false }, containerColor = Pal.Sheet) {
                clipboard?.let { clip ->
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Filled.ContentPaste, null, tint = Pal.Mint) },
                        text = { Text("Paste Here (${clip.items.size} ${if (clip.isCut) "cut" else "copied"})") },
                        onClick = {
                            showFabMenu = false
                            pasteClipboardInto(activePane)
                        },
                    )
                }
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Filled.AutoFixHigh, null, tint = Pal.RustLight) },
                    text = { Text("New Auto-Sort Rule here") },
                    onClick = {
                        showFabMenu = false
                        val nextPrio = (rules.maxOfOrNull { it.priority } ?: 0) + 10
                        val draft = RuleFactory.blankRule(
                            sourceType = activePane.storage,
                            sourcePath = activePane.path,
                            destType = oppositePane.storage,
                            destPath = oppositePane.path,
                            nextPriority = nextPrio,
                        )
                        ruleDraft = draft to activePane
                    },
                )
                if (activePane.storage == StorageType.LOCAL && !activePane.inArchive) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Filled.SportsEsports, null, tint = Pal.BlueLight) },
                        text = { Text("Game tools…") },
                        onClick = openGameTools,
                    )
                }
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null, tint = Pal.Gold) },
                    text = { Text("New Folder") },
                    onClick = { showFabMenu = false; showNewFolderFor = activePane },
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.NoteAdd, null, tint = Pal.BlueLight) },
                    text = { Text("New Empty File") },
                    onClick = { showFabMenu = false; showNewFileFor = activePane },
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Filled.BookmarkAdd, null, tint = Pal.Mint) },
                    text = { Text("Bookmark Current Folder") },
                    onClick = {
                        showFabMenu = false
                        scope.launch {
                            App.repo.addBookmark(FilePaths.name(activePane.path), activePane.storage, activePane.path)
                            toast(ctx, "Bookmarked ${FilePaths.name(activePane.path)}")
                        }
                    },
                )
            }
        }
    }

    // --- Long-press File Action Dialog ("If That, Then This" + Solid Explorer operations)
    discFile?.let { file ->
        DiscDialog(file, close = { discFile = null }) { action, preset ->
            discFile = null
            TransferManager.enqueue(ctx, DiscJob(file, action, preset))
        }
    }
    contextEntry?.let { (pane, entry) ->
        val other = if (pane.id == 0) rightPane else leftPane
        AlertDialog(
            onDismissRequest = { contextEntry = null },
            containerColor = Pal.Sheet,
            title = {
                Column {
                    Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (entry.isDir) "Folder · ${entry.storage.label}" else "${FilePaths.humanSize(entry.size)} · ${entry.kind.label}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (pane.inArchive) {
                        ActionRow(Icons.Filled.FolderZip, "Extract next to archive") {
                            contextEntry = null
                            pane.archivePath?.let { path ->
                                TransferManager.enqueue(ctx, ExtractJobRequest(path, File(path).parent!!, entries = listOf(entry.path)))
                            }
                        }
                    } else {
                    if (!entry.isDir && !pane.inArchive && entry.storage == StorageType.LOCAL &&
                        entry.ext.lowercase() in setOf("iso", "chd", "cue", "bin")) {
                        ActionRow(Icons.Filled.Album, "Disc tools") {
                            contextEntry = null
                            discFile = File(entry.path)
                        }
                    }
                    if (!entry.isDir && ApkInstaller.isInstallable(entry.name)) {
                        AccentButton(
                            text = if (ApkInstaller.isSplitBundle(entry.name)) "Install App Bundle" else "Install App",
                            icon = Icons.Filled.Android,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            contextEntry = null
                            installPackage(entry)
                        }
                    }
                    if (!entry.isDir) {
                        AccentButton(
                            text = "Create Auto-Sort Rule from this file",
                            icon = Icons.Filled.AutoFixHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            contextEntry = null
                            val nextPrio = (rules.maxOfOrNull { it.priority } ?: 0) + 10
                            val draft = RuleFactory.fromSampleFile(
                                sample = entry,
                                suggestedDestType = other.storage,
                                suggestedDestPath = other.path,
                                suggestedDestLabel = FilePaths.name(other.path),
                                nextPriority = nextPrio,
                            )
                            ruleDraft = (if (entry.storage == StorageType.SAF) draft.copy(sourcePath = pane.path) else draft) to pane
                        }
                        Text(
                            "If .${entry.ext.ifEmpty { "file" }} lands in ${FilePaths.name(FilePaths.parent(entry.path))} → move to ${FilePaths.name(other.path)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    }

                    ActionRow(Icons.Filled.ContentCut, "Cut (Paste elsewhere)") {
                        contextEntry = null
                        FileClipboard.cut(listOf(entry))
                        toast(ctx, "Cut ${entry.name} — navigate to destination and tap Paste Here")
                    }
                    ActionRow(Icons.Filled.ContentCopy, "Copy to Clipboard (Paste elsewhere)") {
                        contextEntry = null
                        FileClipboard.copy(listOf(entry))
                        toast(ctx, "Copied ${entry.name} — navigate to destination and tap Paste Here")
                    }
                    ActionRow(Icons.Filled.ContentCopy, "Copy to Other Pane (${FilePaths.name(other.path)})") {
                        contextEntry = null
                        transferToOtherPane(pane, listOf(entry), RuleAction.COPY)
                    }
                    ActionRow(Icons.AutoMirrored.Filled.DriveFileMove, "Move to Other Pane (${FilePaths.name(other.path)})") {
                        contextEntry = null
                        transferToOtherPane(pane, listOf(entry), RuleAction.MOVE)
                    }
                    if (!entry.isDir && entry.storage == StorageType.LOCAL) {
                        ActionRow(Icons.Filled.FolderOpen, "Open with…") {
                            contextEntry = null
                            scope.launch {
                                runCatching {
                                    if (ShizukuBridge.isProtectedAndroidDir(entry.path)) {
                                        val staged = ShizukuBridge.stageForOpenOrShare(ctx, entry)
                                        LocalStorage.openLocalFile(ctx, entry.copy(path = staged.absolutePath))
                                    } else {
                                        LocalStorage.openLocalFile(ctx, if (LocalStorage.needsStaging(ctx, entry)) entry.copy(path = App.storage.stageForOpen(entry).absolutePath) else entry)
                                    }
                                }.onFailure { toast(ctx, "No app to open ${entry.name}") }
                            }
                        }
                        ActionRow(Icons.Filled.Share, "Share") {
                            contextEntry = null
                            scope.launch {
                                runCatching {
                                    if (ShizukuBridge.isProtectedAndroidDir(entry.path)) {
                                        val staged = ShizukuBridge.stageForOpenOrShare(ctx, entry)
                                        LocalStorage.shareLocalFile(ctx, entry.copy(path = staged.absolutePath))
                                    } else {
                                        LocalStorage.shareLocalFile(ctx, if (LocalStorage.needsStaging(ctx, entry)) entry.copy(path = App.storage.stageForOpen(entry).absolutePath) else entry)
                                    }
                                }.onFailure { toast(ctx, "Share failed: ${it.message}") }
                            }
                        }
                    }
                    if (!entry.isDir && (entry.storage == StorageType.NAS_WEBDAV || entry.storage == StorageType.REMOTE)) {
                        ActionRow(Icons.Filled.FolderOpen, "Open with…") {
                            contextEntry = null
                            toast(ctx, "Downloading ${entry.name}…")
                            scope.launch {
                                try {
                                    val staged = App.storage.stageForOpen(entry)
                                    LocalStorage.openLocalFile(ctx, entry.copy(storage = StorageType.LOCAL, path = staged.absolutePath))
                                } catch (e: Exception) {
                                    toast(ctx, "Couldn't open ${entry.name}: ${e.message}")
                                }
                            }
                        }
                        ActionRow(Icons.Filled.Share, "Share") {
                            contextEntry = null
                            toast(ctx, "Downloading ${entry.name}…")
                            scope.launch {
                                try {
                                    val staged = App.storage.stageForOpen(entry)
                                    LocalStorage.shareLocalFile(ctx, entry.copy(storage = StorageType.LOCAL, path = staged.absolutePath))
                                } catch (e: Exception) {
                                    toast(ctx, "Share failed: ${e.message}")
                                }
                            }
                        }
                    }
                    ActionRow(Icons.Filled.DriveFileRenameOutline, "Rename") {
                        contextEntry = null
                        renameTarget = pane to entry
                    }
                    if (entry.storage == StorageType.LOCAL && ArchiveFs.isBrowsableArchive(entry.name)) {
                        ActionRow(Icons.Filled.FolderOpen, "Browse archive contents") {
                            contextEntry = null
                            pane.navigateIntoArchive(entry.path)
                        }
                        ActionRow(Icons.Filled.FolderZip, "Extract here") {
                            contextEntry = null
                            val dest = File(pane.path, FilePaths.baseName(entry.name)).absolutePath
                            TransferManager.enqueue(ctx, ExtractJobRequest(entry.path, dest))
                        }
                        ActionRow(Icons.Filled.FolderZip, "Extract to other pane") {
                            contextEntry = null
                            val dest = File(other.path, FilePaths.baseName(entry.name)).absolutePath
                            TransferManager.enqueue(ctx, ExtractJobRequest(entry.path, dest))
                        }
                    }
                    if (entry.storage == StorageType.LOCAL && !entry.isDir && !ArchiveFs.isBrowsableArchive(entry.name)) {
                        ActionRow(Icons.Filled.FolderZip, "Compress to .zip") {
                            contextEntry = null
                            zipSelection(pane, listOf(entry))
                        }
                    }
                    if (entry.storage == StorageType.LOCAL && entry.isDir) {
                        ActionRow(Icons.Filled.FolderZip, "Compress folder to .zip") {
                            contextEntry = null
                            zipSelection(pane, listOf(entry))
                        }
                    }
                    ActionRow(Icons.Filled.Info, "Properties") {
                        contextEntry = null
                        propsTarget = entry
                    }
                    ActionRow(Icons.Filled.Delete, "Delete", tint = Pal.Coral) {
                        contextEntry = null
                        deleteTargets = pane to listOf(entry)
                    }
                }
                }
            },
            confirmButton = { TextButton(onClick = { contextEntry = null }) { Text("Close") } },
        )
    }

    // --- Rule Editor Dialog (from long-press OR FAB)
    ruleDraft?.let { (draft, pane) ->
        val other = if (pane.id == 0) rightPane else leftPane
        RuleEditorDialog(
            initial = draft,
            bookmarks = bookmarks,
            oppositePaneLocation = other.storage to other.path,
            isNew = true,
            onDismiss = { ruleDraft = null },
            onSave = { saved ->
                ruleDraft = null
                scope.launch {
                    App.repo.saveRule(saved)
                    toast(ctx, "Saved rule '${saved.name}'")
                }
            },
        )
    }

    showNewFolderFor?.let { pane ->
        TextPromptDialog(
            title = "New Folder",
            label = "Folder name",
            confirm = "Create",
            onDismiss = { showNewFolderFor = null },
            onConfirm = { name ->
                showNewFolderFor = null
                scope.launch {
                    runCatching { App.storage.mkdir(pane.storage, pane.path, name) }
                        .onSuccess { pane.refresh(); toast(ctx, "Created $name") }
                        .onFailure { toast(ctx, "Failed: ${it.message}") }
                }
            },
        )
    }

    showNewFileFor?.let { pane ->
        TextPromptDialog(
            title = "New File",
            label = "File name",
            confirm = "Create",
            onDismiss = { showNewFileFor = null },
            onConfirm = { name ->
                showNewFileFor = null
                scope.launch {
                    runCatching { App.storage.createFile(pane.storage, pane.path, name) }
                        .onSuccess { pane.refresh(); toast(ctx, "Created $name") }
                        .onFailure { toast(ctx, "Failed: ${it.message}") }
                }
            },
        )
    }

    renameTarget?.let { (pane, entry) ->
        TextPromptDialog(
            title = "Rename",
            initial = entry.name,
            label = "New name",
            confirm = "Rename",
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                renameTarget = null
                scope.launch {
                    runCatching { App.storage.rename(entry, newName) }
                        .onSuccess { pane.selectedPaths = pane.selectedPaths - entry.path; pane.refresh(); toast(ctx, "Renamed to $newName") }
                        .onFailure { toast(ctx, "Rename failed: ${it.message}") }
                }
            },
        )
    }

    gameToolsFolder?.let { folder ->
        GameToolsDialog(folder, onDisc = { gameToolsFolder = null; discFile = it }, onDismiss = { gameToolsFolder = null; leftPane.refresh(); rightPane.refresh() })
    }

    dropAsk?.let { (source, files) ->
        val target = if (source.id == 0) rightPane else leftPane
        AlertDialog(
            onDismissRequest = { dropAsk = null },
            containerColor = Pal.Sheet,
            title = { Text(if (files.size == 1) files.first().name else "${files.size} items") },
            text = { Text("Copy or move to ${storageLabel(target.storage, target.path)}: ${FilePaths.name(target.path)}?") },
            confirmButton = {
                Row {
                    TextButton(onClick = { dropAsk = null; transferToOtherPane(source, files, RuleAction.COPY) }) { Text("Copy") }
                    TextButton(onClick = { dropAsk = null; transferToOtherPane(source, files, RuleAction.MOVE) }) { Text("Move") }
                }
            },
            dismissButton = { TextButton(onClick = { dropAsk = null }) { Text("Cancel") } },
        )
    }

    deleteTargets?.let { (pane, files) ->
        val willTrash = pane.storage == StorageType.LOCAL && files.all { App.storage.canTrash(it.path) }
        val cloudTrash = if (pane.storage == StorageType.REMOTE)
            files.firstOrNull()?.let { App.connections.get(RemotePaths.split(it.path).first)?.protocol?.trashName } else null
        val lowSpaceWarn by produceState<com.shigarui.sorted.storage.DriveTrashWarning?>(null, pane.storage, files) {
            value = if (willTrash) withContext(Dispatchers.IO) { App.storage.lowSpaceDriveWarning(files.map { it.path }) } else null
        }
        fun runDelete(permanent: Boolean) {
            deleteTargets = null
            val total = files.size
            if (total > 1) deleteProgress = 0 to total
            scope.launch {
                var ok = 0
                var trashed = 0
                for ((i, f) in files.withIndex()) {
                    runCatching { App.storage.delete(f, permanent = permanent) }.onSuccess { ok++; if (it != null) trashed++ }
                    if (total > 1) deleteProgress = (i + 1) to total
                }
                deleteProgress = null
                App.folderIndex.invalidate(pane.storage, pane.path)
                pane.selectedPaths = emptySet()
                pane.refresh()
                toast(
                    ctx,
                    when {
                        ok > 0 && cloudTrash != null -> "Moved $ok item(s) to $cloudTrash"
                        ok > 0 && trashed == ok -> "Moved $ok item(s) to the trash"
                        else -> "Deleted $ok item(s)"
                    },
                )
            }
        }
        val title = if (files.size == 1) "Delete ${files.first().name}?" else "Delete ${files.size} items?"
        val warn = lowSpaceWarn
        if (warn != null) {
            AlertDialog(
                onDismissRequest = { deleteTargets = null },
                containerColor = Pal.Sheet,
                title = { Text(title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "The selected item(s) go to Sorted's trash (Settings → Open trash) for 30 days.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            warn.beforeDeleteMessage(),
                            style = MaterialTheme.typography.bodySmall,
                            color = Pal.RustLight,
                        )
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { runDelete(permanent = true) }) { Text("Delete for good", color = Pal.Coral) }
                        TextButton(onClick = { runDelete(permanent = false) }) { Text("Move to trash") }
                    }
                },
                dismissButton = { TextButton(onClick = { deleteTargets = null }) { Text("Cancel") } },
            )
        } else {
            ConfirmDialog(
                title = title,
                body = when {
                    willTrash -> "The selected item(s) go to Sorted's trash (Settings → Open trash) for 30 days."
                    cloudTrash != null -> "The selected item(s) go to $cloudTrash. You can restore them there."
                    else -> "This permanently removes the selected item(s) from ${pane.storage.label}."
                },
                onDismiss = { deleteTargets = null },
                onConfirm = { runDelete(permanent = false) },
            )
        }
    }

    deleteProgress?.let { (done, total) ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = Pal.Sheet,
            title = { Text("Deleting…") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$done of $total", style = MaterialTheme.typography.bodyMedium, color = Pal.Silver)
                    val progress by animateFloatAsState(done.toFloat() / total.coerceAtLeast(1), label = "del")
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        color = Pal.Coral,
                        trackColor = Pal.Coral.copy(alpha = 0.18f),
                    )
                }
            },
            confirmButton = {},
        )
    }

    propsTarget?.let { entry ->
        var stats by remember(entry) { mutableStateOf<Pair<Int, Long>?>(null) }
        LaunchedEffect(entry) {
            if (entry.storage == StorageType.LOCAL && entry.isDir) {
                stats = withContext(Dispatchers.IO) {
                    if (ShizukuBridge.isProtectedAndroidDir(entry.path)) {
                        runCatching { ShizukuBridge.statSummary(entry.path) }.getOrNull()
                    } else {
                        LocalStorage.computeFolderStats(entry.path)
                    }
                }
            }
        }
        AlertDialog(
            onDismissRequest = { propsTarget = null },
            containerColor = Pal.Sheet,
            title = { Text("Properties") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Name: ${entry.name}", style = MaterialTheme.typography.bodyMedium)
                    Text("Path: ${entry.path}", style = MonoStyle, color = Pal.Silver)
                    Text("Storage: ${entry.storage.label}", style = MaterialTheme.typography.bodySmall)
                    if (entry.isDir) {
                        val s = stats
                        Text(
                            if (s != null) "Contains: ${s.first} file(s), ${FilePaths.humanSize(s.second)}" else "Folder",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        Text("Size: ${FilePaths.humanSize(entry.size)} (${entry.size} B)", style = MaterialTheme.typography.bodySmall)
                        Text("MIME: ${entry.mime}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (entry.modifiedMs > 0L) {
                        Text("Modified: ${FilePaths.formatDate(entry.modifiedMs)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { copyToClipboard(ctx, "path", entry.path) }) { Text("Copy Path") }
            },
            dismissButton = {
                TextButton(onClick = { propsTarget = null }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun PaneSwitchChip(
    label: String,
    storage: StorageType,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .clip(shape)
            .background(if (active) Pal.NavIndicator else Color.White.copy(alpha = 0.07f))
            .border(1.dp, if (active) Pal.RustLight else Color.White.copy(alpha = 0.12f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            storageIcon(storage),
            null,
            tint = if (active) Color.White else Pal.Silver,
            modifier = Modifier.size(15.dp),
        )
        Text(
            label,
            color = if (active) Color.White else Pal.Silver,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One item can be renamed anywhere. Bulk rename works on files Sorted reaches directly. */
private fun canRename(files: List<FileEntry>): Boolean = files.size == 1 ||
    files.isNotEmpty() && files.all { it.storage == StorageType.LOCAL && !ShizukuBridge.isProtectedAndroidDir(it.path) }

@Composable
private fun BarAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).heightIn(min = 36.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
        Text(label, color = Color.White, fontSize = 13.sp, maxLines = 1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilePaneView(
    collapsed: Boolean,
    pane: PaneState,
    isActive: Boolean,
    sortMenuOpen: Boolean,
    rules: List<SortRuleEntity>,
    configMap: Map<String, FolderSortConfigEntity>,
    onFocus: () -> Unit,
    onActions: (FileEntry) -> Unit,
    onCopySelectedToOther: (List<FileEntry>) -> Unit,
    onMoveSelectedToOther: (List<FileEntry>) -> Unit,
    onDeleteSelected: (List<FileEntry>) -> Unit,
    onZipSelected: (List<FileEntry>) -> Unit,
    onSelectionMenu: () -> Unit,
    onRenameSelected: (List<FileEntry>) -> Unit,
    onExtractSelected: () -> Unit,
    onRunFolderRules: () -> Unit,
    /** Both panes on screen: files can be dragged to the other pane, and this pane accepts drops. */
    dragEnabled: Boolean = false,
    onDropFromOther: (List<FileEntry>) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val folderKey = SortRuleEntity.folderKeyOf(pane.storage, pane.path)
    val folderRulesCount = remember(rules, folderKey) { rules.count { it.folderKey() == folderKey && it.enabled } }
    val folderAutoSortOn = RuleMatcher.isFolderAutoSortEnabled(pane.storage, pane.path, configMap)
    val folderSizes by App.folderIndex.sizes.collectAsState()
    val scanningFolders by App.folderIndex.scanning.collectAsState()
    var storageMenuOpen by remember { mutableStateOf(false) }


    if (pane.addingConnection) {
        ConnectionEditorDialog(
            existing = null,
            onDismiss = { pane.addingConnection = false },
            onSaved = { saved ->
                pane.addingConnection = false
                toast(ctx, "Saved ${saved.name}")
                pane.navigate(StorageType.REMOTE, "/${saved.id}")
            },
        )
    }


    pane.reading?.let { request -> DocumentReader(request) { pane.reading = null } }

    /** A row's normal action: tap, or A on a controller. */
    fun activate(entry: FileEntry, fromController: Boolean = false) {
        onFocus()
        val kind = if (entry.isDir) null else documentKind(entry.ext)
        if (pane.selectedPaths.isNotEmpty()) {
            pane.toggleMark(entry.path)
        } else if (kind != null) {
            pane.reading = ReaderRequest(entry, kind, if (pane.inArchive) pane.archivePath else null)
        } else if (pane.inArchive) {
            if (entry.isDir) {
                pane.navigateArchiveDir(entry.path)
            } else {
                scope.launch {
                    toast(ctx, "Extracting ${entry.name}…")
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val staged = ArchiveFs.extractSingleToCache(pane.archivePath!!, entry.path, ctx.cacheDir)
                            withContext(Dispatchers.Main) {
                                LocalStorage.openLocalFile(ctx, entry.copy(storage = StorageType.LOCAL, path = staged.absolutePath))
                            }
                        }
                    }.onFailure { toast(ctx, "Couldn't open ${entry.name}: ${it.message}") }
                }
            }
        } else if (entry.isDir) {
            pane.navigate(entry.storage, entry.path)
        } else if (entry.storage == StorageType.LOCAL && ArchiveFs.isBrowsableArchive(entry.name)) {
            pane.navigateIntoArchive(entry.path)
        } else if (ApkInstaller.isInstallable(entry.name) && fromController) {
            // A controller press never installs straight away: show the actions first.
            onActions(entry)
        } else if (ApkInstaller.isInstallable(entry.name)) {
            TransferManager.enqueue(ctx, InstallJob(entry))
        } else if (entry.storage == StorageType.LOCAL) {
            scope.launch {
                runCatching {
                    if (ShizukuBridge.isProtectedAndroidDir(entry.path)) {
                        val staged = ShizukuBridge.stageForOpenOrShare(ctx, entry)
                        LocalStorage.openLocalFile(ctx, entry.copy(path = staged.absolutePath))
                    } else {
                        LocalStorage.openLocalFile(ctx, if (LocalStorage.needsStaging(ctx, entry)) entry.copy(path = App.storage.stageForOpen(entry).absolutePath) else entry)
                    }
                }.onFailure { onActions(entry) }
            }
        } else if (entry.storage == StorageType.NAS_WEBDAV || entry.storage == StorageType.REMOTE) {
            toast(ctx, "Downloading ${entry.name}…")
            scope.launch {
                try {
                    val staged = App.storage.stageForOpen(entry)
                    LocalStorage.openLocalFile(ctx, entry.copy(storage = StorageType.LOCAL, path = staged.absolutePath))
                } catch (e: Exception) {
                    toast(ctx, "Couldn't open ${entry.name}: ${e.message}")
                }
            }
        } else {
            onActions(entry)
        }
    }

    val dropHover = PaneDrag.hoverPaneId == pane.id
    Column(
        Modifier
            .fillMaxSize()
            .paneDropTarget(dragEnabled && !pane.inArchive, pane, onDropFromOther)
            .clickable(onClick = onFocus)
            .border(
                width = if (isActive || dropHover) 1.5.dp else 0.dp,
                color = when {
                    dropHover -> Pal.Mint
                    isActive -> Pal.RustLight.copy(alpha = 0.45f)
                    else -> Color.Transparent
                },
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        // Pane header: storage switcher, up, refresh, per-folder Auto-Sort ON/OFF toggle + Run here
        if (!collapsed) Row(
            Modifier.fillMaxWidth().padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = { onFocus(); pane.navigateUp() },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up", tint = Pal.Silver, modifier = Modifier.size(18.dp))
            }
            // Storage pill: pick Phone, NAS, or any saved connection (SFTP / FTP / WebDAV)
            Box {
                // On an SD card / USB drive the pill also shows how much room is left (refreshed after every listing).
                val drivePath = if (pane.storage == StorageType.LOCAL) com.shigarui.sorted.storage.StorageVolumes.volumeOf(pane.path)?.path else null
                val space by produceState<com.shigarui.sorted.storage.DriveSpace?>(null, drivePath, pane.entries) {
                    value = drivePath?.let { withContext(Dispatchers.IO) { com.shigarui.sorted.storage.StorageVolumes.spaceOf(it) } }
                }
                PillTag(
                    text = storageLabel(pane.storage, pane.path) + (space?.let { " · ${it.freeText}" } ?: "") + " ▾",
                    color = when {
                        space?.isLow == true -> Pal.RustLight
                        pane.storage == StorageType.NAS_WEBDAV -> Pal.BlueLight
                        pane.storage == StorageType.REMOTE -> Pal.Mint
                        else -> Pal.Gold
                    },
                    modifier = Modifier.clickable {
                        onFocus()
                        storageMenuOpen = true
                    },
                )
                StoragePickerMenu(
                    expanded = storageMenuOpen,
                    onDismiss = { storageMenuOpen = false },
                    onPick = { st, p -> pane.navigate(st, p) },
                    onAddConnection = { pane.addingConnection = true },
                    onConfigureNas = { toast(ctx, "Set up your NAS in Settings → NAS Connection") },
                )
            }
            Spacer(Modifier.weight(1f))
            // Per-folder Auto-Sort ON/OFF pill (right inside the folder!)
            PillTag(
                text = if (folderAutoSortOn) {
                    if (folderRulesCount > 0) "Auto-Sort ON ($folderRulesCount)" else "Auto-Sort ON"
                } else {
                    "Auto-Sort OFF"
                },
                color = if (folderAutoSortOn) Pal.Mint else Pal.Dim,
                modifier = Modifier.clickable {
                    onFocus()
                    scope.launch {
                        App.repo.setFolderAutoSort(
                            type = pane.storage,
                            path = pane.path,
                            label = FilePaths.name(pane.path),
                            autoSortEnabled = !folderAutoSortOn,
                        )
                        toast(
                            ctx,
                            if (!folderAutoSortOn) "Auto-sort enabled for ${FilePaths.name(pane.path)}"
                            else "Auto-sort paused for ${FilePaths.name(pane.path)}",
                        )
                    }
                },
            )
            if (folderRulesCount > 0 && folderAutoSortOn) {
                IconButton(onClick = { onFocus(); onRunFolderRules() }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Filled.PlayArrow, "Run rules in this folder", tint = Pal.RustLight, modifier = Modifier.size(18.dp))
                }
            }
            IconButton(onClick = { onFocus(); pane.refresh() }, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Filled.Refresh, "Refresh", tint = Pal.Silver, modifier = Modifier.size(17.dp))
            }
        }

        // Clickable Breadcrumb Bar
        if (pane.inArchive) {
            ArchiveBreadcrumbBar(pane = pane, onFocus = onFocus)
        } else {
            BreadcrumbBar(pane = pane, onNavigate = { onFocus(); pane.navigate(pane.storage, it) })
        }

        // Optional search input
        if (pane.searchActive) {
            SearchBar(pane)
        }

        // Multi-select action bar
        if (pane.selectedPaths.isNotEmpty()) {
            val selectedEntries = pane.entries.filter { it.path in pane.selectedPaths }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Pal.NavIndicator)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("${selectedEntries.size} selected ▾", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
                    modifier = Modifier.weight(1f).clickable(onClickLabel = "Marked actions", onClick = onSelectionMenu))
                val allSelected = pane.entries.isNotEmpty() && pane.entries.all { it.path in pane.selectedPaths }
                IconButton(
                    onClick = {
                        pane.selectedPaths = if (allSelected) emptySet() else pane.entries.map { it.path }.toSet()
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        Icons.Filled.SelectAll,
                        if (allSelected) "Select none" else "Select all",
                        tint = if (allSelected) Pal.RustLight else Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (!pane.inArchive) {
                IconButton(
                    onClick = {
                        FileClipboard.cut(selectedEntries)
                        pane.selectedPaths = emptySet()
                        toast(ctx, "Cut ${selectedEntries.size} item(s) — navigate and tap Paste Here")
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Filled.ContentCut, "Cut to clipboard", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { onCopySelectedToOther(selectedEntries) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.ContentCopy, "Copy to other pane", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { onMoveSelectedToOther(selectedEntries) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.AutoMirrored.Filled.DriveFileMove, "Move to other pane", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                if (pane.storage == StorageType.LOCAL) {
                    IconButton(onClick = { onZipSelected(selectedEntries) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.FolderZip, "Zip selected", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                IconButton(onClick = { onDeleteSelected(selectedEntries) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Delete, "Delete selected", tint = Pal.Coral, modifier = Modifier.size(18.dp))
                }
                }
                IconButton(onClick = { pane.selectedPaths = emptySet() }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Close, "Clear selection", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }
            // Named buttons: these used to be found only behind the "selected" label.
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (!pane.inArchive && canRename(selectedEntries))
                    BarAction(Icons.Filled.DriveFileRenameOutline, "Rename") { onRenameSelected(selectedEntries) }
                if (pane.inArchive || extractableArchives(selectedEntries).isNotEmpty())
                    BarAction(Icons.Filled.Unarchive, "Extract", onExtractSelected)
                if (!pane.inArchive) BarAction(Icons.Filled.MoreVert, "More…", onSelectionMenu)
            }
            }
            Spacer(Modifier.height(4.dp))
        }

        // Content list
        when {
            pane.loading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Pal.RustLight)
                }
            }
            pane.error != null -> {
                val blocked = pane.shizukuBlock
                val builtInStatus by BuiltInAdbManager.status.collectAsState()
                val shizOnlyStatus by ShizukuBridge.shizukuOnlyStatus.collectAsState()
                val paneScope = rememberCoroutineScope()
                var showPairDialog by remember { mutableStateOf(false) }
                var connectingBuiltIn by remember { mutableStateOf(false) }
                val safGrantLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
                    val uri = res.data?.data
                    if (res.resultCode == Activity.RESULT_OK && uri != null) {
                        SafAndroidOverrides.addGrant(uri, pane.path)
                            .onSuccess {
                                toast(ctx, "Permanent SAF grant saved: ${it.label}")
                                pane.refresh()
                            }
                            .onFailure { toast(ctx, it.message ?: "Could not save SAF grant") }
                    }
                }
                if (showPairDialog) {
                    WirelessAdbPairDialog(
                        onDismiss = { showPairDialog = false },
                        onPaired = { pane.refresh() },
                    )
                }
                EmptyState(
                    icon = Icons.Filled.Cloud,
                    title = if (blocked != null) "Android Folder Access Required" else "Couldn't load folder",
                    body = pane.error ?: "",
                    action = {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (blocked != null) {
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (builtInStatus == BuiltInAdbStatus.NOT_PAIRED) {
                                        AccentButton("Pair Built-In (Once)") { showPairDialog = true }
                                    } else {
                                        AccentButton(if (connectingBuiltIn) "Connecting…" else "Connect Built-In", enabled = !connectingBuiltIn) {
                                            paneScope.launch {
                                                connectingBuiltIn = true
                                                val res = BuiltInAdbManager.connectAndStartDaemon(allowEnableWifiAdb = true)
                                                connectingBuiltIn = false
                                                res.onSuccess { pane.refresh() }
                                                    .onFailure { toast(ctx, it.message ?: "Could not connect") }
                                            }
                                        }
                                    }
                                    FrostButton("Grant via SAF") {
                                        runCatching { safGrantLauncher.launch(SafAndroidOverrides.buildGrantIntent(pane.path)) }
                                            .onFailure { toast(ctx, "Couldn't open folder picker") }
                                    }
                                }
                            }
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                when (shizOnlyStatus) {
                                    ShizukuStatus.PERMISSION_NEEDED -> {
                                        FrostButton("Grant Shizuku") { ShizukuBridge.requestPermission() }
                                    }
                                    ShizukuStatus.NOT_RUNNING -> {
                                        FrostButton("Open Shizuku") {
                                            if (!ShizukuBridge.openShizukuApp(ctx)) toast(ctx, "Couldn't launch Shizuku")
                                        }
                                    }
                                    else -> {}
                                }
                                FrostButton("Retry") {
                                    BuiltInAdbManager.probeOrAutoConnectAsync()
                                    ShizukuBridge.refreshStatus()
                                    pane.refresh()
                                }
                            }
                        }
                    },
                )
            }
            pane.entries.isEmpty() -> {
                EmptyState(
                    icon = Icons.Filled.FolderOpen,
                    title = "Empty folder",
                    body = "Long-press any file to create an auto-sort rule, or tap + to add a folder or rule.",
                )
            }
            else -> {
                val listState = rememberLazyListState()
                if (isActive && pane.searchActive) bindFormList(listState)
                val sections = remember(pane.entries, pane.sort, App.prefs.foldersFirst) {
                    if (pane.entries.size >= 6) {
                        AlphabetIndex.build(
                            entries = pane.entries,
                            sort = pane.sort,
                            foldersFirst = App.prefs.foldersFirst,
                        )
                    } else {
                        emptyList()
                    }
                }
                val showScroller = sections.size >= 2

                LaunchedEffect(pane.storage, pane.path) {
                    listState.scrollToItem(0)
                }

                LaunchedEffect(pane.entries, pane.revealPath, pane.loading) {
                    if (pane.loading || pane.generation == pane.revealSince) return@LaunchedEffect
                    val row = pane.revealPath?.let { p -> pane.entries.indexOfFirst { it.path == p } } ?: -1
                    if (row < 0) return@LaunchedEffect
                    // Mark it first: the selection bar takes room, which would push the last rows out of view again.
                    pane.selectedPaths = setOf(pane.entries[row].path)
                    repeat(3) { androidx.compose.runtime.withFrameNanos { } }
                    listState.scrollToItem(row)
                    pane.revealPath = null
                }

                // Handheld controls: highlighted row, scrolling to it, A / X, and where you came from
                val controllerOn = isActive && (Controller.inUse || App.prefs.controllerHints == "always")
                fun fullyVisible(): Triple<Int, Int, Int> {
                    val info = listState.layoutInfo
                    val top = info.viewportStartOffset + info.beforeContentPadding
                    val bottom = info.viewportEndOffset - info.afterContentPadding
                    val full = info.visibleItemsInfo.filter { it.offset >= top && it.offset + it.size <= bottom }
                    return if (full.isEmpty()) Triple(-1, -1, 1) else Triple(full.first().index, full.last().index, full.size)
                }
                // Right stick: letter by letter over the same sections as the Niagara scroller
                val letterStarts = remember(sections, pane.entries) {
                    if (sections.size >= 2) sections.map { it.targetIndex }.distinct().sorted()
                    else pane.entries.indices.filter { i -> i == 0 || AlphabetIndex.initialFor(pane.entries[i].name) != AlphabetIndex.initialFor(pane.entries[i - 1].name) }
                }
    val currentStarts = androidx.compose.runtime.rememberUpdatedState(letterStarts)
                var jumpLetter by remember { mutableStateOf<Char?>(null) }
                var jumpNonce by remember { mutableIntStateOf(0) }
                LaunchedEffect(jumpNonce) { if (jumpLetter != null) { kotlinx.coroutines.delay(700); jumpLetter = null } }
                LaunchedEffect(pane.entries) {
                    // Follow the file, not the row number; if it's gone, the file now in its place
                    if (pane.entries.isEmpty()) { pane.cursor = 0; return@LaunchedEffect }
                    pane.moveCursor(CursorMath.resolve(pane.entries.map { it.path }, pane.cursorPath, pane.cursor).coerceAtLeast(0))
                }
                LaunchedEffect(pane.cursor, pane.entries, controllerOn) {
                    if (!controllerOn) return@LaunchedEffect
                    val (first, last, rows) = fullyVisible()
                    CursorMath.scrollTarget(pane.cursor, first, last, rows)?.let { listState.animateScrollToItem(it) }
                }
                val curSortMenuOpen by rememberUpdatedState(sortMenuOpen)
                LaunchedEffect(isActive) {
                    if (!isActive) return@LaunchedEffect
                    Controller.commands.collect { cmd ->
                        if (curSortMenuOpen) return@collect
                        when (cmd) {
                            Cmd.UP, Cmd.DOWN -> pane.moveCursor(CursorMath.move(pane.cursor, pane.entries.size, cmd))
                            Cmd.LETTER_UP, Cmd.LETTER_DOWN -> {
                                val to = CursorMath.letterJump(pane.cursor, currentStarts.value, cmd)
                                if (to != pane.cursor) {
                                    pane.moveCursor(to)
                                    jumpLetter = pane.entries.getOrNull(to)?.let { AlphabetIndex.initialFor(it.name) }
                                    jumpNonce++
                                }
                            }
                            Cmd.A -> pane.cursorEntry()?.let { activate(it, fromController = true) }
                            Cmd.X -> pane.cursorEntry()?.let { pane.toggleMark(it.path) }
                            else -> {}
                        }
                    }
                }

                val listKeys = remember(pane.entries) { CursorMath.stableKeys(pane.entries.map { it.path }) }
                val cursorRow = remember(pane.entries, pane.cursorPath, pane.cursor) {
                    CursorMath.resolve(pane.entries.map { it.path }, pane.cursorPath, pane.cursor)
                }
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(end = if (showScroller) 26.dp else 0.dp, bottom = 76.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        itemsIndexed(pane.entries, key = { idx, _ -> listKeys.getOrElse(idx) { "#$idx" } }) { idx, entry ->
                            val selected = entry.path in pane.selectedPaths
                            val atCursor = controllerOn && idx == cursorRow
                            val dragIcon = dragEnabled && !pane.inArchive
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .then(if (atCursor) Modifier.border(2.dp, Pal.Gold, RoundedCornerShape(10.dp)) else Modifier)
                                    .background(if (selected) Pal.Rust.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.04f))
                                    .combinedClickable(
                                        onClick = { activate(entry) },
                                        onLongClick = {
                                            onFocus()
                                            pane.markThrough(entry.path)
                                        },
                                    )
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Compose 1.7 crashes (ClassCastException in LayoutNode.setDensity) when a drag source is kept while
                                // the text size or density changes, so a new size gets a new icon.
                                androidx.compose.runtime.key(androidx.compose.ui.platform.LocalDensity.current) {
                                    Icon(
                                        imageVector = fileKindIcon(entry.kind),
                                        contentDescription = null,
                                        tint = fileKindColor(entry.kind),
                                        modifier = Modifier
                                            .size(26.dp)
                                            .paneDragSource(dragIcon, pane, entry)
                                            .combinedClickable(
                                                onClick = { onFocus(); pane.toggleMark(entry.path) },
                                                onLongClick = if (dragIcon) null else ({ onFocus(); pane.markThrough(entry.path) }),
                                            ),
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        entry.name,
                                        color = Pal.Text,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (entry.isDir) FontWeight.Medium else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta = buildString {
                                        if (!entry.isDir) {
                                            append(FilePaths.humanSize(entry.size))
                                            if (entry.ext.isNotEmpty()) append(" · .${entry.ext}")
                                        } else {
                                            val key = FolderSizeIndex.keyOf(entry.storage, entry.path)
                                            val info: FolderSizeInfo? = folderSizes[key]
                                            val isSizing = key in scanningFolders
                                            when {
                                                info != null -> {
                                                    append(FilePaths.humanSize(info.bytes))
                                                    append(" · ")
                                                    append(if (info.fileCount == 1) "1 file" else "${info.fileCount} files")
                                                    if (isSizing) append(" (updating…)")
                                                }
                                                isSizing -> append("Indexing size…")
                                                else -> append("Folder")
                                            }
                                        }
                                        if (entry.modifiedMs > 0L) append(" · ${FilePaths.formatDate(entry.modifiedMs)}")
                                    }
                                    Text(meta, style = MaterialTheme.typography.labelSmall, color = Pal.Dim, maxLines = 1)
                                }
                                if (pane.selectedPaths.isNotEmpty()) {
                                    Checkbox(
                                        checked = selected,
                                        onCheckedChange = { pane.toggleMark(entry.path) },
                                    )
                                } else {
                                    IconButton(onClick = { onFocus(); onActions(entry) }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Filled.MoreVert, "Actions", tint = Pal.Dim, modifier = Modifier.size(17.dp))
                                    }
                                }
                            }
                        }
                    }

                    if (showScroller) {
                        NiagaraAlphabetScroller(
                            sections = sections,
                            modifier = Modifier.align(Alignment.CenterEnd),
                            onJumpToIndex = { targetIdx ->
                                onFocus()
                                scope.launch { listState.scrollToItem(targetIdx) }
                            },
                        )
                    }
                    jumpLetter?.let { letter ->
                        Text(
                            letter.toString(),
                            fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Pal.Text,
                            modifier = Modifier.align(Alignment.Center)
                                .background(Pal.Rust.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 22.dp, vertical = 8.dp),
                        )
                    }
                    if (controllerOn && Controller.hintsVisible) {
                        ControllerHintStrip(
                            position = "${pane.cursor + 1} / ${pane.entries.size}",
                            moreAbove = listState.canScrollBackward,
                            moreBelow = listState.canScrollForward,
                            marked = pane.selectedPaths.size,
                            modifier = Modifier.align(Alignment.BottomStart),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BreadcrumbBar(pane: PaneState, onNavigate: (String) -> Unit) {
    if (pane.storage == StorageType.SAF) {
        Text(
            "SAF: ${pane.path.takeLast(36)}",
            style = MaterialTheme.typography.labelSmall,
            color = Pal.Silver,
            maxLines = 1,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        return
    }
    // A USB drive / SD card is its own root, named like the drive ("SanDisk USB drive").
    val drive = if (pane.storage == StorageType.LOCAL) com.shigarui.sorted.storage.StorageVolumes.volumeOf(pane.path) else null
    val root = when {
        drive != null -> drive.path
        pane.storage == StorageType.LOCAL -> LocalStorage.defaultRoot()
        else -> "/"
    }
    val relative = if (pane.storage == StorageType.LOCAL && pane.path.startsWith(root)) {
        pane.path.removePrefix(root).trim('/')
    } else {
        pane.path.trim('/')
    }
    val parts = relative.split('/').filter { it.isNotEmpty() }
    val scroll = rememberScrollState()

    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = when {
                drive != null -> drive.label
                pane.storage == StorageType.LOCAL -> "Internal"
                else -> "NAS /"
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (parts.isEmpty()) Pal.RustLight else Pal.Silver,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { onNavigate(root) }
                .padding(horizontal = 5.dp, vertical = 2.dp),
        )
        var acc = root
        parts.forEachIndexed { idx, seg ->
            acc = FilePaths.join(acc, seg)
            val target = acc
            Icon(Icons.Filled.ChevronRight, null, tint = Pal.Dim, modifier = Modifier.size(14.dp))
            Text(
                text = seg,
                style = MaterialTheme.typography.labelMedium,
                color = if (idx == parts.lastIndex) Pal.RustLight else Pal.Silver,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onNavigate(target) }
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun ArchiveBreadcrumbBar(pane: PaneState, onFocus: () -> Unit) {
    val archiveName = FilePaths.name(pane.archivePath ?: return)
    val parts = pane.archiveInternalPath.trim('/').split('/').filter { it.isNotEmpty() }
    val scroll = rememberScrollState()

    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.FolderZip, null, tint = Pal.Dim, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = archiveName,
            style = MaterialTheme.typography.labelMedium,
            color = if (parts.isEmpty()) Pal.RustLight else Pal.Silver,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { onFocus(); pane.navigateArchiveDir("") }
                .padding(horizontal = 5.dp, vertical = 2.dp),
        )
        var acc = ""
        parts.forEachIndexed { idx, seg ->
            acc = if (acc.isEmpty()) seg else "$acc/$seg"
            val target = acc
            Icon(Icons.Filled.ChevronRight, null, tint = Pal.Dim, modifier = Modifier.size(14.dp))
            Text(
                text = seg,
                style = MaterialTheme.typography.labelMedium,
                color = if (idx == parts.lastIndex) Pal.RustLight else Pal.Silver,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onFocus(); pane.navigateArchiveDir(target) }
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun ActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = Pal.Text,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Text(label, color = tint, fontSize = 14.sp)
    }
}

/** A folder that exists but can't be listed (as opposed to an empty one). */
private suspend fun unreadableLocalDir(path: String): Boolean = withContext(Dispatchers.IO) {
    val f = File(path)
    f.isDirectory && f.listFiles() == null
}

private suspend fun loadPane(
    pane: PaneState,
    sort: BrowserSort,
    showHidden: Boolean,
    folderBytes: Map<String, Long> = emptyMap(),
    foldersFirst: Boolean = true,
) {
    val generation = ++pane.generation
    pane.loading = true
    pane.error = null
    pane.shizukuBlock = null
    try {
        val raw = if (pane.inArchive) {
            withContext(Dispatchers.IO) {
                ArchiveFs.listArchive(pane.archivePath!!, pane.archiveInternalPath)
            }
        } else if (pane.searchActive && pane.searchQuery.isNotBlank()) {
            kotlinx.coroutines.delay(200)
            val root = if (pane.searchEverywhere && pane.storage == StorageType.LOCAL) FileIndex.ALL else pane.path
            App.storage.search(pane.storage, root, pane.searchQuery)
        } else {
            val storage = pane.storage
            val path = pane.path
            App.storage.list(storage, path, includeSubfolders = false).also { children ->
                if (storage != StorageType.LOCAL) return@also
                if (children.isEmpty() && unreadableLocalDir(path)) {
                    throw java.io.IOException(
                        "Android won't let Sorted read this folder. For a USB drive or SD card, add it with " +
                            "Settings → Add SAF Folder Bookmark (pick the drive) and open it from the drawer."
                    )
                }
                withContext(Dispatchers.Default) { App.fileIndex.reconcileFolder(path, children) }
            }
        }
        val sorted = withContext(Dispatchers.Default) {
            FilePaths.sortEntries(raw, sort, showHidden, folderBytes, foldersFirst)
        }
        if (generation != pane.generation) return
        pane.selectedPaths = pane.selectedPaths.intersect(sorted.mapTo(hashSetOf()) { it.path })
        pane.entries = sorted
        if (!pane.inArchive) {
            App.folderIndex.indexFolders(sorted, force = false)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ShizukuAccessException) {
        if (generation != pane.generation) return
        pane.shizukuBlock = e.status
        pane.error = e.message ?: "Shizuku permission required"
        pane.entries = emptyList()
    } catch (e: Exception) {
        if (generation != pane.generation) return
        pane.error = e.message ?: "Failed to load"
        pane.entries = emptyList()
    } finally {
        if (generation == pane.generation) pane.loading = false
    }
}

/** A copy or move waiting for the controller review step, with the destination as it was when asked. */
data class ReviewRequest(val source: PaneState, val files: List<FileEntry>, val action: RuleAction, val target: PaneState) {
    val destPath: String = target.path
    val destStorage: StorageType = target.storage
}
