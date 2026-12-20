package com.shigarui.sorted.ui

import android.content.Context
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shigarui.sorted.data.*
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.ReleaseSources
import com.shigarui.sorted.games.WatchTools
import com.shigarui.sorted.games.WatchImport
import com.shigarui.sorted.storage.AppUpdates
import com.shigarui.sorted.storage.LocalStorage
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

@Composable
internal fun WatchPanel(title: String, close: () -> Unit, body: @Composable () -> Unit) {
    val focus = remember { FocusRequester() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FullScreenDialogWindow()
        Surface(Modifier.safeDrawingPadding().fillMaxSize().padding(12.dp), color = Pal.Sheet,
            shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp)) {
                Row {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = Pal.Text)
                    TextButton(onClick = close, modifier = Modifier.focusRequester(focus)) { Text("Back") }
                }
                body()
            }
        }
        FocusOnOpen(focus)
    }
}

@Composable
internal fun EmulatorDirectory(ids: Set<String>, add: (String) -> Unit, close: () -> Unit) {
    WatchPanel("Emulator directory", close) {
        LazyColumn {
            item { Text("Track a publisher in one step. Check releases from your list.", color = Pal.Dim) }
            items(WatchTools.directory, key = { it.id }) { item ->
                HorizontalDivider()
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, color = Pal.Text, style = MaterialTheme.typography.titleMedium)
                        Text(item.system, color = Pal.Silver)
                        if (item.id != item.name) Text("github.com/" + item.id, color = Pal.Dim)
                    }
                    TextButton(enabled = item.id !in ids && ids.size < AppFeeds.LIMIT, onClick = { add(item.id) }) {
                        Text(if (item.id in ids) "Tracked" else if (ids.size == AppFeeds.LIMIT) "List full" else "Track")
                    }
                }
            }
        }
    }
}

@Composable
internal fun BackupOptions(id: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = BeforeUpdate.prefs(ctx)
    var paths by remember { mutableStateOf(prefs.getStringSet("paths:$id", emptySet()).orEmpty()) }
    var data by remember { mutableStateOf(prefs.getBoolean("data:$id", false)) }
    var pick by remember { mutableStateOf(false) }
    WatchPanel("Before updating · $id", close) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Text("Close the emulator before updating. Sorted saves verified, unencrypted ZIPs in Download/Sorted Update Backups before opening the installer. Remove old backups manually.", color = Pal.Text)
                Text("Choose specific save or configuration folders. Avoid the whole Downloads folder. Empty, unreadable or changed inputs can block installation.", color = Pal.Silver)
                FilterChip(data, {
                    data = !data
                    prefs.edit().putBoolean("data:$id", data).apply()
                }, label = { Text("Include package Android/data · requires access") })
                TextButton(onClick = { pick = true }) { Text("Add local folder") }
            }
            items(paths.sorted()) { path ->
                Text(path, color = Pal.Text)
                TextButton(onClick = {
                    paths = paths - path
                    prefs.edit().putStringSet("paths:$id", paths).apply()
                }) { Text("Remove folder") }
            }
            item {
                Text(if (data || paths.isNotEmpty()) "Automatic backup on" else "Automatic backup off", color = Pal.Mint)
                prefs.getString("last:$id", null)?.let { Text("Last backup · $it", color = Pal.Silver) }
            }
        }
    }
    if (pick) RuleFolderPicker(RuleFolderField.SOURCE, StorageType.LOCAL, LocalStorage.defaultRoot(), emptyList(),
        true, { pick = false }) { folder ->
        paths = paths + folder.path
        prefs.edit().putStringSet("paths:$id", paths).apply()
        pick = false
    }
}

@Composable
internal fun HealthPanel(ids: Set<String>, results: Map<String, AppFeeds.Release>, errors: Map<String, String>,
    open: (String) -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = WatchChecks.prefs(ctx)
    val scope = rememberCoroutineScope()
    val archived = remember { mutableStateMapOf<String, Boolean>() }
    var status by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val now = remember { System.currentTimeMillis() }
    val installed = remember(ids) { ids.associateWith { id ->
        AppUpdates.matchInstalled(ctx,id,results[id])
    } }
    var filter by remember { mutableStateOf<String?>(null) }
    val flags = ids.associateWith { id ->
        WatchTools.flags(results[id], installed[id]?.version, errors[id], archived[id] ?: prefs.getBoolean("archived:$id", false), now,
            results[id]?.let { WatchChecks.compare(prefs, id, it, installed[id]) }, prefs.getInt("failCount:$id",0), prefs.getInt("skippedNewer:$id",0))
    }
    val projects = ids.filter { WatchImport.source(it) !in ReleaseSources.presets }.distinctBy { WatchImport.source(it) }
    WatchPanel("Update health", close) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Column {
                    for (label in listOf("Newer release", "Check failed", "Archived project", "Release over a year old", "Repeated check failures", "Newer releases filtered out")) {
                        val count = flags.values.count { WatchTools.matchesFlag(it,label) }
                        FilterChip(filter == label, { filter = if (filter == label) null else label },
                            label = { Text("$label · $count") }, enabled = count > 0 || filter == label)
                    }
                }
                Text("Based on last checks. Version names are estimates. An old release alone does not mean the project was abandoned.", color = Pal.Dim)
                TextButton(enabled = !running && projects.isNotEmpty(), onClick = {
                    running = true
                    scope.launch {
                        var failures = 0
                        for ((i, id) in projects.withIndex()) {
                            status = "Inspecting ${i + 1}/${projects.size} · $id"
                            try {
                                val value = withContext(Dispatchers.IO) { ReleaseSources.archived(WatchImport.source(id)) }
                                for (key in ids.filter { WatchImport.source(it) == WatchImport.source(id) }) {
                                    archived[key] = value
                                    prefs.edit().putBoolean("archived:$key", value).apply()
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                failures++
                                if (e is AppFeeds.CheckError && e.stop) {
                                    status = "Rate limited. Retry later."
                                    running = false
                                    return@launch
                                }
                            }
                        }
                        status = "Archive status checked · ${projects.size - failures} succeeded · $failures unavailable"
                        running = false
                    }
                }) { Text("Check project archive status") }
                Text(status, color = Pal.Silver)
            }
            items(ids.filter { id -> filter?.let { WatchTools.matchesFlag(flags.getValue(id),it) } ?: true }.sortedBy { flags.getValue(it).first() }, key = { it }) { id ->
                HorizontalDivider()
                TextButton(onClick = { open(id) }) { Text(WatchImport.label(id, WatchChecks.channel(prefs, id))) }
                WatchChecks.blocked(prefs, id, results[id]?.let { com.shigarui.sorted.games.UpdateBatch.key(it) })
                    ?.let { Text(it, color = Pal.Silver) }
                Text(flags.getValue(id).joinToString(" · "), color = Pal.Gold)
                val last = prefs.getLong("success:$id", 0)
                val tag = results[id]?.tag ?: "unknown"
                Text("Installed ${installed[id]?.version ?: "unknown"} · Release $tag", color = Pal.Text)
                errors[id]?.let { Text(it, color = Pal.Coral) }
                if (last > 0) Text("Last success · " + DateFormat.getDateTimeInstance().format(Date(last)), color = Pal.Dim)
            }
        }
    }
}

