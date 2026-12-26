package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.playback.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import kotlin.math.ln

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SoundPanelTest {
    @get:Rule val compose = createComposeRule()

    // Native Robolectric cannot idle these text dialogs (also documented by LunaUiTest).
    // SoundScreenRuntimeTest covers invalid and fractional exact entry on real Android.
    @Test fun toneSliderCommitsAndResetPreservesOtherSections() {
        var state by mutableStateOf(PlaybackState(connected = true, audio = AdvancedAudioSettings(
            graphicEnabled = true, bassDb = 6f, balance = .3f, replayGain = ReplayGainSettings(ReplayGainMode.Smart))))
        val applied = mutableListOf<AdvancedAudioSettings>()
        screen({ state }, SoundActions(audio = { applied.add(it); state = state.copy(audio = it) }))
        tab("Tone")
        val panelBounds = compose.onNodeWithTag("sound-panel").fetchSemanticsNode().boundsInRoot
        // Measure the visible label/value row; Material sliders extend their semantics
        // beyond their layout to make the slider's end positions accessible.
        val labelBounds = compose.onNodeWithText("Bass").fetchSemanticsNode().boundsInRoot
        val valueBounds = compose.onNodeWithContentDescription("Set Bass value").fetchSemanticsNode().boundsInRoot
        assertEquals("Sound controls keep the standard leading margin", 16f,
            labelBounds.left - panelBounds.left, 1f)
        assertEquals("Sound controls keep the same scrollbar gutter as other settings pages", 24f,
            panelBounds.right - valueBounds.right, 1f)
        compose.onNodeWithContentDescription("Expand Tone frequencies").performScrollTo().performClick()
        progress("Bass frequency", ln(87.25f))
        compose.runOnIdle {
            assertEquals(1, applied.size)
            assertEquals(87.25f, state.audio.bassFrequencyHz, .001f)
            assertEquals(6f, state.audio.bassDb, 0f)
        }
        compose.onNodeWithContentDescription("Reset Tone").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(100f, state.audio.bassFrequencyHz, 0f)
            assertEquals(0f, state.audio.bassDb, 0f)
            assertEquals(.3f, state.audio.balance, 0f)
            assertTrue(state.audio.graphicEnabled)
            assertEquals(ReplayGainMode.Smart, state.audio.replayGain.mode)
        }
    }

    @Test fun graphicLayoutsAndFractionalGainUseAppOwnedSettings() {
        var state by mutableStateOf(PlaybackState(connected = true, audio = AdvancedAudioSettings(graphicEnabled = true)))
        screen({ state }, SoundActions(audio = { state = state.copy(audio = it) }))
        compose.onNodeWithText("15 bands").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(15, state.audio.graphicBandCount); assertEquals(15, state.audio.graphicGainsDb.size) }
        progress("25 hertz equalizer gain in decibels", 4.75f)
        compose.runOnIdle { assertEquals(4.75f, state.audio.graphicGainsDb.first(), 0f) }
        compose.onNodeWithContentDescription("Reset Graphic equalizer").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(15, state.audio.graphicBandCount); assertTrue(state.audio.graphicGainsDb.all { it == 0f }) }
    }

    @Test fun parametricFrequencyEditingKeepsFilterOpenAndChannelSelectionIsIndependent() {
        var state by mutableStateOf(PlaybackState(connected = true))
        screen({ state }, SoundActions(audio = { state = state.copy(audio = it) }))
        compose.onNodeWithText("Add filter").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Expand 1 · Peak · 1 kHz").performScrollTo().performClick()
        progress("Filter 1 frequency", ln(1450.5f))
        compose.onNodeWithContentDescription("Choose Channel").performScrollTo().performClick()
        compose.onNodeWithText("Right").performClick()
        compose.runOnIdle {
            assertEquals(1, state.audio.parametricBands.size)
            assertEquals(1450.5f, state.audio.parametricBands.single().frequencyHz, .01f)
            assertEquals(DspChannel.Right, state.audio.parametricBands.single().channel)
            assertTrue(state.audio.parametricEnabled)
        }
    }

    @Test fun playbackDurationSliderCommitsAndKeepsOtherPolicy() {
        var state by mutableStateOf(PlaybackState(connected = true, options = PlaybackOptions(duckVolume = .15f)))
        screen({ state }, SoundActions(options = { state = state.copy(options = it) }))
        tab("Playback")
        compose.onNodeWithContentDescription("Expand Transitions").performScrollTo().performClick()
        progress("Manual track crossfade", 1350f)
        compose.runOnIdle { assertEquals(1350, state.options.manualCrossfadeMs); assertEquals(.15f, state.options.duckVolume, 0f) }
        compose.onNodeWithContentDescription("Reset Transitions").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(0, state.options.manualCrossfadeMs); assertEquals(.15f, state.options.duckVolume, 0f) }
    }

    @Test fun outputShowsMeasuredConfigurationAndDoesNotBindPlaceholderRoutes() {
        var state by mutableStateOf(PlaybackState(connected = true, options = PlaybackOptions(bufferMs = 375)))
        val bound = mutableListOf<String?>()
        screen({ state }, SoundActions(bindOutput = { bound.add(it) }))
        tab("Output")
        compose.onNodeWithContentDescription("Expand Output profile").performScrollTo().performClick()
        compose.onNodeWithText("Save current settings for this output").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { state = state.copy(audioPath = AudioPathState(audioSessionId = 42,
            deviceKey = "3:Test headphones", device = "Test headphones", sourceRate = 96_000, sourceChannels = 2,
            sourceMime = "audio/flac", decodedEncoding = "PCM 24-bit", outputRate = 48_000, outputChannels = 2,
            outputEncoding = "PCM float", bufferFrames = 12000, bufferBytes = 96000, bufferDurationMs = 250)) }
        compose.onNodeWithText("Save current settings for this output").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("Test headphones"), bound) }
        compose.onNodeWithText("12000 frames · 96000 bytes · 250 ms").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("48 kHz · PCM float · stereo").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("PCM 24-bit").performScrollTo().assertIsDisplayed()
    }

    @Test fun previousRestartToggleKeepsThresholdAndNavigationResetHasItsOwnScope() {
        var state by mutableStateOf(PlaybackState(connected = true,
            options = PlaybackOptions(manualCrossfadeMs = 1350, duckVolume = .15f)))
        screen({ state }, SoundActions(options = { state = state.copy(options = it.sanitized()) }))
        tab("Playback")
        compose.onNodeWithContentDescription("Expand Navigation").performScrollTo().performClick()
        progress("Restart after", 8.5f)
        compose.runOnIdle { assertEquals(8_500, state.options.previousRestartMs) }
        compose.onNodeWithContentDescription("Previous restarts current track").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Restart after").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle {
            assertFalse(state.options.previousRestartsTrack)
            assertEquals(8_500, state.options.previousRestartMs)
        }
        compose.onNodeWithContentDescription("Previous restarts current track").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Restart after").performScrollTo().assertIsEnabled()
        compose.runOnIdle { assertEquals(8_500, state.options.previousRestartMs) }
        compose.onNodeWithContentDescription("Reset Navigation").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(state.options.previousRestartsTrack)
            assertEquals(3_000, state.options.previousRestartMs)
            assertEquals(1_350, state.options.manualCrossfadeMs)
            assertEquals(.15f, state.options.duckVolume, 0f)
        }
    }

    @Test fun helpIsReadOnlyAndAvailableForCollapsedOrDisconnectedControls() {
        var state by mutableStateOf(PlaybackState(connected = false,
            audio = AdvancedAudioSettings(preampDb = -5.5f)))
        val audioChanges = mutableListOf<AdvancedAudioSettings>()
        val optionChanges = mutableListOf<PlaybackOptions>()
        screen({ state }, SoundActions(audio = { audioChanges.add(it); state = state.copy(audio = it) },
            options = { optionChanges.add(it) }))
        tab("Playback")
        compose.onNodeWithContentDescription("About Silence").performScrollTo().performClick()
        compose.onNodeWithText(SoundHelp.Silence.explanation).assertIsDisplayed()
        compose.onNodeWithText("Got it").performClick()
        compose.onNodeWithContentDescription("Expand Silence").assertExists()
        compose.onNodeWithContentDescription("Silence threshold").assertDoesNotExist()
        tab("Gain")
        compose.onNodeWithContentDescription("About Preamp").performScrollTo().performClick()
        compose.onNodeWithText(SoundHelp.Preamp.explanation).assertIsDisplayed()
        compose.onNodeWithText("Got it").performClick()
        compose.runOnIdle {
            assertEquals(-5.5f, state.audio.preampDb, 0f)
            assertTrue(audioChanges.isEmpty())
            assertTrue(optionChanges.isEmpty())
            state = state.copy(connected = true)
        }
        progress("Preamp", -8f)
        compose.runOnIdle { assertEquals(1, audioChanges.size); assertEquals(-8f, state.audio.preampDb, 0f) }
    }

    @Test fun allCategoriesRemainReachableAtLargeFontScale() {
        var backCount = 0
        screen({ PlaybackState(connected = true) }, SoundActions(), fontScale = 1.7f,
            initialTab = SoundTab.Output, onBack = { backCount++ })
        compose.onNodeWithContentDescription("Sound tab Output").assertIsSelected()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, backCount) }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Audio processing")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals("Primary sound labels use the same 16 sp size as appearance settings", 16f,
            layouts.single().layoutInput.style.fontSize.value, .001f)
        assertEquals("Sound respects the shared font scale", 1.7f,
            layouts.single().layoutInput.density.fontScale, .001f)
        for (label in listOf("Tone", "Gain", "Playback", "Output", "Equalizer")) {
            tab(label)
            compose.onNodeWithTag("sound-settings").assertIsDisplayed()
        }
        compose.onNodeWithContentDescription("Enable audio processing").assertIsDisplayed()
        compose.onNodeWithText("31 bands").performScrollTo().assertIsDisplayed()
    }

    @Test fun collapsedGroupsExplainCurrentChoicesAndKeepResetWithinItsSection() {
        var state by mutableStateOf(PlaybackState(connected = true,
            options = PlaybackOptions(previousRestartMs = 8_500, autoCrossfade = AutoCrossfade.Shuffle, crossfadeMs = 2_500)))
        var changes = 0
        screen({ state }, SoundActions(options = { changes++; state = state.copy(options = it) }))
        tab("Playback")
        compose.onNodeWithText("Crossfade while shuffled · 2.5 s").assertExists()
        compose.onNodeWithText("Previous restarts after 8.5 s").assertExists()
        compose.onNodeWithContentDescription("Reset Navigation").assertDoesNotExist()
        compose.onNodeWithContentDescription("Expand Navigation").performScrollTo().performClick()
        compose.onNodeWithText("Previous restarts after 8.5 s").assertDoesNotExist()
        compose.onNodeWithContentDescription("Reset Navigation").assertExists()
        compose.onNodeWithContentDescription("Collapse Navigation").performScrollTo().performClick()
        compose.runOnIdle { state = state.copy(options = state.options.copy(previousRestartsTrack = false)) }
        compose.onNodeWithText("Previous always changes tracks").assertExists()
        compose.onNodeWithContentDescription("Reset Navigation").assertDoesNotExist()
        compose.runOnIdle { assertEquals("Inspecting sections must not change playback", 0, changes) }
    }

    @Test
    @Config(qualifiers = "w760dp-h232dp-land-mdpi")
    fun shallowPanelKeepsGraphAndTabsInViewBesideLiveFaders() {
        var state by mutableStateOf(PlaybackState(connected = true, audio = AdvancedAudioSettings(graphicEnabled = true)))
        screen({ state }, SoundActions(audio = { state = state.copy(audio = it) }), onBack = {})
        val graph = compose.onNodeWithContentDescription("Equalizer frequency response", substring = true)
        val controls = compose.onNodeWithTag("sound-settings")
        assertTrue(graph.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.right <=
            controls.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left)
        compose.onNodeWithText("31.5").assertIsDisplayed()
        compose.onNodeWithText("16k").assertIsDisplayed()
        compose.onNodeWithContentDescription("Enable Graphic equalizer").assertIsDisplayed().performClick()
        compose.runOnIdle { assertFalse(state.audio.graphicEnabled) }
        compose.onNodeWithContentDescription("Enable Graphic equalizer").performClick()
        compose.onNodeWithText("15 bands").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(15, state.audio.graphicBandCount) }
        progress("25 hertz equalizer gain in decibels", 4.75f)
        compose.runOnIdle { assertEquals(4.75f, state.audio.graphicGainsDb.first(), 0f) }
        compose.onNodeWithText("Add filter").performScrollTo().assertIsDisplayed()
        graph.assertIsDisplayed()
        compose.onNodeWithContentDescription("Enable audio processing").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
        tab("Tone")
        val label = compose.onNodeWithText("Bass").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val value = compose.onNodeWithContentDescription("Set Bass value").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val slider = compose.onNodeWithContentDescription("Bass").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("The slider should fit between the label and the value", label.right <= slider.left && slider.center.x < value.left)
        progress("Bass", 3f)
        compose.runOnIdle { assertEquals(3f, state.audio.bassDb, 0f) }
        tab("Playback")
        compose.onNodeWithContentDescription("Expand Navigation").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Previous restarts current track").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Playback speed").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous restarts current track").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h240dp-land-mdpi")
    fun compactLandscapeWithLargeTextKeepsTabControlsAndLastSectionReachable() {
        screen({ PlaybackState(connected = true) }, SoundActions(), fontScale = 1.7f,
            initialTab = SoundTab.Output, onBack = {})
        compose.onNodeWithContentDescription("Sound tab Output").assertIsSelected().assertIsDisplayed()
        compose.onNodeWithContentDescription("Expand Android route capabilities").performScrollTo().performClick()
        compose.onNodeWithText("Crossfades").performScrollTo().assertIsDisplayed()
        tab("Gain")
        compose.onNodeWithContentDescription("Enable audio processing").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Set Player volume value").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertIsDisplayed()
    }

    private fun screen(state: () -> PlaybackState, actions: SoundActions, fontScale: Float = 1f,
        initialTab: SoundTab = SoundTab.Equalizer, onBack: (() -> Unit)? = null) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                LunaTheme(AppSettings()) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        SoundPanel(state(), actions, Modifier.fillMaxSize().testTag("sound-panel"), initialTab, onBack)
                    }
                }
            }
        }
    }
    private fun tab(name: String) { compose.onNodeWithContentDescription("Sound tab $name").performScrollTo().performClick() }
    private fun progress(description: String, value: Float) {
        compose.onNodeWithContentDescription(description).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
    }
}
