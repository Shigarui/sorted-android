package com.shigarui.sorted

import android.view.KeyEvent
import com.shigarui.sorted.games.ReleaseSummary
import com.shigarui.sorted.ui.BackPress
import com.shigarui.sorted.ui.UpdateMark
import com.shigarui.sorted.ui.backPress
import com.shigarui.sorted.ui.updateMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseSummaryTest {
    @Test fun pullRequestListLosesCreditsAndLinks() = assertEquals(
        listOf("Rework version settings and read real APK versions", "Translate remaining English strings"),
        ReleaseSummary.of("## What's Changed\r\n* Rework version settings and read real APK versions (#2348) by @a in https://github.com/x/y/pull/3620\r\n" +
            "* Translate remaining English strings by @b in https://github.com/x/y/pull/3\r\n* Third by @c in https://x.y\r\n**Full Changelog**: https://github.com/x"))

    @Test fun commitHashesAndMarkdownAreRemoved() = assertEquals(
        listOf("GPU/HW: Don't copy VRAM for recursive reads (Dev)", "Update translation strings (Dev)"),
        ReleaseSummary.of("## Commits\n- e90c668: GPU/HW: Don't copy VRAM for recursive reads (Dev)\n- Update translation strings ([Dev](https://x.y/z))"))

    @Test fun changesUnderAHeadingWinOverAWarning() = assertEquals(listOf("Faster shaders"),
        ReleaseSummary.of("<h3>⚠️Important⚠️</h3>\n\nThis build is not stable.\n- Back up first\n\n## Changes\n- **Faster** `shaders`\n"))

    @Test fun plainTextAndEmptyNotes() {
        assertEquals(listOf("PPSSPP is an emulator. See the announcement for what's new."),
            ReleaseSummary.of("PPSSPP is an emulator. See the [announcement](https://x.y/) for what's new.\n\nSecond paragraph"))
        for (none in listOf("", "\n\n", "---", "**Full Changelog**: https://github.com/x/y/compare/a...b", "![shot](https://x.y/a.png)", "| a | b |\n|---|---|",
            "```\nabcdef some code\n```", "<!-- hidden note"))
            assertEquals(none, emptyList<String>(), ReleaseSummary.of(none))
    }

    @Test fun longLinesAreCutAtAWord() {
        val line = ReleaseSummary.of("- " + "word ".repeat(60)).single()
        assertTrue(line.length <= 110 && line.endsWith("word…"))
    }

    @Test fun updateMarks() {
        assertEquals(UpdateMark.UPDATE, updateMark(true, true, 1, true, false))
        assertEquals(UpdateMark.UNCONFIRMED, updateMark(false, true, null, true, false))
        assertNull(updateMark(false, true, null, true, true))
        assertNull(updateMark(false, false, null, true, false))
        assertNull(updateMark(false, true, 1, true, true))
        assertNull(updateMark(false, true, 0, true, false))
    }

    @Test fun bWithAKeyboardOpen() {
        assertEquals(BackPress.CANCEL, backPress(KeyEvent.KEYCODE_BUTTON_B, true, true))
        assertEquals(BackPress.CANCEL, backPress(KeyEvent.KEYCODE_BUTTON_B, true, false))
        assertEquals(BackPress.HIDE_KEYBOARD, backPress(KeyEvent.KEYCODE_BUTTON_B, false, true))
        assertEquals(BackPress.SYSTEM, backPress(KeyEvent.KEYCODE_BUTTON_B, false, false))
        assertEquals(BackPress.SYSTEM, backPress(KeyEvent.KEYCODE_BACK, true, true))
    }
}
