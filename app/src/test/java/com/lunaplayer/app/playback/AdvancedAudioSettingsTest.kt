package com.lunaplayer.app.playback

import org.junit.Assert.*
import org.junit.Test

class AdvancedAudioSettingsTest {
    @Test fun allControlsAndChannelSpecificBandsRoundTrip() {
        val expected = AdvancedAudioSettings(enabled = false, preampDb = -6f, graphicEnabled = true,
            graphicFirstFrequencyHz = 20f, graphicLastFrequencyHz = 19_000f, graphicQ = 4.3f,
            graphicBandCount = 31, graphicGainsDb = List(31) { it / 3f }, parametricEnabled = true,
            parametricBands = DspFilterType.entries.mapIndexed { index, type -> ParametricBand("band$index", type,
                100f + index * 1000f, -3f, 1.5f, DspChannel.entries[index % 3], index % 2 == 0) },
            toneEnabled = true, bassDb = 7f, bassFrequencyHz = 200f, bassQ = 1f,
            trebleDb = -2f, trebleFrequencyHz = 9000f, trebleQ = 2f, balance = -.3f,
            stereoWidth = 1.5f, mono = true, swapChannels = true, limiterEnabled = false,
            limiterCeilingDb = -1f, limiterReleaseMs = 300f, ditherEnabled = true,
            replayGain = ReplayGainSettings(ReplayGainMode.Album, -2f, -4f, false))
        assertEquals(expected, AdvancedAudioSettings.deserialize(expected.serialize()))
    }

    @Test fun corruptedAndUnboundedPersistenceFailsClosedToNeutral() {
        listOf(null, "", "not dsp", "dsp2:abcd", "dsp2:" + "A".repeat(20_000),
            AdvancedAudioSettings().serialize() + "AAAA").forEach {
            assertEquals(AdvancedAudioSettings(), AdvancedAudioSettings.deserialize(it))
        }
    }

    @Test fun allNumericalInputsBecomeFiniteBoundedAndBandIdsUnique() {
        val settings = AdvancedAudioSettings(preampDb = Float.NaN, graphicBandCount = 200,
            graphicGainsDb = listOf(Float.POSITIVE_INFINITY, -999f, 999f),
            parametricBands = List(80) { ParametricBand("duplicate", frequencyHz = -1f, gainDb = Float.NaN, q = Float.POSITIVE_INFINITY) },
            bassDb = 999f, trebleFrequencyHz = Float.NaN, balance = -9f, stereoWidth = Float.NaN,
            limiterCeilingDb = 12f, limiterReleaseMs = -1f).sanitized()
        assertEquals(0f, settings.preampDb)
        assertEquals(32, settings.graphicBandCount)
        assertEquals(listOf(0f, -24f, 24f), settings.graphicGainsDb.take(3))
        assertEquals(32, settings.parametricBands.size)
        assertEquals(32, settings.parametricBands.map { it.id }.distinct().size)
        assertTrue(settings.parametricBands.all { it.frequencyHz == 5f && it.gainDb == 0f && it.q.isFinite() })
        assertEquals(18f, settings.bassDb)
        assertEquals(10_000f, settings.trebleFrequencyHz)
        assertEquals(-1f, settings.balance)
        assertEquals(1f, settings.stereoWidth)
        assertEquals(0f, settings.limiterCeilingDb)
        assertEquals(10f, settings.limiterReleaseMs)
        assertEquals(settings, settings.sanitized())
    }

    @Test fun changingGraphicLayoutKeepsCommonCenterFrequencies() {
        val original = AdvancedAudioSettings(graphicGainsDb = List(10) { if (it == 5) 6f else 0f })
        listOf(15, 31).forEach { count ->
            val result = original.withGraphicBandCount(count)
            assertEquals(count, result.graphicGainsDb.size)
            assertEquals(6f, result.graphicGainsDb[AdvancedAudioSettings.graphicFrequencies(count).indexOf(1000f)])
        }
        val custom = original.withGraphicBandCount(17).copy(graphicFirstFrequencyHz = 5f, graphicLastFrequencyHz = 20_000f)
        assertEquals(17, custom.graphicFrequencies().size)
        assertEquals(5f, custom.graphicFrequencies().first())
        assertEquals(20_000f, custom.graphicFrequencies().last())
    }

}
