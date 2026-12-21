package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.NavigationAppearance
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackState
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
class PlaybackFeedbackTest {
    @get:Rule val compose = createComposeRule()
    private val track = Track("feedback", "file:///feedback.wav", "Selected song", artist = "Artist", durationMs = 120_000)

    @Test fun requestedPlaybackControlsTheActionThroughBufferingAndFailure() {
        val buffering = PlaybackState(currentTrack = track, isLoading = true, playWhenReady = true)
        assertEquals("Pause", playbackFeedback(buffering).actionLabel)
        assertEquals("Play", playbackFeedback(buffering.copy(playWhenReady = false)).actionLabel)
        assertEquals("Pause", playbackFeedback(buffering.copy(isLoading = false)).actionLabel)
        val failed = buffering.copy(isLoading = false, error = "Source unavailable", retryablePlaybackError = true)
        assertEquals("Retry playback", playbackFeedback(failed).actionLabel)
        assertFalse(playbackFeedback(failed).pause)
        assertEquals("Pause", playbackFeedback(failed.copy(isPlaying = true)).actionLabel)
        assertFalse("An audible track must retain Pause even if a previous source error remains", playbackFeedback(failed.copy(isPlaying = true)).retry)
    }

    @Test fun pausedSettingFailureKeepsPlayAndCannotMasqueradeAsAnUnavailableSource() {
        val rejectedSetting = PlaybackState(currentTrack = track, connected = true,
            error = "This playback setting is unavailable.")
        val feedback = playbackFeedback(rejectedSetting)
        assertEquals("Play", feedback.actionLabel)
        assertEquals("Playback issue · Details", feedback.statusLabel)
        assertFalse(feedback.retry)
        assertEquals("Pause", playbackFeedback(rejectedSetting.copy(isPlaying = true, playWhenReady = true)).actionLabel)

        val failedSource = rejectedSetting.copy(error = "Source unavailable", retryablePlaybackError = true)
        assertEquals("Retry playback", playbackFeedback(failedSource).actionLabel)
        assertEquals("Can't play · Details", playbackFeedback(failedSource).statusLabel)
        val disconnected = rejectedSetting.copy(connected = false, error = "Playback service disconnected.", retryablePlaybackError = true)
        assertEquals("Retry playback", playbackFeedback(disconnected).actionLabel)
    }

    @Test fun miniPlayerExposesBufferingWithoutFlickerAndRecoversItsMetadata() {
        var state by mutableStateOf(PlaybackState(currentTrack = track, isLoading = true, playWhenReady = true))
        var actions = 0
        compose.mainClock.autoAdvance = false
        compose.setContent { LunaTheme(AppSettings()) { Surface {
            MiniPlayerLayout(track, state.isPlaying, 0, track.durationMs, NavigationAppearance(),
                artwork = { Box(it) }, onAction = { actions++ }, playbackState = state)
        } } }
        compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
        compose.onNodeWithTag("Playback loading", useUnmergedTree = true).assertDoesNotExist()
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithTag("Playback loading", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Loading…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.runOnIdle { assertEquals(1, actions); state = state.copy(isLoading = false, playWhenReady = false) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("Playback loading", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        compose.onNodeWithText("Artist").assertIsDisplayed()
    }

    @Test fun mainPlayerErrorFitsTheExistingViewportAndKeepsRetryDistinctFromDetails() {
        var retried = 0
        var details = 0
        val state = PlaybackState(currentTrack = track, queue = listOf(track), error = "File unavailable",
            retryablePlaybackError = true, durationMs = track.durationMs)
        compose.setContent { LunaTheme(AppSettings()) { Surface(Modifier.requiredSize(320.dp, 440.dp)) {
            PlayerLayout(track, state, artwork = { _, modifier -> Box(modifier) }, menu = {},
                onPlayPause = { retried++ }, onPrevious = {}, onNext = {}, onSeek = {}, onShuffle = {}, onQueue = {},
                onPlaybackError = { details++ })
        } } }
        compose.onNodeWithContentDescription("Retry playback").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Playback error details").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retried); assertEquals(1, details) }
        compose.onNodeWithTag("player-artwork").assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))
            .assertCountEquals(0)
    }
}
