package com.shigarui.sorted.ui

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.shigarui.sorted.App
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlin.math.abs

/** What a controller press means in Sorted (after A/B and X/Y swaps). */
enum class Cmd(val label: String) {
    UP("Up"), DOWN("Down"), LEFT("Left"), RIGHT("Right"),
    /** Right stick: previous / next letter, like the Niagara scroller. */
    LETTER_UP("Previous letter"), LETTER_DOWN("Next letter"),
    A("A"), B("B"), X("X"), Y("Y"), L("L"), R("R"),
    /** L2 / R2: the left panel (Places) and the right panel (Sort & folder tools). */
    L2("L2"), R2("R2"), SELECT("Select"), L3("L3 - Toggle bars"),
}

/**
 * Handheld controls (Retroid, Odin, Anbernic, Bluetooth pads). MainActivity hands its window's key and motion
 * events here; dialogs and menus are separate windows, so inside them Android's own focus handles the D-pad, and
 * the system turns A into "select" and B into Back. Files listens to [commands] while [filesOwner] is true.
 */
object Controller {
    private val _commands = MutableSharedFlow<Cmd>(extraBufferCapacity = 32)
    val commands: SharedFlow<Cmd> = _commands

    /** A controller was used since the last touch: show the cursor and button hints. */
    var inUse by mutableStateOf(false)

    /** Files is the screen in front (no drawer, no manual): it gets every command. */
    @Volatile var filesOwner = false
        set(value) { if (field != value) { field = value; stopHeld() } }

    /** Elsewhere: L/R step through the main tabs, B goes back to Files. Set by MainActivity's Root. */
    @Volatile var onOtherTab: ((Cmd) -> Boolean)? = null

    /** Send feedback → Capture a screen is waiting: Select / Start takes the capture instead of opening the menu. */
    @Volatile var onCapture: (() -> Unit)? = null

    /** Only the bars in the foreground activity participate. Dialogs receive their own keys. */
    var onToggleBars: (() -> Boolean)? = null

    /** Shows hints: auto (after controller input), always, off. */
    val hintsVisible: Boolean get() = when (App.prefs.controllerHints) {
        "always" -> true
        "off" -> false
        else -> inUse
    }

