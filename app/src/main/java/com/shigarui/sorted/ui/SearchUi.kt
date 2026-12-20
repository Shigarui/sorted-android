package com.shigarui.sorted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shigarui.sorted.App
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.storage.FilePaths

/** Search box with scope (this folder / whole phone), quick filters, recent searches and the filter cheat sheet. */
@Composable
fun SearchBar(pane: PaneState) {
    var showHelp by remember { mutableStateOf(false) }
    var recents by remember { mutableStateOf(App.prefs.recentSearches) }
    val indexStatus by App.fileIndex.status.collectAsState()
    val drives by com.shigarui.sorted.storage.StorageVolumes.volumes.collectAsState()
    val local = pane.storage == StorageType.LOCAL && !pane.inArchive

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        OutlinedTextField(
            value = pane.searchQuery,
            onValueChange = { pane.searchQuery = it },
            placeholder = {
                Text(if (pane.searchEverywhere && local) if (drives.isEmpty()) "Search the whole phone…" else "Search the phone and its drives…" else "Search in ${FilePaths.name(pane.path)}…")
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                App.prefs.addRecentSearch(pane.searchQuery)
                recents = App.prefs.recentSearches
            }),
            trailingIcon = {
                Row {
                    IconButton(onClick = { showHelp = !showHelp }) {
                        Icon(Icons.AutoMirrored.Filled.HelpOutline, "Search filters", tint = if (showHelp) Pal.RustLight else Pal.Silver)
                    }
                    IconButton(onClick = {
                        App.prefs.addRecentSearch(pane.searchQuery)
                        pane.searchQuery = ""
                        pane.searchActive = false
                    }) { Icon(Icons.Filled.Close, "Close search") }
                }
            },
            modifier = Modifier.stickField().fillMaxWidth(),
        )

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (local) {
                Chip("This folder", selected = !pane.searchEverywhere) { pane.searchEverywhere = false }
                val label = when {
                    indexStatus.building && !indexStatus.ready -> "Whole phone (indexing…)"
                    drives.isNotEmpty() -> "Phone + drives"
                    else -> "Whole phone"
                }
                Chip(label, selected = pane.searchEverywhere) { pane.searchEverywhere = true }
            }
            QUICK_FILTERS.forEach { (label, token) ->
                Chip(label, selected = pane.searchQuery.split(' ').contains(token)) {
                    pane.searchQuery = toggleToken(pane.searchQuery, token)
                }
            }
        }

        if (pane.searchQuery.isBlank() && recents.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Recent:", color = Pal.Dim, fontSize = 12.sp)
                recents.forEach { r -> Chip(r, selected = false) { pane.searchQuery = r } }
                Text(
                    "Clear",
                    color = Pal.BlueLight,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable { App.prefs.clearRecentSearches(); recents = emptyList() }.padding(4.dp),
                )
            }
        }

        if (showHelp) {
            Text(
                HELP,
                color = Pal.Silver,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.25f))
                    .padding(10.dp),
            )
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Color.White else Pal.Silver,
        fontSize = 12.sp,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Pal.NavIndicator else Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/** Adds [token] to the query, or removes it when it's already there. */
internal fun toggleToken(query: String, token: String): String {
    val parts = query.split(' ').filter { it.isNotBlank() }
    return if (token in parts) parts.filter { it != token }.joinToString(" ")
    else (parts + token).joinToString(" ")
}

private val QUICK_FILTERS = listOf(
    "Today" to "dm:today",
    "This week" to "dm:thisweek",
    "> 100 MB" to "size:>100mb",
    "Images" to "type:image",
    "Videos" to "type:video",
    "Docs" to "type:doc",
    "Archives" to "type:archive",
    "APKs" to "type:apk",
    "Folders" to "folder:",
)

private val HELP = """
Every word must match; case and accents are ignored.
report          name contains "report"
a|b             either one
"two words"     exact phrase
*.pdf  IMG_??   wildcards match the whole name
!tmp            leave out (works on any filter)
ext:pdf;docx    extension
type:image      image video audio doc archive apk code folder file
size:>100mb     also <2kb, 10mb..1gb, empty
dm:today        yesterday, thisweek, lastweek, thismonth, 7d, 3m, >2026-01-01, 2026-01-01..2026-02-01
path:download   folder path contains
regex:^IMG_\d+  regular expression on the name
""".trimIndent()
