package com.shigarui.sorted.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/** Every customizable color in Sorted. Defaults are the Ember to Ocean palette. */
enum class Slot(val label: String, val group: String, val default: Long) {
    BG_START("Background top", "Background", 0xFF3E1B07),
    BG_END("Background bottom", "Background", 0xFF0F2940),
    ACCENT_START("Button gradient start", "Buttons & progress", 0xFFA54F20),
    ACCENT_END("Button gradient end", "Buttons & progress", 0xFF3270AD),
    INTERACTIVE("Sliders, switches & links", "Buttons & progress", 0xFF5B93CF),
    HIGHLIGHT("Highlight (selected, badges, active)", "Buttons & progress", 0xFFD07A45),
    CARD_START("Card gradient start", "Cards & art", 0xB82C3033),
    CARD_END("Card gradient end", "Cards & art", 0x8C492F18),
    TILE_START("Badge placeholder start", "Cards & art", 0xFF244E5A),
    TILE_END("Badge placeholder end", "Cards & art", 0xFF541F11),
    SHEET("Sheets, menus & dialogs", "Cards & art", 0xFF17222C),
    TEXT("Main text", "Text", 0xFFEEF1F3),
    TEXT2("Secondary text", "Text", 0xFFC2C8CD),
    NAV_BAR("Navigation bar", "Navigation", 0x40000000),
    NAV_INDICATOR("Selected tab", "Navigation", 0x8CA54F20),
}

data class ThemePreset(val name: String, val colors: Map<Slot, Long>)

object ThemeStore {
    private lateinit var sp: SharedPreferences
    private val colors = mutableStateMapOf<Slot, Color>()

    val presets = listOf(
        ThemePreset("Ember to Ocean", emptyMap()),
        ThemePreset(
            "Teal & Rust", mapOf(
                Slot.BG_START to 0xFF16323A, Slot.BG_END to 0xFF2E120A,
                Slot.ACCENT_START to 0xFF2F6B7A, Slot.ACCENT_END to 0xFFA54F20,
                Slot.HIGHLIGHT to 0xFFE09A6A, Slot.INTERACTIVE to 0xFF6FB3C4,
                Slot.TILE_START to 0xFF3E1B07, Slot.TILE_END to 0xFF0F2940,
                Slot.SHEET to 0xFF1A2629, Slot.NAV_INDICATOR to 0x8C244E5A,
            )
        ),
        ThemePreset(
            "Graphite & Umber", mapOf(
                Slot.BG_START to 0xFF2C3033, Slot.BG_END to 0xFF1E140B,
                Slot.ACCENT_START to 0xFF492F18, Slot.ACCENT_END to 0xFFA54F20,
                Slot.HIGHLIGHT to 0xFFD9A066, Slot.INTERACTIVE to 0xFFC9A27E,
                Slot.CARD_START to 0xB8383D41, Slot.CARD_END to 0x8C2C1C0E,
                Slot.SHEET to 0xFF24272A, Slot.NAV_INDICATOR to 0x8C492F18,
            )
        ),
        ThemePreset(
            "Midnight Blue", mapOf(
                Slot.BG_START to 0xFF0B0F14, Slot.BG_END to 0xFF0F2940,
                Slot.ACCENT_START to 0xFF3270AD, Slot.ACCENT_END to 0xFF5B93CF,
                Slot.HIGHLIGHT to 0xFF8CC4F2, Slot.INTERACTIVE to 0xFF5B93CF,
                Slot.TILE_START to 0xFF0F2940, Slot.TILE_END to 0xFF244E5A,
                Slot.NAV_INDICATOR to 0x8C3270AD,
            )
        ),
        ThemePreset(
            "OLED Black", mapOf(
                Slot.BG_START to 0xFF000000, Slot.BG_END to 0xFF000000,
                Slot.CARD_START to 0xFF121416, Slot.CARD_END to 0xFF121416,
                Slot.SHEET to 0xFF0C0D0E, Slot.NAV_BAR to 0xFF000000,
            )
        ),
    )

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("theme", Context.MODE_PRIVATE)
        for (s in Slot.entries) colors[s] = if (sp.contains(s.name)) Color(sp.getInt(s.name, 0)) else Color(s.default)
    }

    operator fun get(s: Slot): Color = colors[s] ?: Color(s.default)

    fun set(s: Slot, c: Color) {
        colors[s] = c
        if (::sp.isInitialized) sp.edit().putInt(s.name, c.toArgb()).apply()
    }

    fun apply(p: ThemePreset) {
        val e = sp.edit().clear()
        for (s in Slot.entries) {
            val c = Color(p.colors[s] ?: s.default)
            colors[s] = c
            if (p.colors.containsKey(s)) e.putInt(s.name, c.toArgb())
        }
        e.apply()
    }

    /** True while every slot still has [p]'s color, so an edited or randomized theme matches no preset. */
    fun isApplied(p: ThemePreset): Boolean = Slot.entries.all { this[it] == Color(p.colors[it] ?: it.default) }

    /** Every slot's current color as ARGB, for undoing a randomize. */
    fun snapshot(): Map<Slot, Long> = Slot.entries.associateWith { this[it].toArgb().toLong() and 0xFFFFFFFFL }

    /** Sets all given slots at once (saved to prefs); slots missing from [m] keep their current color. */
    fun applyColors(m: Map<Slot, Long>) {
        val e = sp.edit()
        for ((s, v) in m) {
            val c = Color(v)
            colors[s] = c
            e.putInt(s.name, c.toArgb())
        }
        e.apply()
    }

    fun reset(s: Slot) {
        colors[s] = Color(s.default)
        sp.edit().remove(s.name).apply()
    }

    fun resetAll() = apply(presets.first())
}
