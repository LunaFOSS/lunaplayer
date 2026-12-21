package com.lunaplayer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.NavigationAppearance
import com.lunaplayer.app.data.Track
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Exercise the same mini-player used in the app dock and the appearance preview. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MiniPlayerLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val track = Track("mini-layout", "content://test/mini", "A very long song title — 月の光",
        artist = "A very long artist name", album = "An album with a long name", durationMs = 120_000)

    @Test fun largeTextAt320dpKeepsAllPlacementsOrderedVisibleAndTappable() {
        var preferences by mutableStateOf(NavigationAppearance(miniPlayerControls = listOf("next", "play", "previous"),
            miniPlayerMetadata = "combined"))
        render({ preferences }, fontScale = 2f)
        for (size in listOf("compact", "comfortable")) for (placement in listOf("start", "end", "below")) {
            compose.runOnIdle { preferences = preferences.copy(miniPlayerLayout = size, miniPlayerControlsPlacement = placement) }
            val mini = compose.onNodeWithContentDescription("Open player").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val title = compose.onNodeWithText(track.title, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val artwork = compose.onNodeWithTag("mini-artwork", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val controls = listOf("Next track", "Play", "Previous track").map { label ->
                compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.also { bounds ->
                    assertTrue("$label keeps a 48dp target at $size/$placement: $bounds", bounds.width >= 48f && bounds.height >= 48f)
                    assertInside("$label at $size/$placement", mini, bounds)
                }
            }
            controls.zipWithNext().forEach { (first, second) ->
                assertTrue("The saved order is rendered without overlapping touch targets", first.right <= second.left)
            }
            assertInside("Title", mini, title)
            assertTrue("Title retains useful width with three controls and large text", title.width >= 24f)
            when (placement) {
                "start" -> assertTrue("Buttons precede artwork", controls.last().right <= artwork.left)
                "end" -> assertTrue("Buttons follow text", title.right <= controls.first().left)
                "below" -> assertTrue("Buttons use a separate row", maxOf(title.bottom, artwork.bottom) <= controls.first().top)
            }
        }
    }

    @Test fun buttonTapsDispatchExactlyOnceWithoutOpeningThePlayer() {
        var preferences by mutableStateOf(NavigationAppearance(miniPlayerControls = listOf("favorite", "play", "next")))
        val actions = mutableListOf<String>()
        val navigation = mutableListOf<String>()
        var opened = 0
        render({ preferences }, playing = true, favorite = true, onAction = { actions += it },
            onOpen = { opened++ }, onNavigate = { navigation += it })
        for (placement in listOf("start", "end", "below")) {
            compose.runOnIdle { preferences = preferences.copy(miniPlayerControlsPlacement = placement); actions.clear() }
            listOf("Remove favorite", "Pause", "Next track").forEach { label ->
                compose.onNodeWithContentDescription(label).performTouchInput { click(center) }
            }
            compose.runOnIdle {
                assertEquals(listOf("favorite", "play", "next"), actions)
                assertEquals("Nested transport taps must not trigger Open player", 0, opened)
            }
        }
        compose.onNodeWithText(track.title, useUnmergedTree = true).performTouchInput { click(center) }
        compose.onNodeWithContentDescription("Library").performTouchInput { click(center) }
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(listOf("Library"), navigation)
            assertEquals("Navigation does not trigger another mini-player action", listOf("favorite", "play", "next"), actions)
        }
    }

    @Test fun metadataAndArtworkChoicesChangeVisibleContentWithoutReplacingTitle() {
        var preferences by mutableStateOf(NavigationAppearance(miniPlayerArtwork = true, miniPlayerMetadata = "artist"))
        render({ preferences })
        for ((mode, expected) in listOf("artist" to track.artist, "album" to track.album,
            "combined" to "${track.artist} · ${track.album}", "none" to null)) {
            compose.runOnIdle { preferences = preferences.copy(miniPlayerMetadata = mode, miniPlayerArtwork = mode != "none") }
            compose.onNodeWithText(track.title, useUnmergedTree = true).assertIsDisplayed()
            for (text in listOf(track.artist, track.album, "${track.artist} · ${track.album}")) {
                if (text == expected) compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
                else compose.onNodeWithText(text, useUnmergedTree = true).assertDoesNotExist()
            }
            if (mode == "none") compose.onNodeWithTag("mini-artwork", useUnmergedTree = true).assertDoesNotExist()
            else compose.onNodeWithTag("mini-artwork", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test fun progressMovesToChosenEdgeAndCanBeHidden() {
        var preferences by mutableStateOf(NavigationAppearance(miniPlayerControlsPlacement = "below", miniPlayerProgressPlacement = "top"))
        render({ preferences })
        val progressMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        var topProgressCenter = 0f
        for (placement in listOf("top", "bottom")) {
            compose.runOnIdle { preferences = preferences.copy(miniPlayerProgressPlacement = placement) }
            val progress = compose.onNode(progressMatcher, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
            assertEquals(.25f, progress.config[SemanticsProperties.ProgressBarRangeInfo].current, .001f)
            val artwork = compose.onNodeWithTag("mini-artwork", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val title = compose.onNodeWithText(track.title, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val play = compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot
            // Material expands progress semantics beyond its drawing and Android clips
            // that expansion at the window edge. Compare its placement to real content
            // instead of assuming that the expanded semantics equal the painted edge.
            val center = progress.boundsInRoot.center.y
            if (placement == "top") {
                assertTrue("Top progress precedes artwork and track information", center < minOf(artwork.center.y, title.center.y))
                assertTrue("Top progress precedes transport", center < play.top)
                topProgressCenter = center
            } else {
                assertTrue("Bottom progress follows artwork and track information", center > maxOf(artwork.bottom, title.bottom))
                assertTrue("Bottom progress follows the separate transport row", center > play.bottom)
                assertTrue("Switching edges moves the actual indicator across the controls", center - topProgressCenter > play.height)
            }
        }
        compose.runOnIdle { preferences = preferences.copy(miniPlayerProgress = false) }
        compose.onNode(progressMatcher, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
    }

    @Test fun fourControlsMoveBelowTextOnNarrowScreensAndKeepAllActions() {
        val preferences = NavigationAppearance(miniPlayerLayout = "comfortable", miniPlayerControlsPlacement = "start",
            miniPlayerControls = listOf("previous", "play", "next", "favorite"))
        val actions = mutableListOf<String>()
        render({ preferences }, fontScale = 2f, onAction = { actions += it })
        val title = compose.onNodeWithText(track.title, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val buttons = listOf("Previous track", "Play", "Next track", "Favorite")
        val bounds = buttons.map { compose.onNodeWithContentDescription(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        assertTrue("All four controls yield to a readable title", title.width >= 150f)
        bounds.forEach { assertTrue(it.top >= title.bottom && it.width >= 48f && it.height >= 48f) }
        bounds.zipWithNext().forEach { (a,b) -> assertTrue(a.right <= b.left) }
        buttons.forEach { compose.onNodeWithContentDescription(it).performTouchInput { click(center) } }
        compose.runOnIdle { assertEquals(listOf("previous", "play", "next", "favorite"), actions) }
    }

    private fun render(preferences: () -> NavigationAppearance, fontScale: Float = 1f,
        playing: Boolean = false, favorite: Boolean = false, onAction: (String) -> Unit = {},
        onOpen: () -> Unit = {}, onNavigate: (String) -> Unit = {}) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                LunaTheme(AppSettings()) {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                            Box(Modifier.width(320.dp).testTag("mini-dock")) {
                                val current = preferences()
                                AppDock("Library", current, onNavigate, preview = true, miniPlayer = {
                                    MiniPlayerLayout(track, playing, 30_000, track.durationMs, current,
                                        artwork = { modifier -> Box(modifier.testTag("mini-artwork")
                                            .background(MaterialTheme.colorScheme.primaryContainer)) },
                                        onAction = onAction, onOpen = onOpen, favorite = favorite)
                                })
                            }
                        }
                    }
                }
            }
        }
    }

    private fun assertInside(label: String, parent: Rect, child: Rect) {
        assertTrue("$label fits horizontally: $child in $parent", child.left >= parent.left && child.right <= parent.right)
        assertTrue("$label fits vertically: $child in $parent", child.top >= parent.top && child.bottom <= parent.bottom)
    }
}
