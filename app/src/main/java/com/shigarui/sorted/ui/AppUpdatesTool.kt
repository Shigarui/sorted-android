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
import kotlinx.coroutines.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppUpdatesTool() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("app_watches", Context.MODE_PRIVATE) }
    var repos by remember { mutableStateOf(prefs.getStringSet("repos", emptySet()).orEmpty().toSortedSet()) }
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
                        results[id] = withContext(Dispatchers.IO) { AppFeeds.latest(id) }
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
                Text("Import public GitHub repository addresses only. Custom filters, channels and credentials are ignored. Review before checking.", color = Pal.Text)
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
                Text("Watch stable releases. Checking contacts GitHub. Installed versions and signatures are not checked. No automatic downloads.", color = Pal.Dim)
                if (repos.isEmpty()) TextButton(onClick = { save(listOf("shigarui/sorted-android")) }) { Text("Track Sorted") }
            }
            items(repos.toList(), key = { it }) { id ->
                var expanded by remember { mutableStateOf(false) }
                var removing by remember { mutableStateOf(false) }
                val release = results[id]
                val previous = seen[id] ?: prefs.getLong(id, -1)
                HorizontalDivider()
                Text(id, color = Pal.Text, style = MaterialTheme.typography.titleMedium)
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
                    TextButton(enabled = !busy, onClick = { check(listOf(id)) }) { Text("Check") }
                    if (release != null) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Details") }
                    TextButton(enabled = !busy, onClick = { removing = !removing }) { Text(if (removing) "Keep" else "Remove") }
                    if (removing) TextButton(enabled = !busy, onClick = {
                        save(repos - id)
                        prefs.edit().remove(id).apply()
                        errors.remove(id)
                        results.remove(id)
                        seen.remove(id)
                    }) { Text("Stop tracking", color = Pal.Coral) }
                }
                if (expanded && release != null) {
                    Text(release.apks.take(12).joinToString("\n").ifEmpty { "No standalone APK listed" }, color = Pal.Text)
                    Text(release.notes, color = Pal.Text)
                    FlowRow {
                        TextButton(onClick = {
                            val url = Uri.parse("https://github.com/$id/releases/latest")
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
