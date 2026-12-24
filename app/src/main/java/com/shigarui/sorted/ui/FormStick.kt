package com.shigarui.sorted.ui

import android.app.Activity
import android.content.ContextWrapper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.*
import kotlin.math.abs

internal enum class FormDirection { PREVIOUS, NEXT, UP, DOWN }

internal enum class BackPress { CANCEL, HIDE_KEYBOARD, SYSTEM }

/** What B does in a dialog with a text field. Other keys and an ordinary B with no keyboard stay with Android. */
internal fun backPress(keyCode: Int, cancels: Boolean, keyboard: Boolean): BackPress = when {
    keyCode != KeyEvent.KEYCODE_BUTTON_B -> BackPress.SYSTEM
    cancels -> BackPress.CANCEL
    keyboard -> BackPress.HIDE_KEYBOARD
    else -> BackPress.SYSTEM
}

internal fun stickDirection(x: Float, y: Float, held: FormDirection?): FormDirection? {
    val threshold = if (held == null) .60f else .35f
    if (maxOf(abs(x), abs(y)) < threshold) return null
    return if (abs(x) > abs(y)) {
        if (x < 0) FormDirection.PREVIOUS else FormDirection.NEXT
    } else if (y < 0) FormDirection.UP else FormDirection.DOWN
}

private class Field {
    val focus = FocusRequester()
    val scroll = NestedScrollDispatcher()
    val connection = object : NestedScrollConnection {}
    var position = Offset.Zero
    var focused = false
    var placed = false
    var onCancel: (() -> Unit)? = null
}

private fun View.hostWindow(): Window? {
    var view: View? = this
    while (view != null) {
        if (view is DialogWindowProvider) return view.window
        view = view.parent as? View
    }
    var ctx = context
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx.window
        ctx = ctx.baseContext
    }
    return null
}

// Dialogs have their own Android window and do not pass motion events to MainActivity.
private class FormInput(val window: Window, val original: Window.Callback, val scope: CoroutineScope) :
    Window.Callback by original {
    val fields = mutableListOf<Field>()
    var settings: LazyListState? = null
    var seekFields = false
    private var direction: FormDirection? = null
    private var repeatJob: Job? = null
    private var seeking: Job? = null
    private var tookB = false

    private fun stop() {
        repeatJob?.cancel()
        direction = null
    }

    fun detachIfEmpty() {
        if (fields.isEmpty() && settings == null) {
            stop()
            seeking?.cancel()
            if (window.callback === this) window.callback = original
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) { stop(); seeking?.cancel() }
        original.onWindowFocusChanged(hasFocus)
    }

    /** Android turns B into Back only while no keyboard is open: with one open it drops the press (seen on Android 16). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // MainActivity's own window already gives B to Controller.
        if (event.keyCode != KeyEvent.KEYCODE_BUTTON_B || original is Activity) return original.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val decor = window.decorView
            val keyboard = ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            val cancel = fields.firstNotNullOfOrNull { it.onCancel }
            val action = backPress(event.keyCode, cancel != null, keyboard)
            tookB = action != BackPress.SYSTEM
            when (action) {
                BackPress.CANCEL -> cancel?.invoke()
                BackPress.HIDE_KEYBOARD -> decor.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(decor.windowToken, 0)
                BackPress.SYSTEM -> Unit
            }
        }
        val used = tookB
        if (event.action == KeyEvent.ACTION_UP) tookB = false
        return used || original.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) { stop(); seeking?.cancel() }
        return original.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.actionMasked != MotionEvent.ACTION_MOVE)
            return original.dispatchGenericMotionEvent(event)
        val standard = event.device?.getMotionRange(MotionEvent.AXIS_RZ, event.source) != null ||
            event.device?.getMotionRange(MotionEvent.AXIS_RY, event.source) == null
        val x = event.getAxisValue(if (standard) MotionEvent.AXIS_Z else MotionEvent.AXIS_RX)
        val y = event.getAxisValue(if (standard) MotionEvent.AXIS_RZ else MotionEvent.AXIS_RY)
        val next = stickDirection(x, y, direction)
        val handled = direction != null || next != null
        if (direction != next) {
            stop()
            direction = next
            if (next != null) {
                seeking?.cancel()
                if (next == FormDirection.NEXT || next == FormDirection.PREVIOUS) {
                    seeking = scope.launch { jump(next == FormDirection.NEXT) }
                } else {
                    val deviceId = event.deviceId
                    repeatJob = scope.launch {
                        val amount = window.decorView.resources.displayMetrics.density * (if (next == FormDirection.UP) -52f else 52f)
                        while (isActive && window.decorView.hasWindowFocus() && InputDevice.getDevice(deviceId) != null) {
                            val list = settings
                            if (list != null) list.scrollBy(amount)
                            else (fields.find { it.focused } ?: fields.firstOrNull { it.placed })?.scroll
                                ?.dispatchPostScroll(Offset.Zero, Offset(0f, -amount), NestedScrollSource.UserInput)
                            delay(80)
                        }
                    }
                }
            }
        }
        return handled || original.dispatchGenericMotionEvent(event)
    }

    private suspend fun jump(forward: Boolean) {
        val list = settings.takeIf { seekFields }
        val focused = fields.find { it.focused }
        repeat(100) {
            val ordered = fields.filter { it.placed }.sortedWith(compareBy({ it.position.y }, { it.position.x }))
            val items = if (forward) ordered else ordered.asReversed()
            val start = items.indexOf(focused) + 1
            for (field in items.drop(start)) {
                if (runCatching { field.focus.requestFocus(); field.focused }.getOrDefault(false)) return
            }
            if (list == null) {
                for (field in items.take(start)) {
                    if (runCatching { field.focus.requestFocus(); field.focused }.getOrDefault(false)) return
                }
                return
            }
            val distance = list.layoutInfo.viewportSize.height * (if (forward) .75f else -.75f)
            if (list.scrollBy(distance) == 0f) return
            withFrameNanos { }
        }
    }
}

// Keep one handler per window. The frame clock belongs to the view composition, not an individual field.
@Composable
private fun registerInput(field: Field? = null, settings: LazyListState? = null, seek: Boolean = false) {
    val view = LocalView.current
    val context = rememberCoroutineScope().coroutineContext
    DisposableEffect(view, field, settings) {
        val window = view.hostWindow() ?: return@DisposableEffect onDispose {}
        val input = window.callback as? FormInput ?: FormInput(window, window.callback,
            CoroutineScope(context.minusKey(Job) + SupervisorJob())).also { window.callback = it }
        if (field != null) input.fields.add(field)
        if (settings != null) { input.settings = settings; input.seekFields = seek }
        onDispose {
            if (field != null) input.fields.remove(field)
            if (settings != null && input.settings === settings) input.settings = null
            input.detachIfEmpty()
            if (window.callback !== input) input.scope.cancel()
        }
    }
}

/** [onCancel]: for a one-field prompt, where B cancels at once instead of closing the keyboard first. */
internal fun Modifier.stickField(onCancel: (() -> Unit)? = null): Modifier = composed {
    val field = remember { Field() }
    SideEffect { field.onCancel = onCancel }
    registerInput(field)
    this.focusRequester(field.focus).onFocusChanged { field.focused = it.hasFocus }
        .onGloballyPositioned { field.position = it.positionInWindow(); field.placed = true }
        .nestedScroll(field.connection, field.scroll)
}

@Composable
internal fun bindFormList(list: LazyListState) = registerInput(settings = list)

@Composable
internal fun settingsScroll(): LazyListState {
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    registerInput(settings = list, seek = true)
    return list
}