@Composable
internal fun SyncPanel(local: Map<String, AppFeeds.Channel>, apply: (Map<String, AppFeeds.Channel>) -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.getSharedPreferences("watch_sync", Context.MODE_PRIVATE)
    var folder by remember { mutableStateOf(prefs.getString("type", null)?.let {
        WatchSync.Folder(StorageType.valueOf(it), prefs.getString("folder", "").orEmpty())
    }) }
    var picker by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf<Map<String, AppFeeds.Channel>?>(null) }
    var preferRemote by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val preview = remember(local, remote, preferRemote) { runCatching { WatchTools.merge(local, remote.orEmpty(), preferRemote) }.getOrNull() }
    val combined = preview?.keys.orEmpty()
    val conflicts = local.keys.intersect(remote.orEmpty().keys).filter { local[it] != remote?.get(it) }
    WatchPanel("Sync app list", { if (!working) close() }) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Text("Choose the same private Google Drive or NAS folder on each device. Sync merges both lists into sorted-apps.json. Removing a source locally does not delete it remotely.", color = Pal.Text)
                Text("Only public addresses and channels are shared. Backup folders, APK preferences, credentials and approvals stay local.", color = Pal.Dim)
                folder?.let { Text(it.type.label + " · " + it.path, color = Pal.Mint) }
                TextButton(enabled = !working, onClick = { picker = true }) { Text("Choose sync folder") }
                folder?.let { target ->
                    Button(enabled = !working, onClick = {
                        working = true
                        loaded = false
                        message = "Reading list…"
                        scope.launch {
                            try {
                                remote = withContext(Dispatchers.IO) { WatchSync.read(target) }
                                message = if (remote == null) "New shared list" else "Review changes"
                                loaded = true
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { message = "Could not read a valid list. Check connection, permissions and file." }
                            finally { working = false }
                        }
                    }) { Text("Preview sync") }
                }
                Text(message, color = Pal.Text)
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (loaded) {
                item {
                if (preview == null) Text("Cannot merge these lists. Check channels and the 50-app limit.", color = Pal.Coral)
                    Text("${local.size} here · ${remote.orEmpty().size} remote · ${combined.size} merged (limit 50)", color = Pal.Text)
                    if (conflicts.isNotEmpty()) FilterChip(preferRemote, { preferRemote = !preferRemote },
                        label = { Text(if (preferRemote) "Conflicts · keep both (remote primary)" else "Conflicts · keep both (local primary)") })
                }
                items(combined.sorted()) { id ->
                    val ch = preview?.get(id)
                    val here = local.keys.find { WatchImport.source(it) == WatchImport.source(id) && local[it] == ch }
                    val there = remote.orEmpty().any { WatchImport.source(it.key) == WatchImport.source(id) && it.value == ch }
                    val label = WatchImport.source(id) + " · " + ch
                    Text(when {
                        here == null -> "Add here · $label"
                        here != id -> "Keep local (renamed) · $label"
                        !there -> "Upload · $label"
                        else -> label
                    }, color = Pal.Silver)
                }
                item {
                    Button(enabled = !working && combined.size in 1..AppFeeds.LIMIT, onClick = {
                        val target = checkNotNull(folder)
                        val merged = preview ?: return@Button
                        working = true
                        message = "Syncing…"
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { WatchSync.publish(ctx, target, remote, merged) }
                                apply(merged)
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { message = "Could not verify sync. Preview again and check the connection."; loaded = false }
                            finally { working = false }
                        }
                    }) { Text("Sync both lists") }
                }
            }
        }
    }
    if (picker) RuleFolderPicker(RuleFolderField.DESTINATION, folder?.type ?: StorageType.REMOTE,
        folder?.path.orEmpty(), emptyList(), false, { picker = false }) { choice ->
        picker = false
        loaded = false
        val target = WatchSync.Folder(choice.type, choice.path)
        if (target.supported()) {
            folder = target
            prefs.edit().putString("type", choice.type.name).putString("folder", choice.path).apply()
            message = ""
        } else message = "Choose Google Drive, NAS WebDAV, SFTP or FTPS."
    }
}
