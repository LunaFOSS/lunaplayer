package com.lunaplayer.app

import androidx.activity.compose.setContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.ui.LunaTheme
import com.lunaplayer.app.ui.TrackAction
import com.lunaplayer.app.ui.TrackActionGroup
import com.lunaplayer.app.ui.TrackActionsSheet
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises the shared modal independently of the callbacks supplied by each browsing surface. */
@RunWith(AndroidJUnit4::class)
class TrackActionsRuntimeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun identityStaysVisibleActionsRemainReadableAndBoundaryDragsDoNotDismiss() {
        checkRequestedBuild()
        val visible = mutableStateOf(true)
        val textScale = mutableFloatStateOf(1f)
        val events = mutableListOf<String>()
        val track = Track("actions-test", "file:///missing-artwork-test.flac",
            "夜の音楽 — A very long title that continues well beyond the usual song title",
            artist = "An artist with a long multilingual name · オーケストラ",
            album = "An album with a long name · Live at the Concert Hall",
            fileName = "concert.flac", durationMs = 242_000)
        val groups = listOf(
            TrackActionGroup("playback", "Playback", listOf(
                TrackAction("play", "Play next", Icons.Rounded.PlayArrow) { events += "play" },
                TrackAction("unavailable", "Unavailable action", Icons.Rounded.Folder, enabled = false) { events += "disabled" },
            ), twoColumns = true),
            TrackActionGroup("browse", "Browse", (0 until 12).map { index ->
                TrackAction("browse-$index", "Browse destination $index", Icons.Rounded.Folder) { events += "browse-$index" }
            }, twoColumns = true),
            TrackActionGroup("file", "File", listOf(
                TrackAction("information", "Track information", Icons.Rounded.Info) { events += "information" },
                TrackAction("delete", "Delete from device", Icons.Rounded.Delete, destructive = true) { events += "delete" },
            )),
        )
        val repository = LibraryRepository(context)
        compose.runOnUiThread {
            compose.activity.setContent {
                LunaTheme(AppSettings()) {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, textScale.floatValue)) {
                        if (visible.value) TrackActionsSheet(track, repository, groups) {
                            events += "dismiss"
                            visible.value = false
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("Track actions header").assertIsDisplayed()
        compose.onNodeWithText(track.title).assertIsDisplayed()
        compose.onNodeWithText(track.artist).assertIsDisplayed()
        compose.onNodeWithText(track.album).assertIsDisplayed()
        compose.onNodeWithText("4:02 · FLAC").assertIsDisplayed()
        val disabled = compose.onNodeWithTag("Track action unavailable").assertIsNotEnabled()
        disabled.performTouchInput { click() }
        compose.runOnIdle { assertTrue("Disabled actions must not invoke callbacks or dismiss", events.isEmpty()) }
        val headerBounds = compose.onNodeWithTag("Track actions header").fetchSemanticsNode().boundsInRoot

        val content = compose.onNodeWithTag("Track actions content")
        content.performScrollToNode(hasTestTag("Track action delete"))
        compose.onNodeWithTag("Track action delete")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Destructive action"))
            .assertIsDisplayed()
        assertEquals(headerBounds, compose.onNodeWithTag("Track actions header").fetchSemanticsNode().boundsInRoot)
        repeat(3) { content.performTouchInput { swipeUp(durationMillis = 80) } }
        assertEquals("Boundary flings do not move the identity header", headerBounds,
            compose.onNodeWithTag("Track actions header").assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        content.performScrollToNode(hasTestTag("Track action play"))
        repeat(3) { content.performTouchInput { swipeDown(durationMillis = 80) } }
        compose.onNodeWithTag("Track actions header").assertIsDisplayed()
        compose.runOnIdle { assertTrue("Scrolling must not dismiss the sheet", events.isEmpty()) }

        // Large font mode uses one full-width action per row rather than squeezing labels.
        compose.runOnUiThread { textScale.floatValue = 1.6f }
        compose.waitForIdle()
        val play = compose.onNodeWithTag("Track action play").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val unavailable = compose.onNodeWithTag("Track action unavailable").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(play.left, unavailable.left, 1f)
        assertEquals(play.right, unavailable.right, 1f)
        assertTrue("Large-text actions use separate rows", unavailable.top >= play.bottom)
        assertTrue("Action touch target remains at least 48dp", play.height >= 48f * context.resources.displayMetrics.density)
        compose.onNodeWithTag("Track action play").performClick()
        compose.onNodeWithTag("Track actions sheet").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("dismiss", "play"), events) }

        compose.runOnUiThread { events.clear(); visible.value = true }
        compose.onNodeWithContentDescription("Close track options").performClick()
        compose.onNodeWithTag("Track actions sheet").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("dismiss"), events) }
        compose.runOnUiThread { events.clear(); visible.value = true }
        compose.onNodeWithTag("Track actions header").assertIsDisplayed()
        instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("Track actions sheet").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { assertEquals(listOf("dismiss"), events) }
        android.util.Log.i("LunaRuntimeAcceptance", "track actions: long multilingual identity, fixed header, grouped scroll, disabled and destructive semantics, 1.6x text adaptation, callback dismissal order, close and Android Back passed")
    }
}
