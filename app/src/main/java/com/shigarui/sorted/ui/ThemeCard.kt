package com.shigarui.sorted.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Restore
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
import androidx.compose.ui.text.style.TextOverflow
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
        Spacer(Modifier.height(8.dp))
        val presets = ThemeStore.presets
        val inUse = presets.indexOfFirst(ThemeStore::isApplied)
        CardCarousel(presets.size, 210.dp, 150.dp, Pal.Text, onChoose = { i ->
            if (i != inUse) { before = ThemeStore.snapshot(); ThemeStore.apply(presets[i]) }
        }, initial = inUse) { i, lit -> PresetCard(presets[i], i == inUse, lit) }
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

/** A small picture of the app in one preset's own colors, whatever theme is on now. */
@Composable
private fun PresetCard(p: ThemePreset, inUse: Boolean, lit: Boolean) {
    fun c(s: Slot) = Color(p.colors[s] ?: s.default)
    val shape = RoundedCornerShape(18.dp)
    // The backdrop is opaque, so see-through card and bar colors are laid over it as they are in the app.
    val card = Brush.linearGradient(listOf(c(Slot.CARD_START), c(Slot.CARD_END)))
    Column(
        Modifier.fillMaxSize().clip(shape)
            .background(Brush.linearGradient(listOf(c(Slot.BG_START), c(Slot.BG_END), c(Slot.BG_END))))
            .border(if (lit) 3.dp else 1.dp, if (lit) Pal.Gold else c(Slot.TEXT2).copy(alpha = 0.35f), shape),
    ) {
        Column(Modifier.weight(1f).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.name, Modifier.weight(1f), color = c(Slot.TEXT), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (inUse) Icon(Icons.Filled.CheckCircle, "In use", tint = c(Slot.HIGHLIGHT), modifier = Modifier.size(18.dp))
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(card).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(Brush.linearGradient(listOf(c(Slot.TILE_START), c(Slot.TILE_END)))))
                Column(Modifier.weight(1f).padding(start = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.width(80.dp).height(5.dp).clip(CircleShape).background(c(Slot.HIGHLIGHT)))
                    Box(Modifier.width(56.dp).height(4.dp).clip(CircleShape).background(c(Slot.TEXT2)))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(72.dp).height(16.dp).clip(CircleShape).background(Brush.horizontalGradient(listOf(c(Slot.ACCENT_START), c(Slot.ACCENT_END)))))
                Box(Modifier.width(30.dp).height(16.dp).clip(CircleShape).background(c(Slot.INTERACTIVE)))
            }
        }
        Row(Modifier.fillMaxWidth().background(c(Slot.NAV_BAR)).padding(6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            Box(Modifier.width(30.dp).height(10.dp).clip(CircleShape).background(c(Slot.NAV_INDICATOR)))
            repeat(2) { Box(Modifier.width(30.dp).height(10.dp)) }
        }
    }
}
