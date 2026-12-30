package com.shigarui.sorted

import com.shigarui.sorted.ui.storageIcon
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Dns
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.ShizukuBridge
import com.shigarui.sorted.storage.SpaceCounts
import com.shigarui.sorted.storage.StorageQuota
import com.shigarui.sorted.storage.StorageVolumes
import com.shigarui.sorted.ui.ActivityScreen
import com.shigarui.sorted.ui.BarToggle
import com.shigarui.sorted.ui.CollapsedBars
import com.shigarui.sorted.ui.rememberMainBarCollapsed
import com.shigarui.sorted.ui.VisibleBars
import com.shigarui.sorted.ui.LocalVisibleBars
import com.shigarui.sorted.ui.FilesScreen
import com.shigarui.sorted.ui.GradientBackground
import com.shigarui.sorted.ui.ManualScreen
import com.shigarui.sorted.ui.Pal
import com.shigarui.sorted.ui.PaneState
import com.shigarui.sorted.ui.RulesScreen
import com.shigarui.sorted.ui.SettingsScreen
import com.shigarui.sorted.ui.SortedTheme
import com.shigarui.sorted.ui.StorageOverview
import kotlinx.coroutines.launch

enum class MainTab(val label: String, val icon: ImageVector) {
    FILES("Files", Icons.Filled.Folder),
    RULES("Rules", Icons.Filled.AutoFixHigh),
    ACTIVITY("Activity", Icons.Filled.History),
    SETTINGS("Settings", Icons.Filled.Settings),
    UPDATES("Updates", Icons.Filled.Update),
}

