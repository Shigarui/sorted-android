package com.shigarui.sorted.ui

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Builds a random but readable theme for all 15 [Slot]s. Pure Kotlin (no Android classes) so it can be unit tested.
 *
 * The look stays dark like the rest of Sorted: dark backgrounds, mid-tone buttons that carry white text, light
 * highlights and near-white text. Two hues are picked with a colour-harmony rule (analogous, complementary, split
 * complementary or triadic), then every pairing that has to be read is checked and nudged until it passes.
 */
object ThemeRandomizer {
    /** Minimum contrast ratios (WCAG-style) that every generated theme must meet. */
    const val TEXT_ON_SURFACE = 7.0
    const val TEXT2_ON_SURFACE = 4.5
    const val WHITE_ON_BUTTON = 4.5
    const val HIGHLIGHT_ON_BG = 4.5
    const val INTERACTIVE_ON_BG = 3.0

    private class Hsl(var h: Double, var s: Double, var l: Double, val a: Int = 0xFF) {
        fun argb(): Long = toArgb(h, s, l, a)
    }

    private val harmonies = listOf(30.0, 180.0, 150.0, 120.0, -150.0, -120.0)

    fun random(rnd: Random = Random.Default): Map<Slot, Long> {
        val h1 = rnd.nextDouble(0.0, 360.0)
        val h2 = (h1 + harmonies[rnd.nextInt(harmonies.size)] + rnd.nextDouble(-8.0, 8.0) + 360.0) % 360.0

        fun between(a: Double, b: Double) = rnd.nextDouble(a, b)

        val bgStart = Hsl(h1, between(0.45, 0.75), between(0.08, 0.16))
        val bgEnd = Hsl(h2, between(0.45, 0.75), between(0.08, 0.16))
        val accentStart = Hsl(h1, between(0.5, 0.75), between(0.34, 0.44))
        val accentEnd = Hsl(h2, between(0.5, 0.75), between(0.34, 0.44))
        val interactive = Hsl(h2, between(0.5, 0.7), between(0.6, 0.7))
        val highlight = Hsl(h1, between(0.55, 0.75), between(0.6, 0.7))
        val cardStart = Hsl(h1, between(0.06, 0.16), between(0.16, 0.21), 0xB8)
        val cardEnd = Hsl(h1, between(0.3, 0.5), between(0.1, 0.15), 0x8C)
        val tileStart = Hsl(h2, between(0.3, 0.5), between(0.2, 0.28))
        val tileEnd = Hsl(h1, between(0.4, 0.6), between(0.1, 0.18))
        val sheet = Hsl(h2, between(0.2, 0.35), between(0.11, 0.15))
        val text = Hsl(h2, between(0.05, 0.2), between(0.92, 0.96))
        val text2 = Hsl(h2, between(0.05, 0.15), between(0.76, 0.82))
        val navIndicator = Hsl(accentStart.h, accentStart.s, accentStart.l, 0x8C)

        // Buttons carry white text: darken until it is readable.
        for (b in listOf(accentStart, accentEnd)) {
            while (contrast(WHITE, b.argb()) < WHITE_ON_BUTTON && b.l > 0.12) b.l -= 0.01
        }
        navIndicator.l = accentStart.l
        // Highlight (used as text) and interactive (sliders, links) must stand out from both background ends.
        for (c in listOf(bgStart, bgEnd, sheet)) {
            while (contrast(highlight.argb(), c.argb()) < HIGHLIGHT_ON_BG && highlight.l < 0.95) highlight.l += 0.01
            while (contrast(interactive.argb(), c.argb()) < INTERACTIVE_ON_BG + 0.5 && interactive.l < 0.95) interactive.l += 0.01
        }
        // Text must beat every surface it sits on (cards are drawn over the background). Bright hues (yellow, green)
        // can make a surface too light even for near-white text, so darken those surfaces first, then lift the text.
        val plain = listOf(bgStart, bgEnd, sheet, tileStart, tileEnd)
        for (sf in plain) while (contrast(text.argb(), sf.argb()) < TEXT_ON_SURFACE + 1 && sf.l > 0.05) sf.l -= 0.01
        for (card in listOf(cardStart, cardEnd)) {
            fun worst() = listOf(bgStart, bgEnd).minOf { contrast(text.argb(), over(card.argb(), it.argb())) }
            while (worst() < TEXT_ON_SURFACE + 1 && card.l > 0.05) card.l -= 0.01
        }
        val surfaces = plain.map { it.argb() } +
            listOf(cardStart, cardEnd).flatMap { card -> listOf(bgStart, bgEnd).map { over(card.argb(), it.argb()) } }
        fun lift(c: Hsl, need: Double) {
            while (surfaces.any { contrast(c.argb(), it) < need } && c.l < 0.99) c.l += 0.01
        }
        lift(text, TEXT_ON_SURFACE)
        lift(text2, TEXT2_ON_SURFACE)

        return mapOf(
            Slot.BG_START to bgStart.argb(), Slot.BG_END to bgEnd.argb(),
            Slot.ACCENT_START to accentStart.argb(), Slot.ACCENT_END to accentEnd.argb(),
            Slot.INTERACTIVE to interactive.argb(), Slot.HIGHLIGHT to highlight.argb(),
            Slot.CARD_START to cardStart.argb(), Slot.CARD_END to cardEnd.argb(),
            Slot.TILE_START to tileStart.argb(), Slot.TILE_END to tileEnd.argb(),
            Slot.SHEET to sheet.argb(),
            Slot.TEXT to text.argb(), Slot.TEXT2 to text2.argb(),
            Slot.NAV_BAR to Slot.NAV_BAR.default,
            Slot.NAV_INDICATOR to navIndicator.argb(),
        )
    }

