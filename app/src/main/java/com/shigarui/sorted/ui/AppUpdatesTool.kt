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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.WatchTools
import com.shigarui.sorted.games.WatchImport
import com.shigarui.sorted.data.BeforeUpdate
import com.shigarui.sorted.games.ReleaseSources
import com.shigarui.sorted.games.UpdatePolicy
import com.shigarui.sorted.games.UpdateBatch
import com.shigarui.sorted.data.WatchChecks
import com.shigarui.sorted.storage.AppUpdates
import com.shigarui.sorted.storage.ApkInstaller
import com.shigarui.sorted.storage.TransferManager
import com.shigarui.sorted.storage.UpdateJob
import com.shigarui.sorted.storage.FilePaths
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppUpdatesTool(availableOnly: Boolean = false) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("app_watches", Context.MODE_PRIVATE) }
    var repos by remember { mutableStateOf(prefs.getStringSet("repos", emptySet()).orEmpty().toSortedSet()) }
    val channels = remember { mutableStateMapOf<String, AppFeeds.Channel>() }
    fun channel(id: String) = channels[id] ?: WatchChecks.channel(prefs, id)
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
    var github by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf(prefs.getString("githubProfile",null).orEmpty()) }
    var directory by remember { mutableStateOf(false) }
    var health by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var backups by remember { mutableStateOf<String?>(null) }
    var profileRefresh by remember { mutableIntStateOf(0) }
    fun variantKey(id: String) = "variant:${channel(id)}:$id"
    var adding by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<AppFeeds.Preview?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val seen = remember { mutableStateMapOf<String, String>() }
    val revision by WatchChecks.revision.collectAsState()
    var batch by remember { mutableStateOf<List<BatchOption>?>(null) }
    var batchOne by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf<Installing?>(null) }
    var readyOnly by remember { mutableStateOf(false) }
    val results = remember { mutableStateMapOf<String, AppFeeds.Release>() }
    val errors = remember { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(revision) {
        repos.forEach { id ->
            WatchChecks.cached(prefs, id)?.let { results[id] = it }
            val failure = prefs.getString("failure:$id", null)
            if (failure == null) errors.remove(id) else errors[id] = failure
        }
    }
    fun available(id: String): Boolean {
        val release = results[id] ?: return false
        val key = UpdateBatch.key(release)
        if (id in errors || release.files.isEmpty() || WatchChecks.age(prefs, id, release) > 0L ||
            WatchChecks.blocked(prefs, id, key) != null || prefs.getString("latestKey:$id", key) != key) return false
        val current = AppUpdates.matchInstalled(ctx, id, release)
        return newerInstalledApp(WatchChecks.compare(prefs, id, release, current))
    }
    /** The build Sorted may download without asking: the same one the review screen would have ticked. */
    fun suggested(id: String): UpdateJob? {
        if (!available(id) || staged[id]?.ready != null) return null
        val release = results[id] ?: return null
        val key = UpdateBatch.key(release)
        if (key == prefs.getString("seen:$id", null)) return null
        val preference = prefs.getString(variantKey(id), null)
        val matched = WatchTools.matched(release, preference)
        if (preference != null && matched == null) return null
        return UpdateBatch.choose(release, android.os.Build.SUPPORTED_ABIS.toList(), matched)?.let { UpdateJob(id, it, key, release.publishedMs) }
    }
    fun reviewBatch(only: String? = null) {
        batchOne = only != null
        val abis = android.os.Build.SUPPORTED_ABIS.toList()
        val options = repos.mapNotNull { id ->
            if (only != null && id != only || availableOnly && !available(id)) return@mapNotNull null
            val release = results[id] ?: return@mapNotNull null
            if (WatchChecks.age(prefs,id,release) > 0L) return@mapNotNull null
            if (WatchChecks.blocked(prefs, id, UpdateBatch.key(release)) != null) return@mapNotNull null
            if (id in errors || release.files.isEmpty() || staged[id]?.ready != null ||
                transfers.any { it.title == "App update · $id" }) return@mapNotNull null
            val current = AppUpdates.matchInstalled(ctx,id,release)
            val preference = prefs.getString(variantKey(id), null)
            val matched = WatchTools.matched(release, preference)
            val proposed = if (preference != null && matched == null) null else UpdateBatch.choose(release, abis, matched)
            val note = when {
                (WatchChecks.compare(prefs, id, release, current) ?: 1) <= 0 -> "Installed version appears equal or newer"
                UpdateBatch.key(release) == prefs.getString("seen:$id", null) -> "Already marked seen"
                proposed == null -> "Choose a compatible build"
                else -> null
            }
            BatchOption(id, release, if (note == null) proposed else null,
                note ?: current?.let { "Installed · " + it.version } ?: "No matched install · review before downloading")
        }
        if (options.isEmpty()) message = "No eligible APKs. Check releases, queued jobs and staged downloads."
        else batch = options
    }
    fun save(ids: Collection<String>) {
        repos = ids.toSortedSet()
        prefs.edit().putStringSet("repos", repos).apply()
    }
    fun review(read: () -> String) {
        busy = true
        message = ""
        scope.launch {
            try {
                val existing = repos.associateWith { channel(it) }
                preview = withContext(Dispatchers.IO) { AppFeeds.preview(read(), existing) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: StackOverflowError) {
                message = "JSON nesting too deep."
            } catch (_: Exception) {
                message = "Cannot read list. Use supported URLs or Obtainium JSON up to 1 MiB and 1,000 entries."
            } finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && uri.scheme == "content") review { checkNotNull(ctx.contentResolver.openInputStream(uri)).use(AppFeeds::readBounded) }
    }
    fun check(ids: List<String>, bulk: Boolean = false) {
        busy = true
        scope.launch {
            try {
                var waiting = 0
                var wait = ""
                val order = com.shigarui.sorted.data.AppUpdateWorker.due(ids, Long.MAX_VALUE, System.currentTimeMillis()) { WatchChecks.tried(prefs, it) }
                for ((i, id) in order.withIndex()) {
                    message = "Checking ${i + 1}/${ids.size} · $id"
                    try {
                        val selected = channel(id)
                        results[id] = WatchChecks.check(prefs, id, selected, fresh = ids.size == 1)
                        errors.remove(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: AppFeeds.CheckError) {
                        WatchChecks.failure(prefs,id,e.reason,e.stop)
                        val failure = prefs.getString("failure:$id", null)
                        if (failure == null) errors.remove(id) else errors[id] = failure
                        if (e.stop) { waiting++; wait = e.reason }
                    } catch (_: Exception) {
                        errors[id] = "Could not read release. Check connection or try later."
                    WatchChecks.failure(prefs,id,errors[id].orEmpty())
                    }
                }
                message = "Checked ${ids.size - waiting} · ${ids.count { it in errors }} unavailable" +
                    if (waiting > 0) " · $waiting waiting. $wait Updates already found stay listed." else ""
                if (bulk) reviewBatch()
            } finally { busy = false }
        }
    }

    val run by updateRun.collectAsState()
    if (availableOnly) LaunchedEffect(run) {
        if (run.isEmpty()) return@LaunchedEffect
        // A row leaves the queue when its download ends for any reason, after its result is saved.
        TransferManager.queue.rows.first { rows -> rows.none { row -> run.any { updateTitle(it) == row.title } } }
        snapshotFlow { installing }.first { it == null }
        val ready = withContext(Dispatchers.IO) {
            run.mapNotNull { id -> AppUpdates.results.value[id]?.ready?.let { installChoice(ctx, id, it) } }
        }
        message = "${ready.size} of ${run.size} ready to install."
        updateRun.value = emptySet()
        if (ready.isNotEmpty()) installing = Installing(ready, false)
    }

    batch?.let { rows ->
        BatchReview(rows, if (batchOne) 0 else (repos.size - rows.size).coerceAtLeast(0), close = { batch = null }) { jobs ->
            val valid = jobs.filter { job ->
                (!availableOnly || available(job.repo)) &&
                    results[job.repo]?.let { UpdateBatch.key(it) } == job.releaseKey &&
                    transfers.none { it.title == "App update · " + job.repo } && staged[job.repo]?.ready == null &&
                    results[job.repo]?.files?.contains(job.asset) == true && job.repo !in errors &&
                    WatchChecks.blocked(prefs, job.repo, job.releaseKey) == null
            }
            if (valid.size == jobs.size) {
                TransferManager.enqueueUpdates(ctx, valid)
                if (availableOnly) updateRun.value += valid.map { it.repo }
                message = if (availableOnly) "Queued ${valid.size} downloads. The install list opens here when they finish."
                    else "Queued ${valid.size} downloads. Return here to approve each verified APK."
            } else message = "Releases or queue changed. Please review again."
            batch = null
        }
        return
    }
    if (availableOnly) {
        // Avoid querying PackageManager on every transfer progress tick.
        val data by remember(refresh, revision, staged) {
            derivedStateOf {
                var others = 0
                val list = repos.mapNotNull { id ->
                    val ready = staged[id]?.ready
                    val label = WatchImport.label(id, channel(id))
                    val install = ready?.let { installChoice(ctx, id, it) }
                    if (ready != null && install == null) {
                        others++
                        return@mapNotNull null
                    }
                    if (ready == null && !available(id)) return@mapNotNull null
                    val current = install?.current ?: AppUpdates.matchInstalled(ctx, id, results[id]) ?: return@mapNotNull null
                    AvailableUpdate(id, label, current.version,
                        ready?.identity?.version ?: results.getValue(id).tag, install, staged[id]?.error, current.pkg, suggested(id),
                        results[id]?.notes.orEmpty())
                }
                list to others
            }
        }
        val (rows, otherStaged) = data
        val progress = transfers.associate { it.title to "${it.phase.label} · ${it.progress.percent}%" }
        AvailableUpdates(rows, progress, repos.size, errors.size, otherStaged, busy, message,
            check = { check(repos.toList()) }, review = { reviewBatch(it) },
            download = { jobs ->
                val valid = jobs.filter { job -> suggested(job.repo) == job && transfers.none { it.title == updateTitle(job.repo) } }
                TransferManager.enqueueUpdates(ctx, valid)
                updateRun.value += valid.map { it.repo }
                message = if (valid.size == jobs.size) "The install list opens here when downloads finish."
                    else "Releases or queue changed. Please review again."
            },
            install = { installing = it })
        installing?.let { chosen ->
            UpdateInstallQueue(chosen.choices, chosen.now) {
                installing = null
                message = it
                refresh++
            }
        }
        return
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    if (github) GithubPicker(username, {
        username = it
        prefs.edit().putString("githubProfile",it.ifEmpty { null }).apply()
    },repos.associateWith { channel(it) }, { json ->
        github = false
        preview = null
        review { json }
    }) { github = false }
    if (directory) EmulatorDirectory(repos, { id ->
        save(repos + id)
        readyOnly = false
        message = "Tracking $id"
    }) { directory = false }
    if (health) HealthPanel(repos, results, errors, { id ->
        health = false
        readyOnly = false
        scope.launch {
            withFrameNanos { }
            listState.scrollToItem(2 + repos.indexOf(id))
        }
    }) { health = false }
    backups?.let { id -> BackupOptions(id) { backups = null; profileRefresh++ } }
    if (syncing) SyncPanel(repos.associateWith { channel(it) }, { merged ->
        val old = repos.associateWith { channel(it) }
        com.shigarui.sorted.data.WatchStore.migrate(ctx, old, merged)
        for (id in old.keys + merged.keys) if (old[id] != merged[id]) {
            channels.remove(id)
            merged[id]?.let { channels[id] = it }
            results.remove(id)
            errors.remove(id)
            seen.remove(id)
        }
        save(merged.keys)
        syncing = false
        readyOnly = false
        message = "Synced ${merged.size} apps. Check all to refresh releases."
    }) { syncing = false }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    TextButton(enabled = !busy && repos.isNotEmpty(), onClick = {
                        val missing = repos.filter { it !in results }
                        if (missing.isEmpty()) reviewBatch() else check(missing, true)
                    }) { Text(if (repos.any { it !in results }) "Check & bulk update" else "Bulk update") }
                    TextButton(enabled = !busy, onClick = { directory = true }) { Text("Emulators") }
                    TextButton(enabled = !busy && repos.isNotEmpty(), onClick = { health = true }) { Text("Health") }
                    TextButton(enabled = !busy && transfers.none { it.title.startsWith("App update · ") } && staged.values.none { it.ready != null },
                        onClick = { syncing = true }) { Text("Sync list") }
                    val count = staged.count { it.key in repos && it.value.ready != null }
                    if (count > 0 || readyOnly) TextButton(onClick = { readyOnly = !readyOnly }) {
                        Text(if (readyOnly) "Show all" else "Review downloads ($count)")
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message.isNotBlank()) Text(message, color = Pal.Text)
        }
        if (adding) {
            item {
                Button(enabled = !busy && repos.size < AppFeeds.LIMIT, onClick = { github = true }) {
                    Text(if (repos.size >= AppFeeds.LIMIT) "Watch list full" else "Import from GitHub")
                }
                Text("Quick add", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReleaseSources.presets.forEach { id ->
                        FilterChip(selected = id in repos, enabled = !busy && id !in repos && repos.size < AppFeeds.LIMIT,
                            onClick = {
                                save(repos + id)
                                preview = null
                                message = "Tracking $id. Return to the list and choose Check."
                            }, label = { Text(id) })
                    }
                }
                Text("Paste a GitHub, GitLab.com or Codeberg.org project link. Review each channel, package and APK filter. Unsupported rules may be held for review. No credentials or custom headers are imported.", color = Pal.Text)
                OutlinedTextField(input, { if (it.length <= 8192) input = it else message = "Use a file for longer lists."
                    preview = null },
                    modifier = Modifier.fillMaxWidth().stickField(), enabled = !busy,
                    label = { Text("GitHub owner/repo or project URLs") }, maxLines = 4)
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
                items(plan.entries) { entry ->
                    Text(WatchImport.label(entry.id, entry.channel), color = Pal.Text)
                    entry.pkg?.let { Text(it, color = Pal.Dim) }
                    if (entry.filter.isNotEmpty()) Text((if (entry.invert) "Exclude " else "Match ") + entry.filter, color = Pal.Silver)
                    if (entry.note.isNotEmpty()) Text((if (entry.hold) "Pinned for review · " else "") + entry.note, color = Pal.Gold)
                }
                items(plan.issues) { Text(it, color = Pal.Silver) }
                if (plan.repos.isNotEmpty()) item {
                    Button(onClick = {
                        val edit = prefs.edit()
                        for (entry in plan.entries) {
                            val id = entry.id
                            channels[id] = entry.channel
                            edit.putString("channel:$id", entry.channel.name)
                                .putString("importPkg:$id", entry.pkg)
                                .putString("filter:$id", entry.filter)
                                .putBoolean("invert:$id", entry.invert)
                            if (entry.hold) edit.putString("pin:$id", "Review imported settings")
                        }
                        edit.apply()
                        save(repos + plan.repos)
                        preview = null
                        input = ""
                        adding = false
                        message = "Saved locally. Check contacts each source."
                    }) { Text("Track ${plan.repos.size} sources") }
                }
            }
        } else {
            item {
                CheckSettings(refresh)
                GithubKeySettings()
                if (transfers.any { it.title.startsWith("App update · ") } || staged.values.any { it.ready != null })
                    Text("Finish or discard staged APKs before syncing the list.", color = Pal.Silver)
                Text("Check sources, then open Details to choose an APK. Downloads appear in the Files queue. Review signatures here before installing.", color = Pal.Dim)
                if (repos.isEmpty()) TextButton(onClick = { save(listOf("shigarui/sorted-android")) }) { Text("Track Sorted") }
            }
            items(repos.filter { !readyOnly || staged[it]?.ready != null }, key = { com.shigarui.sorted.data.WatchStore.rowKey(it,channel(it)) }) { id ->
                var expanded by remember { mutableStateOf(false) }
                var removing by remember { mutableStateOf(false) }
                val release = results[id]
                val pending = transfers.firstOrNull { it.title == "App update · $id" }
                val locked = busy || pending != null
                val stagedResult = staged[id]
                val ready = stagedResult?.ready
                val current = remember(id, ready, refresh, release) {
                if (ready != null) AppUpdates.installed(ctx, ready.identity.pkg) else AppUpdates.matchInstalled(ctx,id,release)
                }
                val backupOn = remember(id, profileRefresh) {
                    val p = BeforeUpdate.prefs(ctx)
                    p.getBoolean("data:$id", false) || p.getStringSet("paths:$id", emptySet()).orEmpty().isNotEmpty()
                }
                val source = WatchImport.source(id)
                val releaseKey = remember(release) { release?.let { UpdateBatch.key(it) } }
                var pin by remember(id) { mutableStateOf(prefs.getString("pin:$id", null)) }
                var skip by remember(id) { mutableStateOf(prefs.getString("skip:$id", null)) }
                val skipped = releaseKey != null && skip == releaseKey
                var options by remember(id) { mutableStateOf(false) }
                val previous = seen[id] ?: prefs.getString("seen:$id", null)
                val comparison = release?.let { WatchChecks.compare(prefs, id, it, current) }
                val mark = updateMark(release != null && available(id), current != null, comparison,
                    previous != null && previous != releaseKey, skipped || pin != null || id in errors || release != null && WatchChecks.age(prefs, id, release) > 0L)
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(id, current?.pkg, size = 36.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(WatchImport.label(id, channel(id)), color = Pal.Text, style = MaterialTheme.typography.titleMedium)
                        if (current != null) Text("${current.version} (${current.code})" +
                            if (mark == UpdateMark.UPDATE) " → ${release?.tag}" else "",
                            color = if (mark == UpdateMark.UPDATE) Pal.Mint else Pal.Silver, style = MaterialTheme.typography.bodySmall)
                        if (mark != null) {
                            Spacer(Modifier.height(4.dp))
                            UpdatePill(mark)
                        }
                    }
                }
                if (mark != null) WhatsNew(release?.notes.orEmpty())
                if (current != null && current.pkg != WatchImport.source(id)) Text("Installed · ${current.pkg}", color = Pal.Dim, style = MaterialTheme.typography.bodySmall)
            if (release != null) {
                val wait = WatchChecks.age(prefs,id,release)
                if (wait > 0) Text("Age hold · " + ((wait+3599999)/3600000) + "h remaining", color = Pal.Gold)
                if (WatchChecks.validHint(prefs,id,release))
                    Text("APK metadata (unverified) · " + prefs.getString("manifestPkg:$id","") + " · " +
                        prefs.getString("manifestName:$id","") + " (" + prefs.getLong("manifestCode:$id",0) + ")", color = Pal.Silver)
            }
                if (pending != null) Text("${pending.phase.label} · ${pending.progress.percent}% · Files queue", color = Pal.Mint)
                stagedResult?.error?.let { Text(it, color = Pal.Coral) }
                errors[id]?.let { Text(it, color = Pal.Coral) }
                if (release != null) {
                    val status = when (previous) {
                        null -> "Release"
                        releaseKey -> "Seen"
                        else -> "Release changed"
                    }
                    val hint = when {
                        comparison == null -> "Version unconfirmed"
                        comparison > 0 -> "Newer version"
                        comparison < 0 -> "Older release"
                        else -> "Same version"
                    }
                    Text("$status · ${release.tag} · ${release.apks.size} APKs · $hint", color = Pal.Mint)
                } else Text("Unchecked this session", color = Pal.Dim)
                FlowRow {
                    TextButton(enabled = !locked, onClick = { options = !options }) { Text("Channels & controls") }
                    TextButton(enabled = !locked, onClick = { check(listOf(id)) }) { Text("Check") }
                    TextButton(enabled = !locked, onClick = { backups = id }) {
                        Text(if (backupOn) "Backup · On" else "Backup · Off")
                    }
                    if (release != null) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Details") }
                    TextButton(enabled = !locked, onClick = { removing = !removing }) { Text(if (removing) "Keep" else "Remove") }
                    if (removing) TextButton(enabled = !locked, onClick = {
                        save(repos - id)
                        com.shigarui.sorted.data.WatchStore.purge(ctx, id)
                        channels.remove(id)
                        errors.remove(id)
                        results.remove(id)
                        seen.remove(id)
                    }) { Text("Stop tracking and forget signer", color = Pal.Coral) }
                }
                if (pin != null) Text("Pinned · $pin", color = Pal.Gold)
                if (skipped) Text("Skipped this release", color = Pal.Silver)
                if (options) {
                    Text("Add a separate watch. Pinning holds this watch and blocks installs of the same known package in Sorted. Manual checks still work.", color = Pal.Silver)
                    FlowRow {
                        ReleaseSources.channels(source).forEach { option ->
                            val slot = WatchImport.slot(source, option, repos.associateWith { channel(it) })
                            TextButton(enabled = !locked && slot != null && repos.size < AppFeeds.LIMIT, onClick = {
                                if (slot != null) {
                                    prefs.edit().putString("channel:$slot", option.name).apply()
                                    channels[slot] = option
                                    save(repos + slot)
                                    readyOnly = false
                                }
                            }) { Text(if (slot == null) "✓ " + option.name else "+ " + option.name) }
                        }
                        TextButton(enabled = !locked, onClick = {
                            pin = if (pin != null) null else current?.let { "${it.version} (${it.code})" } ?: "Updates paused"
                            prefs.edit().putString("pin:$id", pin)
                                .putString("pinnedPackage:$id", if (pin != null) current?.pkg else null).apply()
                            profileRefresh++
                            refresh++
                        }) { Text(if (pin != null) "Unpin" else if (current != null) "Pin installed version" else "Hold updates") }
                        if (releaseKey != null) TextButton(enabled = !locked, onClick = {
                            skip = if (skipped) null else releaseKey
                            prefs.edit().putString("skip:$id", skip).remove("alert:$id").apply()
                            refresh++
                        }) { Text(if (skipped) "Undo skip" else "Skip this release") }
                    }
                    val pattern = prefs.getString("filter:$id", null)
                    if (!pattern.isNullOrEmpty()) TextButton(enabled = !locked && ready == null, onClick = {
                        prefs.edit().remove("filter:$id").remove("invert:$id").apply()
                        results.remove(id)
                        WatchChecks.forget(prefs, id)
                        check(listOf(id))
                    }) { Text("Clear imported APK filter · $pattern") }
                }
                if (ready != null && pending == null) {
                    if (!locked && AppUpdates.reason(ctx, id, ready.identity, current) != null) {
                        var reset by remember(id) { mutableStateOf(false) }
                        TextButton(onClick = { reset = true }) { Text("Reset trusted package and signer…") }
                        if (reset) AlertDialog(onDismissRequest = { reset = false },
                            title = { Text("Forget this app’s identity?") },
                            text = { Text("Verify the next APK against its publisher. Installed signatures and built-in package checks still apply.") },
                            confirmButton = { TextButton(onClick = {
                                reset = false
                                AppUpdates.forgetTrust(ctx, id)
                                prefs.edit().remove("importPkg:$id").apply()
                                refresh++
                            }) { Text("Forget and review again") } },
                            dismissButton = { TextButton(onClick = { reset = false }) { Text("Cancel") } })
                    }
                    InstallReview(id, ready, current, backupOn, pin != null || skip == ready.releaseKey,
                        AppUpdates.reason(ctx, id, ready.identity, current))
                }
                if (expanded && release != null) {
                    val key = variantKey(id)
                    var saved by remember(key) { mutableStateOf(prefs.getString(key, null)) }
                    val best = if (saved != null) WatchTools.matched(release, saved)
                        else UpdatePolicy.preferred(release.apks, android.os.Build.SUPPORTED_ABIS.toList())
                    if (release.files.isEmpty()) Text("No standalone APK listed", color = Pal.Text)
                    else if (errors[id] == null) {
                        var chosen by remember(release, key, saved) { mutableStateOf(best) }
                        Text(when {
                            saved != null && best == null -> "Saved variant unavailable. Choose a different APK."
                            saved != null -> "Remembered · $best"
                            best == null -> "Choose an APK variant"
                            else -> "Suggested for this device · $best"
                        }, color = Pal.Text)
                        release.files.forEach { asset ->
                            TextButton(enabled = !locked, onClick = { chosen = asset.name }) {
                                Text((if (chosen == asset.name) "✓ " else "") + asset.name + " · " + FilePaths.humanSize(asset.size))
                            }
                        }
                        val asset = release.files.singleOrNull { it.name == chosen }
                        FlowRow {
                            if (asset != null) TextButton(enabled = !locked, onClick = {
                                saved = WatchTools.pattern(asset.name, release.tag)
                                WatchChecks.clearHint(prefs.edit(),id).putString(key, saved).apply()
                                refresh++
                            }) { Text("Remember variant") }
                            if (saved != null) TextButton(enabled = !locked, onClick = {
                                WatchChecks.clearHint(prefs.edit(),id).remove(key).apply()
                                refresh++
                                saved = null
                            }) { Text("Forget variant") }
                        }
                        if (asset != null) Button(enabled = !locked && pin == null && !skipped, onClick = {
                            AppUpdates.clear(id)
                            TransferManager.enqueue(ctx, UpdateJob(id, asset, UpdateBatch.key(release), release.publishedMs))
                            expanded = false
                        }) { Text("Download and verify") }
                    }
                    Text(release.notes, color = Pal.Text)
                    FlowRow {
                        TextButton(onClick = {
                            val url = Uri.parse(ReleaseSources.page(source, release.tag))
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url)) }
                                .onFailure { message = "No browser available" }
                        }) { Text("Open source page") }
                        TextButton(onClick = {
                            val key = UpdateBatch.key(release)
                            seen[id] = key
                            prefs.edit().putString("seen:$id", key).remove(id).apply()
                            expanded = false
                        }) { Text("Mark seen") }
                    }
                }
            }
        }
    }
}

