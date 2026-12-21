package com.shigarui.sorted.ui

import kotlinx.coroutines.flow.update
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import com.shigarui.sorted.data.WatchChecks
import com.shigarui.sorted.games.AppFeeds
import com.shigarui.sorted.games.UpdateBatch
import com.shigarui.sorted.storage.*
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CheckSettings(refresh: Int) {
    val ctx = LocalContext.current
    val p = WatchChecks.prefs(ctx)
    val revision by WatchChecks.revision.collectAsState()
    val hours = remember(revision) { p.getInt("hours", 0) }
    val unmetered = remember(revision) { p.getBoolean("unmetered", false) }
    val enabled = remember(refresh, revision) { WatchChecks.notifications(ctx) }
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text("Background checks · " + if (hours == 0) "Off" else "Every ${hours}h" + if (!enabled) " · Alerts blocked" else "")
    }
    if (expanded) {
        Text("One alert for new releases. The first check may run immediately. Android may delay later checks. Checks may read APK metadata. Installation always needs your approval.", color = Pal.Text)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (interval in listOf(0, 6, 12, 24)) {
                FilterChip(hours == interval, { WatchChecks.schedule(ctx, interval, unmetered) },
                    label = { Text(if (interval == 0) "Off" else "${interval}h") })
            }
            FilterChip(unmetered, { WatchChecks.schedule(ctx, hours, !unmetered) }, label = { Text("Unmetered only") })
            val charging = remember(revision) { p.getBoolean("charging",false) }
            FilterChip(charging, {
                p.edit().putBoolean("charging",!charging).apply()
                WatchChecks.schedule(ctx,hours,unmetered)
            }, label = { Text("Require charging") })
        }
        Text("Minimum release age for alerts and bulk updates", color = Pal.Text)
        val age = remember(revision) { p.getInt("minAgeDays",0) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (days in listOf(0,1,3,7)) FilterChip(age == days, {
                p.edit().putInt("minAgeDays",days).apply()
                WatchChecks.revision.update { it + 1 }
            }, label = { Text(if (days==0) "Off" else "$days d") })
        }
        if (hours > 0) {
            val last = p.getLong("lastCheck", 0L)
            Text(if (last == 0L) "Waiting for first check" else
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(last)) + " · " + p.getString("lastResult", ""),
                color = Pal.Text)
            TextButton(onClick = {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                runCatching { ctx.startActivity(intent) }
            }) { Text(if (enabled) "Notification settings" else "Enable notifications in Android") }
        }
    }
}

internal data class BatchOption(val id: String, val release: AppFeeds.Release, val default: AppFeeds.Asset?, val note: String)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BatchReview(options: List<BatchOption>, skipped: Int, close: () -> Unit, submit: (List<UpdateJob>) -> Unit) {
    val selected = remember { mutableStateMapOf<String, AppFeeds.Asset>().apply {
        for (item in options) item.default?.let { put(item.id, it) }
    } }
    val focus = remember { FocusRequester() }
    var confirming by remember { mutableStateOf(false) }
    val bytes = selected.values.sumOf { it.size }
    BackHandler { if (confirming) confirming = false else close() }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(confirming) {
        list.scrollToItem(0)
        focus.requestFocus()
    }
    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Text(if (confirming) "Confirm downloads" else "Review APKs", style = MaterialTheme.typography.titleLarge)
            Text("${selected.size} selected · ${FilePaths.humanSize(bytes)} · $skipped unavailable, queued or staged", color = Pal.Text)
            Text("Releases may include new apps. Android versions and signatures are checked after download. Confirm each install separately.", color = Pal.Dim)
            FlowRow {
                TextButton(modifier = Modifier.focusRequester(focus), onClick = { if (confirming) confirming = false else close() }) {
                    Text(if (confirming) "Edit" else "Back")
                }
                if (!confirming) {
                    TextButton(onClick = { selected.clear() }) { Text("Clear") }
                    TextButton(onClick = { options.forEach { row -> row.default?.let { selected[row.id] = it } } }) { Text("Select suggested") }
                }
                Button(enabled = selected.isNotEmpty(), onClick = {
                    if (!confirming) confirming = true
                    else submit(options.mapNotNull { row ->
                        selected[row.id]?.let { UpdateJob(row.id, it, UpdateBatch.key(row.release), row.release.publishedMs) }
                    })
                }) { Text(if (confirming) "Queue ${selected.size} downloads" else "Review selected") }
            }
        }
        items(options.filter { !confirming || it.id in selected }, key = { it.id }) { row ->
            HorizontalDivider()
            Text("${row.id} · ${row.release.tag}", color = Pal.Text)
            if (confirming) Text(selected.getValue(row.id).name, color = Pal.Mint)
            else {
                Text(row.note, color = Pal.Silver)
                row.release.files.forEach { file ->
                    FilterChip(selected[row.id] == file, {
                        if (selected[row.id] == file) selected.remove(row.id) else selected[row.id] = file
                    }, label = { Text("${file.name} · ${FilePaths.humanSize(file.size)}") },
                        enabled = UpdateBatch.choose(row.release, Build.SUPPORTED_ABIS.toList(), file.name) != null)
                }
            }
        }
    }
}