    /** True when [theme] meets every contrast rule above. Used by tests and as a final guard before applying. */
    fun isReadable(theme: Map<Slot, Long>): Boolean {
        if (!theme.keys.containsAll(Slot.entries)) return false
        fun c(s: Slot) = theme.getValue(s)
        val bgs = listOf(c(Slot.BG_START), c(Slot.BG_END), c(Slot.SHEET))
        val surfaces = bgs + listOf(c(Slot.TILE_START), c(Slot.TILE_END)) +
            listOf(c(Slot.CARD_START), c(Slot.CARD_END)).flatMap { card -> listOf(c(Slot.BG_START), c(Slot.BG_END)).map { over(card, it) } }
        return surfaces.all { contrast(c(Slot.TEXT), it) >= TEXT_ON_SURFACE && contrast(c(Slot.TEXT2), it) >= TEXT2_ON_SURFACE } &&
            bgs.all { contrast(c(Slot.HIGHLIGHT), it) >= HIGHLIGHT_ON_BG && contrast(c(Slot.INTERACTIVE), it) >= INTERACTIVE_ON_BG } &&
            listOf(Slot.ACCENT_START, Slot.ACCENT_END).all { contrast(WHITE, c(it)) >= WHITE_ON_BUTTON }
    }

    private const val WHITE = 0xFFFFFFFFL

    /** Contrast ratio between two colours (alpha ignored), 1.0 to 21.0. */
    fun contrast(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun luminance(argb: Long): Double {
        fun ch(shift: Int): Double {
            val v = ((argb shr shift) and 0xFF) / 255.0
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }

    /** Colour [top] (with its own alpha) laid over opaque [bottom]. */
    private fun over(top: Long, bottom: Long): Long {
        val a = ((top shr 24) and 0xFF) / 255.0
        fun mix(shift: Int): Long {
            val t = (top shr shift) and 0xFF
            val b = (bottom shr shift) and 0xFF
            return (t * a + b * (1 - a)).toLong().coerceIn(0, 255)
        }
        return 0xFF000000L or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    private fun toArgb(h: Double, s: Double, l: Double, alpha: Int): Long {
        val sat = s.coerceIn(0.0, 1.0)
        val lig = l.coerceIn(0.0, 1.0)
        val c = (1 - abs(2 * lig - 1)) * sat
        val hp = ((h % 360.0) + 360.0) % 360.0 / 60.0
        val x = c * (1 - abs(hp % 2 - 1))
        val (r1, g1, b1) = when (hp.toInt()) {
            0 -> Triple(c, x, 0.0)
            1 -> Triple(x, c, 0.0)
            2 -> Triple(0.0, c, x)
            3 -> Triple(0.0, x, c)
            4 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        val m = lig - c / 2
        fun b(v: Double) = Math.round((v + m) * 255).coerceIn(0L, 255L)
        return (alpha.toLong() shl 24) or (b(r1) shl 16) or (b(g1) shl 8) or b(b1)
    }
}
