package com.shigarui.sorted.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.GithubLibrary
import com.shigarui.sorted.games.WatchImport
import kotlinx.coroutines.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GithubPicker(saved: String, rememberUser: (String) -> Unit,
                          watches: Map<String,AppFeeds.Channel>, preview: (String) -> Unit, close: () -> Unit) {
    var input by remember { mutableStateOf(saved) }
    var keep by remember { mutableStateOf(saved.isNotEmpty()) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var projects by remember { mutableStateOf<List<GithubLibrary.Project>?>(null) }
    var note by remember { mutableStateOf("") }
    var tip by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf("") } // whose list this is
    val scope = rememberCoroutineScope()
    val selected = remember { mutableStateMapOf<String,Boolean>() }
    var search by remember { mutableStateOf("") }
    var source by remember { mutableIntStateOf(0) }
    var android by remember { mutableStateOf(false) }
    var gaming by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    val room = (AppFeeds.LIMIT - watches.size).coerceAtLeast(0)
    fun refresh() {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val loaded = GithubLibrary.load(shown, fresh = true)
                note = loaded.note
                tip = loaded.tip
                projects = loaded.rows
                if (!loaded.partial) selected.keys.retainAll(loaded.rows.mapTo(HashSet()) { it.id })
            } catch (e: CancellationException) { throw e }
            catch (e: AppFeeds.CheckError) { error = "Not refreshed. " + e.reason }
            catch (_: Exception) { error = "Not refreshed. Check your connection and retry." }
            finally { busy = false }
        }
    }
    WatchPanel("GitHub · Projects", close) {
        val rows = projects
        if (rows == null) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Text(if (AppFeeds.gate?.signedIn == true)
                        "Browse repositories and stars, up to 1,000 of each. With your own username, private repositories your GitHub key can see are listed first, newest at the top."
                        else "Browse public repositories and stars. No sign-in. Up to 1,000 of each. To see your own private repositories, add a GitHub key in Manage watches.", color = Pal.Text)
                    OutlinedTextField(input, { input = it.take(64); error = "" }, singleLine = true,
                        enabled = !busy, modifier = Modifier.fillMaxWidth().stickField(), label = { Text("GitHub username") })
                    FlowRow {
                        FilterChip(keep, { keep = !keep }, enabled = !busy, label = { Text("Remember username") })
                        if (saved.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                            rememberUser(""); input = ""; keep = false
                        }) { Text("Forget") }
                        val user = GithubLibrary.username(input)
                        Button(enabled = !busy && user != null, onClick = {
                            val name = checkNotNull(user)
                            busy = true
                            error = ""
                            scope.launch {
                                try {
                                    val loaded = GithubLibrary.load(name)
                                    note = loaded.note
                                    tip = loaded.tip
                                    shown = name
                                    projects = loaded.rows
                                    rememberUser(if (keep) name else "")
                                } catch (e: CancellationException) { throw e }
                                catch (e: AppFeeds.CheckError) { error = e.reason }
                                catch (_: Exception) { error = "Could not load GitHub. Check your connection and retry." }
                                finally { busy = false }
                            }
                        }) { Text("Browse") }
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (error.isNotBlank()) Text(error,color = Pal.Gold)
                }
            }
        } else {
            if (note.isNotBlank()) Text(note,color = Pal.Gold)
            if (error.isNotBlank()) Text(error,color = Pal.Gold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} selected · $room slots · Stable",Modifier.weight(1f),color = Pal.Text)
                // Relabelled, not disabled: disabling a focused button drops the controller cursor.
                TextButton(onClick = { refresh() }) { Text(if (busy) "Refreshing…" else "Refresh") }
                Button(enabled = selected.isNotEmpty(), onClick = { preview(GithubLibrary.selection(selected.keys)) }) {
                    Text("Preview")
                }
            }
            val visible = rows.filter {
                (source == 0 || (source == 1 && it.owned) || (source == 2 && it.starred) || (source == 3 && it.hidden)) &&
                    (!android || it.android) && (!gaming || it.gaming.isNotEmpty()) && (!checked || it.id in selected) && (it.id.contains(search.trim(),true) || it.gaming.any { label -> label.contains(search.trim(),true) })
            }
            LazyColumn {
                item {
                    OutlinedTextField(search,{ search = it },singleLine = true,modifier = Modifier.fillMaxWidth().stickField(),
                        label = { Text("Search project, owner or gaming label") })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (listOf("All","Owned","Starred") + if (rows.any { it.hidden }) listOf("Private") else emptyList()).forEachIndexed { i, label ->
                            FilterChip(source == i,{ source = i },label = { Text(label) })
                        }
                        FilterChip(gaming,{ gaming = !gaming },label = { Text("Retro gaming") })
                        FilterChip(android,{ android = !android },label = { Text("Android hints") })
                        FilterChip(checked,{ checked = !checked },label = { Text("Selected") })
                    }
                    Text("${visible.size} projects · Combine Retro gaming and Android hints to narrow results. Compatibility is unverified.",color = Pal.Silver)
                    if (tip.isNotBlank()) Text(tip,color = Pal.Silver)
                }
                items(visible,key = { it.id }) { row ->
                    val watched = WatchImport.slot(row.id,AppFeeds.Channel.Stable,watches) == null
                    val picked = row.id in selected
                    val enabled = !watched && (picked || selected.size < room)
                    Row(Modifier.fillMaxWidth().toggleable(picked || watched, enabled, Role.Checkbox) {
                        if (it) selected[row.id] = true else selected.remove(row.id)
                    }.padding(vertical = 6.dp),verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(picked || watched,null,enabled = enabled)
                        Column(Modifier.padding(start = 10.dp)) {
                            Text(row.id,color = Pal.Text)
                            if (row.gaming.isNotEmpty()) Text(row.gaming.joinToString(" · "),color = Pal.Gold)
                            Text(listOfNotNull(if (row.hidden) "Private" else null,if (row.android) "Android hint" else null,if (row.owned) "Owned" else null,if (row.starred) "Starred" else null,
                                if (row.fork) "Fork" else null,if (row.archived) "Archived" else null,
                                if (watched) "Already watched" else null).joinToString(" · "),color = Pal.Silver)
                        }
                    }
                }
            }
        }
    }
}
