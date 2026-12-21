package com.lunaplayer.app.playback

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AudioPresetCodecTest {
    @Test fun jsonPreservesEverySoundControlAndCustomGraphicLayout() {
        val settings = AdvancedAudioSettings(enabled = false, preampDb = -3f, graphicEnabled = true,
            graphicBandCount = 17, graphicGainsDb = List(17) { it / 3f }, graphicFirstFrequencyHz = 10f,
            graphicLastFrequencyHz = 19_000f, graphicQ = 2.8f, parametricEnabled = true,
            parametricBands = listOf(ParametricBand("left shelf", DspFilterType.LowShelf, 125f, 4.5f, .8f, DspChannel.Left)),
            toneEnabled = true, bassDb = 3f, trebleDb = -2f, balance = .2f, stereoWidth = 1.7f, mono = true,
            swapChannels = true, limiterCeilingDb = -1.5f, limiterReleaseMs = 300f, ditherEnabled = true,
            replayGain = ReplayGainSettings(ReplayGainMode.Smart, -4f, -6f, false))
        assertEquals(settings, AudioPresetCodec.parse(AudioPresetCodec.exportJson(settings, "My complete preset")))
    }

    @Test fun autoEqAndChannelSpecificApoFiltersImportAndExportFaithfully() {
        val text = """
            # Parametric AutoEQ / Equalizer APO
            Preamp: -6.5 dB
            Filter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.71
            Filter 2: ON PK Fc 1000 Hz Gain -3.2 dB Q 2.4
            Channel: L
            Filter 3: OFF HSC Fc 10000 Hz Gain 2 dB Q 0.707
            Channel: R
            Filter 4: ON HPQ Fc 30 Hz Q .8
            Filter 5: ON LP Fc 15000 Hz
            Filter 6: ON NO Fc 500 Hz Q 8
        """.trimIndent()
        val imported = AudioPresetCodec.parse(text)
        assertEquals(-6.5f, imported.preampDb)
        assertEquals(6, imported.parametricBands.size)
        assertTrue(imported.parametricEnabled)
        assertEquals(DspChannel.Left, imported.parametricBands[2].channel)
        assertFalse(imported.parametricBands[2].enabled)
        assertEquals(DspChannel.Right, imported.parametricBands.last().channel)
        val again = AudioPresetCodec.parse(AudioPresetCodec.exportEqualizerApo(imported))
        assertEquals(imported, again)
    }

    @Test fun exportedGraphicAndToneStagesMatchTheirActualBiquadResponse() {
        val original = AdvancedAudioSettings(graphicEnabled = true,
            graphicGainsDb = List(10) { if (it == 4) 4f else if (it == 7) -2f else 0f },
            graphicQ = 1.8f, toneEnabled = true, bassDb = 3f, trebleDb = -3f)
        val imported = AudioPresetCodec.parse(AudioPresetCodec.exportEqualizerApo(original))
        val frequencies = listOf(25f, 100f, 500f, 1000f, 4000f, 12_000f)
        val expected = DspAudioProcessor.frequencyResponseDb(original, frequencies)
        val actual = DspAudioProcessor.frequencyResponseDb(imported, frequencies)
        expected.zip(actual).forEach { (a, b) -> assertEquals(a, b, .0001f) }
    }

    @Test fun invalidPresetsExplainProblemsInsteadOfReturningFlatSettings() {
        fun rejected(text: String, message: String) {
            val error = assertThrows(AudioPresetCodec.ParseException::class.java) { AudioPresetCodec.parse(text) }
            assertTrue("${error.message} should mention $message", error.message!!.contains(message, ignoreCase = true))
        }
        rejected("", "empty")
        rejected("x".repeat(128_001), "too large")
        rejected("Preamp: NaN dB", "Line 1")
        rejected("Preamp: 999 dB", "between")
        rejected("Filter 1: ON PK Fc 1000 Hz Gain 6 dB", "requires Q")
        rejected("Filter 1: ON PK Fc 1000 Hz Gain 99 dB Q 1", "Gain")
        rejected("Filter 1: ON PK Fc 1000 Hz Gain 6 dB Q 0", "Q")
        rejected("Convolution: room.wav", "Unsupported directive")
        rejected("GraphicEQ: 20 0; 1000 2; 20000 0", "parametric")
        rejected("Channel: C", "Channel")
        rejected("Channel: L\nPreamp: -3 dB", "Channel-specific")
        rejected("Filter 1: ON PK Fc 1000 Hz Gain 0 dB Q 1\nFilter 1: ON HP Fc 20 Hz", "repeated")
        rejected("{\"format\":\"other\",\"version\":1,\"settings\":{}}", "format")
        rejected("{\"format\":\"LunaPlayerAudio\",\"version\":2,\"settings\":{}}", "version")
        rejected("{\"format\":\"LunaPlayerAudio\",\"version\":1,\"settings\":{\"preampDb\":\"-6\"}}", "number")
        rejected("{\"format\":\"LunaPlayerAudio\",\"version\":1,\"settings\":{\"fakeControl\":2}}", "unsupported field")
        rejected("{\"format\":\"LunaPlayerAudio\",\"version\":1,\"settings\":{\"graphicBandCount\":5,\"graphicGainsDb\":[0]}}", "exactly 5")
    }

    @Test fun tooManyApoFiltersAreNotSilentlyTruncatedOnImportOrExport() {
        val text = (1..33).joinToString("\n") { "Filter $it: ON PK Fc 1000 Hz Gain 1 dB Q 1" }
        assertThrows(AudioPresetCodec.ParseException::class.java) { AudioPresetCodec.parse(text) }
        val settings = AdvancedAudioSettings(graphicEnabled = true, graphicGainsDb = List(10) { 1f },
            parametricEnabled = true, parametricBands = List(32) { ParametricBand("$it", gainDb = 1f) })
        assertThrows(AudioPresetCodec.ParseException::class.java) { AudioPresetCodec.exportEqualizerApo(settings) }
    }
}
