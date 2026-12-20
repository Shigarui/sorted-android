package com.shigarui.sorted.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.UpdatePolicy
import com.shigarui.sorted.storage.AppUpdates
import com.shigarui.sorted.storage.ApkInstaller
import com.shigarui.sorted.storage.TransferManager
import com.shigarui.sorted.storage.UpdateJob
import com.shigarui.sorted.storage.FilePaths
import kotlinx.coroutines.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppUpdatesTool() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("app_watches", Context.MODE_PRIVATE) }
    var repos by remember { mutableStateOf(prefs.getStringSet("repos", emptySet()).orEmpty().toSortedSet()) }
    val channels = remember { mutableStateMapOf<String, AppFeeds.Channel>() }
    fun channel(id: String) = channels[id] ?: AppFeeds.Channel.entries.firstOrNull {
        it.name == prefs.getString("channel:$id", null)
    } ?: AppFeeds.Channel.Stable
    val staged by AppUpdates.results.collectAsState()
    val transfers by TransferManager.queue.rows.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    DisposableEffect(ctx) {
        val lifecycle = (ctx as? androidx.activity.ComponentActivity)?.lifecycle
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    var adding by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<AppFeeds.Preview?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val seen = remember { mutableStateMapOf<String, Long>() }
    val results = remember { mutableStateMapOf<String, AppFeeds.Release>() }
    val errors = remember { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    fun save(ids: Collection<String>) {
        repos = ids.toSortedSet()
        prefs.edit().putStringSet("repos", repos).apply()
    }
    fun review(read: () -> String) {
        busy = true
        message = ""
        scope.launch {
            try {
                preview = withContext(Dispatchers.IO) { AppFeeds.preview(read(), repos) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: StackOverflowError) {
                message = "JSON nesting too deep."
            } catch (_: Exception) {
                message = "Cannot read list. Use GitHub URLs or Obtainium JSON up to 1 MiB and 1,000 entries."
            } finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && uri.scheme == "content") review { checkNotNull(ctx.contentResolver.openInputStream(uri)).use(AppFeeds::readBounded) }
    }
    fun check(ids: List<String>) {
        busy = true
        scope.launch {
            try {
                for ((i, id) in ids.withIndex()) {
                    message = "Checking ${i + 1}/${ids.size} · $id"
                    try {
                        val selected = channel(id)
                        results[id] = withContext(Dispatchers.IO) { AppFeeds.latest(id, selected) }
                        errors.remove(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: AppFeeds.CheckError) {
                        errors[id] = e.reason
                        if (e.stop) {
                            message = "Stopped after ${i + 1} checks. ${e.reason}"
                            return@launch
                        }
                    } catch (_: Exception) {
                        errors[id] = "Could not read release. Check connection or try later."
                    }
                }
                message = "Checked ${ids.size} · ${ids.count { it in errors }} unavailable"
            } finally { busy = false }
        }
    }

    LaunchedEffect(Unit) { focus.requestFocus() }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            FlowRow {
                TextButton(enabled = !busy, modifier = Modifier.focusRequester(focus), onClick = {
                    adding = !adding
                    input = ""
                    preview = null
                    message = ""
                }) { Text(if (adding) "Back to list" else "Add / import") }
                if (!adding) {
                    Button(enabled = !busy && repos.isNotEmpty(), onClick = { check(repos.toList()) }) { Text("Check all") }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotBlank()) Text(message, color = Pal.Text)
        }
        if (adding) {
            item {
                Text("Import public GitHub repository addresses only. Imported filters, channels and credentials are ignored. Choose channels after import. Review before checking.", color = Pal.Text)
                OutlinedTextField(input, { if (it.length <= 8192) input = it else message = "Use a file for longer lists."
                    preview = null },
                    modifier = Modifier.fillMaxWidth().stickField(), enabled = !busy,
                    label = { Text("Owner/repo or GitHub URLs, one per line") }, maxLines = 4)
                FlowRow {
                    TextButton(enabled = !busy && input.isNotBlank(), onClick = { review { input } }) { Text("Preview") }
                    TextButton(enabled = !busy, onClick = {
                        preview = null
                        picker.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
                    }) { Text("Open list or Obtainium JSON") }
                }
            }
            preview?.let { plan ->
                item {
                    Text("${plan.repos.size} new · ${plan.duplicates} duplicates · ${plan.skipped} unsupported or over limit (${AppFeeds.LIMIT})", color = Pal.Text)
                }
                items(plan.repos) { Text(it, color = Pal.Text) }
                if (plan.repos.isNotEmpty()) item {
                    Button(onClick = {
                        save(repos + plan.repos)
                        preview = null
                        input = ""
                        adding = false
                        message = "Saved locally. Check sends repository names to GitHub."
                    }) { Text("Track ${plan.repos.size} repositories") }
                }
            }
        } else {
            item {
                Text("Check GitHub, then open Details to choose an APK. Downloads appear in the Files queue. Review signatures here before installing.", color = Pal.Dim)
                if (repos.isEmpty()) TextButton(onClick = { save(listOf("shigarui/sorted-android")) }) { Text("Track Sorted") }
            }
            items(repos.toList(), key = { it }) { id ->
                var expanded by remember { mutableStateOf(false) }
                var removing by remember { mutableStateOf(false) }
                val release = results[id]
                val pending = transfers.firstOrNull { it.title == "App update · $id" }
                val locked = busy || pending != null
                val stagedResult = staged[id]
                val ready = stagedResult?.ready
                val current = remember(id, ready, refresh, release) {
                    AppUpdates.installed(ctx, ready?.identity?.pkg ?: AppUpdates.expected(ctx, id))
                }
                val previous = seen[id] ?: prefs.getLong(id, -1)
                HorizontalDivider()
                Text(id, color = Pal.Text, style = MaterialTheme.typography.titleMedium)
                if (current != null) Text("Installed · ${current.pkg} · ${current.version} (${current.code})", color = Pal.Text)
                if (pending != null) Text("${pending.phase.label} · ${pending.progress.percent}% · Files queue", color = Pal.Mint)
                stagedResult?.error?.let { Text(it, color = Pal.Coral) }
                errors[id]?.let { Text(it, color = Pal.Coral) }
                if (release != null) {
                    val status = when (previous) {
                        -1L -> "First check"
                        release.id -> "Seen"
                        else -> "Release changed"
                    }
                    Text("$status · ${release.tag} · ${release.apks.size} APKs", color = Pal.Mint)
                } else Text("Unchecked this session", color = Pal.Dim)
                FlowRow {
                    TextButton(enabled = !locked, onClick = {
                        val next = AppFeeds.Channel.entries[(channel(id).ordinal + 1) % AppFeeds.Channel.entries.size]
                        channels[id] = next
                        prefs.edit().putString("channel:$id", next.name).remove(id).apply()
                        results.remove(id)
                        errors.remove(id)
                        seen.remove(id)
                        AppUpdates.clear(id)
                        expanded = false
                    }) { Text("Channel · " + channel(id).name) }
                    TextButton(enabled = !locked, onClick = { check(listOf(id)) }) { Text("Check") }
                    if (release != null) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Details") }
                    TextButton(enabled = !locked, onClick = { removing = !removing }) { Text(if (removing) "Keep" else "Remove") }
                    if (removing) TextButton(enabled = !locked, onClick = {
                        save(repos - id)
                        prefs.edit().remove(id).remove("channel:$id").apply()
                        channels.remove(id)
                        AppUpdates.clear(id)
                        errors.remove(id)
                        results.remove(id)
                        seen.remove(id)
                    }) { Text("Stop tracking", color = Pal.Coral) }
                }
                if (ready != null && pending == null) {
                    InstallReview(id, ready, current)
                }
                if (expanded && release != null) {
                    val best = UpdatePolicy.preferred(release.apks, android.os.Build.SUPPORTED_ABIS.toList())
                    if (release.files.isEmpty()) Text("No standalone APK listed", color = Pal.Text)
                    else if (errors[id] == null) {
                        var chosen by remember(release, id) { mutableStateOf(best) }
                        Text(if (best == null) "Choose an APK variant" else "Suggested for this device · $best", color = Pal.Text)
                        release.files.forEach { asset ->
                            TextButton(enabled = !locked, onClick = { chosen = asset.name }) {
                                Text((if (chosen == asset.name) "✓ " else "") + asset.name + " · " + FilePaths.humanSize(asset.size))
                            }
                        }
                        val asset = release.files.singleOrNull { it.name == chosen }
                        if (asset != null) Button(enabled = !locked, onClick = {
                            AppUpdates.clear(id)
                            TransferManager.enqueue(ctx, UpdateJob(id, asset))
                            expanded = false
                        }) { Text("Download and verify") }
                    }
                    Text(release.notes, color = Pal.Text)
                    FlowRow {
                        TextButton(onClick = {
                            val url = Uri.parse("https://github.com/$id/releases/tag/" + Uri.encode(release.tag))
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url)) }
                                .onFailure { message = "No browser available" }
                        }) { Text("Open on GitHub") }
                        TextButton(onClick = {
                            seen[id] = release.id
                            prefs.edit().putLong(id, release.id).apply()
                            expanded = false
                        }) { Text("Mark seen") }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstallReview(id: String, ready: AppUpdates.Ready, current: UpdatePolicy.Identity?) {
    val ctx = LocalContext.current
    val candidate = ready.identity
    val reason = AppUpdates.reason(ctx, id, candidate, current)
    val scope = rememberCoroutineScope()
    var checking by remember(ready) { mutableStateOf(false) }
    var notice by remember(ready, current) { mutableStateOf("") }
    Text("Verified APK · ${ready.asset.name}", color = Pal.Mint)
    Text("${candidate.pkg} · ${candidate.version} (${candidate.code})", color = Pal.Text)
    Text("Signer SHA-256 · ${candidate.signer}", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    if (reason != null) Text(reason, color = Pal.Gold)
    else {
        Text(if (current == null) "No visible installed copy. Confirm the package and fingerprint with the publisher before trusting it."
            else "Matches the installed signer. Android will ask for confirmation.", color = Pal.Text)
        Button(enabled = !checking, onClick = {
            checking = true
            scope.launch {
                try {
                    if (!ApkInstaller.canRequestInstalls(ctx)) {
                        notice = "Allow installs for Sorted, then return here and try again."
                        ApkInstaller.openInstallPermissionSettings(ctx)
                    } else {
                        withContext(Dispatchers.IO) { AppUpdates.confirm(ctx, id, ready, current) }
                        ApkInstaller.installSingleApk(ctx, ready.file)
                        notice = "Installation requested. Return here to check the installed version."
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    notice = "Could not start installation. Recheck the release and download again."
                } finally { checking = false }
            }
        }) { Text(if (checking) "Rechecking…" else if (current == null) "Trust signer and install" else "Install update") }
    }
    if (notice.isNotEmpty()) Text(notice, color = Pal.Text)
    TextButton(enabled = !checking, onClick = {
        AppUpdates.clear(id)
    }) { Text("Discard download") }
}