class MainActivity : ComponentActivity() {
    private val notificationPermission =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Without this on Android 13+, transfer/extract progress notifications are silently hidden.
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        AppLog.i("Start", "MainActivity created (fresh=${savedInstanceState == null})")
        if (savedInstanceState == null) {
            openStartFolders()
            handleLink(intent)
        }
        // The release-alert notification opens the Updates tab (the tab itself survives recreation).
        if (savedInstanceState == null && intent.action == com.shigarui.sorted.data.WatchChecks.OPEN) com.shigarui.sorted.ui.UiRequests.tab = MainTab.UPDATES.name
        setContent {
            SortedTheme(frosted = App.prefs.frosted) {
                GradientBackground {
                    val bars = remember { VisibleBars() }
                    androidx.compose.runtime.CompositionLocalProvider(LocalVisibleBars provides bars) {
                        Root()
                    }
                }
            }
        }
    }

    // Handheld controls: Files gets controller buttons first; anything unused carries on as normal.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        com.shigarui.sorted.ui.Controller.onKey(event) || super.dispatchKeyEvent(event)

    /** A controller that disconnects while its stick is held never sends "released". */
    private val padListener = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) {}
        override fun onInputDeviceChanged(deviceId: Int) {}
        override fun onInputDeviceRemoved(deviceId: Int) = com.shigarui.sorted.ui.Controller.stopHeld()
    }

    override fun onStart() {
        super.onStart()
        getSystemService(android.hardware.input.InputManager::class.java)?.registerInputDeviceListener(padListener, null)
    }

    override fun onStop() {
        getSystemService(android.hardware.input.InputManager::class.java)?.unregisterInputDeviceListener(padListener)
        super.onStop()
    }

    override fun onPause() {
        com.shigarui.sorted.ui.Controller.stopHeld()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) com.shigarui.sorted.ui.Controller.clearPressed()
        if (!hasFocus) com.shigarui.sorted.ui.Controller.stopHeld()
    }

    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean =
        com.shigarui.sorted.ui.Controller.onMotion(ev) || super.dispatchGenericMotionEvent(ev)

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) com.shigarui.sorted.ui.Controller.onTouch()
        return super.dispatchTouchEvent(ev)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == com.shigarui.sorted.data.WatchChecks.OPEN) com.shigarui.sorted.ui.UiRequests.tab = MainTab.UPDATES.name
        handleLink(intent)
    }

    /**
     * Fresh start (Sorted was closed, not just in the background): each pane opens its chosen start folder
     * (Settings → Browsing). A start folder on a drive that isn't plugged in, or a removed connection, is skipped.
     */
    private fun openStartFolders() {
        for (pane in listOf(App.leftPane, App.rightPane)) {
            val (type, path) = App.prefs.startFolder(pane.id) ?: continue
            val available = when (type) {
                StorageType.LOCAL -> java.io.File(path).isDirectory
                StorageType.REMOTE -> App.connections.get(com.shigarui.sorted.storage.RemotePaths.split(path).first) != null
                StorageType.NAS_WEBDAV -> App.prefs.nasConfigured
                StorageType.SAF -> true
            }
            if (!available) {
                AppLog.i("Start", "Start folder for pane ${pane.id + 1} isn't available: $path")
                continue
            }
            if (pane.storage != type || pane.path != path || pane.inArchive) {
                AppLog.i("Start", "Pane ${pane.id + 1} opens its start folder $path")
                pane.navigate(type, path)
            }
        }
    }

    /** Hands a `sorted://` link (deep link, app shortcut) to the UI. */
    private fun handleLink(intent: android.content.Intent?) {
        // Explicit links from older shortcuts can still target MainActivity directly.
        if (LinkActivity.pending != null) return
        if (intent?.action != android.content.Intent.ACTION_VIEW) return
        val link = DeepLink.parse(intent.dataString)
        if (link == null) {
            AppLog.w("DeepLink", "Ignored link: ${intent.dataString}")
            return
        }
        AppLog.i("DeepLink", "Handling $link")
        com.shigarui.sorted.ui.UiRequests.handle(link)
    }

    override fun onResume() {
        super.onResume()
        LinkActivity.takePending()?.let { com.shigarui.sorted.ui.UiRequests.handle(it) }
        com.shigarui.sorted.storage.SafAndroidOverrides.reloadAndPrune()
        com.shigarui.sorted.storage.BuiltInAdbManager.refreshPermissionFlags()
        com.shigarui.sorted.storage.BuiltInAdbManager.probeOrAutoConnectAsync()
        ShizukuBridge.refreshStatus()
        com.shigarui.sorted.storage.StorageVolumes.refresh(this)
        App.nas.onAppForegrounded()
        com.shigarui.sorted.storage.TransferManager.syncKeepAlive(this)
    }

    @Composable
    private fun Root() {
        val scope = rememberCoroutineScope()
        val drawerState = androidx.compose.runtime.key(LocalDensity.current.density, LocalConfiguration.current.orientation) {
            rememberDrawerState(DrawerValue.Closed)
        }
        var tabName by rememberSaveable { mutableStateOf(MainTab.FILES.name) }
        val tab = MainTab.entries.firstOrNull { it.name == tabName } ?: MainTab.FILES
        fun setTab(next: MainTab) { tabName = next.name }
        var showManual by rememberSaveable { mutableStateOf(false) }
        val visibleBars = LocalVisibleBars.current
        var showStorage by rememberSaveable { mutableStateOf(false) }

        // App-scoped panes survive rotation, fold/unfold, and any Activity recreation
        val leftPane = App.leftPane
        val rightPane = App.rightPane
        var activePaneId by rememberSaveable { mutableIntStateOf(0) }

        val bookmarks by App.repo.bookmarksFlow.collectAsState(initial = emptyList())
        val connections by App.connections.connections.collectAsState()
        val volumes by com.shigarui.sorted.storage.StorageVolumes.volumes.collectAsState()
        val pendingFailures by App.repo.failedTransfersFlow.collectAsState(initial = emptyList())

        val activePane = if (activePaneId == 0) leftPane else rightPane

        // Deep links, app shortcuts and the Quick Settings tile
        val ui = com.shigarui.sorted.ui.UiRequests
        val ctx = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(ui.tab) {
            ui.tab?.let { name -> MainTab.entries.firstOrNull { it.name == name }?.let { showManual = false; setTab(it) } }
            ui.tab = null
        }
        LaunchedEffect(ui.focusPane) {
            ui.focusPane?.let { activePaneId = it }
            ui.focusPane = null
        }
        LaunchedEffect(ui.message) {
            ui.message?.let { com.shigarui.sorted.ui.toast(ctx, it) }
            ui.message = null
        }
        if (ui.showTrash) com.shigarui.sorted.ui.TrashDialog(onDismiss = { ui.showTrash = false })
        if (ui.showDuplicates) com.shigarui.sorted.ui.DuplicatesDialog(
            here = activePane.path.takeIf { activePane.storage == StorageType.LOCAL && !activePane.inArchive && !com.shigarui.sorted.storage.ShizukuBridge.isProtectedAndroidDir(it) },
            onDismiss = { ui.showDuplicates = false },
        )
        if (ui.showFeedback) com.shigarui.sorted.ui.FeedbackDialog(close = { ui.showFeedback = false })
        // First launch: the setup wizard (skippable; Settings and the Manual open it again)
        LaunchedEffect(Unit) { if (!App.prefs.setupDone) ui.showSetup = true }
        if (ui.showSetup) com.shigarui.sorted.ui.SetupWizard(
            onClose = { ui.showSetup = false },
            onOpenManual = { showManual = true },
        )
        if (showStorage) StorageOverview(
            volumes, connections, bookmarks,
            onDismiss = { showStorage = false },
            onTrash = { showStorage = false; ui.showTrash = true },
            onShowInFolder = { showStorage = false; showManual = false; setTab(MainTab.FILES); activePane.reveal(it) },
        )

        // Keep ScreenContent in movableContentOf so switching NavigationBar <-> NavigationRail
        // on rotation or fold/unfold moves the live UI instead of destroying it.
        // A moved screen isn't recomposed, so it must not hold the drawer state, which rotation replaces.
        val movableBody = remember {
            movableContentOf<MainTab, Boolean, Int> { curTab, isTwoPane, curActivePaneId ->
                ScreenContent(
                    tab = curTab,
                    twoPane = isTwoPane,
                    leftPane = leftPane,
                    rightPane = rightPane,
                    activePaneId = curActivePaneId,
                    onActivePaneChange = { activePaneId = it },
                    onOpenDrawer = { ui.openDrawer?.invoke() },
                    onOpenManual = { showManual = true },
                )
            }
        }

        // Handheld controls: opening Places with a controller puts the D-pad on its first row
        val drawerFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        var drawerFocused by remember { mutableStateOf(false) }
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
        LaunchedEffect(drawerState.isOpen, drawerFocused) {
            // The cursor must not stay on a row nobody can see: A would open it.
            if (!drawerState.isOpen && drawerFocused) focusManager.clearFocus()
        }
        LaunchedEffect(drawerState.isOpen) {
            if (drawerState.isOpen && com.shigarui.sorted.ui.Controller.inUse) {
                repeat(6) { kotlinx.coroutines.delay(80); if (runCatching { drawerFocus.requestFocus() }.isSuccess) return@LaunchedEffect }
            }
        }
        // Handheld controls: who gets controller buttons right now
        val controller = com.shigarui.sorted.ui.Controller
        val filesActive = tab == MainTab.FILES && !drawerState.isOpen && !showManual
        DisposableEffect(Unit) { onDispose { controller.filesOwner = false; controller.onOtherTab = null; controller.onToggleBars = null; ui.openDrawer = null } }
        val handleTab: (com.shigarui.sorted.ui.Cmd) -> Boolean = handler@{ cmd ->
            // L2 opens / closes the left panel (Places) from any tab
            if (cmd == com.shigarui.sorted.ui.Cmd.L2 && !showManual) {
                scope.launch { if (drawerState.isOpen) drawerState.close() else drawerState.open() }
                return@handler true
            }
            if (drawerState.isOpen || showManual) return@handler false
            val tabs = MainTab.entries
            when (cmd) {
                com.shigarui.sorted.ui.Cmd.L -> { setTab(tabs[(tabs.indexOf(tab) - 1 + tabs.size) % tabs.size]); true }
                com.shigarui.sorted.ui.Cmd.R -> { setTab(tabs[(tabs.indexOf(tab) + 1) % tabs.size]); true }
                com.shigarui.sorted.ui.Cmd.B -> if (tab != MainTab.FILES) { setTab(MainTab.FILES); true } else false
                com.shigarui.sorted.ui.Cmd.SELECT -> if (tab != MainTab.FILES) { setTab(MainTab.FILES); true } else false
                else -> false
            }
        }

        androidx.compose.runtime.SideEffect {
            controller.filesOwner = filesActive
            controller.onOtherTab = handleTab
            controller.onToggleBars = { !drawerState.isOpen && visibleBars?.toggle() == true }
            ui.openDrawer = { scope.launch { drawerState.open() } }
        }
        BackHandler(enabled = drawerState.isOpen) {
            scope.launch { drawerState.close() }
        }
        BackHandler(enabled = !drawerState.isOpen && showManual) {
            showManual = false
        }
        BackHandler(enabled = !drawerState.isOpen && !showManual && tab == MainTab.FILES) {
            if (activePane.selectedPaths.isNotEmpty()) {
                activePane.selectedPaths = emptySet()
            } else if (!activePane.navigateUp()) {
                finish()
            }
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = drawerState.isOpen || tab != MainTab.FILES || activePaneId == 0,
            drawerContent = {
                val config = LocalConfiguration.current
                val landscape = config.screenWidthDp > config.screenHeightDp
                ModalDrawerSheet(
                    drawerContainerColor = Pal.Sheet,
                    modifier = Modifier.width(if (landscape) 360.dp else 300.dp),
                ) {
                    // Keep tools in the same scroll as folders so they cannot squeeze the list off a short screen.
                    LazyColumn(
                        Modifier
                            // A closed drawer is only moved off screen, where the D-pad could still enter it.
                            .layout { measurable, constraints ->
                                val rows = measurable.measure(constraints)
                                layout(rows.width, rows.height) {
                                    if (drawerState.currentOffset > -rows.width) rows.place(0, 0)
                                }
                            }
                            .onFocusChanged { drawerFocused = it.hasFocus }
                            .focusRequester(drawerFocus)
                            .focusGroup()
                            .fillMaxHeight()
                            .windowInsetsPadding(
                                WindowInsets.systemBars.union(WindowInsets.displayCutout)
                                    .only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)
                            )
                            .padding(horizontal = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        item {
                            Column(Modifier.padding(top = 10.dp, bottom = 4.dp)) {
                                if (!landscape) {
                                    Text("Sorted", style = MaterialTheme.typography.titleLarge, color = Pal.RustLight)
                                    Text("Folder tree · NAS · Auto-sort rules", style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(12.dp))
                                }
                                Text("Storage & Bookmarks (Pane ${activePaneId + 1})", style = MaterialTheme.typography.labelMedium, color = Pal.BlueLight)
                            }
                        }
                        // Phone storage, then any USB drive / SD card plugged in right now
                        item {
                            DrawerRow(
                                icon = Icons.Filled.Smartphone,
                                label = "Phone storage",
                                tint = Pal.Gold,
                                detail = localSpace(com.shigarui.sorted.storage.LocalStorage.defaultRoot(), drawerState.isOpen),
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    setTab(MainTab.FILES)
                                    activePane.navigate(StorageType.LOCAL, com.shigarui.sorted.storage.LocalStorage.defaultRoot())
                                },
                            )
                        }
                        items(volumes, key = { "vol_" + it.path }) { v ->
                            DrawerRow(
                                icon = if (v.isUsb) Icons.Filled.Usb else Icons.Filled.SdCard,
                                label = v.label + if (v.readOnly) " (read-only)" else "",
                                tint = Pal.Gold,
                                detail = localSpace(v.path, drawerState.isOpen),
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    setTab(MainTab.FILES)
                                    activePane.navigate(StorageType.LOCAL, v.path)
                                },
                            )
                        }
                        item {
                            DrawerRow(Icons.Filled.Storage, "Storage overview", Pal.Mint) {
                                showStorage = true
                                scope.launch { drawerState.close() }
                            }
                            DrawerRow(Icons.Filled.ContentCopy, "Find duplicates", Pal.Mint) {
                                ui.showDuplicates = true
                                scope.launch { drawerState.close() }
                            }
                        }
                        // NAS WebDAV root entry
                        item {
                            DrawerRow(
                                icon = Icons.Filled.Cloud,
                                label = if (App.prefs.nasConfigured) "NAS (WebDAV /)" else "Configure NAS in Settings",
                                tint = Pal.BlueLight,
                                detail = if (App.prefs.nasConfigured) nasSpace(drawerState.isOpen) else null,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    if (App.prefs.nasConfigured) {
                                        setTab(MainTab.FILES)
                                        activePane.navigate(StorageType.NAS_WEBDAV, "/")
                                    } else {
                                        setTab(MainTab.SETTINGS)
                                    }
                                },
                            )
                        }
                        // Saved SFTP / FTP / WebDAV connections
                        items(connections, key = { "conn_" + it.id }) { c ->
                            DrawerRow(
                                icon = Icons.Filled.Dns,
                                label = "${c.name} (${c.protocol.label})",
                                tint = Pal.Mint,
                                detail = connectionSpace(c, drawerState.isOpen),
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    setTab(MainTab.FILES)
                                    activePane.navigate(StorageType.REMOTE, "/${c.id}")
                                },
                            )
                        }
                        item {
                            DrawerRow(
                                icon = Icons.Filled.Add,
                                label = if (connections.isEmpty()) "Add SFTP / FTP / WebDAV…" else "Manage connections",
                                tint = Pal.Silver,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    setTab(MainTab.SETTINGS)
                                },
                            )
                        }
                        items(bookmarks, key = { it.id }) { bm ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        scope.launch { drawerState.close() }
                                        setTab(MainTab.FILES)
                                        activePane.navigate(bm.storage, bm.path)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    storageIcon(bm.storage),
                                    null,
                                    tint = Pal.Gold,
                                    modifier = Modifier.size(19.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(bm.label, color = Pal.Text, modifier = Modifier.weight(1f))
                                if (!bm.id.startsWith("bm_")) {
                                    IconButton(
                                        onClick = { scope.launch { App.repo.deleteBookmark(bm.id) } },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(Icons.Filled.Delete, "Remove", tint = Pal.Dim, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                        item {
                            HorizontalDivider(color = Color.White.copy(alpha = 0.09f))
                            Spacer(Modifier.height(8.dp))
                            Text("Tools & Navigation", style = MaterialTheme.typography.labelMedium, color = Pal.RustLight)
                        }
                        items(MainTab.entries) { t ->
                            DrawerRow(
                                icon = t.icon,
                                label = if (t == MainTab.ACTIVITY && pendingFailures.isNotEmpty()) "${t.label} (${pendingFailures.size} queued)" else t.label,
                                tint = if (!showManual && tab == t) Pal.RustLight else Pal.Silver,
                                onClick = {
                                    showManual = false
                                    setTab(t)
                                    scope.launch { drawerState.close() }
                                },
                            )
                        }
                        item {
                            DrawerRow(
                                icon = Icons.Filled.Delete,
                                label = "Trash",
                                tint = Pal.Silver,
                                onClick = {
                                    ui.showTrash = true
                                    scope.launch { drawerState.close() }
                                },
                            )
                            DrawerRow(
                                icon = Icons.AutoMirrored.Filled.MenuBook,
                                label = "User Manual & Guides",
                                tint = if (showManual) Pal.RustLight else Pal.Mint,
                                onClick = {
                                    showManual = true
                                    scope.launch { drawerState.close() }
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            },
        ) {
            // System bars + camera cutout WITHOUT ime, so IME is never applied twice on Z Fold / Android 15+
            val systemBarsAndCutout = WindowInsets.systemBars.union(WindowInsets.displayCutout)
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

            BoxWithConstraints(Modifier.fillMaxSize()) {
                // Galaxy Z Fold adaptive breakpoints:
                // < 600dp: bottom NavigationBar
                // >= 600dp: NavigationRail
                // >= 720dp: two-pane side-by-side dual file manager
                val wide = maxWidth >= 600.dp
                val twoPane = maxWidth >= 720.dp

                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        NavigationRail(
                            containerColor = Pal.NavBar,
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            modifier = Modifier
                                .fillMaxHeight()
                                .background(Pal.NavBar)
                                .windowInsetsPadding(systemBarsAndCutout.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
                                .verticalScroll(rememberScrollState()),
                        ) {
                            MainTab.entries.forEach { t ->
                                NavigationRailItem(
                                    selected = !showManual && tab == t,
                                    onClick = { showManual = false; setTab(t) },
                                    icon = { Icon(t.icon, t.label) },
                                    label = { Text(t.label) },
                                    colors = NavigationRailItemDefaults.colors(
                                        indicatorColor = Pal.NavIndicator,
                                        selectedIconColor = Color.White,
                                        unselectedIconColor = Pal.Silver,
                                        selectedTextColor = Pal.Text,
                                        unselectedTextColor = Pal.Silver,
                                    ),
                                )
                            }
                            NavigationRailItem(
                                selected = showManual,
                                onClick = { showManual = true },
                                icon = { Icon(Icons.AutoMirrored.Filled.MenuBook, "Manual") },
                                label = { Text("Manual") },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = Pal.NavIndicator,
                                    selectedIconColor = Color.White,
                                    unselectedIconColor = Pal.Mint,
                                    selectedTextColor = Pal.Text,
                                    unselectedTextColor = Pal.Silver,
                                ),
                            )
                        }
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .windowInsetsPadding(systemBarsAndCutout.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom)),
                        ) {
                            if (showManual) {
                                ManualScreen(onClose = { showManual = false })
                            } else {
                                movableBody(tab, twoPane, activePaneId)
                            }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .weight(1f)
                                .windowInsetsPadding(systemBarsAndCutout.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                                .then(
                                    if (imeVisible) Modifier.windowInsetsPadding(WindowInsets.ime.only(WindowInsetsSides.Bottom))
                                    else Modifier
                                ),
                        ) {
                            if (showManual) {
                                ManualScreen(onClose = { showManual = false })
                            } else {
                                movableBody(tab, false, activePaneId)
                            }
                        }
                        // Hide bottom NavigationBar while the keyboard is open so focused text fields never get pushed off screen
                        if (!imeVisible) {
                            var tabsCollapsed by rememberMainBarCollapsed(CollapsedBars.TABS)
                            NavigationBar(
                                // Pad outside the height limit so gesture / three-button insets never eat into the icons.
                                modifier = Modifier.background(Pal.NavBar)
                                    .windowInsetsPadding(systemBarsAndCutout.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                                    .then(if (tabsCollapsed) Modifier.height(48.dp) else Modifier),
                                containerColor = Pal.NavBar,
                                windowInsets = WindowInsets(0, 0, 0, 0),
                            ) {
                                MainTab.entries.forEach { t ->
                                    NavigationBarItem(
                                        selected = !showManual && tab == t,
                                        onClick = { showManual = false; setTab(t) },
                                        icon = { Icon(t.icon, t.label) },
                                        label = if (tabsCollapsed) null else ({ Text(t.label, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }),
                                        colors = NavigationBarItemDefaults.colors(
                                            indicatorColor = Pal.NavIndicator,
                                            selectedIconColor = Color.White,
                                            unselectedIconColor = Pal.Silver,
                                            selectedTextColor = Pal.Text,
                                            unselectedTextColor = Pal.Silver,
                                        ),
                                    )
                                }
                                BarToggle(tabsCollapsed, "bottom tabs", bottom = true) { tabsCollapsed = !tabsCollapsed }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ScreenContent(
        tab: MainTab,
        twoPane: Boolean,
        leftPane: PaneState,
        rightPane: PaneState,
        activePaneId: Int,
        onActivePaneChange: (Int) -> Unit,
        onOpenDrawer: () -> Unit,
        onOpenManual: () -> Unit,
    ) {
        Box(Modifier.fillMaxSize().background(Color.Transparent)) {
            when (tab) {
                MainTab.FILES -> FilesScreen(
                    twoPane = twoPane,
                    leftPane = leftPane,
                    rightPane = rightPane,
                    activePaneId = activePaneId,
                    onActivePaneChange = onActivePaneChange,
                    onOpenDrawer = onOpenDrawer,
                )
                MainTab.RULES -> RulesScreen()
                MainTab.ACTIVITY -> ActivityScreen()
                MainTab.SETTINGS -> SettingsScreen(onOpenManual = onOpenManual)
                MainTab.UPDATES -> com.shigarui.sorted.ui.UpdatesTab()
            }
        }
    }

    /** Phone storage and drives are read each time the menu opens. */
    @Composable
    private fun localSpace(path: String, open: Boolean) = spaceText("local:$path", open, 0) {
        StorageVolumes.spaceOf(path)?.let { StorageQuota.mounted(listOf(it)) }
    }

    @Composable
    private fun nasSpace(open: Boolean): String {
        val p = App.prefs
        // Adding, editing or first opening an SFTP connection to the NAS asks again at once.
        val sftp = App.connections.nasSftp().joinToString { "${it.id}:${it.revision}:${it.hostKeyFingerprint}" }
        return spaceText("nas:${p.nasLanUrl}|${p.nasRemoteUrl}|${p.nasUser}|$sftp", open, SpaceCounts.NETWORK_KEEP_MS) {
            App.connections.nasQuota(App.nas)
        }
    }

    @Composable
    private fun connectionSpace(conn: RemoteConnection, open: Boolean): String =
        SpaceCounts.blocked(conn)
            ?: spaceText(SpaceCounts.key(conn), open, SpaceCounts.NETWORK_KEEP_MS) { App.connections.quota("/${conn.id}") }

    @Composable
    private fun spaceText(key: String, open: Boolean, keepMs: Long, read: suspend () -> StorageQuota?): String {
        // The closed menu is still composed, so only ask while it's open.
        LaunchedEffect(key, open) { if (open) SpaceCounts.shared.refresh(key, keepMs, read) }
        return SpaceCounts.shared.text(key)
    }

    @Composable
    private fun DrawerRow(icon: ImageVector, label: String, tint: Color, detail: String? = null, onClick: () -> Unit) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
            Column {
                Text(label, color = tint)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Pal.Silver) }
            }
        }
    }
}
