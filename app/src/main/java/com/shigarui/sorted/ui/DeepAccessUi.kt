package com.shigarui.sorted.ui

import android.app.Activity
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PhonelinkSetup
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.storage.BuiltInAdbManager
import com.shigarui.sorted.storage.BuiltInAdbStatus
import com.shigarui.sorted.storage.SafAndroidOverrides
import com.shigarui.sorted.storage.SafOverridePaths
import com.shigarui.sorted.storage.ShizukuBridge
import com.shigarui.sorted.storage.ShizukuStatus
import kotlinx.coroutines.launch

/**
 * One-time Wireless Debugging pairing dialog with live mDNS port auto-detection.
 * Pairs Sorted's Keystore-encrypted RSA key directly with Android's `adbd`, self-grants
 * `WRITE_SECURE_SETTINGS`, and spawns Sorted's own UID 2000 file daemon (no Shizuku app needed).
 */
@Composable
fun WirelessAdbPairDialog(
    onDismiss: () -> Unit,
    onPaired: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val discoveredPort by BuiltInAdbManager.discoveredPairingPort.collectAsState()

    var portText by remember { mutableStateOf("") }
    var codeText by remember { mutableStateOf("") }
    var pairing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        BuiltInAdbManager.startPairingDiscovery()
        onDispose { BuiltInAdbManager.stopPairingDiscovery() }
    }

    LaunchedEffect(discoveredPort) {
        val p = discoveredPort
        if (p != null && portText.isBlank()) {
            portText = p.toString()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!pairing) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.PhonelinkSetup, null, tint = Pal.Mint)
                Text("Pair Built-In Android/data Access")
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "One-time Wireless Debugging setup (no Shizuku app required):\n" +
                        "1. Open Developer Options in split-screen (or switch apps).\n" +
                        "2. Turn on Wireless Debugging → tap 'Pair device with pairing code'.\n" +
                        "3. Enter the pairing port & 6-digit code below.",
                    style = MaterialTheme.typography.bodySmall,
                )
                FrostButton("Open Developer Options", icon = Icons.Filled.Settings) {
                    BuiltInAdbManager.openDeveloperOptions(ctx)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                        label = { Text("Pairing Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.stickField().weight(1f),
                    )
                    if (discoveredPort != null) {
                        PillTag("Auto: $discoveredPort", Pal.Mint)
                    }
                }
                OutlinedTextField(
                    value = codeText,
                    onValueChange = { codeText = it.filter(Char::isDigit).take(6) },
                    label = { Text("6-Digit Pairing Code") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.stickField().fillMaxWidth(),
                )
                if (errorMsg != null) {
                    Text(errorMsg!!, style = MaterialTheme.typography.bodySmall, color = Pal.Coral)
                }
            }
        },
        confirmButton = {
            AccentButton(if (pairing) "Pairing…" else "Pair & Start", enabled = !pairing) {
                val port = portText.toIntOrNull() ?: 0
                scope.launch {
                    pairing = true
                    errorMsg = null
                    val res = BuiltInAdbManager.pairAndStart(port, codeText)
                    pairing = false
                    res.onSuccess { msg ->
                        toast(ctx, msg)
                        onPaired()
                        onDismiss()
                    }.onFailure { err ->
                        errorMsg = err.message ?: "Pairing failed"
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !pairing) { Text("Cancel") }
        },
    )
}

/**
 * Dialog to target a specific `/Android/data/<package>` (or `/Android/obb/<package>`) subfolder
 * before launching Android's SAF folder picker.
 */
