package com.lunaplayer.app.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DspAudioProcessorTest {
    @Test fun neutralPreservesEveryPcm16ValueAndHighResolutionLowBits() {
        val pcm16 = ByteBuffer.allocate(131_072).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in -32768..32767) pcm16.putShort(sample.toShort())
        assertArrayEquals(pcm16.array(), processBytes(AdvancedAudioSettings(), C.ENCODING_PCM_16BIT, pcm16.array(), 1))
        for (encoding in listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN,
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_16BIT_BIG_ENDIAN)) {
            val size = when (encoding) { C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
                C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2; else -> 4 }
            val input = ByteArray(size * 1000) { index -> (index * 73 + index / 7).toByte() }
            assertArrayEquals("encoding=$encoding must preserve low bits", input, processBytes(AdvancedAudioSettings(), encoding, input, 1))
        }
        val floats = floatBuffer(floatArrayOf(-1f, -.12345679f, -0f, 0f, 1e-20f, .99999994f, 1f))
        assertArrayEquals(floats.array(), processBytes(AdvancedAudioSettings(), C.ENCODING_PCM_FLOAT, floats.array(), 1))
    }

    @Test fun parametricPeakHasSpecifiedGainAndOnlyChangesRequestedChannel() {
        val settings = AdvancedAudioSettings(parametricEnabled = true, parametricBands = listOf(
            ParametricBand("peak", frequencyHz = 1000f, gainDb = 6f, q = 2f, channel = DspChannel.Left)))
        val input = sine(1000.0)
        val output = process(settings, input)
        assertEquals(6.0, gainDb(input, output, 0), .03)
        assertEquals(0.0, gainDb(input, output, 1), .0001)
        val distant = sine(50.0)
        assertEquals(0.0, gainDb(distant, process(settings, distant), 0), .02)
    }

    @Test fun graphicLayoutsUseTheirPublishedCenterFrequencies() {
        for (count in listOf(10, 15, 31)) {
            val centers = AdvancedAudioSettings.graphicFrequencies(count)
            val center = centers.indexOf(1000f)
            val settings = AdvancedAudioSettings(graphicEnabled = true).withGraphicBandCount(count).copy(
                graphicGainsDb = List(count) { if (it == center) -9f else 0f })
            val input = sine(1000.0)
            assertEquals("$count-band response", -9.0, gainDb(input, process(settings, input), 0), .03)
        }
    }

    @Test fun shelvesPassFiltersAndNotchHaveActualFrequencySelectiveResponses() {
        fun response(type: DspFilterType, frequency: Double, gain: Float = 0f): Double {
            val settings = AdvancedAudioSettings(parametricEnabled = true,
                parametricBands = listOf(ParametricBand("filter", type, 1000f, gain)))
            val input = sine(frequency)
            return gainDb(input, process(settings, input), 0)
        }
        assertEquals(6.0, response(DspFilterType.LowShelf, 50.0, 6f), .02)
        assertEquals(6.0, response(DspFilterType.HighShelf, 12_000.0, 6f), .02)
        assertTrue(response(DspFilterType.LowPass, 10_000.0) < -40)
        assertTrue(response(DspFilterType.HighPass, 50.0) < -45)
        assertTrue(response(DspFilterType.Notch, 1000.0) < -80)
        val tone = AdvancedAudioSettings(toneEnabled = true, bassDb = 6f, bassFrequencyHz = 1000f,
            trebleDb = -6f, trebleFrequencyHz = 4000f)
        val low = sine(50.0); val high = sine(16_000.0)
        assertEquals(6.0, gainDb(low, process(tone, low), 0), .05)
        assertEquals(-6.0, gainDb(high, process(tone, high), 0), .05)
    }

    @Test fun stereoMatrixHasExactMonoWidthBalanceAndSwapResults() {
        val input = FloatArray(2000) { if (it % 2 == 0) .25f else -.125f }
        fun check(settings: AdvancedAudioSettings, left: Float, right: Float) {
            val result = process(settings, input)
            assertEquals(left, result[1000], .000001f)
            assertEquals(right, result[1001], .000001f)
        }
        check(AdvancedAudioSettings(mono = true), .0625f, .0625f)
        check(AdvancedAudioSettings(stereoWidth = 0f), .0625f, .0625f)
        check(AdvancedAudioSettings(stereoWidth = 2f), .4375f, -.3125f)
        check(AdvancedAudioSettings(balance = 1f), 0f, -.125f)
        check(AdvancedAudioSettings(balance = -1f), .25f, 0f)
        check(AdvancedAudioSettings(swapChannels = true), -.125f, .25f)
    }

    @Test fun linkedLimiterNeverExceedsCeilingAndMeterReportsRealOutput() {
        val processor = configured(AdvancedAudioSettings(preampDb = 12f, limiterCeilingDb = -1f))
        val input = FloatArray(9600) { if (it % 2 == 0) .8f else .4f }
        val result = process(processor, input)
        val ceiling = 10.0.pow(-1.0 / 20).toFloat()
        assertTrue(result.all { abs(it) <= ceiling + 1e-7f })
        assertEquals(2f, result[400] / result[401], .00001f)
        val meters = processor.latestMeters()
        assertEquals(-1f, meters.peakLeftDbfs, .001f)
        assertEquals(-1f, meters.rmsLeftDbfs, .001f)
        assertEquals(-7.0206f, meters.rmsRightDbfs, .001f)
        assertTrue(meters.limiterReductionDb > 11f)
        assertEquals(0L, meters.clippedSamples)
        assertEquals(4800L, meters.processedFrames)
        assertEquals(48_000, meters.sampleRate)
        assertEquals(C.ENCODING_PCM_FLOAT, meters.encoding)
    }

    @Test fun disabledLimiterReportsClippingAndMasterBypassLeavesReplayGainActive() {
        val processor = configured(AdvancedAudioSettings(preampDb = 24f, limiterEnabled = false))
        val boosted = process(processor, FloatArray(4800) { .5f })
        assertTrue(boosted.all { it == 1f })
        assertEquals(4800L, processor.latestMeters().clippedSamples)
        val bypass = configured(AdvancedAudioSettings(enabled = false, preampDb = 24f, mono = true,
            parametricEnabled = true, parametricBands = listOf(ParametricBand(gainDb = 24f))))
        bypass.setReplayGainDb(-6.0206f)
        val result = process(bypass, FloatArray(4800) { if (it % 2 == 0) .5f else -.25f })
        assertEquals(.25f, result[4798], .000001f)
        assertEquals(-.125f, result[4799], .000001f)
    }

    @Test fun gainAndBankChangesRampWithoutFlushDroppingFramesOrClicks() {
        val processor = configured(AdvancedAudioSettings())
        process(processor, FloatArray(2000) { .1f })
        processor.updateSettings(AdvancedAudioSettings(preampDb = -20f))
        val first = process(processor, FloatArray(2000) { .1f })
        assertEquals(.1f, first[0], .000001f)
        assertEquals(.01f, first.last(), .000001f)
        for (i in 2 until first.size step 2) assertTrue(abs(first[i] - first[i - 2]) < .001f)
        processor.setReplayGainDb(-20f)
        val fade = process(processor, FloatArray(2000) { .1f })
        assertEquals(.001f, fade.last(), .000001f)
        for (index in 1 until fade.size) assertTrue(fade[index] <= fade[index - 1])
        processor.setReplayGainDb(0f)
        var count = 0
        repeat(100) { iteration ->
            processor.updateSettings(AdvancedAudioSettings(parametricEnabled = true,
                parametricBands = listOf(ParametricBand("test", frequencyHz = 80f + iteration * 150f, gainDb = iteration % 7 - 3f))))
            val result = process(processor, FloatArray(256) { .05f })
            assertEquals(256, result.size)
            assertTrue(result.all { it.isFinite() && abs(it) < 1f })
            count += result.size
        }
        assertEquals(25_600, count)
    }

    @Test fun ditherHasBoundedUnbiasedNoiseAndDoesNotPolluteNeutralBypass() {
        val data = ByteBuffer.allocate(40_000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(20_000) { data.putShort(1) }
        val flat = AdvancedAudioSettings(ditherEnabled = true)
        assertArrayEquals(data.array(), processBytes(flat, C.ENCODING_PCM_16BIT, data.array(), 1))
        val setting = flat.copy(preampDb = -20f)
        val output = processBytes(setting, C.ENCODING_PCM_16BIT, data.array(), 1)
        assertArrayEquals(output, processBytes(setting, C.ENCODING_PCM_16BIT, data.array(), 1))
        val shorts = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var sum = 0.0; var nonzero = 0
        while (shorts.hasRemaining()) { val sample = shorts.get().toInt(); assertTrue(sample in -1..1); sum += sample; if (sample != 0) nonzero++ }
        assertEquals(.1, sum / 20_000, .015)
        assertTrue(nonzero > 1000)
    }

    @Test fun commitsFasterThanCrossfadeDoNotJumpAwayFromTheAudibleMix() {
        val processor = configured(AdvancedAudioSettings())
        process(processor, FloatArray(1024) { .2f })
        var previous = .2f
        repeat(40) { change ->
            processor.updateSettings(AdvancedAudioSettings(preampDb = if (change % 2 == 0) 6f else -6f))
            // 128 frames at 48kHz: another committed change every 2.67ms, inside the 10ms ramp.
            val result = process(processor, FloatArray(256) { .2f })
            for (index in result.indices step 2) {
                assertTrue("An unfinished bank crossfade must not be discarded: $previous -> ${result[index]}", abs(result[index] - previous) < .002f)
                previous = result[index]
            }
        }
        val settled = process(processor, FloatArray(4800) { .2f })
        assertEquals((.2 * 10.0.pow(-6.0 / 20)).toFloat(), settled.last(), .000001f)
    }

    @Test fun maximumBandStackAndMalformedFloatInputStayFinite() {
        val settings = AdvancedAudioSettings(graphicEnabled = true, graphicBandCount = 31, graphicGainsDb = List(31) { 24f },
            parametricEnabled = true, parametricBands = List(32) { ParametricBand("$it", frequencyHz = 20f + it * 600f, gainDb = 24f, q = .1f) })
        val processor = configured(settings)
        val input = FloatArray(48_000) { if (it < 2) 1f else 0f }
        input[400] = Float.NaN; input[402] = Float.POSITIVE_INFINITY
        val result = process(processor, input)
        assertEquals(input.size, result.size)
        assertTrue(result.all { it.isFinite() && abs(it) <= 1f })
    }

    private fun configured(settings: AdvancedAudioSettings, encoding: Int = C.ENCODING_PCM_FLOAT, channels: Int = 2): DspAudioProcessor =
        DspAudioProcessor(settings).apply { assertEquals(encoding, configure(AudioFormat(48_000, channels, encoding)).encoding); flush() }

    private fun process(settings: AdvancedAudioSettings, input: FloatArray): FloatArray = process(configured(settings), input)
    private fun process(processor: DspAudioProcessor, input: FloatArray): FloatArray {
        val buffer = floatBuffer(input).apply { flip() }
        processor.queueInput(buffer)
        assertFalse(buffer.hasRemaining())
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(output.remaining()).also(output::get)
    }
    private fun processBytes(settings: AdvancedAudioSettings, encoding: Int, input: ByteArray, channels: Int): ByteArray {
        val processor = configured(settings, encoding, channels)
        processor.queueInput(ByteBuffer.wrap(input))
        val output = processor.output
        return ByteArray(output.remaining()).also(output::get)
    }
    private fun floatBuffer(samples: FloatArray): ByteBuffer = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        .apply { samples.forEach(::putFloat) }
    private fun sine(frequency: Double): FloatArray = FloatArray(48_000) { index ->
        (.02 * sin(2 * PI * frequency * (index / 2) / 48_000)).toFloat()
    }
    private fun gainDb(input: FloatArray, output: FloatArray, channel: Int): Double {
        var before = 0.0; var after = 0.0
        for (index in 24_000 + channel until input.size step 2) { before += input[index].toDouble().pow(2); after += output[index].toDouble().pow(2) }
        return 10 * log10(after / before)
    }
}
