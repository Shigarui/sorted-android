package com.shigarui.sorted.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shigarui.sorted.storage.BrowserSort
import com.shigarui.sorted.storage.FileEntry
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

enum class IndexGroup { FOLDERS, FILES, MIXED }

data class IndexSlot(
    val letter: Char,
    val targetIndex: Int,
    val group: IndexGroup = IndexGroup.MIXED,
)

/** Pure alphabet indexing & Niagara wave math helpers (JVM unit-testable). */
object AlphabetIndex {
    const val DEFAULT_MAX_SLOTS = 28

    fun initialFor(name: String): Char {
        val clean = name.trimStart('.', ' ', '_', '-')
        val ch = clean.firstOrNull()?.uppercaseChar() ?: return '#'
        return if (ch in 'A'..'Z') ch else '#'
    }

    /**
     * Builds ordered [IndexSlot] entries for the current file list.
     *
     * When [foldersFirst] is true and [entries] contains both folders and standalone files, produces
     * a two-zone index (Folders on top → Files below) so dragging the sidebar smoothly sweeps through
     * every folder AND continues directly into every standalone file beneath them.
     * If combined initials exceed [maxSlots], compacts proportionally while always keeping the first
     * and last letter of each section.
     */
    fun build(
        entries: List<FileEntry>,
        sort: BrowserSort,
        foldersFirst: Boolean = true,
        maxSlots: Int = DEFAULT_MAX_SLOTS,
    ): List<IndexSlot> {
        if (entries.isEmpty()) return emptyList()

        val hasDirs = entries.any { it.isDir }
        val hasFiles = entries.any { !it.isDir }

        if (foldersFirst && hasDirs && hasFiles) {
            val folderSlots = collectGroupSlots(entries, sort, IndexGroup.FOLDERS) { it.isDir }
            val fileSlots = collectGroupSlots(entries, sort, IndexGroup.FILES) { !it.isDir }
            val total = folderSlots.size + fileSlots.size
            if (total <= maxSlots) {
                return folderSlots + fileSlots
            }
            val minPerGroup = 4
            val rawFolderBudget = (maxSlots.toFloat() * folderSlots.size / total).roundToInt()
            val folderBudget = rawFolderBudget.coerceIn(
                minOf(folderSlots.size, minPerGroup),
                maxOf(minOf(folderSlots.size, minPerGroup), maxSlots - minOf(fileSlots.size, minPerGroup)),
            )
            val fileBudget = (maxSlots - folderBudget).coerceAtLeast(minOf(fileSlots.size, minPerGroup))
            return compactSlots(folderSlots, folderBudget) + compactSlots(fileSlots, fileBudget)
        }

        val group = when {
            !foldersFirst -> IndexGroup.MIXED
            hasDirs -> IndexGroup.FOLDERS
            else -> IndexGroup.FILES
        }
        val slots = collectGroupSlots(entries, sort, group) { true }
        return compactSlots(slots, maxSlots)
    }

    private fun collectGroupSlots(
        entries: List<FileEntry>,
        sort: BrowserSort,
        group: IndexGroup,
        predicate: (FileEntry) -> Boolean,
    ): List<IndexSlot> {
        val firstSeen = LinkedHashMap<Char, Int>()
        entries.forEachIndexed { idx, entry ->
            if (!predicate(entry)) return@forEachIndexed
            val letter = initialFor(entry.name)
            if (!firstSeen.containsKey(letter)) {
                firstSeen[letter] = idx
            }
        }
        if (firstSeen.isEmpty()) return emptyList()
        val orderedKeys = when (sort) {
            BrowserSort.NAME_ASC -> firstSeen.keys.sortedWith(compareBy { if (it == '#') ' ' else it })
            BrowserSort.NAME_DESC -> firstSeen.keys.sortedWith(compareByDescending { if (it == '#') ' ' else it })
            else -> firstSeen.keys.toList() // Keep monotonic list order for Newest / Largest / Type
        }
        return orderedKeys.map { ch -> IndexSlot(ch, firstSeen.getValue(ch), group) }
    }

    /** Evenly samples [slots] down to [budget], always preserving the first and last anchor. */
    fun compactSlots(slots: List<IndexSlot>, budget: Int): List<IndexSlot> {
        if (slots.size <= budget || budget <= 0) return slots
        if (budget == 1) return listOf(slots.first())
        val out = ArrayList<IndexSlot>(budget)
        val last = slots.lastIndex
        var prevIdx = -1
        for (i in 0 until budget) {
            val raw = (i.toDouble() * last / (budget - 1)).roundToInt().coerceIn(0, last)
            val pick = if (raw <= prevIdx) (prevIdx + 1).coerceAtMost(last) else raw
            out += slots[pick]
            prevIdx = pick
        }
        return out
    }