@Composable
fun SafOverrideTargetDialog(
    initialPath: String,
    onDismiss: () -> Unit,
    onLaunchPicker: (targetLocalPath: String) -> Unit,
) {
    val storageRoot = remember {
        runCatching { Environment.getExternalStorageDirectory().absolutePath }
            .getOrDefault(SafOverridePaths.DEFAULT_STORAGE_ROOT)
    }
    var folderPath by remember {
        mutableStateOf(
            if (initialPath.isNotBlank()) initialPath
            else "$storageRoot/Android/data/"
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Grant Permanent Folder via SAF") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Enter the target folder path (e.g. /storage/emulated/0/Android/data/com.termux) or leave Android/data to pick a folder or an app's DocumentsProvider. Granted folders survive reboots without ADB or Shizuku.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = folderPath,
                    onValueChange = { folderPath = it },
                    label = { Text("Target Android/data or obb path") },
                    singleLine = true,
                    modifier = Modifier.stickField().fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            AccentButton("Open Picker") {
                onLaunchPicker(SafOverridePaths.normalizePath(folderPath))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * Settings card for Built-In Wireless ADB Daemon + Permanent Per-Folder SAF Overrides + Optional Shizuku Fallback.
 */
@Composable
fun DeepAccessCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = App.prefs

    val builtInStatus by BuiltInAdbManager.status.collectAsState()
    val builtInError by BuiltInAdbManager.lastError.collectAsState()
    val writeSecureGranted by BuiltInAdbManager.writeSecureGranted.collectAsState()
    val safGrants by SafAndroidOverrides.grants.collectAsState()
    val shizukuOnlyStatus by ShizukuBridge.shizukuOnlyStatus.collectAsState()

    var autoReconnect by remember { mutableStateOf(prefs.adbAutoReconnect) }
    var turnOffAfterStart by remember { mutableStateOf(prefs.adbTurnOffAfterStart) }
    var showPairDialog by remember { mutableStateOf(false) }
    var showSafTargetDialog by remember { mutableStateOf(false) }
    var pendingSafTargetPath by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }

    val safOverridePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data
        if (res.resultCode == Activity.RESULT_OK && uri != null) {
            val added = SafAndroidOverrides.addGrant(uri, pendingSafTargetPath)
            added.onSuccess { grant ->
                toast(ctx, "Permanent SAF override saved: ${grant.label}")
            }.onFailure { err ->
                toast(ctx, err.message ?: "Could not save SAF override")
            }
        }
        pendingSafTargetPath = null
    }

    if (showPairDialog) {
        WirelessAdbPairDialog(onDismiss = { showPairDialog = false })
    }

    if (showSafTargetDialog) {
        SafOverrideTargetDialog(
            initialPath = "",
            onDismiss = { showSafTargetDialog = false },
            onLaunchPicker = { targetPath ->
                showSafTargetDialog = false
                pendingSafTargetPath = targetPath
                runCatching { safOverridePicker.launch(SafAndroidOverrides.buildGrantIntent(targetPath)) }
                    .onFailure { toast(ctx, "Couldn't open system folder picker") }
            },
        )
    }

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Security, null, tint = Pal.Mint)
            Text("  Android/data & obb Overrides", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            val (badge, color) = when (builtInStatus) {
                BuiltInAdbStatus.CONNECTED -> "Built-In Active" to Pal.Mint
                BuiltInAdbStatus.CONNECTING -> "Connecting…" to Pal.Gold
                BuiltInAdbStatus.DISCONNECTED -> if (safGrants.isNotEmpty()) "SAF (${safGrants.size})" to Pal.BlueLight else "Standby" to Pal.Silver
                BuiltInAdbStatus.NOT_PAIRED -> when {
                    shizukuOnlyStatus == ShizukuStatus.READY -> "Shizuku" to Pal.Mint
                    safGrants.isNotEmpty() -> "SAF (${safGrants.size})" to Pal.BlueLight
                    else -> "Not Set" to Pal.Dim
                }
            }
            PillTag(badge, color)
        }

        Spacer(Modifier.height(10.dp))

        // 1. Built-in Wireless ADB Daemon (No Shizuku App Needed)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("1. Built-In Helper (No Shizuku App)", style = MaterialTheme.typography.titleSmall)
                Text(
                    when (builtInStatus) {
                        BuiltInAdbStatus.CONNECTED ->
                            "Running directly inside Sorted (UID 2000). Full access to Android/data & obb."
                        BuiltInAdbStatus.CONNECTING ->
                            "Starting Sorted's local helper via Wireless Debugging…"
                        BuiltInAdbStatus.DISCONNECTED ->
                            if (writeSecureGranted) "Paired & auto-reconnect armed — restarts automatically on Wi-Fi after reboot."
                            else "Paired — tap Connect while Wireless Debugging is on (will auto-arm reboot reconnect)."
                        BuiltInAdbStatus.NOT_PAIRED ->
                            "Pair once with Wireless Debugging so Sorted accesses Android/data & obb without Shizuku."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (writeSecureGranted) {
            Spacer(Modifier.height(4.dp))
            PillTag("Auto-Reconnect Permission Granted (WRITE_SECURE_SETTINGS)", Pal.Mint)
        }
        if (!builtInError.isNullOrBlank() && builtInStatus != BuiltInAdbStatus.CONNECTED) {
            Spacer(Modifier.height(4.dp))
            Text(builtInError!!, style = MaterialTheme.typography.bodySmall, color = Pal.Coral)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (builtInStatus) {
                BuiltInAdbStatus.NOT_PAIRED -> {
                    AccentButton("Pair Once", icon = Icons.Filled.PhonelinkSetup) { showPairDialog = true }
                }
                BuiltInAdbStatus.DISCONNECTED -> {
                    AccentButton("Connect", icon = Icons.Filled.Link) {
                        scope.launch {
                            val res = BuiltInAdbManager.connectAndStartDaemon(allowEnableWifiAdb = true)
                            res.onSuccess { toast(ctx, "Built-in Android/data helper connected") }
                                .onFailure { toast(ctx, it.message ?: "Connect failed") }
                        }
                    }
                    FrostButton("Re-pair") { showPairDialog = true }
                    FrostButton("Forget") {
                        scope.launch {
                            BuiltInAdbManager.forgetPairing()
                            toast(ctx, "Cleared built-in pairing")
                        }
                    }
                }
                BuiltInAdbStatus.CONNECTING -> {
                    FrostButton("Connecting…", enabled = false) {}
                }
                BuiltInAdbStatus.CONNECTED -> {
                    FrostButton("Stop Helper") {
                        scope.launch {
                            BuiltInAdbManager.stopDaemon()
                            toast(ctx, "Stopped built-in helper")
                        }
                    }
                    FrostButton("Re-pair") { showPairDialog = true }
                }
            }
        }

        if (builtInStatus != BuiltInAdbStatus.NOT_PAIRED) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-reconnect on Wi-Fi after reboot", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Uses self-granted WRITE_SECURE_SETTINGS to restart the helper silently after a reboot.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = autoReconnect,
                    onCheckedChange = { on ->
                        autoReconnect = on
                        prefs.adbAutoReconnect = on
                    },
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Turn off Wireless Debugging after connect", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Optional. Leave off if Android stops background helpers when Wireless Debugging turns off.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = turnOffAfterStart,
                    onCheckedChange = { on ->
                        turnOffAfterStart = on
                        prefs.adbTurnOffAfterStart = on
                    },
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Pal.Dim.copy(alpha = 0.25f))
        Spacer(Modifier.height(10.dp))

        // 2. Permanent Per-Folder SAF Overrides
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("2. Permanent Per-Folder SAF Overrides", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Persisted folder grants survive reboots with zero ADB or Shizuku (checked first; works for apps exposing DocumentsProvider or allowed Android/data subfolders). Sorted's own folder is always accessible natively.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        if (safGrants.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                safGrants.forEach { grant ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(grant.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(grant.localPath, style = MaterialTheme.typography.labelSmall, color = Pal.Silver, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(
                            onClick = {
                                SafAndroidOverrides.removeGrant(grant.localPath)
                                toast(ctx, "Removed SAF override: ${grant.label}")
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Filled.Delete, "Remove SAF override", tint = Pal.Coral, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        FrostButton("Grant Folder via SAF", icon = Icons.Filled.FolderOpen) {
            showSafTargetDialog = true
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Pal.Dim.copy(alpha = 0.25f))
        Spacer(Modifier.height(10.dp))

        // 3. Optional Shizuku Fallback
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("3. Shizuku Fallback (Optional)", style = MaterialTheme.typography.titleSmall)
                Text(
                    when (shizukuOnlyStatus) {
                        ShizukuStatus.READY -> "Shizuku connected (used if built-in helper isn't running)"
                        ShizukuStatus.CONNECTING -> "Connecting to Shizuku…"
                        ShizukuStatus.PERMISSION_NEEDED -> "Shizuku running — tap Grant if you prefer Shizuku"
                        ShizukuStatus.NOT_RUNNING -> "Installed, not running (not needed when built-in helper is active)"
                        ShizukuStatus.NOT_INSTALLED -> "Not installed — not required"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            when (shizukuOnlyStatus) {
                ShizukuStatus.READY -> PillTag("Ready", Pal.Mint)
                ShizukuStatus.CONNECTING -> PillTag("Connecting…", Pal.Gold)
                ShizukuStatus.PERMISSION_NEEDED -> AccentButton("Grant") { ShizukuBridge.requestPermission() }
                ShizukuStatus.NOT_RUNNING -> FrostButton("Open") {
                    if (!ShizukuBridge.openShizukuApp(ctx)) toast(ctx, "Couldn't launch Shizuku")
                }
                ShizukuStatus.NOT_INSTALLED -> PillTag("Optional", Pal.Dim)
            }
        }
    }
}
