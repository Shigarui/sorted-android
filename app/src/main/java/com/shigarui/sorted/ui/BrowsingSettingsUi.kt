package com.shigarui.sorted.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.StorageVolumes

/**
 * Settings → Browsing: the folder each pane opens to when Sorted starts fresh, plugged-in drives,
 * and the folders that keep their own sort order.
 */
@Composable
fun BrowsingSettingsCard() {
    val ctx = LocalContext.current
    var version by remember { mutableIntStateOf(0) } // re-read prefs after a change
    val drives by StorageVolumes.volumes.collectAsState()

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.FolderOpen, null, tint = Pal.Gold)
            Text("  Browsing", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            "Start folders: what each pane opens to when Sorted starts after being closed. Leave one empty to carry on where you left off.",
            style = MaterialTheme.typography.bodySmall,
            color = Pal.Silver,
            modifier = Modifier.padding(top = 6.dp),
        )
        for (pane in listOf(App.leftPane, App.rightPane)) {
            val start = remember(version) { App.prefs.startFolder(pane.id) }
            Column(Modifier.padding(top = 8.dp)) {
                Text(
                    "Pane ${pane.id + 1}: " + (start?.let { (t, p) -> "${storageLabel(t, p)} · ${FilePaths.name(p)}" } ?: "where you left off"),
                    style = MaterialTheme.typography.titleSmall,
                )
                start?.let { Text(it.second, style = MaterialTheme.typography.bodySmall, color = Pal.Dim) }
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FrostButton("Use its current folder", enabled = !pane.inArchive) {
                        App.prefs.setStartFolder(pane.id, pane.storage, pane.path)
                        version++
                        toast(ctx, "Pane ${pane.id + 1} opens ${FilePaths.name(pane.path)} when Sorted starts")
                    }
                    if (start != null) {
                        FrostButton("Clear") {
                            App.prefs.setStartFolder(pane.id, null)
                            version++
                        }
                    }
                }
            }
        }

        val sorted = remember(version) { App.prefs.folderSorts.size }
        Text(
            if (sorted == 0) {
                "Folder sort: pick a sort from the sort menu in any folder and that folder keeps it. None set yet."
            } else {
                "Folder sort: $sorted folder(s) keep their own sort. Others use the default from the sort menu."
            },
            style = MaterialTheme.typography.bodySmall,
            color = Pal.Silver,
            modifier = Modifier.padding(top = 12.dp),
        )
        if (sorted > 0) {
            FrostButton("Reset all folder sorts", modifier = Modifier.padding(top = 4.dp)) {
                App.prefs.clearFolderSorts()
                version++
                App.leftPane.refresh()
                App.rightPane.refresh()
                toast(ctx, "Every folder uses the default sort again")
            }
        }

        Text(
            if (drives.isEmpty()) {
                "Drives: none plugged in. USB drives (OTG) and SD cards show up in the drawer and the storage menu as soon as Android mounts them."
            } else {
                "Drives: " + drives.joinToString(", ") { it.label + if (it.readOnly) " (read-only)" else "" }
            },
            style = MaterialTheme.typography.bodySmall,
            color = Pal.Silver,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}
