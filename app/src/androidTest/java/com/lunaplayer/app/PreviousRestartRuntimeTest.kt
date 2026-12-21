package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.playback.PlaybackOptions
import com.lunaplayer.app.playback.PlaybackService
import com.lunaplayer.app.playback.PlaybackState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Native-clock behavior and release gesture rendering with two generated PCM WAV files. */
@RunWith(AndroidJUnit4::class)
class PreviousRestartRuntimeTest {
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

    @Test fun restartSwipesStayStillAndNativePreviousHonorsToggleThresholdAndLatchedIntent() {
        compose.waitUntil(15_000) { model.library.value.tracks.size == 2 && model.player.state.value.connected }
        compose.runOnUiThread {
            model.settings(model.library.value.settings.copy(playerGestures = true))
            model.player.setShuffle(false)
        }
        setOptions(PlaybackOptions())
        verifyAppearanceCrosslinkAndSwitch()
        compose.onNodeWithText("Second track", substring = false).performClick()
        await { it.currentTrack?.id == "test:1" && it.isPlaying && it.positionMs > 300 && it.audioPath.dspFrames > 1000 }
        val initial = model.player.state.value
        assertEquals("The source must be decoded through Android", 8_000, initial.audioPath.sourceRate)
        try {
            seek(5_500)
            assertRestartGesture()
            await { it.currentTrack?.id == "test:1" && it.positionMs in 1..2_000 && it.isPlaying }
            assertClockAdvances()

            // A higher user threshold changes the same gesture at the same position.
            setOptions(PlaybackOptions(previousRestartMs = 12_500))
            seek(5_500)
            assertTrackGesture()
            await { it.currentTrack?.id == "test:0" && it.positionMs > 150 && it.isPlaying }

            // Disabling retains the threshold and selects the preceding song even above it.
            playSecond()
            setOptions(PlaybackOptions(previousRestartsTrack = false, previousRestartMs = 12_500))
            seek(15_000)
            assertTrackGesture()
            await { it.currentTrack?.id == "test:0" && it.positionMs > 150 && it.isPlaying }
            assertEquals(12_500, model.player.state.value.options.previousRestartMs)

            // Gesture intent is decided when dragging starts, even if the native position
            // crosses the threshold before release. The prior song must still be selected.
            playSecond()
            setOptions(PlaybackOptions(previousRestartMs = 12_500))
            seek(5_500)
            assertTrackGesture { seek(15_000) }
            await { it.currentTrack?.id == "test:0" && it.positionMs > 150 && it.isPlaying }

            // Transport buttons continue evaluating the current native position themselves.
            playSecond()
            seek(15_000)
            compose.onNodeWithContentDescription("Previous track", substring = false).performClick()
            await { it.currentTrack?.id == "test:1" && it.positionMs in 1..2_000 && it.isPlaying }
            assertClockAdvances()
            val final = model.player.state.value
            assertEquals("Navigation must not hide engine recovery", initial.engineRecoveries, final.engineRecoveries)
            assertEquals("Navigation must not starve the output", initial.audioUnderruns, final.audioUnderruns)
            assertNull(final.error)
            Log.i("LunaRuntimeAcceptance", "Previous policy: default3s restart kept artwork/metadata fixed with cue; " +
                "12.5s threshold selected previous at5.5s; disabled selected previous at15s and retained threshold; " +
                "native threshold crossing during drag honored latched previous intent; transport restarted at15s; " +
                "two generated PCM WAV files decoded; underruns=${final.audioUnderruns}, recoveries=${final.engineRecoveries}")
        } finally {
            compose.mainClock.autoAdvance = true
            compose.runOnUiThread { model.player.clearQueue(); model.player.setPlaybackOptions(PlaybackOptions()) }
        }
    }