    /**
     * Smooth Niagara-style wave falloff (`0f..1f`) peaking at `activeIndex` and tapering smoothly
     * across neighboring letters (Gaussian curve with sigma = 1.45 slots).
     */
    fun waveWeight(slotIndex: Int, activeIndex: Float): Float {
        if (activeIndex < 0f) return 0f
        val d = abs(slotIndex - activeIndex)
        if (d > 4.2f) return 0f
        return exp(-(d * d) / (2.0 * 1.45 * 1.45)).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * Niagara Launcher-style right-edge wave alphabet scrubber.
 * Supports two-zone scrolling (Folders tinted Gold on top → subtle divider → Files below) so users
 * can scrub smoothly through both subfolders and standalone files in a single continuous gesture.
 */
@Composable
fun NiagaraAlphabetScroller(
    sections: List<IndexSlot>,
    modifier: Modifier = Modifier,
    onJumpToIndex: (Int) -> Unit,
) {
    if (sections.size < 2) return

    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val isTwoZone = remember(sections) {
        sections.any { it.group == IndexGroup.FOLDERS } && sections.any { it.group == IndexGroup.FILES }
    }
    val firstFileSlotIndex = remember(sections) {
        if (isTwoZone) sections.indexOfFirst { it.group == IndexGroup.FILES } else -1
    }

    var isDragging by remember { mutableStateOf(false) }
    var pointerY by remember { mutableFloatStateOf(0f) }
    var activeFloatIndex by remember { mutableFloatStateOf(-1f) }
    var lastSelectedSlot by remember { mutableIntStateOf(-1) }
    var railHeightPx by remember { mutableFloatStateOf(1f) }

    fun updateFromY(y: Float) {
        val clampedY = y.coerceIn(0f, railHeightPx)
        pointerY = clampedY
        val fraction = (clampedY / railHeightPx).coerceIn(0f, 0.9999f)
        val fIdx = fraction * (sections.size - 1).coerceAtLeast(1)
        activeFloatIndex = fIdx
        val slot = fIdx.roundToInt().coerceIn(0, sections.lastIndex)
        if (slot != lastSelectedSlot) {
            lastSelectedSlot = slot
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onJumpToIndex(sections[slot].targetIndex)
        }
    }

    Box(
        modifier = modifier.fillMaxHeight(),
        contentAlignment = Alignment.CenterEnd,
    ) {
        // Floating Niagara letter bubble tracking finger Y just to the left of the wave
        val activeSlot = sections.getOrNull(lastSelectedSlot)
        val bubbleHalfPx = with(density) { 28.dp.toPx() }
        val bubbleOffsetX = with(density) { (-78).dp.roundToPx() }
        val bubbleY = (pointerY - bubbleHalfPx).coerceIn(0f, (railHeightPx - bubbleHalfPx * 2f).coerceAtLeast(0f)).roundToInt()

        AnimatedVisibility(
            visible = isDragging && activeSlot != null,
            enter = fadeIn() + scaleIn(initialScale = 0.7f),
            exit = fadeOut() + scaleOut(targetScale = 0.7f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(bubbleOffsetX, bubbleY) },
        ) {
            val inFolders = isTwoZone && activeSlot?.group == IndexGroup.FOLDERS
            Box(
                Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .then(if (inFolders) Modifier.background(Pal.Sheet) else Modifier.background(Pal.accent))
                    .border(
                        width = if (inFolders) 2.dp else 1.5.dp,
                        color = if (inFolders) Pal.Gold else Color.White.copy(alpha = 0.35f),
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = activeSlot?.letter?.toString() ?: "",
                        color = if (inFolders) Pal.Gold else Color.White,
                        fontSize = if (isTwoZone) 21.sp else 24.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 22.sp,
                    )
                    if (isTwoZone) {
                        Text(
                            text = if (inFolders) "DIR" else "FILE",
                            color = if (inFolders) Pal.Gold.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.85f),
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 9.sp,
                        )
                    }
                }
            }
        }

        // Right-edge touchable letter rail with wave pop-out animation
        Column(
            modifier = Modifier
                .width(28.dp)
                .fillMaxHeight()
                .padding(top = 6.dp, bottom = 78.dp)
                .onSizeChanged { sz -> railHeightPx = sz.height.toFloat().coerceAtLeast(1f) }
                .pointerInput(sections) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                    try {
                        isDragging = true
                        lastSelectedSlot = -1
                        updateFromY(down.position.y)
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) {
                                break
                            }
                            updateFromY(change.position.y)
                            change.consume()
                        }
                    } finally {
                        isDragging = false
                        activeFloatIndex = -1f
                        lastSelectedSlot = -1
                    }
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            sections.forEachIndexed { idx, slot ->
                if (idx == firstFileSlotIndex) {
                    Box(
                        Modifier
                            .width(10.dp)
                            .height(1.5.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(Pal.Gold.copy(alpha = 0.6f))
                    )
                }
                val weight = if (isDragging) AlphabetIndex.waveWeight(idx, activeFloatIndex) else 0f
                val targetShift = (-32f * weight).dp
                val shiftX by animateDpAsState(
                    targetValue = targetShift,
                    animationSpec = spring(stiffness = 650f, dampingRatio = 0.75f),
                    label = "niagara_shift_$idx",
                )
                val scale by animateFloatAsState(
                    targetValue = 1f + 0.65f * weight,
                    animationSpec = spring(stiffness = 650f, dampingRatio = 0.75f),
                    label = "niagara_scale_$idx",
                )
                val isSelected = isDragging && idx == lastSelectedSlot
                val isFolderSlot = isTwoZone && slot.group == IndexGroup.FOLDERS
                Text(
                    text = slot.letter.toString().uppercase(Locale.US),
                    color = when {
                        isSelected && isFolderSlot -> Pal.Gold
                        isSelected -> Pal.RustLight
                        weight > 0.25f && isFolderSlot -> Pal.Gold
                        weight > 0.25f -> Pal.Text
                        isFolderSlot -> Pal.Gold.copy(alpha = 0.78f)
                        else -> Pal.Silver.copy(alpha = 0.72f)
                    },
                    fontSize = 10.sp,
                    fontWeight = if (isSelected || weight > 0.35f) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier
                        .offset(x = shiftX)
                        .scale(scale),
                )
            }
        }
    }
}
