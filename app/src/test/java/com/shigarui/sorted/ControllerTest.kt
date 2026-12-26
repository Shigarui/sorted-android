package com.shigarui.sorted

import android.view.KeyEvent
import com.shigarui.sorted.ui.Cmd
import com.shigarui.sorted.ui.Controller
import com.shigarui.sorted.ui.CursorMath
import com.shigarui.sorted.ui.StickStepper
import com.shigarui.sorted.ui.TriggerPress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerTest {
    @Test fun leftStickClickTogglesVisibleBarsWithoutTakingQuickAccess() {
        assertEquals(Cmd.L3, Controller.map(KeyEvent.KEYCODE_BUTTON_THUMBL, true, true))
        assertEquals(Cmd.SELECT, Controller.map(KeyEvent.KEYCODE_BUTTON_SELECT))
        assertNull(Controller.map(KeyEvent.KEYCODE_BUTTON_THUMBR))
        val bars = com.shigarui.sorted.ui.VisibleBars()
        val header = androidx.compose.runtime.mutableStateOf(false)
        val tabs = androidx.compose.runtime.mutableStateOf(true)
        val previous = Controller.onToggleBars
        val inUse = Controller.inUse
        try {
            Controller.onToggleBars = bars::toggle
            assertTrue(!Controller.send(Cmd.L3))
            bars.states.addAll(listOf(header, tabs))
            assertTrue(Controller.send(Cmd.L3))
            assertTrue(header.value && tabs.value)
            Controller.send(Cmd.L3)
            assertTrue(!header.value && !tabs.value)
            Controller.send(Cmd.L3)
            assertTrue(header.value && tabs.value)
            bars.states.remove(tabs) // Wide screen or keyboard open
            Controller.send(Cmd.L3)
            assertTrue(!header.value && tabs.value)
        } finally {
            Controller.onToggleBars = previous
            Controller.inUse = inUse
        }
    }

    @Test fun buttonsMapAndSwap() {
        assertEquals(Cmd.A, Controller.map(KeyEvent.KEYCODE_BUTTON_A))
        assertEquals(Cmd.B, Controller.map(KeyEvent.KEYCODE_BUTTON_B))
        assertEquals(Cmd.B, Controller.map(KeyEvent.KEYCODE_BUTTON_A, swapAB = true))
        assertEquals(Cmd.A, Controller.map(KeyEvent.KEYCODE_BUTTON_B, swapAB = true))
        assertEquals(Cmd.Y, Controller.map(KeyEvent.KEYCODE_BUTTON_X, swapXY = true))
        assertEquals(Cmd.A, Controller.map(KeyEvent.KEYCODE_DPAD_CENTER, swapAB = true)) // not a printed button
        assertEquals(Cmd.L, Controller.map(KeyEvent.KEYCODE_BUTTON_L1))
        assertEquals(Cmd.SELECT, Controller.map(KeyEvent.KEYCODE_BUTTON_START))
        assertEquals(Cmd.L2, Controller.map(KeyEvent.KEYCODE_BUTTON_L2))
        assertEquals(Cmd.R2, Controller.map(KeyEvent.KEYCODE_BUTTON_R2))
        assertEquals(Cmd.UP, Controller.map(KeyEvent.KEYCODE_DPAD_UP))
        assertNull(Controller.map(KeyEvent.KEYCODE_VOLUME_UP))
        assertNull(Controller.map(KeyEvent.KEYCODE_A)) // keyboard letters pass through
    }

    @Test fun rightStickStepsOncePerPushAndKnowsWhenHeld() {
        val p = StickStepper()
        assertNull(p.update(0.2f))
        assertNull(p.update(0.5f)) // not far enough
        assertEquals(Cmd.LETTER_DOWN, p.update(0.8f))
        assertNull(p.update(0.9f)) // held: the repeat timer takes over, no second step here
        assertEquals(Cmd.LETTER_DOWN, p.direction)
        assertNull(p.update(0.1f)) // back to rest
        assertNull(p.direction)
        assertEquals(Cmd.LETTER_UP, p.update(-0.7f))
        assertEquals(Cmd.LETTER_DOWN, p.update(0.7f)) // flicked straight to the other side
    }

    @Test fun triggersPressOnceAndReArm() {
        val t = TriggerPress()
        assertEquals(false, t.update(0.3f))
        assertEquals(true, t.update(0.9f))
        assertEquals(false, t.update(1.0f)) // still held
        assertEquals(false, t.update(0.5f))
        assertEquals(false, t.update(0.1f))
        assertEquals(true, t.update(0.7f))
    }

    @Test fun cursorStopsAtEnds() {
        assertEquals(0, CursorMath.move(0, 10, Cmd.UP))
        assertEquals(9, CursorMath.move(9, 10, Cmd.DOWN))
        assertEquals(4, CursorMath.move(3, 10, Cmd.DOWN))
        assertEquals(0, CursorMath.move(5, 0, Cmd.DOWN)) // empty folder
    }

    @Test fun rightStickJumpsByLetter() {
        val starts = listOf(0, 4, 9, 15) // A at 0, B at 4, C at 9, D at 15
        assertEquals(4, CursorMath.letterJump(0, starts, Cmd.LETTER_DOWN))
        assertEquals(9, CursorMath.letterJump(5, starts, Cmd.LETTER_DOWN))
        assertEquals(17, CursorMath.letterJump(17, starts, Cmd.LETTER_DOWN)) // last letter: stays
        assertEquals(4, CursorMath.letterJump(6, starts, Cmd.LETTER_UP)) // mid-letter: start of this letter
        assertEquals(0, CursorMath.letterJump(4, starts, Cmd.LETTER_UP)) // at a start: previous letter
        assertEquals(0, CursorMath.letterJump(0, starts, Cmd.LETTER_UP))
        assertEquals(3, CursorMath.letterJump(3, emptyList(), Cmd.LETTER_DOWN))
    }

    @Test fun scrollOnlyWhenCursorLeavesTheScreen() {
        assertNull(CursorMath.scrollTarget(3, 0, 5, 6))
        assertEquals(2, CursorMath.scrollTarget(2, 3, 8, 6))
        assertEquals(4, CursorMath.scrollTarget(9, 3, 8, 6)) // row 9 lands at the bottom
        assertEquals(7, CursorMath.scrollTarget(7, -1, -1, 1)) // nothing laid out yet
    }

    // Review item 18: the cursor stays on the file, not the row number
    @Test fun cursorFollowsTheFileWhenTheListReorders() {
        val before = listOf("/r/A", "/r/B", "/r/C")
        val after = listOf("/r/C", "/r/A", "/r/B") // Largest: C's size arrived
        assertEquals(2, CursorMath.resolve(after, "/r/B", 1))
        assertEquals(1, CursorMath.resolve(listOf("/r/A", "/r/C"), "/r/B", 1)) // B deleted: the file in its place
        assertEquals(1, CursorMath.resolve(listOf("/r/A", "/r/C"), "/r/Gone", 5)) // clamped
        assertEquals(1, CursorMath.resolve(before, "/r/B/", 0)) // trailing slash on folders
        assertEquals(0, CursorMath.resolve(emptyList(), "/r/B", 3))
        assertEquals(listOf("/a", "/b", "/a#2"), CursorMath.stableKeys(listOf("/a", "/b", "/a")))
    }

    // Review item 19: after focus loss or a disconnect, held inputs wait for a return to rest
    @Test fun disarmedStickAndTriggerWaitForRest() {
        val s = StickStepper()
        assertEquals(Cmd.LETTER_DOWN, s.update(0.9f))
        s.disarm()
        assertNull(s.direction)
        assertNull(s.update(0.9f)) // still held: nothing
        assertNull(s.update(-0.9f))
        assertNull(s.update(0.1f)) // back at rest
        assertEquals(Cmd.LETTER_UP, s.update(-0.9f))

        val t = TriggerPress()
        t.disarm()
        assertEquals(false, t.update(1f))
        assertEquals(false, t.update(0.1f))
        assertEquals(true, t.update(1f))
    }
    @Test fun selectTakesTheFeedbackCaptureWhileTheBarIsUp() {
        val sent = mutableListOf<Cmd>()
        var captures = 0
        Controller.filesOwner = false
        Controller.onOtherTab = { sent += it; true }
        try {
            Controller.onCapture = { captures++ }
            assertTrue(Controller.send(Cmd.SELECT))
            assertTrue(Controller.send(Cmd.L)) // other buttons still navigate
            assertEquals(1, captures)
            assertEquals(listOf(Cmd.L), sent)
            Controller.onCapture = null
            Controller.send(Cmd.SELECT)
            assertEquals(1, captures)
            assertEquals(listOf(Cmd.L, Cmd.SELECT), sent)
        } finally {
            Controller.onCapture = null
            Controller.onOtherTab = null
        }
    }

    @Test fun longPressMarksFromTheLastMarkedFile() {
        val list = listOf("a", "b", "c", "d", "e", "f")
        fun mark(marked: Set<String>, anchor: String?, target: String, paths: List<String> = list) =
            CursorMath.markThrough(paths, marked, anchor, target).sorted().joinToString("")
        assertEquals("c", mark(emptySet(), null, "c"))
        assertEquals("c", mark(emptySet(), "a", "c")) // marks were cleared: an old anchor must not come back
        assertEquals("bcde", mark(setOf("b"), "b", "e"))
        assertEquals("bcde", mark(setOf("e"), "e", "b"))
        assertEquals("abdef", mark(setOf("a", "b", "d"), "d", "f")) // earlier marks stay, gaps stay
        assertEquals("def", mark(setOf("a", "d").minus("a"), "a", "f")) // anchor unmarked: nearest marked file
        assertEquals("ace", mark(setOf("e"), "e", "c", listOf("e", "a", "c", "b", "d", "f"))) // follows the file after a re-sort
        assertEquals("a", mark(setOf("a"), "a", "gone"))
    }
}
