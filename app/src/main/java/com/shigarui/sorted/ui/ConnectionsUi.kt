package com.shigarui.sorted.ui

import java.io.IOException
import com.shigarui.sorted.storage.TokenSource
import com.shigarui.sorted.storage.OAuthUrls
import com.shigarui.sorted.storage.OAuthTokens
import com.shigarui.sorted.storage.OAuthBridge
import com.shigarui.sorted.storage.GoogleDriveAuth
import com.shigarui.sorted.storage.CloudAccounts
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.LocalStorage
import com.shigarui.sorted.storage.RemoteConnection
import com.shigarui.sorted.storage.RemotePaths
import com.shigarui.sorted.storage.RemoteProtocol
import kotlinx.coroutines.launch

fun storageIcon(storage: StorageType): ImageVector = when (storage) {
    StorageType.NAS_WEBDAV -> Icons.Filled.Cloud
    StorageType.REMOTE -> Icons.Filled.Dns
    else -> Icons.Filled.Smartphone
}

/** Short label for a pane's storage pill: "Local", "NAS", or the open connection's name. */
fun storageLabel(storage: StorageType, path: String): String = when (storage) {
    StorageType.NAS_WEBDAV -> "NAS"
    StorageType.REMOTE -> {
        val id = RemotePaths.split(path).first
        if (id.isEmpty()) "Connections" else App.connections.get(id)?.name ?: id
    }
    StorageType.LOCAL -> com.shigarui.sorted.storage.StorageVolumes.volumeOf(path)?.label ?: storage.label
    else -> storage.label
}

/**
 * Menu of places a pane can open: phone, NAS, every saved connection, and "Add connection…".
 * [onPick] gets the storage and the folder to open.
 */
@Composable
fun StoragePickerMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onPick: (StorageType, String) -> Unit,
    onAddConnection: () -> Unit,
    onConfigureNas: () -> Unit,
) {
    val connections by App.connections.connections.collectAsState()
    val volumes by com.shigarui.sorted.storage.StorageVolumes.volumes.collectAsState()
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, containerColor = Pal.Sheet) {
        DropdownMenuItem(
            text = { Text("Phone storage") },
            leadingIcon = { Icon(Icons.Filled.Smartphone, null, tint = Pal.Gold) },
            onClick = { onDismiss(); onPick(StorageType.LOCAL, LocalStorage.defaultRoot()) },
        )
        // USB drives and SD cards that are plugged in right now
        volumes.forEach { v ->
            DropdownMenuItem(
                text = {
                    Column {
                        Text(v.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val space = androidx.compose.runtime.produceState<com.shigarui.sorted.storage.DriveSpace?>(null, v.path) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.shigarui.sorted.storage.StorageVolumes.spaceOf(v.path) }
                        }.value
                        Text(
                            v.path + (space?.let { " · ${it.longText}" } ?: "") + if (v.readOnly) " · read-only" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (space?.isLow == true) Pal.RustLight else Color.Unspecified,
                            maxLines = 1,
                        )
                    }
                },
                leadingIcon = { Icon(if (v.isUsb) Icons.Filled.Usb else Icons.Filled.SdCard, null, tint = Pal.Gold) },
                onClick = { onDismiss(); onPick(StorageType.LOCAL, v.path) },
            )
        }
        DropdownMenuItem(
            text = { Text(if (App.prefs.nasConfigured) "NAS (WebDAV)" else "NAS: set up in Settings") },
            leadingIcon = { Icon(Icons.Filled.Cloud, null, tint = Pal.BlueLight) },
            onClick = {
                onDismiss()
                if (App.prefs.nasConfigured) onPick(StorageType.NAS_WEBDAV, "/") else onConfigureNas()
            },
        )
        if (connections.isNotEmpty()) HorizontalDivider(color = Color.White.copy(alpha = 0.09f))
        connections.forEach { c ->
            DropdownMenuItem(
                text = {
                    Column {
                        Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${c.protocol.label} · ${c.subtitle}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                leadingIcon = { Icon(Icons.Filled.Dns, null, tint = Pal.Mint) },
                onClick = { onDismiss(); onPick(StorageType.REMOTE, "/${c.id}") },
            )
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.09f))
        DropdownMenuItem(
            text = { Text("Add connection (SFTP, FTP, WebDAV)…") },
            leadingIcon = { Icon(Icons.Filled.Add, null, tint = Pal.RustLight) },
            onClick = { onDismiss(); onAddConnection() },
        )
    }
}

