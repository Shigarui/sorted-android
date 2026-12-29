package com.shigarui.sorted.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.shigarui.sorted.App
import com.shigarui.sorted.DeepLink
import com.shigarui.sorted.data.StorageType
import com.shigarui.sorted.rules.SortScheduler
import java.io.File

/** One-shot UI requests from deep links, app shortcuts and the Quick Settings tile; MainActivity's Root consumes them. */
object UiRequests {
    /** MainTab name to switch to. */
    var tab by mutableStateOf<String?>(null)
    var focusPane by mutableStateOf<Int?>(null)
    var showTrash by mutableStateOf(false)
    /** Find duplicates, for the folder open in Files or for everything. */
    var showDuplicates by mutableStateOf(false)
    /** Open the setup wizard (first launch, Settings → Setup wizard, the Manual). */
    var showSetup by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    /** Settings → Send feedback. Hosted by Root (not Settings) so the draft survives "Capture a screen" on another tab. */
    var showFeedback by mutableStateOf(false)
    /** Opens the side menu. Root sets it again on every recomposition, so it always reaches the drawer on screen. */
    var openDrawer: (() -> Unit)? = null

    fun handle(link: DeepLink) {
        val pane = App.leftPane
        when (link) {
            is DeepLink.Open -> {
                if (!File(link.path).isDirectory) { message = "Folder not found: ${link.path}"; return }
                pane.navigate(StorageType.LOCAL, link.path)
                focusPane = 0
                tab = "FILES"
            }
            is DeepLink.Search -> {
                startSearch(pane, link)
                focusPane = 0
                tab = "FILES"
            }
            DeepLink.RunRules -> {
                SortScheduler.runNow(App.instance)
                message = "Running rules…"
            }
            DeepLink.Trash -> showTrash = true
            is DeepLink.Tab -> tab = link.name.uppercase()
        }
    }

    internal fun startSearch(pane: PaneState, link: DeepLink.Search) {
        val dir = link.path?.takeIf { File(it).isDirectory }
        // Navigate even for a phone search so archive contents and selections cannot mask results.
        val target = dir ?: if (pane.storage == StorageType.LOCAL) pane.path else App.fileIndex.root
        pane.navigate(StorageType.LOCAL, target)
        pane.searchEverywhere = dir == null
        pane.searchQuery = link.query
        pane.searchActive = true
    }
}
