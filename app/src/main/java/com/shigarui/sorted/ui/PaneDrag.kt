package com.shigarui.sorted.ui

import android.content.ClipData
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import com.shigarui.sorted.storage.FileEntry

/**
 * Drag files from one pane to the other when both are on screen (unfolded Fold, or the stacked split).
 * Long-press a file's icon and drag; dropping on the other pane asks Copy or Move. The dragged items are kept here
 * (not read back from the clip), so only Sorted's own panes accept the drop.
 */
object PaneDrag {
    var sourcePaneId by mutableStateOf<Int?>(null)
    var entries: List<FileEntry> = emptyList()
    /** Pane id currently under the finger, for the drop highlight. */
    var hoverPaneId by mutableStateOf<Int?>(null)

    fun clear() { sourcePaneId = null; entries = emptyList(); hoverPaneId = null }
}

/** Makes a row icon a drag handle. Drags the whole selection when [entry] is selected, otherwise just [entry]. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.paneDragSource(enabled: Boolean, pane: PaneState, entry: FileEntry): Modifier {
    if (!enabled) return this
    return dragAndDropSource {
        detectDragGesturesAfterLongPress(
            onDragStart = {
                val items = if (entry.path in pane.selectedPaths) pane.entries.filter { it.path in pane.selectedPaths } else listOf(entry)
                PaneDrag.entries = items
                PaneDrag.sourcePaneId = pane.id
                startTransfer(
                    DragAndDropTransferData(ClipData.newPlainText("Sorted files", items.joinToString("\n") { it.name }))
                )
            },
            onDrag = { _, _ -> },
        )
    }
}

/** Makes a pane accept drops from the other pane. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.paneDropTarget(enabled: Boolean, pane: PaneState, onDrop: (List<FileEntry>) -> Unit): Modifier {
    val drop by rememberUpdatedState(onDrop)
    val target = remember(pane.id) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val items = PaneDrag.entries
                PaneDrag.hoverPaneId = null
                if (items.isEmpty()) return false
                drop(items)
                return true
            }
            override fun onEntered(event: DragAndDropEvent) { PaneDrag.hoverPaneId = pane.id }
            override fun onExited(event: DragAndDropEvent) { if (PaneDrag.hoverPaneId == pane.id) PaneDrag.hoverPaneId = null }
            override fun onEnded(event: DragAndDropEvent) { PaneDrag.clear() }
        }
    }
    if (!enabled) return this
    return dragAndDropTarget(
        shouldStartDragAndDrop = { PaneDrag.sourcePaneId != null && PaneDrag.sourcePaneId != pane.id },
        target = target,
    )
}
