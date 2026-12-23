package com.shigarui.sorted.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * A row of cards with one in front and its neighbours folded back like the pages of an open book.
 *
 * Touch: swipe, tap a side card to bring it forward, tap the front card to choose it. Controller: the whole
 * carousel is one focus stop, so left / right turn the cards, A chooses, and up / down move on to what's around it.
 *
 * @param card draws one card. It must fill the space it's given and be opaque, because cards overlap. `lit` is
 *   true for the front card while the controller cursor is on the carousel.
 */
@Composable
internal fun CardCarousel(
    count: Int,
    cardWidth: Dp,
    cardHeight: Dp,
    dot: Color,
    onChoose: (Int) -> Unit,
    modifier: Modifier = Modifier,
    initial: Int = 0,
    focus: FocusRequester = remember { FocusRequester() },
    card: @Composable (index: Int, lit: Boolean) -> Unit,
) {
    if (count == 0) return
    val pager = rememberPagerState(initial.coerceIn(0, count - 1)) { count }
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }

    fun turnTo(page: Int) {
        scope.launch { pager.animateScrollToPage(page.coerceIn(0, count - 1)) }
    }

    Column(
        modifier
            .focusRequester(focus)
            .onFocusChanged { focused = it.isFocused; if (!it.isFocused) pressed = false }
            .onKeyEvent { e ->
                val down = e.type == KeyEventType.KeyDown
                when (e.key) {
                    // From targetPage, so quick presses add up instead of restarting from the card still in view.
                    Key.DirectionLeft -> { if (down) turnTo(pager.targetPage - 1); true }
                    Key.DirectionRight -> { if (down) turnTo(pager.targetPage + 1); true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        // Act on release, and only if the press began here: a press may have opened this window.
                        if (down) pressed = true
                        else if (pressed) { pressed = false; onChoose(pager.targetPage) }
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(cardHeight)) {
            val width = minOf(cardWidth, maxWidth)
            HorizontalPager(
                state = pager,
                contentPadding = PaddingValues(horizontal = (maxWidth - width) / 2),
                beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .zIndex(-abs(page - pager.currentPage - pager.currentPageOffsetFraction))
                        .graphicsLayer {
                            // How many cards this one is from the front: negative on the left, positive on the right.
                            val from = page - pager.currentPage - pager.currentPageOffsetFraction
                            val fold = from.coerceIn(-1f, 1f)
                            val back = abs(fold)
                            // Hinge on the edge facing the front card, so that edge stays put as the card folds.
                            transformOrigin = TransformOrigin(0.5f - fold / 2f, 0.5f)
                            rotationY = 28f * fold
                            scaleX = 1f - 0.12f * back
                            scaleY = 1f - 0.12f * back
                            translationX = -from * size.width * 0.08f
                            alpha = 1f - 0.45f * back
                            cameraDistance = 16f
                        }
                        // Touch and screen readers use the cards; the controller stays on the carousel itself.
                        .focusProperties { canFocus = false }
                        .clickable(
                            interactionSource = null, indication = null, role = Role.Button,
                            onClick = { if (page == pager.currentPage) onChoose(page) else turnTo(page) },
                        ),
                ) { card(page, focused && page == pager.currentPage) }
            }
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(count) { i ->
                val front = i == pager.currentPage
                Box(Modifier.size(if (front) 8.dp else 6.dp).background(if (front) dot else dot.copy(alpha = 0.3f), CircleShape))
            }
        }
    }
}