    /** Button code → command. Returns null for keys that aren't controller keys (keyboard, volume…). */
    fun map(keyCode: Int, swapAB: Boolean = false, swapXY: Boolean = false): Cmd? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> Cmd.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Cmd.DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> Cmd.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Cmd.RIGHT
        KeyEvent.KEYCODE_DPAD_CENTER -> Cmd.A
        KeyEvent.KEYCODE_BUTTON_A -> if (swapAB) Cmd.B else Cmd.A
        KeyEvent.KEYCODE_BUTTON_B -> if (swapAB) Cmd.A else Cmd.B
        KeyEvent.KEYCODE_BUTTON_X -> if (swapXY) Cmd.Y else Cmd.X
        KeyEvent.KEYCODE_BUTTON_Y -> if (swapXY) Cmd.X else Cmd.Y
        KeyEvent.KEYCODE_BUTTON_THUMBL -> Cmd.L3
        KeyEvent.KEYCODE_BUTTON_L1 -> Cmd.L
        KeyEvent.KEYCODE_BUTTON_R1 -> Cmd.R
        KeyEvent.KEYCODE_BUTTON_L2 -> Cmd.L2
        KeyEvent.KEYCODE_BUTTON_R2 -> Cmd.R2
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START -> Cmd.SELECT
        else -> null
    }

    private fun fromController(e: KeyEvent): Boolean {
        val s = e.source
        return KeyEvent.isGamepadButton(e.keyCode) ||
            (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (s and InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD ||
            (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    /** Hold-to-repeat only moves; other buttons act once per press. */
    private fun repeats(c: Cmd) = c == Cmd.UP || c == Cmd.DOWN

    /** Keys whose press we used, so their release (and any system fallback) is swallowed too. */
    private val swallowed = HashSet<Int>()
    fun clearPressed() { swallowed.clear() }

    /** Returns true when the event was used (MainActivity then stops it). */
    fun onKey(e: KeyEvent): Boolean {
        if (!fromController(e)) return false
        val cmd = map(e.keyCode, App.prefs.swapAB, App.prefs.swapXY) ?: return false
        if (e.action == KeyEvent.ACTION_UP) return swallowed.remove(e.keyCode)
        if (e.action != KeyEvent.ACTION_DOWN) return false
        if (e.repeatCount > 0) {
            if (e.keyCode !in swallowed) return false
            if (repeats(cmd)) _commands.tryEmit(cmd)
            return true
        }
        swallowed.remove(e.keyCode)
        if (cmd == Cmd.L2) leftTrigger.disarm()
        if (cmd == Cmd.R2) rightTrigger.disarm()
        val used = send(cmd)
        if (used) swallowed += e.keyCode
        return used
    }

    /** Files gets everything while it's in front; otherwise the tab / drawer handler decides. */
    internal fun send(cmd: Cmd): Boolean {
        inUse = true
        if (cmd == Cmd.L3) return onToggleBars?.invoke() == true
        if (cmd == Cmd.SELECT) onCapture?.let { it(); return true }
        return if (filesOwner) { _commands.tryEmit(cmd); true } else onOtherTab?.invoke(cmd) == true
    }

    private val rightStick = StickStepper()
    private val leftTrigger = TriggerPress()
    private val rightTrigger = TriggerPress()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var repeatCmd: Cmd? = null
    private val repeater = object : Runnable {
        override fun run() {
            val c = repeatCmd ?: return
            if (!filesOwner) { stopHeld(); return }
            _commands.tryEmit(c)
            main.postDelayed(this, 110)
        }
    }

    /**
     * Forgets anything held: stops the right-stick repeat and makes the stick and both triggers wait for a return to
     * rest before they act again. Called when the window loses focus (a dialog, another app), on pause, when a
     * controller disconnects, when Files stops owning the controls and on touch, because the "released" event may
     * never arrive then.
     */
    fun stopHeld() {
        repeatCmd = null
        main.removeCallbacks(repeater)
        rightStick.disarm()
        leftTrigger.disarm()
        rightTrigger.disarm()
    }

    private fun axisValue(e: MotionEvent, vararg axes: Int): Float? {
        val dev = e.device ?: return null
        for (a in axes) {
            val range = dev.getMotionRange(a, e.source) ?: continue
            val v = e.getAxisValue(a)
            return if (kotlin.math.abs(v) <= range.flat) 0f else v
        }
        return null
    }

    /**
     * Right stick up/down jumps letter by letter (hold to keep going). Analog L2/R2 triggers open the side panels.
     * The left stick and hat become D-pad keys in Android itself.
     */
    fun onMotion(e: MotionEvent): Boolean {
        if ((e.source and InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK || e.action != MotionEvent.ACTION_MOVE) return false
        var used = false
        axisValue(e, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)?.let { if (leftTrigger.update(it)) used = send(Cmd.L2) or used }
        axisValue(e, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)?.let { if (rightTrigger.update(it)) used = send(Cmd.R2) or used }
        axisValue(e, MotionEvent.AXIS_RZ, MotionEvent.AXIS_Z)?.let { v ->
            val before = rightStick.direction
            val step = rightStick.update(v)
            if (step != null && filesOwner) {
                inUse = true
                _commands.tryEmit(step)
                repeatCmd = step
                main.removeCallbacks(repeater)
                main.postDelayed(repeater, 360)
                used = true
            } else if (rightStick.direction == null && before != null) {
                repeatCmd = null
                main.removeCallbacks(repeater)
                used = true
            }
        }
        return used
    }

    /** Touch hides the cursor and hints again. */
    fun onTouch() {
        stopHeld()
        if (inUse) inUse = false
    }
}

/** Right stick: steps once past 0.60, stops under 0.35 (a resting stick never moves anything). */
class StickStepper(private val engage: Float = 0.60f, private val release: Float = 0.35f) {
    /** The held direction, or null at rest. */
    var direction: Cmd? = null
        private set
    private var armed = true
    /** Ignore the stick until it has been back at rest (after focus loss, a disconnect…). */
    fun disarm() { direction = null; armed = false }
    fun update(v: Float): Cmd? {
        if (abs(v) < release) { direction = null; armed = true; return null }
        if (!armed || abs(v) < engage) return null
        val d = if (v < 0) Cmd.LETTER_UP else Cmd.LETTER_DOWN
        if (d == direction) return null
        direction = d
        return d
    }
}

/** An analog trigger counts as one press when pulled past 0.60, and re-arms under 0.35. */
class TriggerPress(private val engage: Float = 0.60f, private val release: Float = 0.35f) {
    private var down = false
    /** Count the next press only after the trigger has been let go. */
    fun disarm() { down = true }
    fun update(v: Float): Boolean {
        if (v < release) { down = false; return false }
        if (down || v < engage) return false
        down = true
        return true
    }
}

/** List math for the Files cursor, kept apart from Compose so it can be tested. */
object CursorMath {
    private fun same(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')

    /**
     * The cursor's row after the list changed (a re-sort, a refresh, a delete): the row of file [key] if it's still
     * there, otherwise [fallback] clamped to the list, which is the file that took the removed one's place.
     */
    fun resolve(paths: List<String>, key: String?, fallback: Int): Int {
        if (paths.isEmpty()) return 0
        if (key != null) paths.indexOfFirst { same(it, key) }.let { if (it >= 0) return it }
        return fallback.coerceIn(0, paths.size - 1)
    }

    /**
     * [marked] plus every file from [anchor] to [target]. If the anchor is gone or no longer marked, the range starts
     * at the nearest marked file. With nothing marked only [target] is.
     */
    fun markThrough(paths: List<String>, marked: Set<String>, anchor: String?, target: String): Set<String> {
        val to = paths.indexOf(target)
        if (to < 0) return marked
        val from = paths.indexOf(anchor).takeIf { it >= 0 && anchor in marked }
            ?: paths.indices.filter { paths[it] in marked }.minByOrNull { kotlin.math.abs(it - to) } ?: to
        return marked + paths.subList(minOf(from, to), maxOf(from, to) + 1)
    }

    /** List keys that stay with their file when rows move: the path, plus "#2", "#3"… if a path is listed twice. */
    fun stableKeys(paths: List<String>): List<String> {
        val seen = HashMap<String, Int>()
        return paths.map { p ->
            val n = (seen[p] ?: 0) + 1
            seen[p] = n
            if (n == 1) p else "$p#$n"
        }
    }

    /** Cursor after a move, clamped to the list (stops at both ends, no wrap). */
    fun move(cursor: Int, size: Int, cmd: Cmd): Int {
        if (size <= 0) return 0
        val next = when (cmd) {
            Cmd.UP -> cursor - 1
            Cmd.DOWN -> cursor + 1
            else -> cursor
        }
        return next.coerceIn(0, size - 1)
    }

    /**
     * Right-stick letter jump over the Niagara scroller's sections ([starts] = first row of each letter, in order).
     * Down: start of the next letter. Up: start of this letter, or of the previous one if already there.
     * Stays put at either end, and with no sections.
     */
    fun letterJump(cursor: Int, starts: List<Int>, cmd: Cmd): Int = when (cmd) {
        Cmd.LETTER_DOWN -> starts.firstOrNull { it > cursor } ?: cursor
        Cmd.LETTER_UP -> starts.lastOrNull { it < cursor } ?: cursor
        else -> cursor
    }

    /**
     * Where to scroll so [cursor] is fully on screen, or null if it already is. [first]/[last] are the fully
     * visible rows, [rows] how many fit.
     */
    fun scrollTarget(cursor: Int, first: Int, last: Int, rows: Int): Int? = when {
        first < 0 -> cursor
        cursor < first -> cursor
        cursor > last -> (cursor - rows.coerceAtLeast(1) + 1).coerceAtLeast(0)
        else -> null
    }
}
