package com.shigarui.sorted.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.storage.DriveTrashWarning
import com.shigarui.sorted.storage.Trash

/** Only Sorted's own trash can be bypassed. Never remember this choice across confirmations. */
@Composable
internal fun DeleteItemsDialog(
    title: String,
    count: Int,
    trashCount: Int,
    low: DriveTrashWarning?,
    serviceTrash: String? = null,
    note: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (Boolean) -> Unit,
) {
    val cancel = remember { FocusRequester() }
    var bypass by remember(count, trashCount) { mutableStateOf(false) }
    val permanentCount = when {
        serviceTrash != null -> 0
        bypass -> count
        else -> count - trashCount
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Pal.Sheet,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (serviceTrash != null) {
                    Text("Items will move to $serviceTrash. You can restore them there.")
                } else if (trashCount > 0) {
                    Row(
                        Modifier.fillMaxWidth().toggleable(bypass, role = Role.Checkbox, onValueChange = { bypass = it })
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = bypass, onCheckedChange = null)
                        Spacer(Modifier.width(10.dp))
                        Text("Delete permanently", color = Pal.Coral)
                    }
                    if (!bypass) {
                        Text("Sorted’s trash will keep $trashCount of $count for ${Trash.KEEP_DAYS} days. Empty trash to free the space sooner.")
                        low?.let { Text(it.beforeDeleteMessage(), style = MaterialTheme.typography.bodySmall, color = Pal.RustLight) }
                    }
                }
                if (permanentCount > 0) {
                    val warning = when {
                        bypass -> "Skip trash this time. This cannot be undone."
                        permanentCount == count -> "No trash is available here. This cannot be undone."
                        else -> "$permanentCount of $count cannot go to trash and will be permanently deleted."
                    }
                    Text(warning, color = Pal.Coral)
                }
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Pal.Silver) }
            }
            FocusOnOpen(cancel)
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(bypass) }, enabled = count > 0) {
                when (permanentCount) {
                    0 -> Text("Move to trash")
                    count -> Text("Delete for good", color = Pal.Coral)
                    else -> Text("Delete", color = Pal.Coral)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancel)) { Text("Cancel") } },
    )
}
