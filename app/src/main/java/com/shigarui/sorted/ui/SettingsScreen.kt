package com.shigarui.sorted.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri

import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.shigarui.sorted.App
import com.shigarui.sorted.BuildConfig
import com.shigarui.sorted.Diagnostics
import com.shigarui.sorted.data.RulesMarkdownSync
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.data.SyncProvider
import com.shigarui.sorted.rules.SortScheduler

import com.shigarui.sorted.storage.NasLink
import com.shigarui.sorted.storage.RemoteProtocol
import com.shigarui.sorted.storage.TransferManager
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onOpenManual: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = App.prefs
    val nasLink by App.nas.link.collectAsState()
    val savedConnections by App.connections.connections.collectAsState()

    var lanUrl by remember { mutableStateOf(prefs.nasLanUrl) }
    var remoteUrl by remember { mutableStateOf(prefs.nasRemoteUrl) }
    var nasUser by remember { mutableStateOf(prefs.nasUser) }
    var nasPass by remember { mutableStateOf(prefs.nasPassword) }
    var keepNasAlive by remember { mutableStateOf(prefs.keepNasAliveInBackground) }
    var testingNas by remember { mutableStateOf(false) }

    var scheduleEnabled by remember { mutableStateOf(prefs.scheduleEnabled) }
    var scheduleMinutes by remember { mutableIntStateOf(prefs.scheduleMinutes) }
    var wifiOnly by remember { mutableStateOf(prefs.scheduleWifiOnly) }
    var instantWatch by remember { mutableStateOf(prefs.instantWatchEnabled) }
    var lastRunSummary by remember { mutableStateOf(prefs.lastRuleRunSummary) }

    var syncLabel by remember { mutableStateOf(prefs.syncTreeLabel) }
    var safSyncEnabled by remember { mutableStateOf(prefs.safSyncEnabled) }
    var autoSyncMd by remember { mutableStateOf(prefs.autoSyncRulesMd) }
    var lastSyncSummary by remember { mutableStateOf(prefs.lastSyncSummary) }
    var selectedSyncProvider by remember { mutableStateOf(SyncProvider.SAF) }
    var testingSync by remember { mutableStateOf(false) }

    var gdriveEnabled by remember { mutableStateOf(prefs.gdriveSyncEnabled) }
    var gdriveToken by remember { mutableStateOf(prefs.gdriveAccessToken) }
    var gdriveFolderId by remember { mutableStateOf(prefs.gdriveFolderId) }

    var dropboxEnabled by remember { mutableStateOf(prefs.dropboxSyncEnabled) }
    var dropboxToken by remember { mutableStateOf(prefs.dropboxAccessToken) }
    var dropboxPath by remember { mutableStateOf(prefs.dropboxRemotePath) }

    var onedriveEnabled by remember { mutableStateOf(prefs.onedriveSyncEnabled) }
    var onedriveToken by remember { mutableStateOf(prefs.onedriveAccessToken) }
    var onedrivePath by remember { mutableStateOf(prefs.onedriveRemotePath) }

    var nasSyncEnabled by remember { mutableStateOf(prefs.nasSyncEnabled) }
    var nasSyncPath by remember { mutableStateOf(prefs.nasSyncPath) }

    var customDavEnabled by remember { mutableStateOf(prefs.customWebDavSyncEnabled) }
    var customDavUrl by remember { mutableStateOf(prefs.customWebDavUrl) }
    var customDavUser by remember { mutableStateOf(prefs.customWebDavUser) }
    var customDavPass by remember { mutableStateOf(prefs.customWebDavPassword) }
    var customDavPath by remember { mutableStateOf(prefs.customWebDavPath) }


    val safSyncPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val label = DocumentFile.fromTreeUri(ctx, uri)?.name ?: uri.lastPathSegment ?: "SAF Folder"
            prefs.syncTreeUri = uri.toString()
            prefs.syncTreeLabel = label
            syncLabel = label
            scope.launch {
                lastSyncSummary = App.repo.syncMarkdownNow()
                toast(ctx, lastSyncSummary)
            }
        }
    }

    val safBookmarkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val label = DocumentFile.fromTreeUri(ctx, uri)?.name ?: "SAF Folder"
            scope.launch {
                App.repo.addBookmark(label, StorageType.SAF, uri.toString(), "folder")
                toast(ctx, "Added SAF bookmark: $label")
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
        state = settingsScroll(),
        contentPadding = PaddingValues(bottom = 84.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Settings", style = MaterialTheme.typography.titleLarge)
                    Text("Sorted ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FrostButton("User Manual", icon = Icons.AutoMirrored.Filled.MenuBook) {
                        onOpenManual()
                    }
                    FrostButton("Setup wizard") { UiRequests.showSetup = true }
                }
            }
        }

        // --- Storage, SAF & Shizuku
        item {
            StorageAccessCard(onAddSafBookmark = { safBookmarkPicker.launch(null) })
        }

        // --- Built-In Wireless ADB Daemon, Per-Folder SAF Overrides & Optional Shizuku Fallback
        item {
            DeepAccessCard()
        }

        // --- NAS WebDAV Connection (LAN + Tailscale, Keystore AES-GCM encrypted password)
        item {
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Cloud, null, tint = Pal.BlueLight)
                    Text("  NAS Connection (WebDAV)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    val (pillText, pillColor) = when (val l = nasLink) {
                        is NasLink.Up -> "Up (${l.via})" to Pal.Mint
                        is NasLink.Checking -> "Checking…" to Pal.Gold
                        is NasLink.Down -> "Offline" to Pal.Coral
                        NasLink.Unknown -> (if (prefs.nasConfigured) "Saved" else "Not set") to Pal.Silver
                    }
                    PillTag(pillText, pillColor)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Tries LAN first, then Tailscale. Password is encrypted with Android Keystore AES-GCM and never logged.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = lanUrl,
                    onValueChange = { lanUrl = it },
                    label = { Text("LAN WebDAV URL") }, placeholder = { Text("http://192.168.1.50:5005") },
                    singleLine = true,
                    modifier = Modifier.stickField().fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = remoteUrl,
                    onValueChange = { remoteUrl = it },
                    label = { Text("Remote URL") }, placeholder = { Text("Optional Tailscale or remote URL") },
                    singleLine = true,
                    modifier = Modifier.stickField().fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = nasUser,
                        onValueChange = { nasUser = it },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.stickField().weight(1f),
                    )
                    OutlinedTextField(
                        value = nasPass,
                        onValueChange = { nasPass = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.stickField().weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccentButton(if (testingNas) "Testing…" else "Save & Test", enabled = !testingNas) {
                        prefs.nasLanUrl = lanUrl
                        prefs.nasRemoteUrl = remoteUrl
                        prefs.nasUser = nasUser
                        prefs.nasPassword = nasPass
                        scope.launch {
                            testingNas = true
                            val result = App.nas.testConnection()
                            testingNas = false
                            when (result) {
                                is NasLink.Up -> toast(ctx, "Connected via ${result.via}")
                                is NasLink.Down -> toast(ctx, result.reason)
                                else -> {}
                            }
                        }
                    }
                    FrostButton("Clear Creds") {
                        prefs.clearNasCredentials()
                        nasUser = ""
                        nasPass = ""
                        keepNasAlive = false
                        TransferManager.stopKeepAlive(ctx)
                        App.nas.forget("cleared")
                        toast(ctx, "Cleared NAS credentials")
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Keep NAS alive in background", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Uses a Wi-Fi lock and heartbeat during background transfers. Turns off after 30 idle minutes or when Android ends the session.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = keepNasAlive,
                        onCheckedChange = { on ->
                            keepNasAlive = on
                            prefs.keepNasAliveInBackground = on
                            TransferManager.syncKeepAlive(ctx)
                            toast(ctx, if (on) "Keeping NAS session alive in background" else "Background NAS keep-alive turned off")
                        },
                    )
                }
            }
        }

        // --- Extra connections: SFTP / FTP / FTPS / WebDAV
        item {
            ConnectionsCard()
        }

        // --- Start folders, folder sort, drives
        item {
            BrowsingSettingsCard()
        }

        // --- Search index & trash
        item {
            SearchAndTrashCard()
        }

        // --- Handheld controls
        item {
            HandheldControlsCard()
        }

        // --- Games (name lists, regions, RetroAchievements)
        item {
            GamesSettingsCard()
        }

        // --- Backup, export / import and automatic date-stamped backups
        item {
            BackupCard()
        }
        item {
            DataBackupCard()
        }

        // --- Schedule & Instant Watchers
        item {
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Schedule, null, tint = Pal.RustLight)
                    Text("  Auto-Sort Schedule & Watchers", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Instant folder watch (FileObserver)", style = MaterialTheme.typography.titleSmall)
                        Text("Automatically sort files seconds after they land in watched local folders.", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = instantWatch,
                        onCheckedChange = {
                            instantWatch = it
                            prefs.instantWatchEnabled = it
                            App.watcher.refreshAsync()
                        },
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Scheduled background runs (WorkManager)", style = MaterialTheme.typography.titleSmall)
                        Text("Also retries queued failures and prunes 14-day audit log.", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = scheduleEnabled,
                        onCheckedChange = {
                            scheduleEnabled = it
                            prefs.scheduleEnabled = it
                            SortScheduler.sync(ctx, prefs)
                        },
                    )
                }
                if (scheduleEnabled) {
                    Spacer(Modifier.height(6.dp))
                    Text("Interval", style = MaterialTheme.typography.labelMedium)
                    Text("For rules without a schedule of their own. Set one in the rule, or per folder in Rules → Folder Toggles.", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15 to "15m", 30 to "30m", 60 to "1h", 360 to "6h", 720 to "12h", 1440 to "24h").forEach { (mins, lbl) ->
                            FilterChip(
                                selected = scheduleMinutes == mins,
                                onClick = {
                                    scheduleMinutes = mins
                                    prefs.scheduleMinutes = mins
                                    SortScheduler.sync(ctx, prefs)
                                },
                                label = { Text(lbl) },
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Wi-Fi only (saves mobile data for NAS rules)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(
                            checked = wifiOnly,
                            onCheckedChange = {
                                wifiOnly = it
                                prefs.scheduleWifiOnly = it
                                SortScheduler.sync(ctx, prefs)
                            },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("Last run: $lastRunSummary", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                FrostButton("Run All Rules Now", icon = Icons.Filled.PlayArrow) {
                    scope.launch {
                        val res = App.executor.runAll(dryRun = false)
                        lastRunSummary = res.shortText()
                        prefs.lastRuleRunMs = System.currentTimeMillis()
                        prefs.lastRuleRunSummary = lastRunSummary
                        toast(ctx, lastRunSummary)
                    }
                }
            }
        }

        // --- Multi-Provider Rules Markdown Sync (SAF, Google Drive, Dropbox, OneDrive, NAS & Custom WebDAV)
        item {
            val gdriveConn = savedConnections.firstOrNull { it.protocol == RemoteProtocol.GDRIVE }
            val dropboxConn = savedConnections.firstOrNull { it.protocol == RemoteProtocol.DROPBOX }
            val onedriveConn = savedConnections.firstOrNull { it.protocol == RemoteProtocol.ONEDRIVE }

            val activeSyncCount = listOf(
                safSyncEnabled && prefs.syncTreeUri.isNotBlank(),
                gdriveEnabled && (gdriveConn != null || gdriveToken.isNotBlank()),
                dropboxEnabled && (dropboxConn != null || dropboxToken.isNotBlank()),
                onedriveEnabled && (onedriveConn != null || onedriveToken.isNotBlank()),
                nasSyncEnabled && prefs.nasConfigured,
                customDavEnabled && customDavUrl.isNotBlank(),
            ).count { it }

            fun saveCurrentSyncFields() {
                prefs.safSyncEnabled = safSyncEnabled
                prefs.gdriveSyncEnabled = gdriveEnabled
                prefs.gdriveAccessToken = gdriveToken
                prefs.gdriveFolderId = gdriveFolderId
                prefs.dropboxSyncEnabled = dropboxEnabled
                prefs.dropboxAccessToken = dropboxToken
                prefs.dropboxRemotePath = dropboxPath
                prefs.onedriveSyncEnabled = onedriveEnabled
                prefs.onedriveAccessToken = onedriveToken
                prefs.onedriveRemotePath = onedrivePath
                prefs.nasSyncEnabled = nasSyncEnabled
                prefs.nasSyncPath = nasSyncPath
                prefs.customWebDavSyncEnabled = customDavEnabled
                prefs.customWebDavUrl = customDavUrl
                prefs.customWebDavUser = customDavUser
                prefs.customWebDavPassword = customDavPass
                prefs.customWebDavPath = customDavPath
            }

            fun providerReady(p: SyncProvider): Boolean = when (p) {
                SyncProvider.SAF -> safSyncEnabled && prefs.syncTreeUri.isNotBlank()
                SyncProvider.GOOGLE_DRIVE -> gdriveEnabled && (gdriveConn != null || gdriveToken.isNotBlank())
                SyncProvider.DROPBOX -> dropboxEnabled && (dropboxConn != null || dropboxToken.isNotBlank())
                SyncProvider.ONEDRIVE -> onedriveEnabled && (onedriveConn != null || onedriveToken.isNotBlank())
                SyncProvider.NAS_WEBDAV -> nasSyncEnabled && prefs.nasConfigured
                SyncProvider.CUSTOM_WEBDAV -> customDavEnabled && customDavUrl.isNotBlank()
            }

            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Sync, null, tint = Pal.Mint)
                    Text("  Sync Options (Cloud & Local)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    PillTag(
                        if (activeSyncCount > 0) "$activeSyncCount Active" else "Local only",
                        if (activeSyncCount > 0) Pal.Mint else Pal.Silver,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Mirrors rules & folder toggles as ${RulesMarkdownSync.FILE_NAME} across Google Drive, Dropbox, OneDrive, NAS/WebDAV, or SAF (Syncthing / FolderSync). Tokens are encrypted in Keystore and never exported.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(6.dp))
                Text("Status: $lastSyncSummary", style = MaterialTheme.typography.labelSmall, color = Pal.Dim)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto-sync on rule edits", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = autoSyncMd, onCheckedChange = { autoSyncMd = it; prefs.autoSyncRulesMd = it })
                }

                Spacer(Modifier.height(6.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    SyncProvider.entries.forEach { p ->
                        val ready = providerReady(p)
                        FilterChip(
                            selected = selectedSyncProvider == p,
                            onClick = { selectedSyncProvider = p },
                            label = { Text(if (ready) "✓ ${p.label}" else p.label) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(selectedSyncProvider.subtitle, style = MaterialTheme.typography.bodySmall, color = Pal.BlueLight)
                Spacer(Modifier.height(6.dp))

                when (selectedSyncProvider) {
                    SyncProvider.SAF -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable SAF folder sync", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Switch(checked = safSyncEnabled, onCheckedChange = { safSyncEnabled = it; prefs.safSyncEnabled = it })
                        }
                        Text("SAF Folder: ${syncLabel.ifBlank { "Not selected" }}", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FrostButton("Pick Folder", icon = Icons.Filled.FolderOpen) { safSyncPicker.launch(null) }
                            FrostButton(if (testingSync) "Testing…" else "Test", enabled = !testingSync) {
                                scope.launch {
                                    testingSync = true
                                    val r = App.cloudSync.testProvider(SyncProvider.SAF)
                                    testingSync = false
                                    toast(ctx, "${r.provider.label}: ${r.detail}")
                                }
                            }
                            FrostButton("Pull .md", icon = Icons.Filled.Download) {
                                scope.launch {
                                    lastSyncSummary = App.repo.pullMarkdownFrom(SyncProvider.SAF)
                                    toast(ctx, lastSyncSummary)
                                }
                            }
                        }
                    }

                    SyncProvider.GOOGLE_DRIVE -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable Google Drive sync", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Switch(checked = gdriveEnabled, onCheckedChange = { gdriveEnabled = it; prefs.gdriveSyncEnabled = it })
                        }
                        if (gdriveConn != null) {
                            Text(
                                "✓ Using your signed-in Google Drive connection (${gdriveConn.name}) — tokens refresh automatically, no manual Bearer token needed.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Pal.Mint,
                            )
                        } else {
                            Text(
                                "Recommended: add a Google Drive account under Connections above (auto-refreshes, no token pasting). Or paste an optional manual Bearer token below:",
                                style = MaterialTheme.typography.bodySmall,
                                color = Pal.Gold,
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = gdriveToken,
                                onValueChange = { gdriveToken = it },
                                label = { Text("OAuth token") }, placeholder = { Text("Optional") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.stickField().fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = gdriveFolderId,
                            onValueChange = { gdriveFolderId = it },
                            label = { Text("Drive folder ID") }, placeholder = { Text("Leave blank for My Drive root") },
                            singleLine = true,
                            modifier = Modifier.stickField().fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AccentButton(if (testingSync) "Testing…" else "Save & Test", enabled = !testingSync) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    testingSync = true
                                    val r = App.cloudSync.testProvider(SyncProvider.GOOGLE_DRIVE)
                                    testingSync = false
                                    toast(ctx, "${r.provider.label}: ${r.detail}")
                                }
                            }
                            FrostButton("Pull .md", icon = Icons.Filled.Download) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    lastSyncSummary = App.repo.pullMarkdownFrom(SyncProvider.GOOGLE_DRIVE)
                                    toast(ctx, lastSyncSummary)
                                }
                            }
                            if (gdriveToken.isNotBlank()) {
                                FrostButton("Clear Token") {
                                    gdriveToken = ""
                                    prefs.clearCloudToken("gdrive_token")
                                    toast(ctx, "Cleared manual Google Drive token")
                                }
                            }
                        }
                    }

                    SyncProvider.DROPBOX -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable Dropbox sync", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Switch(checked = dropboxEnabled, onCheckedChange = { dropboxEnabled = it; prefs.dropboxSyncEnabled = it })
                        }
                        if (dropboxConn != null) {
                            Text(
                                "✓ Using your signed-in Dropbox connection (${dropboxConn.name}) — tokens refresh automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Pal.Mint,
                            )
                        } else {
                            Text(
                                "Tip: add Dropbox under Connections above for auto-refreshing sign-in, or paste a manual token below:",
                                style = MaterialTheme.typography.bodySmall,
                                color = Pal.Gold,
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = dropboxToken,
                                onValueChange = { dropboxToken = it },
                                label = { Text("Dropbox token") }, placeholder = { Text("Optional OAuth access token") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.stickField().fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = dropboxPath,
                            onValueChange = { dropboxPath = it },
                            label = { Text("Remote path") }, placeholder = { Text("/Sorted/sorted-rules.md") },
                            singleLine = true,
                            modifier = Modifier.stickField().fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AccentButton(if (testingSync) "Testing…" else "Save & Test", enabled = !testingSync) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    testingSync = true
                                    val r = App.cloudSync.testProvider(SyncProvider.DROPBOX)
                                    testingSync = false
                                    toast(ctx, "${r.provider.label}: ${r.detail}")
                                }
                            }
                            FrostButton("Pull .md", icon = Icons.Filled.Download) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    lastSyncSummary = App.repo.pullMarkdownFrom(SyncProvider.DROPBOX)
                                    toast(ctx, lastSyncSummary)
                                }
                            }
                            if (dropboxToken.isNotBlank()) {
                                FrostButton("Clear Token") {
                                    dropboxToken = ""
                                    prefs.clearCloudToken("dropbox_token")
                                    toast(ctx, "Cleared manual Dropbox token")
                                }
                            }
                        }
                    }

                    SyncProvider.ONEDRIVE -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable OneDrive sync", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Switch(checked = onedriveEnabled, onCheckedChange = { onedriveEnabled = it; prefs.onedriveSyncEnabled = it })
                        }
                        if (onedriveConn != null) {
                            Text(
                                "✓ Using your signed-in OneDrive connection (${onedriveConn.name}) — tokens refresh automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Pal.Mint,
                            )
                        } else {
                            Text(
                                "Tip: add OneDrive under Connections above for auto-refreshing sign-in, or paste a manual token below:",
                                style = MaterialTheme.typography.bodySmall,
                                color = Pal.Gold,
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedTextField(
                                value = onedriveToken,
                                onValueChange = { onedriveToken = it },
                                label = { Text("Graph token") }, placeholder = { Text("Optional bearer token") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.stickField().fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = onedrivePath,
                            onValueChange = { onedrivePath = it },
                            label = { Text("Remote path") }, placeholder = { Text("/Sorted/sorted-rules.md") },
                            singleLine = true,
                            modifier = Modifier.stickField().fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AccentButton(if (testingSync) "Testing…" else "Save & Test", enabled = !testingSync) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    testingSync = true
                                    val r = App.cloudSync.testProvider(SyncProvider.ONEDRIVE)
                                    testingSync = false
                                    toast(ctx, "${r.provider.label}: ${r.detail}")
                                }
                            }
                            FrostButton("Pull .md", icon = Icons.Filled.Download) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    lastSyncSummary = App.repo.pullMarkdownFrom(SyncProvider.ONEDRIVE)
                                    toast(ctx, lastSyncSummary)
                                }
                            }
                            if (onedriveToken.isNotBlank()) {
                                FrostButton("Clear Token") {
                                    onedriveToken = ""
                                    prefs.clearCloudToken("onedrive_token")
                                    toast(ctx, "Cleared manual OneDrive token")
                                }
                            }
                        }
                    }

                    SyncProvider.NAS_WEBDAV -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable NAS WebDAV sync", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Switch(checked = nasSyncEnabled, onCheckedChange = { nasSyncEnabled = it; prefs.nasSyncEnabled = it })
                        }
                        Text(
                            if (prefs.nasConfigured) "Reuses your configured NAS WebDAV connection above."
                            else "Configure your NAS connection in the card above first.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (prefs.nasConfigured) Pal.Mint else Pal.Gold,
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = nasSyncPath,
                            onValueChange = { nasSyncPath = it },
                            label = { Text("NAS path") }, placeholder = { Text("/Sorted/sorted-rules.md") },
                            singleLine = true,
                            modifier = Modifier.stickField().fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AccentButton(if (testingSync) "Testing…" else "Save & Test", enabled = !testingSync) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    testingSync = true
                                    val r = App.cloudSync.testProvider(SyncProvider.NAS_WEBDAV)
                                    testingSync = false
                                    toast(ctx, "${r.provider.label}: ${r.detail}")
                                }
                            }
                            FrostButton("Pull .md", icon = Icons.Filled.Download) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    lastSyncSummary = App.repo.pullMarkdownFrom(SyncProvider.NAS_WEBDAV)
                                    toast(ctx, lastSyncSummary)
                                }
                            }
                        }
                    }

                    SyncProvider.CUSTOM_WEBDAV -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable Custom WebDAV sync", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            Switch(checked = customDavEnabled, onCheckedChange = { customDavEnabled = it; prefs.customWebDavSyncEnabled = it })
                        }
                        OutlinedTextField(
                            value = customDavUrl,
                            onValueChange = { customDavUrl = it },
                            label = { Text("WebDAV base URL") }, placeholder = { Text("Nextcloud, Koofr, pCloud…") },
                            singleLine = true,
                            modifier = Modifier.stickField().fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = customDavUser,
                                onValueChange = { customDavUser = it },
                                label = { Text("Username") },
                                singleLine = true,
                                modifier = Modifier.stickField().weight(1f),
                            )
                            OutlinedTextField(
                                value = customDavPass,
                                onValueChange = { customDavPass = it },
                                label = { Text("Password") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.stickField().weight(1f),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = customDavPath,
                            onValueChange = { customDavPath = it },
                            label = { Text("Remote path") }, placeholder = { Text("/Sorted/sorted-rules.md") },
                            singleLine = true,
                            modifier = Modifier.stickField().fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AccentButton(if (testingSync) "Testing…" else "Save & Test", enabled = !testingSync) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    testingSync = true
                                    val r = App.cloudSync.testProvider(SyncProvider.CUSTOM_WEBDAV)
                                    testingSync = false
                                    toast(ctx, "${r.provider.label}: ${r.detail}")
                                }
                            }
                            FrostButton("Pull .md", icon = Icons.Filled.Download) {
                                saveCurrentSyncFields()
                                scope.launch {
                                    lastSyncSummary = App.repo.pullMarkdownFrom(SyncProvider.CUSTOM_WEBDAV)
                                    toast(ctx, lastSyncSummary)
                                }
                            }
                            FrostButton("Clear Creds") {
                                customDavUser = ""
                                customDavPass = ""
                                customDavEnabled = false
                                prefs.customWebDavSyncEnabled = false
                                prefs.customWebDavUser = ""
                                prefs.clearCloudToken("custom_webdav_pass")
                                toast(ctx, "Cleared Custom WebDAV credentials")
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccentButton("Sync All Enabled", icon = Icons.Filled.Sync) {
                        saveCurrentSyncFields()
                        scope.launch {
                            lastSyncSummary = App.repo.syncMarkdownNow()
                            toast(ctx, lastSyncSummary)
                        }
                    }
                    FrostButton("Share .md", icon = Icons.Filled.Share) {
                        scope.launch {
                            val md = App.repo.renderRulesMarkdown()
                            shareMarkdownFile(ctx, RulesMarkdownSync.FILE_NAME, md, "Sorted Auto-Sort Rules")
                        }
                    }
                }
            }
        }

        // --- ThemeCard (15-slot ThemeStore + HSV picker + Randomize)
        item {
            ThemeCard()
        }

        // --- Diagnostics (Rolling AppLog + Crash dump + Export to Download/Sorted + Share) and Send feedback; all scrubbed by LogScrubber
        item {
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.BugReport, null, tint = Pal.Gold)
                    Text("  Feedback & Diagnostics", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Send feedback reports a problem, an error or a feature idea with screenshots and the activity log. Export saves the log, crash reports, exit reasons and app logcat to Download/Sorted. Logins, passwords, keys, tokens, e-mail and IP addresses are removed from both.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccentButton("Send feedback", icon = Icons.Filled.Feedback) { UiRequests.showFeedback = true }
                    FrostButton("Export activity log", icon = Icons.Filled.Share) {
                        (ctx as? Activity)?.let { Diagnostics.export(it) }
                    }
                }
            }
        }
    }
}
