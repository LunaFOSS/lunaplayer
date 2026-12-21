package com.lunaplayer.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.AdvancedAudioSettings
import com.lunaplayer.app.playback.DspChannel
import com.lunaplayer.app.playback.PlaybackOptions
import com.lunaplayer.app.playback.PlaybackState
import com.lunaplayer.app.playback.PlayerConnection
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.UUID

/** Exercises real Compose controls, document-independent presets, session acknowledgement and
 * the native audio path. Uses only the test APK's generated PCM provider; no library import. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SoundScreenRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(DefaultAppearanceRule()).around(compose)
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test fun soundTabsExactEqualizerAndPresetRoundTripReachTheService() {
        lateinit var model: LunaViewModel
        lateinit var observer: PlayerConnection
        compose.runOnUiThread {
            model = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
            // This controller makes no optimistic edits; its state proves service acknowledgement.
            observer = PlayerConnection(context)
        }
        compose.waitUntil(15_000) { model.player.state.value.connected && observer.state.value.connected }
        val original = model.player.state.value
        val presetName = "UI acceptance ${UUID.randomUUID().toString().take(8)}"
        try {
            val fixture = Track("sound-ui:fixture", "content://com.lunaplayer.app.test.playback/track1.wav",
                "Sound UI fixture", artist = "Instrumentation", durationMs = 24_000,
                mimeType = "audio/wav", fileName = "track1.wav")
            compose.runOnUiThread {
                model.player.setAdvancedAudio(AdvancedAudioSettings())
                model.player.setPlaybackOptions(PlaybackOptions())
                model.player.setSpeed(1f); model.player.setPitch(1f); model.player.setSkipSilence(false)
                model.player.setShuffle(false)
                model.player.play(listOf(fixture), 0)
            }
            compose.waitUntil(15_000) {
                observer.state.value.let { it.currentTrack?.id == fixture.id && it.isPlaying &&
                    it.positionMs >= 300 && it.audioPath.audioSessionId > 0 }
            }
            compose.onNode(hasContentDescription("Sound", substring = false) and hasClickAction()).performClick()
            compose.onNodeWithContentDescription("Enable Graphic equalizer").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Set 31.5 Hz gain").performScrollTo().performClick()
            compose.onNodeWithContentDescription("31.5 Hz gain exact value").performTextReplacement("3.75")
            compose.onNodeWithText("Set").performClick()
            compose.waitUntil(15_000) {
                observer.state.value.audio.let { it.graphicEnabled && it.graphicGainsDb.first() == 3.75f }
            }
            assertNull(observer.state.value.error)

            compose.onNodeWithText("Presets").performClick()
            compose.onNodeWithText("Save current settings").performClick()
            compose.onNode(hasSetTextAction()).performTextInput(presetName)
            compose.onNodeWithText("Save").performClick()
            compose.waitUntil(15_000) { presetName in observer.state.value.presets }
            compose.onNodeWithText("Close").performClick()
            compose.onNodeWithContentDescription("Reset Graphic equalizer").performScrollTo().performClick()
            compose.waitUntil(15_000) { observer.state.value.audio.graphicGainsDb.all { it == 0f } }
            compose.onNodeWithText("Presets").performClick()
            compose.onNodeWithText(presetName).performScrollTo().performClick()
            compose.waitUntil(15_000) { observer.state.value.audio.graphicGainsDb.first() == 3.75f }

            // These dialogs are exercised on Android: native Robolectric does not idle their
            // modal text fields. The separate controller below proves every committed edit.
            compose.onNodeWithText("Add filter").performScrollTo().performClick()
            compose.waitUntil(15_000) { observer.state.value.audio.parametricBands.size == 1 }
            compose.onNodeWithContentDescription("Expand 1 · Peak · 1 kHz").performScrollTo().performClick()
            exactValue("Filter 1 frequency", "1450.5")
            compose.waitUntil(15_000) { observer.state.value.audio.parametricBands.single().frequencyHz == 1450.5f }
            compose.onNodeWithContentDescription("Choose Channel").performScrollTo().performClick()
            compose.onNodeWithText("Right").performClick()
            compose.waitUntil(15_000) { observer.state.value.audio.parametricBands.single().channel == DspChannel.Right }
            assertTrue(observer.state.value.audio.parametricEnabled)
            assertEquals(3.75f, observer.state.value.audio.graphicGainsDb.first(), 0f)

            tab("Tone")
            compose.onNodeWithContentDescription("Enable Tone").performScrollTo().performClick()
            compose.waitUntil(15_000) { observer.state.value.audio.toneEnabled }
            compose.onNodeWithContentDescription("Set Bass value").performScrollTo().performClick()
            val bass = compose.onNodeWithContentDescription("Bass exact value")
            bass.performTextReplacement("NaN")
            compose.onNodeWithText("Set").assertIsNotEnabled()
            bass.performTextReplacement("19")
            compose.onNodeWithText("Set").assertIsNotEnabled()
            assertEquals("Invalid edits must not reach playback", 0f, observer.state.value.audio.bassDb, 0f)
            bass.performTextReplacement("-3.75")
            compose.onNodeWithText("Set").performClick()
            compose.waitUntil(15_000) { observer.state.value.audio.bassDb == -3.75f }
            compose.onNodeWithContentDescription("Expand Tone frequencies").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Set Bass frequency value").performScrollTo().performClick()
            val frequency = compose.onNodeWithContentDescription("Bass frequency exact value")
            frequency.performTextReplacement("1001")
            compose.onNodeWithText("Set").assertIsNotEnabled()
            frequency.performTextReplacement("87.25")
            compose.onNodeWithText("Set").performClick()
            compose.waitUntil(15_000) { observer.state.value.audio.bassFrequencyHz == 87.25f }
            exactValue("Balance", "0.3")
            compose.waitUntil(15_000) { observer.state.value.audio.balance == .3f }
            compose.onNodeWithContentDescription("Reset Tone").performScrollTo().performClick()
            compose.waitUntil(15_000) { observer.state.value.audio.let { it.bassDb == 0f && it.bassFrequencyHz == 100f } }
            observer.state.value.audio.let {
                assertEquals(.3f, it.balance, 0f)
                assertEquals(3.75f, it.graphicGainsDb.first(), 0f)
                assertEquals(DspChannel.Right, it.parametricBands.single().channel)
            }

            tab("Gain")
            tab("Playback")
            val duckVolume = observer.state.value.options.duckVolume
            compose.onNodeWithContentDescription("Expand Transitions").performScrollTo().performClick()
            exactValue("Manual track crossfade", "1350")
            compose.waitUntil(15_000) { observer.state.value.options.manualCrossfadeMs == 1350 }
            assertEquals(duckVolume, observer.state.value.options.duckVolume, 0f)
            compose.onNodeWithContentDescription("Reset Transitions").performScrollTo().performClick()
            compose.waitUntil(15_000) { observer.state.value.options.manualCrossfadeMs == 0 }
            assertEquals(duckVolume, observer.state.value.options.duckVolume, 0f)

            tab("Output")
            compose.onNodeWithText("Decoded PCM").assertExists()
            compose.onNodeWithText("AudioTrack").assertExists()
            assertTrue("The native output reports a configured format", observer.state.value.audioPath.outputRate > 0)
            assertNull("UI sound edits must not break playback", observer.state.value.error)
        } finally {
            compose.runOnUiThread {
                model.player.deleteAudioPreset(presetName)
                restore(model.player, original)
            }
            compose.waitUntil(15_000) {
                presetName !in observer.state.value.presets && observer.state.value.audio == original.audio &&
                    observer.state.value.options == original.options
            }
            compose.runOnUiThread { observer.release() }
        }
    }

    private fun tab(name: String) {
        compose.onNodeWithContentDescription("Sound tab $name").performScrollTo().performClick()
        compose.onNodeWithTag("sound-settings").assertIsDisplayed()
    }

    private fun exactValue(title: String, value: String) {
        compose.onNodeWithContentDescription("Set $title value").performScrollTo().performClick()
        compose.onNodeWithContentDescription("$title exact value").performTextReplacement(value)
        compose.onNodeWithText("Set").performClick()
    }

    private fun restore(connection: PlayerConnection, original: PlaybackState) {
        connection.setAdvancedAudio(original.audio); connection.setPlaybackOptions(original.options)
        connection.setVolume(original.volume); connection.setSpeed(original.speed); connection.setPitch(original.pitch)
        connection.setSkipSilence(original.skipSilence)
        if (original.queue.isEmpty()) connection.clearQueue()
        else {
            connection.play(original.queue, original.index.coerceIn(original.queue.indices))
            connection.seekTo(original.positionMs)
            if (!original.isPlaying) connection.togglePlayPause()
        }
        connection.setShuffle(original.shuffle)
    }
}
