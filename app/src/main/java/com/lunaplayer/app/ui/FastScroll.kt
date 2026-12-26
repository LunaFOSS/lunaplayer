package com.lunaplayer.app.ui

import android.graphics.Paint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.AlphabetIndex
import com.lunaplayer.app.data.LibraryListIdentity
import com.lunaplayer.app.data.fastScrollTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** Content clearance for ordinary page/dialog scrollbars, measured from the rail's edge. */
internal val StandardScrollContentEnd = 24.dp

/** Overlay that does not force short dialogs to fill their maximum height. */
@Composable
internal fun BoxScope.FastScrollOverlay(state: LazyListState) {
    Box(Modifier.matchParentSize()) {
        FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

@Composable
internal fun BoxScope.FastScrollOverlay(state: ScrollState) {
    Box(Modifier.matchParentSize()) {
        FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

/** Wrap a scrolling surface in a Box and align this overlay to CenterEnd. Accessibility can
 * operate the full rail; pointer input is limited to the drawn handle with a small allowance.
 * Library rails retain their original geometry even when alphabet letters are disabled. */
@Composable
fun FastScrollBar(
    state: LazyListState,
    modifier: Modifier = Modifier,
    alphabet: AlphabetIndex? = null,
    lettersEnabled: Boolean = LocalAppearance.current.scrollLetters,
    hapticsEnabled: Boolean = LocalAppearance.current.scrollHaptics,
    libraryStyle: Boolean = false,
) {
    val metrics by remember(state) { derivedStateOf {
        val layout = state.layoutInfo
        val first = layout.visibleItemsInfo.firstOrNull()
        val fractional = if (first != null && first.size > 0) state.firstVisibleItemScrollOffset.toFloat() / first.size else 0f
        ScrollMetrics(
            position = if (!state.canScrollForward) 1f else
                (state.firstVisibleItemIndex + fractional) / layout.totalItemsCount.coerceAtLeast(1),
            first = state.firstVisibleItemIndex, count = layout.totalItemsCount,
            scrollable = state.canScrollForward || state.canScrollBackward, moving = state.isScrollInProgress,
        )
    } }
    ScrollRail(metrics, modifier, alphabet, lettersEnabled, hapticsEnabled, libraryStyle) { request ->
        if (request.index != null) state.scrollToItem(request.index)
        else state.scrollToFraction(request.fraction)
    }
}

/** Fractional item offsets matter for settings where one lazy item can be taller than the
 * viewport. Measure the target after jumping, then scrub inside it instead of stranding users
 * at the top of a large card. No whole-list measurement or height cache is needed. */
private suspend fun LazyListState.scrollToFraction(raw: Float) {
    val count = layoutInfo.totalItemsCount
    if (count == 0) return
    val fraction = raw.coerceIn(0f, 1f)
    val position = fraction * count
    val item = position.toInt().coerceAtMost(count - 1)
    scrollToItem(item)
    val target = layoutInfo.visibleItemsInfo.firstOrNull { it.index == item } ?: return
    val offset = if (fraction == 1f) {
        val viewport = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
        (target.size - viewport + layoutInfo.afterContentPadding).coerceAtLeast(0)
    } else ((position - item) * target.size).roundToInt()
    if (offset > 0) scrollToItem(item, offset)
}

@Composable
fun FastScrollBar(
    state: LazyGridState,
    modifier: Modifier = Modifier,
    alphabet: AlphabetIndex? = null,
    lettersEnabled: Boolean = LocalAppearance.current.scrollLetters,
    hapticsEnabled: Boolean = LocalAppearance.current.scrollHaptics,
    libraryStyle: Boolean = false,
) {
    val metrics by remember(state) { derivedStateOf {
        val layout = state.layoutInfo
        ScrollMetrics(
            position = if (!state.canScrollForward) 1f else state.firstVisibleItemIndex.toFloat() / (layout.totalItemsCount - 1).coerceAtLeast(1),
            first = state.firstVisibleItemIndex, count = layout.totalItemsCount,
            scrollable = state.canScrollForward || state.canScrollBackward, moving = state.isScrollInProgress,
        )
    } }
    ScrollRail(metrics, modifier, alphabet, lettersEnabled, hapticsEnabled, libraryStyle) { request ->
        state.scrollToItem(request.index ?: fastScrollTarget(request.fraction, state.layoutInfo.totalItemsCount))
    }
}

@Composable
fun FastScrollBar(
    state: ScrollState,
    modifier: Modifier = Modifier,
    hapticsEnabled: Boolean = LocalAppearance.current.scrollHaptics,
) {
    val metrics by remember(state) { derivedStateOf {
        // ScrollState reports Int.MAX_VALUE until its first measurement.
        val extent = state.maxValue
        ScrollMetrics(
            position = state.value.toFloat() / extent.coerceAtLeast(1),
            first = state.value, count = extent, scrollable = extent in 1 until Int.MAX_VALUE,
            moving = state.isScrollInProgress,
        )
    } }
    ScrollRail(metrics, modifier, null, false, hapticsEnabled, libraryStyle = false) { request ->
        state.scrollTo((request.fraction * state.maxValue).roundToInt())
    }
}

/** The list identity key avoids List.equals on the main thread. Old indices are removed
 * immediately when filtering/sorting changes; no current title is looked up by scanning rows. */
@Composable
internal fun <T> rememberAlphabetIndex(
    items: List<T>, sortKey: String?, descending: Boolean, enabled: Boolean,
    label: (T) -> String,
): AlphabetIndex? = key(LibraryListIdentity(items), sortKey, descending, enabled) {
    val index by produceState<AlphabetIndex?>(null) {
        if (enabled && sortKey != null && items.isNotEmpty()) {
            value = withContext(Dispatchers.Default) { AlphabetIndex.build(items, descending, label) }
        }
    }
    index
}

private data class ScrollMetrics(
    val position: Float, val first: Int, val count: Int,
    val scrollable: Boolean, val moving: Boolean,
)
private data class ScrollRequest(val fraction: Float = 0f, val index: Int? = null)

/** Keep the full #, A–Z, * hit map when the list is short. Sample only the printed labels,
 * preferring populated sections. The active section always gets a full-size badge. */
internal class AlphabetLabels(index: AlphabetIndex, private val height: Float, density: Density) {
    private val inset = with(density) { 8.dp.toPx() }
    private val step = (height - inset * 2).coerceAtLeast(1f) / index.symbols.size
    val compact = step < 14f * density.density
    val textSize = if (compact) 13f * density.density * density.fontScale.coerceIn(1f, 1.2f)
        else minOf(11f * density.density * density.fontScale.coerceAtMost(1.25f), step * .8f)
    val radius = if (compact) minOf(11f * density.density, height / 2) else minOf(11f * density.density, step * .52f)
    private val labels = BooleanArray(index.symbols.size) { !compact }
    private val markers = BooleanArray(index.symbols.size)

    init {
        if (compact) {
            val populated = BooleanArray(labels.size) { index.target(index.symbols[it]) != null }
            // Anchors stay put during a drag, even when an intermediate letter is selected.
            for (present in listOf(true, false)) {
                for (slot in labels.indices) {
                    if (populated[slot] == present && labels.indices.none { labels[it] && distance(it, slot) < textSize * 1.6f }) {
                        labels[slot] = true
                    }
                }
            }
            var lastMarker = -1
            for (slot in labels.indices) {
                if (populated[slot] && labels.indices.none { labels[it] && distance(it, slot) < textSize * .6f } &&
                    (lastMarker < 0 || distance(slot, lastMarker) >= textSize * .4f)) {
                    markers[slot] = true
                    lastMarker = slot
                }
            }
        }
    }

    private fun distance(first: Int, second: Int) = abs(center(first) - center(second))
    fun center(slot: Int) = (inset + step * (slot + .5f)).coerceIn(radius, height - radius)
    fun showLabel(slot: Int, active: Int) = !compact || slot == active ||
        (labels[slot] && distance(slot, active) >= radius + textSize * .55f)
    fun showMarker(slot: Int, active: Int) = markers[slot] && distance(slot, active) >= radius + textSize * .2f
}

/** Geometry is independent of whichever row/card is visible: mixed-height appearance
 * sections must not resize the thumb while the user is holding it. */
private fun scrollbarBounds(width: Float, height: Float, density: Float, labels: AlphabetLabels?, libraryStyle: Boolean, fraction: Float): Rect {
    val top = 8f * density
    val trackHeight = (height - top * 2).coerceAtLeast(1f)
    if (labels != null) {
        if (labels.compact) return Rect(width - 32f * density, 0f, width - 2f * density, height)
        return Rect(width - 26f * density, top, width - 2f * density, top + trackHeight)
    }
    val thumbHeight = (56f * density).coerceAtMost(trackHeight)
    val y = top + (trackHeight - thumbHeight) * fraction.coerceIn(0f, 1f)
    return if (libraryStyle) Rect(width - 7f * density, y, width - 3f * density, y + thumbHeight)
        else Rect(width - 10f * density, y, width - 4f * density, y + thumbHeight)
}

@Composable
private fun ScrollRail(
    metrics: ScrollMetrics, modifier: Modifier, alphabet: AlphabetIndex?,
    lettersEnabled: Boolean, hapticsEnabled: Boolean, libraryStyle: Boolean, onScroll: suspend (ScrollRequest) -> Unit,
) {
    if (!metrics.scrollable) return
    val index = alphabet?.takeIf { lettersEnabled && it.itemCount == metrics.count }
    val libraryRail = libraryStyle || index != null
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentScroll by rememberUpdatedState(onScroll)
    val requests = remember { Channel<ScrollRequest>(Channel.CONFLATED) }
    LaunchedEffect(requests) { requests.receiveAsFlow().collectLatest { currentScroll(it) } }
    DisposableEffect(requests) { onDispose { requests.close() } }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var popupLetter by remember { mutableStateOf<String?>(null) }
    var railHeight by remember { mutableIntStateOf(1) }
    var railWidth by remember { mutableIntStateOf(1) }
    var lastHapticLetter by remember(index) { mutableStateOf<String?>(null) }
    val currentLetter = if (dragging) popupLetter ?: index?.labelAt(metrics.first) else index?.labelAt(metrics.first)
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val railColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val textPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    val gestureInset = with(density) { 8.dp.toPx() }
    val hitLeeway = with(density) { (if (libraryRail) 2.dp else 3.dp).toPx() }
    val fractionNow = if (dragging) dragFraction else metrics.position.coerceIn(0f, 1f)
    val labels = remember(index, railHeight, density) { index?.let { AlphabetLabels(it, railHeight.toFloat(), density) } }
    val drawnBounds = scrollbarBounds(railWidth.toFloat(), railHeight.toFloat(), density.density, labels, libraryRail, fractionNow)
    val verticalLeeway = if (labels?.compact == true) 0f else hitLeeway
    val hitBounds = Rect(drawnBounds.left - hitLeeway, drawnBounds.top - verticalLeeway,
        drawnBounds.right + hitLeeway, drawnBounds.bottom + verticalLeeway)
    val latestDrawnBounds by rememberUpdatedState(drawnBounds)
    val latestHitBounds by rememberUpdatedState(hitBounds)
    val latestPosition by rememberUpdatedState(metrics.position.coerceIn(0f, 1f))
    val select: (Float, Boolean) -> Unit = { raw, direct ->
        val fraction = raw.coerceIn(0f, 1f)
        val symbol = index?.nearestSymbol(fraction)
        if (direct) {
            dragFraction = fraction
            if (symbol != null) {
                popupLetter = symbol.toString()
                if (hapticsEnabled && popupLetter != lastHapticLetter) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                lastHapticLetter = popupLetter
            }
        }
        if (symbol != null) requests.trySend(ScrollRequest(index = index.target(symbol)))
        else requests.trySend(ScrollRequest(fraction))
    }
    val latestSelect by rememberUpdatedState(select)
    Box(modifier.width(if (libraryRail) 48.dp else StandardScrollContentEnd).onSizeChanged { railHeight = it.height; railWidth = it.width }) {
        // This full-size canvas has no pointer handler. Misses reach the underlying content.
        Canvas(Modifier.fillMaxSize()
            .semantics {
                contentDescription = if (index != null) "Alphabet scrollbar" else "Scrollbar"
                stateDescription = currentLetter ?: "${(metrics.position * 100).roundToInt()} percent"
                progressBarRangeInfo = ProgressBarRangeInfo(metrics.position.coerceIn(0f, 1f), 0f..1f)
                setProgress { latestSelect(it, false); true }
                if (index != null) customActions = index.symbols.mapNotNull { symbol ->
                    index.target(symbol)?.let { target ->
                        CustomAccessibilityAction("Jump to $symbol") {
                            requests.trySend(ScrollRequest(index = target))
                            true
                        }
                    }
                }
            }) {
            // Modifier.offset mirrors the touch target in RTL. Canvas coordinates are physical.
            val logical = scrollbarBounds(size.width, size.height, density.density, labels, libraryRail, fractionNow)
            val bounds = if (layoutDirection == LayoutDirection.Rtl) {
                Rect(size.width - logical.right, logical.top, size.width - logical.left, logical.bottom)
            } else logical
            if (index != null && labels != null) {
                val x = bounds.center.x
                val active = index.symbols.indexOfFirst { it == currentLetter?.firstOrNull() }
                drawRoundRect(railColor.copy(alpha = if (dragging) .96f else .6f),
                    bounds.topLeft, bounds.size, CornerRadius(bounds.width / 2))
                textPaint.textSize = labels.textSize
                index.symbols.forEachIndexed { slot, symbol ->
                    val selected = slot == active
                    val y = labels.center(slot)
                    if (!labels.showLabel(slot, active)) {
                        if (labels.showMarker(slot, active)) drawCircle(muted.copy(alpha = .55f), 1.2.dp.toPx(), Offset(x, y))
                        return@forEachIndexed
                    }
                    val present = index.target(symbol) != null
                    if (selected) drawCircle(primary, labels.radius, Offset(x, y))
                    textPaint.color = (if (selected) onPrimary else muted.copy(alpha = if (present) .95f else .28f)).toArgb()
                    textPaint.isFakeBoldText = selected || present
                    drawIntoCanvas { it.nativeCanvas.drawText(symbol.toString(), x,
                        y - (textPaint.ascent() + textPaint.descent()) / 2, textPaint) }
                }
            } else {
                drawRoundRect(muted.copy(alpha = if (dragging || metrics.moving) .85f else .38f),
                    bounds.topLeft, bounds.size, CornerRadius(3.dp.toPx()))
            }
        }
        // Disable Compose's automatic minimum touch expansion for this deliberately exact
        // gesture surface. TalkBack still has the larger progress/jump actions above.
        val viewConfiguration = LocalViewConfiguration.current
        val exactTouchConfiguration = remember(viewConfiguration) {
            object : ViewConfiguration by viewConfiguration { override val minimumTouchTargetSize = DpSize.Zero }
        }
        CompositionLocalProvider(LocalViewConfiguration provides exactTouchConfiguration) {
            Box(Modifier.offset { IntOffset(hitBounds.left.roundToInt(), hitBounds.top.roundToInt()) }
                .size(with(density) { hitBounds.width.toDp() }, with(density) { hitBounds.height.toDp() })
                .testTag("Scrollbar handle")
                .pointerInput(index, gestureInset, hitLeeway) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        // Guard rounding and platform hit slop as well as the layout bounds.
                        if (down.position.x !in 0f..size.width.toFloat() || down.position.y !in 0f..size.height.toFloat()) return@awaitEachGesture
                        val startBounds = latestDrawnBounds
                        var pointerY = down.position.y + latestHitBounds.top
                        val grabOffset = pointerY - startBounds.top
                        down.consume()
                        dragging = true
                        dragFraction = latestPosition
                        lastHapticLetter = null
                        fun selectAtPointer() {
                            val fraction = if (index != null) (pointerY - gestureInset) / (railHeight - 2 * gestureInset).coerceAtLeast(1f)
                            else (pointerY - grabOffset - gestureInset) /
                                (railHeight - 2 * gestureInset - startBounds.height).coerceAtLeast(1f)
                            latestSelect(fraction, true)
                        }
                        if (index != null) selectAtPointer()
                        try {
                            do {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                pointerY += change.positionChange().y
                                change.consume()
                                if (change.pressed) selectAtPointer()
                            } while (event.changes.any { it.id == down.id && it.pressed })
                        } finally {
                            dragging = false
                            lastHapticLetter = null
                        }
                    }
                })
        }
        val bubbleSize = with(density) { 56.dp.roundToPx() }
        val popupCenter = if (index != null && labels != null && popupLetter != null)
            labels.center(index.symbols.indexOf(popupLetter!!.first()).coerceAtLeast(0)) else 0f
        AnimatedVisibility(dragging && index != null && popupLetter != null,
            Modifier.align(Alignment.TopEnd).offset {
                IntOffset(-with(density) { (if (labels?.compact == true) 44.dp else 38.dp).roundToPx() },
                    (popupCenter - bubbleSize / 2).roundToInt().coerceIn(0, (railHeight - bubbleSize).coerceAtLeast(0)))
            }, enter = fadeIn(tween(80)), exit = fadeOut(tween(100))) {
            Surface(Modifier.testTag("Scrollbar letter popup"), shape = RoundedCornerShape(18.dp),
                color = primary, contentColor = onPrimary, shadowElevation = 3.dp) {
                Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.2f))) {
                        Text(popupLetter.orEmpty(), style = MaterialTheme.typography.headlineMedium)
                    }
                }
            }
        }
    }
}
