package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Persisted orientation overrides, real window rotation, and Android-decoded fixture playback. */
@RunWith(AndroidJUnit4::class)
class PlayerOrientationRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            LibraryStore(context).saveImportedTracks(AudioFixtures.tracks(context))
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun landscapeCanBeEditedPreviewedAndRotatedWithoutChangingPortraitOrInterruptingPlayback() {
        await(hasContentDescription("Options for First track"))
        compose.onNode(hasText("First track") and hasAnyDescendant(hasContentDescription("Options for First track"))).performClick()
        compose.waitUntil(15_000) { model.player.state.value.let { it.isPlaying && it.positionMs > 400 } }
        compose.runOnUiThread { model.player.cycleRepeat() }
        compose.waitUntil(5_000) { model.player.state.value.repeatMode == Player.REPEAT_MODE_ALL }
        compose.runOnUiThread { model.player.cycleRepeat() }
        compose.waitUntil(5_000) { model.player.state.value.repeatMode == Player.REPEAT_MODE_ONE }
        val baseline = model.player.state.value
        val portrait = model.library.value.settings.appearance.player
        try {
            compose.onNodeWithContentDescription("Player options").performClick()
            compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action customize"))
            compose.onNodeWithTag("Track action customize").performClick()
            await(hasText("Presets"))
            compose.onNodeWithText("Landscape", substring = false).performClick()
            compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Artist and album"))
            compose.onNodeWithContentDescription("Artist and album").performClick()
            compose.onNodeWithText("Hidden", substring = false).performScrollTo().performClick()
            compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Shuffle and repeat buttons"))
            compose.onNodeWithText("Shuffle and repeat buttons").performScrollTo().performClick()
            compose.waitUntil(10_000) { LibraryStore(context).settings.appearance.landscapePlayer?.let { it.metadata == "none" && !it.transportModes } == true }
            assertEquals(portrait, LibraryStore(context).settings.appearance.player)
            compose.onNodeWithText("Full screen preview").performClick()
            val previewArt = compose.onNode(hasTestTag("player-artwork") and hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val previewSeek = compose.onNode(hasContentDescription("Track position") and hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("Landscape preview remains wide on a portrait phone", previewSeek.left > previewArt.right)
            compose.onNodeWithText("Done", substring = false).performClick()
            compose.onNodeWithContentDescription("Back", substring = false).performClick()
            await(hasTestTag("player-layout"))
            compose.onNodeWithContentDescription("Open artist: Test artist").assertIsDisplayed()
            rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, landscape = true)
            compose.onNodeWithContentDescription("Open artist: Test artist").assertDoesNotExist()
            compose.onNodeWithContentDescription("Shuffle off").assertDoesNotExist()
            compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
            compose.onNodeWithContentDescription("Next track").assertIsDisplayed()
            assertClockAdvances()
            rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, landscape = false)
            compose.onNodeWithContentDescription("Open artist: Test artist").assertIsDisplayed()
            compose.onNodeWithContentDescription("Shuffle off").assertIsDisplayed()
            assertClockAdvances()
            compose.activityRule.scenario.recreate()
            await(hasTestTag("player-layout"))
            assertEquals(portrait, model.library.value.settings.appearance.player)
            assertEquals("none", model.library.value.settings.appearance.landscapePlayer!!.metadata)
            assertClockAdvances()
            val current = model.player.state.value
            assertEquals(baseline.audioUnderruns, current.audioUnderruns)
            assertEquals(baseline.engineRecoveries, current.engineRecoveries)
            assertNull(current.error)
            android.util.Log.i("LunaRuntimeAcceptance", "orientation: independent landscape edited, previewed, persisted and restored after rotation/recreation; real PCM native clock advanced; " +
                "underruns=${current.audioUnderruns}, recoveries=${current.engineRecoveries}, baselineUnderruns=${baseline.audioUnderruns}, baselineRecoveries=${baseline.engineRecoveries}")
        } finally {
            compose.runOnUiThread {
                compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                model.player.clearQueue()
            }
        }
    }

    private fun rotate(orientation: Int, landscape: Boolean) {
        compose.runOnUiThread { compose.activity.requestedOrientation = orientation }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("player-layout").fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.let {
                if (landscape) it.width > it.height else it.height > it.width
            } == true
        }
        compose.waitForIdle()
    }

    private fun assertClockAdvances() {
        val before = model.player.state.value
        val duration = before.durationMs.coerceAtLeast(1)
        compose.waitUntil(5_000) {
            val current = model.player.state.value
            current.isPlaying && current.currentTrack?.id == before.currentTrack?.id &&
                (current.positionMs - before.positionMs + duration) % duration in 250..(duration / 2)
        }
    }

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
}
