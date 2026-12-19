package com.shigarui.sorted.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.shigarui.sorted.App

/** Settings -> Theme: presets, live preview, and full HSV/opacity picker for all 15 [Slot]s. */
@Composable
fun ThemeCard() {
    val ctx = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Slot?>(null) }
    var frosted by remember { mutableStateOf(App.prefs.frosted) }
    var before by remember { mutableStateOf<Map<Slot, Long>?>(null) }

    GlassCard {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Palette, null, tint = Pal.RustLight)
            Text("  Theme", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (expanded) "Collapse" else "Expand")
        }
        Spacer(Modifier.height(8.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Pal.background).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassCard(padding = PaddingValues(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Pal.tealRust))
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text("Downloads → Documents", color = Pal.RustLight)
                        Text(".pdf · Instant rule · Active", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                GradientProgress(0.72f)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AccentButton("Sort now", icon = Icons.Filled.AutoFixHigh) {}
                FrostButton("Dry run") {}
                Switch(true, {})
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Pal.NavBar).padding(6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                Box(Modifier.width(48.dp).height(24.dp).clip(RoundedCornerShape(12.dp)).background(Pal.NavIndicator))
                Box(Modifier.width(48.dp).height(24.dp))
                Box(Modifier.width(48.dp).height(24.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("Presets", style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeStore.presets.forEach { p ->
                AssistChip(
                    onClick = { ThemeStore.apply(p) },
                    label = { Text(p.name) },
                    leadingIcon = {
                        val a = Color(p.colors[Slot.ACCENT_START] ?: Slot.ACCENT_START.default)
                        val b = Color(p.colors[Slot.BG_END] ?: Slot.BG_END.default)
                        Box(Modifier.size(16.dp).clip(CircleShape).background(Brush.linearGradient(listOf(a, b))))
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            AccentButton("Randomize", icon = Icons.Filled.Casino) {
                before = ThemeStore.snapshot()
                ThemeStore.applyColors(ThemeRandomizer.random())
            }
            before?.let { prev -> FrostButton("Undo", icon = Icons.Filled.Restore) { ThemeStore.applyColors(prev); before = null } }
        }
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            Slot.entries.groupBy { it.group }.forEach { (group, slots) ->
                Text(group, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                slots.forEach { s ->
                    val c = ThemeStore[s]
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { editing = s }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(30.dp).clip(CircleShape).background(Color(0xFF777777)).background(c).border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape))
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(s.label)
                            Text(c.hex(), style = MaterialTheme.typography.bodySmall)
                        }
                        if (c != Color(s.default)) Icon(Icons.Filled.Restore, "Reset", tint = Pal.Dim, modifier = Modifier.clickable { ThemeStore.reset(s) }.padding(6.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Frosted glass buttons", modifier = Modifier.weight(1f))
                Switch(frosted, { frosted = it; App.prefs.frosted = it; (ctx as? Activity)?.recreate() })
            }
            Spacer(Modifier.height(8.dp))
            FrostButton("Reset all colors", icon = Icons.Filled.Restore) { ThemeStore.resetAll() }
        } else {
            Text("Tap Theme to edit each of the 15 color slots with the HSV picker, or Randomize for a new readable look.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        }
    }

    editing?.let { s ->
        ColorPickerDialog(s.label, ThemeStore[s], Color(s.default), onDismiss = { editing = null }) { ThemeStore.set(s, it); editing = null }
    }
}
