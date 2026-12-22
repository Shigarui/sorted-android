package com.shigarui.sorted.ui

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.data.BeforeUpdate
import com.shigarui.sorted.data.WatchChecks
import com.shigarui.sorted.games.AppFeeds.Channel
import com.shigarui.sorted.games.UpdatePolicy.Identity
import com.shigarui.sorted.games.WatchImport
import com.shigarui.sorted.storage.ApkInstaller
import com.shigarui.sorted.storage.AppUpdates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class InstallChoice(val id: String, val ready: AppUpdates.Ready, val current: Identity, val channel: Channel) {
    val pkg get() = ready.identity.pkg
    val label get() = WatchImport.label(id, channel)
    val apkMissing get() = !ready.file.isFile

    fun installedAfterPrompt(actual: Identity?): Boolean =
        actual != null && actual.pkg == pkg && actual.code == ready.identity.code && actual.signer == ready.identity.signer
}

// Two channels may target the same package. Updating Sorted itself restarts the process.
internal fun installOrder(choices: List<InstallChoice>, self: String) =
    choices.distinctBy { it.pkg }.sortedBy { it.pkg == self }

internal fun installChoice(ctx: Context, id: String, ready: AppUpdates.Ready): InstallChoice? {
    val current = AppUpdates.installed(ctx, ready.identity.pkg) ?: return null
    if (AppUpdates.reason(ctx, id, ready.identity, current) != null) return null
    return watchedChoice(WatchChecks.prefs(ctx), id, ready, current)
}

internal fun watchedChoice(p: SharedPreferences, id: String, ready: AppUpdates.Ready, current: Identity): InstallChoice? {
    if (id !in p.getStringSet("repos", emptySet()).orEmpty() ||
        WatchChecks.age(p, id, ready.publishedMs) > 0L ||
        WatchChecks.blocked(p, id, ready.releaseKey) != null) return null
    return InstallChoice(id, ready, current, WatchChecks.channel(p, id))
}

/** Keep one Android prompt outstanding. Never resume an unattended batch after process death. */
@Composable
internal fun UpdateInstallQueue(choices: List<InstallChoice>, now: Boolean = false, close: (String) -> Unit) {
    val ctx = LocalContext.current
    val selected = remember { mutableStateMapOf<String, String>().apply {
        installOrder(choices, ctx.packageName).forEach { put(it.pkg, it.id) }
    } }
    var queue by remember { mutableStateOf(if (now) installOrder(choices, ctx.packageName) else emptyList()) }
    var notice by remember { mutableStateOf("") }
    val next = queue.firstOrNull()
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val item = queue.firstOrNull() ?: return@rememberLauncherForActivityResult
        // Installer result codes differ across devices. Only advance on an actual package match.
        if (!item.installedAfterPrompt(AppUpdates.installed(ctx, item.pkg))) {
            close("Install queue stopped. ${item.pkg} was cancelled or could not be confirmed. Review remaining downloads.")
        } else {
            if (AppUpdates.results.value[item.id]?.ready == item.ready) AppUpdates.clear(item.id)
            queue = queue.drop(1)
            if (queue.isEmpty()) close("Selected updates installed.")
        }
    }

    LaunchedEffect(next) {
        val item = next ?: return@LaunchedEffect
        try {
            // Android can clear cached files when storage runs low; stop before a backup is made for nothing.
            if (item.apkMissing) {
                AppUpdates.clear(item.id)
                close("The downloaded APK for ${item.pkg} was removed, likely by low storage. Queue its download again.")
                return@LaunchedEffect
            }
            if (!ApkInstaller.canRequestInstalls(ctx)) {
                queue = emptyList()
                notice = "Allow installs for Sorted, then start the queue again."
                ApkInstaller.openInstallPermissionSettings(ctx)
                return@LaunchedEffect
            }
            notice = "Running any configured backups and checking ${item.pkg}…"
            withContext(Dispatchers.IO) {
                check(AppUpdates.results.value[item.id]?.ready == item.ready)
                check(installChoice(ctx, item.id, item.ready) == item)
                BeforeUpdate.run(ctx, item.id, item.pkg)
                AppUpdates.confirm(ctx, item.id, item.ready, item.current)
            }
            notice = "Waiting for Android to confirm ${item.pkg}…"
            @Suppress("DEPRECATION")
            installer.launch(ApkInstaller.singleApkIntent(ctx, item.ready.file)
                .setAction(Intent.ACTION_INSTALL_PACKAGE).putExtra(Intent.EXTRA_RETURN_RESULT, true))
        } catch (e: CancellationException) {
            throw e
        } catch (e: BeforeUpdate.AccessError) {
            close(e.message ?: "Backup access required before installing ${item.pkg}.")
        } catch (e: Exception) {
            AppLog.e("UpdateQueue", "Queue stopped at ${item.pkg}", e)
            close("Queue stopped at ${item.pkg}. Check backup access, the installed version and the downloaded APK.")
        }
    }

    AlertDialog(
        onDismissRequest = { if (next == null) close("") },
        title = { Text(if (next == null) "Queue installs" else "${queue.size} left to install") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (notice.isNotEmpty()) item { Text(notice) }
                if (next == null) {
                    item { Text("Choose one build per app. Saved backups run first. Approve each update in Android. Cancelling stops the queue.") }
                    items(choices, key = { it.id }) { item ->
                        val checked = selected[item.pkg] == item.id
                        Row(Modifier.fillMaxWidth().toggleable(checked) {
                            if (it) selected[item.pkg] = item.id else selected.remove(item.pkg)
                        }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, onCheckedChange = null)
                            Column(Modifier.padding(8.dp)) {
                                Text(item.label, style = MaterialTheme.typography.titleSmall)
                                if (item.pkg != item.label) Text(item.pkg, style = MaterialTheme.typography.bodySmall, color = Pal.Dim)
                                Text("${item.current.version} → ${item.ready.identity.version} · ${item.ready.asset.name}")
                            }
                        }
                    }
                } else item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
        },
        confirmButton = {
            if (next == null) Button(enabled = selected.isNotEmpty(), onClick = {
                queue = installOrder(choices.filter { selected[it.pkg] == it.id }, ctx.packageName)
            }) { Text("Install ${selected.size}") }
        },
        dismissButton = {
            TextButton(onClick = { close(if (next == null) "" else "Install queue stopped.") }) {
                Text(if (next == null) "Back" else "Stop queue")
            }
        }
    )
}
