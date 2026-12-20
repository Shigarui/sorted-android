package com.shigarui.sorted.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.shigarui.sorted.storage.FilePaths
import com.shigarui.sorted.storage.QueuePhase
import com.shigarui.sorted.storage.QueueRow
import com.shigarui.sorted.storage.TransferManager

// Anchor below the banner, moving up on short landscape displays.
private object QueuePosition : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset = IntOffset(
        ((windowSize.width - popupContentSize.width) / 2).coerceAtLeast(0),
        anchorBounds.bottom.coerceAtMost(windowSize.height - popupContentSize.height).coerceAtLeast(0)
    )
}

@Composable
internal fun TransferDropdown(rows: List<QueueRow>, close: () -> Unit) {
    val config = LocalConfiguration.current
    val first = remember { FocusRequester() }
    Popup(popupPositionProvider = QueuePosition, onDismissRequest = close,
        properties = PopupProperties(focusable = true)) {
        Surface(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                .widthIn(max = 680.dp).fillMaxWidth().heightIn(max = (config.screenHeightDp * .68f).dp),
            color = Pal.Sheet, contentColor = Pal.Text, shape = RoundedCornerShape(16.dp), shadowElevation = 12.dp
        ) {
            Column(Modifier.padding(horizontal = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Transfer queue (${rows.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = close, modifier = Modifier.focusRequester(first)) { Text("Close") }
                }
                HorizontalDivider()
                LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = 8.dp)) {
                    items(rows, key = { it.id }) { row -> TransferRow(row) }
                }
            }
            FocusOnOpen(first)
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun TransferRow(row: QueueRow) {
    val queue = TransferManager.queue
    val p = row.progress
    val running = row.phase == QueuePhase.RUNNING
    var confirm by remember(row.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(row.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val detail = buildList {
            add(if (row.next) "Starting next" else row.phase.label)
            if (!p.isIndeterminate) add("${p.percent}%")
            if (p.totalBytes > 0) add("${FilePaths.humanSize(p.bytesDone)} / ${FilePaths.humanSize(p.totalBytes)}")
            if (p.totalItems > 1) add("${p.doneItems}/${p.totalItems} files")
            if (running && p.bytesPerSec > 0) add(FilePaths.humanSpeed(p.bytesPerSec))
        }
        Text(detail.joinToString(" · "), color = if (running) Pal.Mint else Pal.Silver,
            style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(5.dp))
        GradientProgress(p.fraction, indeterminate = running && p.isIndeterminate)
        if (row.blocked != null) Text(row.blocked, color = Pal.Silver, style = MaterialTheme.typography.labelSmall)
        if (row.phase != QueuePhase.CANCELLING) {
            FlowRow(Modifier.fillMaxWidth()) {
                if (confirm) {
                    TextButton(onClick = { confirm = false }) { Text("Keep") }
                    TextButton(onClick = { queue.cancel(row.id) }) { Text("Cancel item", color = Pal.Coral) }
                } else {
                    if (running || row.phase == QueuePhase.WAITING) {
                        TextButton(onClick = { queue.pause(row.id) }) { Text("Pause") }
                    }
                    if ((row.phase == QueuePhase.WAITING || row.phase == QueuePhase.PAUSED) && !row.next && row.blocked == null) {
                        TextButton(onClick = { queue.startNow(row.id) }) {
                            Text(if (row.phase == QueuePhase.PAUSED) "Resume" else "Start now")
                        }
                    }
                    TextButton(onClick = { confirm = true }) { Text("Cancel", color = Pal.Coral) }
                }
            }
        }
        HorizontalDivider()
    }
}
