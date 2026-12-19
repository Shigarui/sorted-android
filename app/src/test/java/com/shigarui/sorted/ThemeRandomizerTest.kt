package com.shigarui.sorted

import com.shigarui.sorted.ui.Slot
import com.shigarui.sorted.ui.ThemeRandomizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ThemeRandomizerTest {
    @Test fun everySlotIsFilled() {
        val t = ThemeRandomizer.random(Random(1))
        assertEquals(Slot.entries.toSet(), t.keys)
    }

    @Test fun sameSeedGivesSameTheme() {
        assertEquals(ThemeRandomizer.random(Random(42)), ThemeRandomizer.random(Random(42)))
        assertNotEquals(ThemeRandomizer.random(Random(42)), ThemeRandomizer.random(Random(43)))
    }

    @Test fun thousandThemesAreAllReadable() {
        for (seed in 0 until 1000) {
            val t = ThemeRandomizer.random(Random(seed))
            assertTrue("seed $seed unreadable: ${t.mapValues { java.lang.Long.toHexString(it.value) }}", ThemeRandomizer.isReadable(t))
        }
    }

    @Test fun keepsTheDarkLookAndAlphas() {
        for (seed in 0 until 200) {
            val t = ThemeRandomizer.random(Random(seed))
            assertEquals(0xFFL, t[Slot.BG_START]!! shr 24)
            assertEquals(0xB8L, t[Slot.CARD_START]!! shr 24)
            assertEquals(0x8CL, t[Slot.CARD_END]!! shr 24)
            assertEquals(0x8CL, t[Slot.NAV_INDICATOR]!! shr 24)
            assertEquals(Slot.NAV_BAR.default, t[Slot.NAV_BAR])
            // backgrounds stay dark: white text must read on them
            assertTrue(ThemeRandomizer.contrast(0xFFFFFFFFL, t[Slot.BG_START]!!) > 7.0)
        }
    }

    @Test fun differentSeedsGiveDifferentHues() {
        val tops = (0 until 50).map { ThemeRandomizer.random(Random(it))[Slot.BG_START] }.toSet()
        assertTrue(tops.size > 40)
    }

    @Test fun defaultThemeIsReadableByTheSameRules() {
        // sanity check of the checker: Sorted's own Ember to Ocean palette must pass
        val d = Slot.entries.associateWith { it.default }
        assertTrue(ThemeRandomizer.isReadable(d))
    }

    @Test fun checkerRejectsUnreadableText() {
        val bad = ThemeRandomizer.random(Random(7)).toMutableMap()
        bad[Slot.TEXT] = bad[Slot.BG_START]!!
        assertTrue(!ThemeRandomizer.isReadable(bad))
    }
}
