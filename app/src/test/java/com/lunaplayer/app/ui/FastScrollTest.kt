package com.lunaplayer.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.lunaplayer.app.data.AlphabetIndex
import com.lunaplayer.app.data.AppSettings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class FastScrollTest {
    @get:Rule val compose = createComposeRule()
    private val titles = ('A'..'Z').flatMap { letter -> List(120) { "$letter title $it" } }
    private val alphabet = AlphabetIndex.build(titles) { it }

    @Test fun scrollbarWaitsForMeasuredContent() {
        var measured by mutableStateOf(false)
        compose.setContent {
            val state = rememberScrollState()
            Box(Modifier.size(300.dp)) {
                if (measured) Spacer(Modifier.verticalScroll(state).height(900.dp))
                FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
        val rail = compose.onNodeWithContentDescription("Scrollbar")
        rail.assertDoesNotExist()
        compose.runOnIdle { measured = true }
        rail.assertIsDisplayed()
    }

    @Test fun rtlScrollbarDrawsWhereTheHandleCanBeDragged() {
        lateinit var state: ScrollState
        compose.setContent { LunaTheme(AppSettings()) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                state = rememberScrollState()
                Box(Modifier.size(300.dp).background(Color.White)) {
                    Spacer(Modifier.fillMaxWidth().verticalScroll(state).height(900.dp))
                    FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                }
            }
        } }
        val rail = compose.onNodeWithContentDescription("Scrollbar")
        val handle = compose.onNodeWithTag("Scrollbar handle").fetchSemanticsNode().boundsInRoot
        val point = handle.center - rail.fetchSemanticsNode().boundsInRoot.topLeft
        val pixels = rail.captureToImage().toPixelMap()
        assertTrue(point.x < pixels.width / 2f)
        assertNotEquals(pixels[0, point.y.toInt()], pixels[point.x.toInt(), point.y.toInt()])
        rail.performTouchInput { down(point); moveTo(Offset(point.x, height - 1f)); up() }
        compose.waitUntil { state.value == state.maxValue }
    }

    @Test fun letterTapReachesExactSectionAndAccessibilityCanJumpToLastLetter() {
        lateinit var state: LazyListState
        compose.setContent { LunaTheme(AppSettings()) {
            state = rememberLazyListState()
            Box(Modifier.width(360.dp).height(600.dp)) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                    items(titles.size) { Text(titles[it], Modifier.height(48.dp)) }
                }
                FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet)
            }
        } }
        val rail = compose.onNodeWithContentDescription("Alphabet scrollbar")
        rail.performTouchInput { click(Offset(width / 2f, 8f + (height - 16f) * 3.5f / 28f)) }
        compose.waitUntil { state.firstVisibleItemIndex == 240 }
        val actions = rail.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle {
            assertTrue(actions.first { it.label == "Jump to Z" }.action())
        }
        compose.waitUntil { state.firstVisibleItemIndex == 3000 }
        compose.onNodeWithText("Z title 0").assertIsDisplayed()
    }

    @Test fun disabledLettersRetainProportionalScrubbingToBothEnds() {
        lateinit var state: LazyListState
        compose.setContent { LunaTheme(AppSettings()) {
            state = rememberLazyListState()
            Box(Modifier.width(360.dp).height(600.dp)) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                    items(titles.size) { Text(titles[it], Modifier.height(48.dp)) }
                }
                FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet,
                    lettersEnabled = false, libraryStyle = true)
            }
        } }
        compose.onNodeWithContentDescription("Alphabet scrollbar").assertDoesNotExist()
        val rail = compose.onNodeWithContentDescription("Scrollbar")
        val handle = compose.onNodeWithTag("Scrollbar handle").fetchSemanticsNode().boundsInRoot
        assertEquals("Library keeps its original touch width without letters", 8f, handle.width, .1f)
        assertEquals(60f, handle.height, .1f)
        // This falls within the wider ordinary-page target, but outside the library handle.
        rail.performTouchInput { down(Offset(width - 12f, 30f)); moveTo(Offset(width - 12f, 160f), delayMillis = 150); up() }
        compose.runOnIdle { assertEquals(0, state.firstVisibleItemIndex); assertEquals(0, state.firstVisibleItemScrollOffset) }
        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
        compose.waitUntil { !state.canScrollForward }
        assertTrue(state.firstVisibleItemIndex > 3000)
        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        compose.waitUntil { state.firstVisibleItemIndex == 0 }
    }

    @Test fun hapticsArePerCrossedLetterAndCanBeDisabled() {
        val events = mutableListOf<HapticFeedbackType>()
        val feedback = object : HapticFeedback { override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { events += hapticFeedbackType } }
        lateinit var state: LazyListState
        var enabled by mutableStateOf(true)
        compose.setContent { LunaTheme(AppSettings()) {
            CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                state = rememberLazyListState()
                Box(Modifier.width(360.dp).height(600.dp)) {
                    LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                        items(titles.size) { Text(titles[it], Modifier.height(48.dp)) }
                    }
                    FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet, hapticsEnabled = enabled)
                }
            }
        } }
        val rail = compose.onNodeWithContentDescription("Alphabet scrollbar")
        rail.performTouchInput { down(Offset(width / 2f, 8f + (height - 16f) * 1.5f / 28f)) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, events.size) }
        rail.performTouchInput { moveTo(Offset(width / 2f, 8f + (height - 16f) * 1.7f / 28f)) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, events.size) }
        rail.performTouchInput { moveTo(Offset(width / 2f, 8f + (height - 16f) * 2.5f / 28f)) }
        compose.waitUntil { state.firstVisibleItemIndex == 120 }
        compose.runOnIdle { assertEquals(2, events.size); enabled = false }
        rail.performTouchInput { moveTo(Offset(width / 2f, 8f + (height - 16f) * 3.5f / 28f)) }
        compose.waitUntil { state.firstVisibleItemIndex == 240 }
        compose.runOnIdle { assertEquals(2, events.size) }
        rail.performTouchInput { up() }
    }

    @Test fun gridAlphabetJumpsUseItemIndicesAcrossColumns() {
        lateinit var state: LazyGridState
        compose.setContent { LunaTheme(AppSettings()) {
            state = rememberLazyGridState()
            Box(Modifier.width(360.dp).height(600.dp)) {
                LazyVerticalGrid(GridCells.Fixed(3), state = state, modifier = Modifier.fillMaxSize()) {
                    items(titles.size) { Text(titles[it], Modifier.height(96.dp)) }
                }
                FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet)
            }
        } }
        val actions = compose.onNodeWithContentDescription("Alphabet scrollbar").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle {
            assertTrue(actions.first { it.label == "Jump to Q" }.action())
        }
        compose.waitUntil { state.firstVisibleItemIndex == 1920 }
        compose.onNodeWithText("Q title 0").assertIsDisplayed()
    }

    @Test fun proportionalScrubbingReachesInsideCardsTallerThanViewport() {
        lateinit var state: LazyListState
        compose.setContent { LunaTheme(AppSettings()) {
            state = rememberLazyListState()
            Box(Modifier.width(360.dp).height(600.dp)) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                    items(2) { Text("Large card $it", Modifier.height(1200.dp)) }
                }
                FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        } }
        val rail = compose.onNodeWithContentDescription("Scrollbar")
        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
        compose.waitUntil { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 600 }
        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
        compose.waitUntil { !state.canScrollForward }
        compose.runOnIdle {
            assertEquals(1, state.firstVisibleItemIndex)
            assertEquals(600, state.firstVisibleItemScrollOffset)
        }
    }

    @Test fun shortRailsKeepLabelsReadableAndLeaveRoomForAnySelectedLetter() {
        for (height in listOf(100f, 118f, 126f, 164f, 230f, 310f, 400f)) {
            for (font in listOf(1f, 1.8f)) {
                val labels = AlphabetLabels(alphabet, height, Density(1f, font))
                assertTrue(labels.textSize >= 12f)
                assertTrue(labels.radius * 2 >= labels.textSize)
                for (active in alphabet.symbols.indices) {
                    val visible = alphabet.symbols.indices.filter { labels.showLabel(it, active) }
                    assertTrue(active in visible)
                    assertTrue(visible.size in 2 until alphabet.symbols.size)
                    assertTrue(labels.center(active) in labels.radius..height - labels.radius)
                    for ((first, second) in visible.zipWithNext()) {
                        fun extent(slot: Int) = if (slot == active) labels.radius else labels.textSize / 2
                        assertTrue(labels.center(second) - labels.center(first) >= extent(first) + extent(second))
                    }
                }
            }
        }
    }

    @Test fun shortDescendingRailScrubsThroughEveryBucketIncludingMarkers() {
        val symbols = AlphabetIndex.SYMBOLS.reversed()
        val tracks = symbols.flatMap { symbol -> List(16) { if (symbol == '*') "東京 $it" else "$symbol track $it" } }
        val descending = AlphabetIndex.build(tracks, descending = true) { it }
        val events = mutableListOf<HapticFeedbackType>()
        val feedback = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { events += hapticFeedbackType }
        }
        lateinit var state: LazyListState
        compose.setContent { LunaTheme(AppSettings()) {
            CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                state = rememberLazyListState()
                Box(Modifier.fillMaxWidth().height(184.dp)) {
                    LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                        items(tracks.size) { Text(tracks[it], Modifier.height(48.dp)) }
                    }
                    FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), descending)
                }
            }
        } }
        val rail = compose.onNodeWithContentDescription("Alphabet scrollbar")
        val actions = rail.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(symbols.map { "Jump to $it" }, actions.map { it.label })
        rail.performTouchInput {
            down(Offset(width * .7f, 1f))
            for (slot in 1..symbols.lastIndex) {
                moveTo(Offset(width * .7f, 8f + (height - 16f) * (slot + .5f) / symbols.size), delayMillis = 24)
            }
        }
        compose.waitUntil { state.firstVisibleItemIndex == tracks.size - 16 }
        compose.onNodeWithText("#", substring = false).assertIsDisplayed()
        compose.runOnIdle { assertEquals(symbols.size, events.size) }
        rail.performTouchInput { up() }
    }

    @Test fun compactLargeFontRailRetainsEveryLetterActionAndAnUnclippedPopup() {
        lateinit var state: LazyListState
        compose.setContent { LunaTheme(AppSettings()) {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                state = rememberLazyListState()
                Box(Modifier.width(320.dp).height(300.dp)) {
                    LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(end = 48.dp)) {
                        items(titles.size) { Text(titles[it], Modifier.height(64.dp), maxLines = 1) }
                    }
                    FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet)
                }
            }
        } }
        val rail = compose.onNodeWithContentDescription("Alphabet scrollbar")
        val actions = rail.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(26, actions.size)
        rail.performTouchInput { down(Offset(width / 2f, 8f + (height - 16f) * 23.5f / 28f)) }
        compose.waitUntil { state.firstVisibleItemIndex == 2640 }
        compose.onNodeWithText("W", substring = false).assertIsDisplayed()
        val popup = compose.onNodeWithText("W", substring = false).fetchSemanticsNode().boundsInRoot
        assertTrue(popup.width <= 56f)
        assertTrue(popup.height <= 56f)
        rail.performTouchInput { up() }
    }

    @Test fun onlyVisibleAlphabetRailPlusTwoDpAcceptsTouchesAndReleaseHidesPopupPromptly() {
        lateinit var state: LazyListState
        compose.setContent { LunaTheme(AppSettings()) {
            state = rememberLazyListState()
            Box(Modifier.width(360.dp).height(600.dp)) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                    items(titles.size) { Text(titles[it], Modifier.height(48.dp)) }
                }
                FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet)
            }
        } }
        val rail = compose.onNodeWithContentDescription("Alphabet scrollbar")
        // Drawn rail starts22dp into the48dp accessibility node;19dp is beyond2dp leeway.
        rail.performTouchInput { click(Offset(19f, 8f + (height - 16f) * 3.5f / 28f)) }
        compose.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
        compose.onNodeWithTag("Scrollbar letter popup").assertDoesNotExist()
        rail.performTouchInput { down(Offset(21f, 8f + (height - 16f) * 3.5f / 28f)) }
        compose.waitUntil { state.firstVisibleItemIndex == 240 }
        compose.onNodeWithTag("Scrollbar letter popup").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        rail.performTouchInput { up() }
        // Let Android apply the release and each rendered frame; a single virtual-time jump
        // can postpone AnimatedVisibility's disposal until the next native layout traversal.
        repeat(10) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.onNodeWithTag("Scrollbar letter popup").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
    }

    @Test fun naturalContentScrollingBesideRailHasNoPopupOrLetterHaptics() {
        val events = mutableListOf<HapticFeedbackType>()
        val feedback = object : HapticFeedback { override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { events += hapticFeedbackType } }
        lateinit var state: LazyListState
        compose.setContent { LunaTheme(AppSettings()) {
            CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                state = rememberLazyListState()
                Box(Modifier.width(360.dp).height(600.dp)) {
                    LazyColumn(state = state, modifier = Modifier.fillMaxSize().testTag("Content")) {
                        items(titles.size) { Text(titles[it], Modifier.height(48.dp)) }
                    }
                    FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet)
                }
            }
        } }
        val rail = compose.onNodeWithContentDescription("Alphabet scrollbar")
        // A drag outside the visible rail belongs to the list.
        rail.performTouchInput { down(Offset(10f, 500f)); moveTo(Offset(10f, 100f), delayMillis = 200) }
        compose.waitUntil { state.firstVisibleItemIndex > 0 }
        compose.onNodeWithTag("Scrollbar letter popup").assertDoesNotExist()
        compose.runOnIdle { assertTrue(events.isEmpty()); assertTrue(state.firstVisibleItemIndex < 20) }
        rail.performTouchInput { up() }
        // Accessible/programmatic navigation can cross many sections without showing a drag popup.
        rail.performSemanticsAction(SemanticsActions.SetProgress) { it(.8f) }
        compose.waitUntil { state.firstVisibleItemIndex > 2000 }
        compose.onNodeWithTag("Scrollbar letter popup").assertDoesNotExist()
        compose.runOnIdle { assertTrue(events.isEmpty()) }
    }

    @Test fun fixedThumbRequiresAnActualHitAndKeepsItsGrabOffsetAcrossUnequalRows() {
        lateinit var state: LazyListState
        val heights = listOf(100, 1400, 80, 1900, 120, 900)
        compose.setContent { LunaTheme(AppSettings()) {
            state = rememberLazyListState()
            Box(Modifier.width(360.dp).height(600.dp)) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                    items(heights.size) { Text("Card $it", Modifier.height(heights[it].dp)) }
                }
                FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        } }
        val rail = compose.onNodeWithContentDescription("Scrollbar")
        val handle = compose.onNodeWithTag("Scrollbar handle")
        val expectedHeight = handle.fetchSemanticsNode().boundsInRoot.height
        assertEquals(62f, expectedHeight, .1f)
        assertEquals(12f, handle.fetchSemanticsNode().boundsInRoot.width, .1f)
        // Empty track and positions beyond the 3dp allowance still belong to the content.
        // Drag down while the list is at the top: neither gesture should scrub the rail.
        rail.performTouchInput { down(Offset(width - 7f, 300f)); moveTo(Offset(width - 7f, 450f), delayMillis = 150); up() }
        rail.performTouchInput { down(Offset(width - 14f, 30f)); moveTo(Offset(width - 14f, 160f), delayMillis = 150); up() }
        compose.runOnIdle { assertEquals(0, state.firstVisibleItemIndex); assertEquals(0, state.firstVisibleItemScrollOffset) }
        // The new inner allowance is easier to catch, while keeping the initial grab offset.
        rail.performTouchInput { down(Offset(width - 12f, 30f)) }
        compose.runOnIdle { assertEquals(0, state.firstVisibleItemScrollOffset) }
        rail.performTouchInput { moveTo(Offset(width - 12f, 160f), delayMillis = 150) }
        compose.waitUntil { state.firstVisibleItemIndex > 0 }
        assertEquals(expectedHeight, handle.fetchSemanticsNode().boundsInRoot.height, .1f)
        rail.performTouchInput { moveTo(Offset(width - 12f, 558f), delayMillis = 150) }
        compose.waitUntil { !state.canScrollForward }
        assertEquals(expectedHeight, handle.fetchSemanticsNode().boundsInRoot.height, .1f)
        rail.performTouchInput { up() }
        compose.onNodeWithTag("Scrollbar letter popup").assertDoesNotExist()
        compose.onNode(hasText("%", substring = true)).assertDoesNotExist()
        listOf(.2f, .4f, .6f, .8f).forEach { fraction ->
            rail.performSemanticsAction(SemanticsActions.SetProgress) { it(fraction) }
            compose.waitForIdle()
            assertEquals(expectedHeight, handle.fetchSemanticsNode().boundsInRoot.height, .1f)
        }
    }
}