    private fun verifyAppearanceCrosslinkAndSwitch() {
        compose.onNode(hasContentDescription("Settings", substring = false) and hasClickAction()).performClick()
        compose.onNodeWithText("Appearance", substring = false).performClick()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Previous track behavior"))
        compose.onNodeWithText("Previous track behavior").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Sound tab Playback").assertIsSelected()
        compose.onNodeWithContentDescription("Previous restarts current track").performScrollTo().assertIsOn().performClick()
        await { !it.options.previousRestartsTrack }
        compose.onNodeWithContentDescription("Set Restart after value").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Previous restarts current track").performClick()
        await { it.options.previousRestartsTrack && it.options.previousRestartMs == 3_000 }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Previous track behavior").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back", substring = false).performClick()
        compose.onNode(hasContentDescription("Library", substring = false) and hasClickAction()).performClick()
    }

    private fun assertRestartGesture() {
        compose.waitForIdle()
        val artwork = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:test:1", useUnmergedTree = true)
        val title = compose.onNodeWithContentDescription("Open track: Second track", substring = false)
        val before = cover.fetchSemanticsNode().boundsInRoot
        val titleBefore = title.fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        try {
            artwork.performTouchInput { down(center); moveBy(Offset(width * .4f, 0f), delayMillis = 80) }
            compose.mainClock.advanceTimeByFrame()
            val during = cover.fetchSemanticsNode().boundsInRoot
            assertEquals("A restart must not drag the artwork horizontally", before.left, during.left, 1f)
            assertEquals("A restart must not scale the artwork", before.width, during.width, 1f)
            assertEquals("A restart must not slide the title", titleBefore.left, title.fetchSemanticsNode().boundsInRoot.left, 1f)
            compose.onNodeWithTag("player-restart-feedback", useUnmergedTree = true).assertIsDisplayed()
            artwork.performTouchInput { up() }
            repeat(5) {
                compose.mainClock.advanceTimeByFrame()
                assertEquals("Restart confirmation must leave the cover in place", before.left,
                    cover.fetchSemanticsNode().boundsInRoot.left, 1f)
            }
        } finally { compose.mainClock.autoAdvance = true }
    }

    private fun assertTrackGesture(duringDrag: (() -> Unit)? = null) {
        compose.waitForIdle()
        val artwork = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:test:1", useUnmergedTree = true)
        val before = cover.fetchSemanticsNode().boundsInRoot.left
        compose.mainClock.autoAdvance = false
        try {
            artwork.performTouchInput { down(center); moveBy(Offset(width * .4f, 0f), delayMillis = 80) }
            compose.mainClock.advanceTimeByFrame()
            assertTrue("A real previous-track gesture still slides the cover", cover.fetchSemanticsNode().boundsInRoot.left > before + 20f)
            compose.onNodeWithTag("player-restart-feedback", useUnmergedTree = true).assertDoesNotExist()
            duringDrag?.invoke()
            artwork.performTouchInput { up() }
        } finally { compose.mainClock.autoAdvance = true }
    }

    private fun playSecond() {
        compose.runOnUiThread { model.player.play(model.library.value.tracks, 1) }
        await { it.currentTrack?.id == "test:1" && it.positionMs in 150..2_000 && it.isPlaying }
        compose.waitForIdle()
    }

    private fun setOptions(options: PlaybackOptions) {
        compose.runOnUiThread { model.player.setPlaybackOptions(options) }
        await { it.options == options && PlaybackOptions.deserialize(context.getSharedPreferences("luna_playback", 0)
            .getString("playbackOptions", null)) == options }
    }

    private fun seek(position: Long) {
        compose.runOnUiThread { model.player.seekTo(position) }
        await { it.currentTrack?.id == "test:1" && it.positionMs in position..position + 1_000 && it.isPlaying }
    }

    private fun assertClockAdvances() {
        val position = model.player.state.value.positionMs
        await { it.positionMs > position + 350 && it.isPlaying }
    }

    private fun await(predicate: (PlaybackState) -> Boolean) {
        compose.waitUntil(15_000) {
            val state = model.player.state.value
            assertNull("Native playback failed: $state", state.error)
            predicate(state)
        }
    }
}