/** Settings card: the list of saved connections with add / edit / remove. */
@Composable
fun ConnectionsCard() {
    val ctx = LocalContext.current
    val connections by App.connections.connections.collectAsState()
    var editing by remember { mutableStateOf<RemoteConnection?>(null) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<RemoteConnection?>(null) }

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Dns, null, tint = Pal.Mint)
            Text("  Connections", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            PillTag(if (connections.isEmpty()) "None" else "${connections.size} saved", if (connections.isEmpty()) Pal.Silver else Pal.Mint)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Add more servers alongside your NAS: SFTP, FTP, FTPS, or any WebDAV cloud (Nextcloud, pCloud, Koofr, Box…). " +
                "Open them from the storage pill on either pane, copy/move between them, and use them in rules. Passwords and keys are Keystore-encrypted.",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(8.dp))
        connections.forEach { c ->
            Row(
                Modifier.fillMaxWidth().clickable { editing = c }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Dns, null, tint = Pal.Mint, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(c.name, color = Pal.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(c.subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                PillTag(c.protocol.label, Pal.BlueLight)
                IconButton(onClick = { editing = c }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Edit, "Edit", tint = Pal.Silver, modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = { removing = c }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Delete, "Remove", tint = Pal.Dim, modifier = Modifier.size(17.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        AccentButton("Add connection", icon = Icons.Filled.Add) { adding = true }
    }

    if (adding || editing != null) {
        ConnectionEditorDialog(
            existing = editing,
            onDismiss = { adding = false; editing = null },
            onSaved = { saved ->
                adding = false
                editing = null
                toast(ctx, "Saved ${saved.name}")
            },
        )
    }
    removing?.let { c ->
        ConfirmDialog(
            title = "Remove ${c.name}?",
            body = "Removes the saved server and its password from this phone. Nothing on the server is touched. " +
                "Rules that use it will fail until you add it again with the same name.",
            confirm = "Remove",
            onDismiss = { removing = null },
            onConfirm = {
                App.connections.delete(c.id)
                removing = null
                toast(ctx, "Removed ${c.name}")
            },
        )
    }
}

/** Add or edit one connection, with a Test button that tries the unsaved values. */
@Composable
fun ConnectionEditorDialog(
    existing: RemoteConnection?,
    onDismiss: () -> Unit,
    onSaved: (RemoteConnection) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var protocol by remember { mutableStateOf(existing?.protocol ?: RemoteProtocol.SFTP) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf((existing?.port ?: protocol.defaultPort).toString()) }
    var user by remember { mutableStateOf(existing?.username ?: "") }
    var password by remember { mutableStateOf("") }
    var privateKey by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var root by remember { mutableStateOf(existing?.rootPath ?: "/") }
    var passive by remember { mutableStateOf(existing?.passive ?: true) }
    var selfSigned by remember { mutableStateOf(existing?.allowSelfSigned ?: false) }
    var hostKey by remember { mutableStateOf(existing?.hostKeyFingerprint ?: "") }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val ctx = LocalContext.current
    val isDav = protocol == RemoteProtocol.WEBDAV
    // Saved secrets only carry over while the connection keeps its type.
    val keepSecrets = existing != null && existing.protocol == protocol
    val keepPassword = keepSecrets && existing.hasPassword == true
    val keepKey = keepSecrets && existing.hasPrivateKey == true
    val signedIn = when (protocol) {
        RemoteProtocol.GDRIVE -> user.isNotBlank()
        RemoteProtocol.DROPBOX, RemoteProtocol.ONEDRIVE -> password.isNotEmpty() || keepPassword
        else -> true
    }
    var dropboxVerifier by remember { mutableStateOf("") }
    var dropboxCode by remember { mutableStateOf("") }
    var signingIn by remember { mutableStateOf(false) }

    suspend fun finishGoogle(token: String?) {
        if (token == null) {
            result = false to "Google didn't return a sign-in"
            return
        }
        user = try {
            CloudAccounts.google(token)
        } catch (e: CloudAccounts.RejectedDriveToken) {
            GoogleDriveAuth.clearRejectedToken(ctx, token)
            user = ""
            result = false to e.message.orEmpty()
            return
        }.ifEmpty { throw IOException("Signed in, but couldn't read the Google account") }
        result = true to "Signed in as $user"
    }

    val googleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        scope.launch {
            try {
                finishGoogle(GoogleDriveAuth.resultFromIntent(ctx, r.data).accessToken)
            } catch (e: Exception) {
                result = false to "Google sign-in cancelled or failed: ${e.message}"
            }
            signingIn = false
        }
    }

    if (signingIn && protocol == RemoteProtocol.ONEDRIVE) {
        androidx.compose.material3.TextButton(onClick = { OAuthBridge.cancel(); signingIn = false }) {
            androidx.compose.material3.Text("Cancel browser sign-in")
        }
    }
    // OneDrive comes back from the browser through OAuthRedirectActivity.
    androidx.compose.runtime.DisposableEffect(protocol) {
        onDispose { if (protocol == RemoteProtocol.ONEDRIVE) OAuthBridge.cancel() }
    }
    val redirect by OAuthBridge.results.collectAsState()
    LaunchedEffect(redirect) {
        val r = redirect ?: return@LaunchedEffect
        val expected = OAuthBridge.pendingState
        val verifier = OAuthBridge.pendingVerifier
        try {
        if (protocol != RemoteProtocol.ONEDRIVE) return@LaunchedEffect

        when {
            r.error != null -> result = false to "Microsoft sign-in: ${r.error}"
            expected.isBlank() || r.state != expected || r.code == null -> result = false to "Sign-in reply didn't match: try again"
            else -> try {
                val (access, refresh) = OAuthTokens.oneDriveExchange(host, r.code, verifier)
                password = refresh
                user = CloudAccounts.microsoft(access.value)
                result = true to "Signed in" + if (user.isNotEmpty()) " as $user" else ""
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                result = false to (e.message ?: "Microsoft sign-in failed")
            }
        }
        } finally {
            if (OAuthBridge.pendingState == expected) OAuthBridge.cancel()
            signingIn = false
        }
    }

    fun draft(): RemoteConnection? {
        val p = port.trim().toIntOrNull() ?: protocol.defaultPort
        RemotePaths.validate(protocol, name, host, p)?.let { result = false to it; return null }
        if (!signedIn) {
            result = false to "Sign in to ${protocol.label} first"
            return null
        }
        return RemoteConnection(
            id = existing?.id ?: App.connections.newId(name),
            name = name.trim(),
            protocol = protocol,
            host = host.trim(),
            port = if (isDav || protocol.isCloud) protocol.defaultPort else p,
            username = user.trim(),
            rootPath = RemotePaths.normalize(root.ifBlank { "/" }),
            passive = passive,
            allowSelfSigned = selfSigned,
            hostKeyFingerprint = hostKey,
        )
    }
    // Blank secret fields keep what's saved when editing; for a new connection blank means "none".
    fun pw() = password.ifEmpty { if (keepSecrets) null else "" }
    fun key() = privateKey.ifBlank { if (keepSecrets) null else "" }
    fun phrase() = passphrase.ifEmpty { if (keepSecrets) null else "" }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text(if (existing == null) "Add connection" else "Edit ${existing.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RemoteProtocol.entries.forEach { pr ->
                        FilterChip(
                            selected = protocol == pr,
                            onClick = {
                                if (pr != protocol) {
                                    if (port.toIntOrNull() == protocol.defaultPort || port.isBlank()) port = pr.defaultPort.toString()
                                    password = ""
                                    if (pr.isCloud || protocol.isCloud) {
                                        // A sign-in or server address doesn't carry between these kinds.
                                        user = if (existing?.protocol == pr) existing.username else ""
                                        host = if (existing?.protocol == pr) existing.host else ""
                                    }
                                    if (name.isBlank() || name == protocol.label) name = if (pr.isCloud) pr.label else ""
                                    protocol = pr
                                    result = null
                                }
                            },
                            label = { Text(pr.label) },
                        )
                    }
                }
                Text(protocol.hint, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, label = { Text("Name (e.g. Home server)") }, singleLine = true, modifier = Modifier.stickField().fillMaxWidth())
                if (protocol.isCloud) {
                    CloudSignInSection(
                        protocol = protocol,
                        clientId = host,
                        onClientId = { host = it.trim() },
                        account = user,
                        signedIn = signedIn,
                        busy = signingIn,
                        dropboxCode = dropboxCode,
                        onDropboxCode = { dropboxCode = it },
                        onSignIn = {
                            result = null
                            when (protocol) {
                                RemoteProtocol.GDRIVE -> {
                                    signingIn = true
                                    scope.launch {
                                        try {
                                            val r = GoogleDriveAuth.authorize(ctx, null)
                                            val pending = r.pendingIntent
                                            if (r.hasResolution() && pending != null) {
                                                googleLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                                            } else {
                                                finishGoogle(r.accessToken)
                                                signingIn = false
                                            }
                                        } catch (e: Exception) {
                                            signingIn = false
                                            result = false to "Google sign-in failed: ${e.message}. Is the Android OAuth client set up for this app?"
                                        }
                                    }
                                }
                                RemoteProtocol.DROPBOX -> {
                                    if (host.isBlank()) { result = false to "Enter your Dropbox App key first"; return@CloudSignInSection }
                                    dropboxVerifier = OAuthUrls.newVerifier()
                                    dropboxCode = ""
                                    OAuthBridge.openBrowser(ctx, OAuthUrls.dropboxAuthorize(host, OAuthUrls.challenge(dropboxVerifier)))
                                    result = true to "Tap Allow in Dropbox, copy the code it shows, paste it below, then Finish."
                                }
                                else -> {
                                    if (host.isBlank()) { result = false to "Enter your Application (client) ID first"; return@CloudSignInSection }
                                    val (verifier, state) = OAuthBridge.begin()
                                    signingIn = true
                                    OAuthBridge.openBrowser(ctx, OAuthUrls.oneDriveAuthorize(host, OAuthUrls.challenge(verifier), state))
                                }
                            }
                        },
                        onDropboxFinish = {
                            if (dropboxVerifier.isEmpty()) { result = false to "Tap Sign in first"; return@CloudSignInSection }
                            signingIn = true
                            scope.launch {
                                result = try {
                                    val refresh = OAuthTokens.dropboxExchange(host, dropboxCode, dropboxVerifier)
                                    password = refresh
                                    val appKey = host
                                    user = CloudAccounts.dropbox(TokenSource { OAuthTokens.dropboxRefresh(appKey, refresh) })
                                    dropboxCode = ""
                                    true to "Signed in" + if (user.isNotEmpty()) " as $user" else ""
                                } catch (e: Exception) {
                                    false to (e.message ?: "Dropbox sign-in failed")
                                }
                                signingIn = false
                            }
                        },
                    )
                } else if (isDav) {
                    OutlinedTextField(
                        host, { host = it },
                        label = { Text("WebDAV URL") },
                        placeholder = { Text("https://cloud.example.com/remote.php/dav/files/me") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.stickField().fillMaxWidth(),
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            host, { host = it },
                            label = { Text("Server or IP") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.stickField().weight(1f),
                        )
                        OutlinedTextField(
                            port, { port = it.filter(Char::isDigit).take(5) },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.stickField().width(90.dp),
                        )
                    }
                }
                if (!protocol.isCloud) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        user, { user = it },
                        label = { Text(if (protocol == RemoteProtocol.FTP) "Username (blank = anonymous)" else "Username") },
                        singleLine = true,
                        modifier = Modifier.stickField().weight(1f),
                    )
                    OutlinedTextField(
                        password, { password = it },
                        label = { Text(if (keepPassword) "Password (saved)" else "Password") },
                        placeholder = { if (keepPassword) Text("leave blank to keep") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.stickField().weight(1f),
                    )
                }
                if (protocol == RemoteProtocol.SFTP) {
                    OutlinedTextField(
                        privateKey, { privateKey = it },
                        label = { Text(if (keepKey) "Private key (saved)" else "Private key (optional)") },
                        placeholder = { Text(if (keepKey) "leave blank to keep" else "paste -----BEGIN … PRIVATE KEY-----") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.stickField().fillMaxWidth(),
                    )
                    if (privateKey.isNotBlank() || keepKey) {
                        OutlinedTextField(
                            passphrase, { passphrase = it },
                            label = { Text("Key passphrase (if any)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.stickField().fillMaxWidth(),
                        )
                    }
                }
                OutlinedTextField(
                    root, { root = it },
                    label = { Text(if (isDav) "Start folder inside that URL" else if (protocol.isCloud) "Start folder (/ = top of your ${protocol.label})" else "Start folder on server") },
                    singleLine = true,
                    modifier = Modifier.stickField().fillMaxWidth(),
                )
                if (protocol == RemoteProtocol.FTP || protocol == RemoteProtocol.FTPS) {
                    SwitchLine("Passive mode", "Leave on unless your server says otherwise", passive) { passive = it }
                }
                if (protocol == RemoteProtocol.FTPS || (isDav && host.trim().startsWith("https", ignoreCase = true))) {
                    SwitchLine("Allow self-signed certificate", "Only for your own home server", selfSigned) { selfSigned = it }
                }
                if (protocol == RemoteProtocol.FTP) {
                    Text("Plain FTP sends your password unencrypted: use it only on your home network.", color = Pal.Gold, style = MaterialTheme.typography.bodySmall)
                }
                if (protocol == RemoteProtocol.SFTP && hostKey.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Server key: ${hostKey.take(28)}…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { hostKey = "" }) { Text("Forget") }
                    }
                }
                result?.let { (ok, msg) ->
                    Text(msg, color = if (ok) Pal.Mint else Pal.Coral, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(
                    enabled = !testing,
                    onClick = {
                        val d = draft() ?: return@TextButton
                        testing = true
                        result = true to "Testing…"
                        scope.launch {
                            result = try {
                                val (msg, learned) = App.connections.test(d, pw(), key(), phrase())
                                if (protocol == RemoteProtocol.SFTP) hostKey = learned
                                true to msg
                            } catch (e: Exception) {
                                false to (e.message ?: e.javaClass.simpleName)
                            }
                            testing = false
                        }
                    },
                ) { Text(if (testing) "Testing…" else "Test") }
                TextButton(onClick = {
                    val d = draft() ?: return@TextButton
                    App.connections.save(d, pw(), key(), phrase())
                    onSaved(d)
                }) { Text("Save") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Sign-in block for Google Drive, Dropbox and OneDrive, with the one-time setup in plain words. */
@Composable
private fun CloudSignInSection(
    protocol: RemoteProtocol,
    clientId: String,
    onClientId: (String) -> Unit,
    account: String,
    signedIn: Boolean,
    busy: Boolean,
    dropboxCode: String,
    onDropboxCode: (String) -> Unit,
    onSignIn: () -> Unit,
    onDropboxFinish: () -> Unit,
) {
    val setup = when (protocol) {
        RemoteProtocol.GDRIVE -> "Choose a Google account. Sorted requests full Drive access to browse existing files, transfer files and sync rules."
        RemoteProtocol.DROPBOX -> "One-time setup: at dropbox.com/developers/apps create a Scoped access, Full Dropbox app, tick the files.* and " +
            "account_info.read permissions, and paste its App key here."
        else -> "One-time setup: in entra.microsoft.com → App registrations, register an app for personal and work accounts with a " +
            "Public client redirect URI ${OAuthUrls.REDIRECT_URI}, and paste its Application (client) ID here."
    }
    Text(setup, style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    if (protocol != RemoteProtocol.GDRIVE) {
        OutlinedTextField(
            clientId, onClientId,
            label = { Text(if (protocol == RemoteProtocol.DROPBOX) "Dropbox App key" else "Application (client) ID") },
            singleLine = true,
            modifier = Modifier.stickField().fillMaxWidth(),
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                signedIn && account.isNotBlank() -> "Signed in as $account"
                signedIn -> "Signed in"
                else -> "Not signed in"
            },
            color = if (signedIn) Pal.Mint else Pal.Silver,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(enabled = !busy, onClick = onSignIn) {
            Text(
                when {
                    busy -> "Waiting…"
                    signedIn -> "Sign in again"
                    protocol == RemoteProtocol.GDRIVE -> "Sign in with Google"
                    protocol == RemoteProtocol.DROPBOX -> "Sign in"
                    else -> "Sign in with Microsoft"
                }
            )
        }
    }
    if (protocol == RemoteProtocol.DROPBOX) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                dropboxCode, onDropboxCode,
                label = { Text("Code from Dropbox") },
                singleLine = true,
                modifier = Modifier.stickField().weight(1f),
            )
            TextButton(enabled = !busy && dropboxCode.isNotBlank(), onClick = onDropboxFinish) { Text("Finish") }
        }
    }
}

@Composable
private fun SwitchLine(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