@Composable
private fun InstallReview(id: String, ready: AppUpdates.Ready, current: UpdatePolicy.Identity?, backupOn: Boolean, held: Boolean, installBlock: String?) {
    val ctx = LocalContext.current
    val candidate = ready.identity
    val reason = if (held) "Unpin or undo skip before installation" else installBlock
    val scope = rememberCoroutineScope()
    var checking by remember(ready) { mutableStateOf(false) }
    var preparation by remember(ready) { mutableStateOf<Job?>(null) }
    var notice by remember(ready, current) { mutableStateOf("") }
    Text("Verified APK · ${ready.asset.name}", color = Pal.Mint)
    Text("${candidate.pkg} · ${candidate.version} (${candidate.code})", color = Pal.Text)
    Text("Signer SHA-256 · ${candidate.signer}", style = MaterialTheme.typography.bodySmall, color = Pal.Silver)
    if (candidate.rotates(current?.signer) || candidate.rotates(AppUpdates.prefs(ctx).getString("sign:$id", null)))
        Text("Publisher rotated signing key (verified lineage)", color = Pal.Mint)
    val sameVersion = reason == "Already installed"
    if (reason != null && !sameVersion) Text(reason, color = Pal.Gold)
    else {
        if (sameVersion) Text("Same version is already installed", color = Pal.Gold)
        else Text(if (current == null) "No visible installed copy. Confirm the package and fingerprint with the publisher before trusting it."
            else "Matches the installed signer. Android will ask for confirmation.", color = Pal.Text)
        Button(enabled = !checking, onClick = {
            checking = true
            preparation = scope.launch {
                try {
                    if (!ApkInstaller.canRequestInstalls(ctx)) {
                        notice = "Allow installs for Sorted, then return here and try again."
                        ApkInstaller.openInstallPermissionSettings(ctx)
                    } else {
                        if (backupOn && current != null) {
                            notice = "Backing up and checking ZIPs… Keep this screen open."
                            try {
                                withContext(Dispatchers.IO) { BeforeUpdate.run(ctx, id, candidate.pkg) }
                            } catch (e: CancellationException) { throw e }
                        catch (e: BeforeUpdate.AccessError) { notice = e.message.orEmpty(); return@launch }
                            catch (_: Exception) {
                                notice = "Installation stopped. Check backup folder access, available space and contents."
                                return@launch
                            }
                        }
                        notice = "Checking the package before installation…"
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
        }) { Text(if (checking) "Preparing…" else if (sameVersion) "Install anyway" else if (backupOn && current != null) "Back up and install" else if (current == null) "Trust signer and install" else "Install update") }
    }
    if (checking) {
        AlertDialog(onDismissRequest = {}, title = { Text("Preparing ${candidate.pkg}") },
            text = { Column {
                Text(notice)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } }, confirmButton = {
                TextButton(onClick = {
                    preparation?.cancel()
                    notice = "Installation cancelled."
                }) { Text("Cancel") }
            })
    } else if (notice.isNotEmpty()) Text(notice, color = Pal.Text)
    TextButton(enabled = !checking, onClick = {
        AppUpdates.clear(id)
    }) { Text("Discard download") }
}
