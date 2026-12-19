package com.shigarui.sorted.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.games.DiscAction
import com.shigarui.sorted.games.DiscPreset
import java.io.File

@Composable
internal fun DiscDialog(source: File, close: () -> Unit, run: (DiscAction, DiscPreset) -> Unit) {
    val first = remember { FocusRequester() }
    var preset by remember(source) { mutableStateOf(DiscPreset.FAST) }
    val ext = source.extension.lowercase()
    val options = when (ext) {
        "iso" -> listOf(DiscAction.DVD, DiscAction.CD)
        "cue" -> listOf(DiscAction.CD)
        "chd" -> listOf(DiscAction.VERIFY, DiscAction.EXTRACT)
        else -> emptyList()
    }
    AlertDialog(
        onDismissRequest = close, containerColor = Pal.Sheet,
        title = { Text("Disc tools", color = Pal.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(source.name, color = Pal.Text)
                Text(when (ext) {
                    "bin" -> "Open the matching CUE sheet to convert all tracks together. A BIN alone cannot identify the track layout."
                    "iso" -> "Choose DVD for PSP or DVD images. Use CD only for a single Mode 1/2048 data track."
                    "cue" -> "Includes all referenced BIN tracks in this folder. Supports Mode 1, raw Mode 2 and audio."
                    else -> "Checks the disc data and metadata. Extracts a DVD to ISO or a CD to a new folder with a CUE and one BIN per track. Some v5 codecs and layouts are unsupported."
                }, color = Pal.Silver)
                if (options.isNotEmpty()) {
                    if (ext == "cue" || ext == "iso") {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DiscPreset.entries.forEach { choice ->
                                FilterChip(
                                    selected = preset == choice,
                                    onClick = { preset = choice },
                                    label = { Text(choice.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        labelColor = Pal.Text, selectedLabelColor = Pal.Text,
                                        selectedContainerColor = Pal.Rust.copy(alpha = 0.35f),
                                    ),
                                    leadingIcon = if (preset == choice) ({ Text("✓", color = Pal.Text) }) else null,
                                )
                            }
                        }
                        Text(when (preset) {
                            DiscPreset.FAST -> "Quick compression. Saves as ….chd."
                            DiscPreset.HIGH -> "Slower, usually smaller. Saves as … (High).chd."
                            DiscPreset.MAXIMUM -> "LZMA + DEFLATE. Slowest. Saves as … (Maximum).chd."
                        }, color = Pal.Silver)
                    }
                    Text("Keeps originals. Never replaces existing files.", color = Pal.Silver)
                    options.forEachIndexed { i, action ->
                        val label = if (ext == "iso" && action == DiscAction.CD) "CD ISO to CHD" else action.label
                        AccentButton(label, Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier)) {
                            run(action, preset)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close, modifier = if (options.isEmpty()) Modifier.focusRequester(first) else Modifier) { Text("Close") } },
    )
    LaunchedEffect(source) { withFrameNanos { }; first.requestFocus() }
}
