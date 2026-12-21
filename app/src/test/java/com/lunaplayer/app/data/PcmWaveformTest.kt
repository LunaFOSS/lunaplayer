package com.lunaplayer.app.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PcmWaveformTest {
    @Test fun peaksPreserveSilenceAndTimedDynamicsAcrossStereoBuffers() {
        val waveform = PcmWaveform(1_000_000, bins = 4)
        waveform.add(shorts(0, 0, 8192, -16384), 0, 4, 2, PcmWaveform.PCM_16)
        waveform.add(shorts(16384, -8192, 0, -32768), 500_000, 4, 2, PcmWaveform.PCM_16)
        assertEquals(listOf(0f, .5f, .5f, 1f), waveform.finish()!!.peaks)
    }

    @Test fun unsigned8BitAndPacked24BitUseCorrectZeroAndSign() {
        val eight = PcmWaveform(1_000_000, 3)
        eight.add(ByteBuffer.wrap(byteArrayOf(128.toByte(), 0, 192.toByte())), 0, 3, 1, PcmWaveform.PCM_8)
        assertEquals(listOf(0f, 1f, .5f), eight.finish()!!.peaks)
        val packed = PcmWaveform(1_000_000, 2)
        packed.add(ByteBuffer.wrap(byteArrayOf(0, 0, 0x80.toByte(), 0, 0, 0x40)), 0, 2, 1, PcmWaveform.PCM_24)
        assertEquals(listOf(1f, .5f), packed.finish()!!.peaks)
    }

    @Test fun floatPcmRejectsNonFiniteSamplesAndClampsValidPeaks() {
        val waveform = PcmWaveform(1_000_000, 4)
        val pcm = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        listOf(Float.NaN, Float.POSITIVE_INFINITY, -.75f, 1.5f).forEach(pcm::putFloat)
        pcm.flip()
        waveform.add(pcm, 0, 4, 1, PcmWaveform.PCM_FLOAT)
        assertEquals(listOf(0f, 0f, .75f, 1f), waveform.finish()!!.peaks)
    }

    @Test fun emptyDecodeNeverProducesAnInventedWaveform() {
        assertNull(PcmWaveform(1_000_000).finish())
    }

    @Test fun rmsDistinguishesDynamicsEvenWhenEveryBinHasFullScalePeaks() {
        val waveform = PcmWaveform(1_000_000, 4)
        val pcm = ByteBuffer.allocate(800).order(ByteOrder.LITTLE_ENDIAN)
        repeat(400) { frame ->
            val level = if (frame % 100 == 0) 32767 else intArrayOf(3000, 6000, 12000, 24000)[frame / 100]
            pcm.putShort(level.toShort())
        }
        pcm.flip()
        waveform.add(pcm, 0, 400, 1, PcmWaveform.PCM_16)
        val result = waveform.finish()!!
        assertTrue(result.peaks.all { it > .99f })
        assertTrue(result.rms[3] > result.rms[0] * 4)
        val display = waveformDisplayLevels(result)
        assertTrue("Loud mastering must not flatten all bars", display.last() > display.first() + .5f)
    }

    @Test fun partialAnalysisSeparatesUnmeasuredBinsFromTrueSilence() {
        val waveform = PcmWaveform(1_000_000, 4)
        waveform.add(shorts(0), 0, 4, 1, PcmWaveform.PCM_16)
        val snapshot = waveform.snapshot()!!
        assertEquals(1, snapshot.measuredBins)
        assertFalse(snapshot.complete)
        assertEquals(0f, snapshot.rms[0])
        assertTrue(waveform.finish()!!.complete)
    }

    @Test fun resumedBuffersDoNotDoubleCountAlreadyDecodedFrames() {
        val waveform = PcmWaveform(1_000_000, 2)
        waveform.add(shorts(32767, 0), 0, 4, 1, PcmWaveform.PCM_16)
        waveform.add(shorts(32767, 0, 8192, 8192), 0, 4, 1, PcmWaveform.PCM_16, ignoreBeforeUs = 500_000)
        val result = waveform.finish()!!
        assertEquals(kotlin.math.sqrt(.5).toFloat(), result.rms[0], .001f)
        assertEquals(.25f, result.rms[1], .001f)
    }

    @Test fun resumePrerollDiscardsDecoderWarmupWithoutChangingMeasuredPeaksOrRms() {
        val expected = PcmWaveform(1_000_000, 4)
        val actual = PcmWaveform(1_000_000, 4)
        val initial = shortArrayOf(4096, 8192, 12288, 16384, 16384, 12288)
        val remaining = shortArrayOf(8192, 4096)
        expected.add(shorts(*(initial + remaining).map { it.toInt() }.toIntArray()), 0, 8, 1, PcmWaveform.PCM_16)
        actual.add(shorts(*initial.map { it.toInt() }.toIntArray()), 0, 8, 1, PcmWaveform.PCM_16)
        val resumeUs = actual.decodedUntilUs
        // A replacement decoder begins 500 ms before the checkpoint. Its cold-start
        // transient and already measured overlap must not alter either statistic.
        actual.add(shorts(32767, -32768, 16384, 12288, 8192, 4096), 250_000, 8, 1,
            PcmWaveform.PCM_16, ignoreBeforeUs = resumeUs)
        assertEquals(expected.finish(), actual.finish())
        assertEquals(1_000_000L, actual.decodedUntilUs)
    }

    @Test fun unknownDurationStillProducesMeasuredWholeTrack() {
        val waveform = PcmWaveform(0)
        val pcm = ByteBuffer.allocate(8000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4000) { pcm.putShort(16384) }; pcm.flip()
        waveform.add(pcm, 0, 1000, 1, PcmWaveform.PCM_16)
        val result = waveform.finish()!!
        assertEquals(4_000_000L, result.durationUs)
        assertTrue(result.rms.all { kotlin.math.abs(it - .5f) < .001f })
    }

    @Test fun multiHourWaveformsHaveNoDurationLimit() {
        val duration = 4L * 60 * 60 * 1_000_000
        val waveform = PcmWaveform(duration)
        waveform.add(shorts(16384), duration - 1_000_000, 1, 1, PcmWaveform.PCM_16)
        assertEquals(duration, waveform.finish()!!.durationUs)
        assertEquals(.5f, waveform.finish()!!.peaks.last())
    }

    @Test fun repeatedAndInvalidCodecTimestampsCannotCollapseMp3IntoOneBin() {
        val timeline = PcmTimeline(0)
        val waveform = PcmWaveform(4_000_000, 4)
        for (second in 0..3) {
            val pts = longArrayOf(7_000_000_000L, 0, -50_000, 0)[second]
            val start = timeline.next(pts, 44_100, 44_100)
            assertEquals(second * 1_000_000L, start)
            val pcm = ByteBuffer.allocate(44_100 * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(44_100 * 2) { pcm.putShort(((second + 1) * 4096).toShort()) }; pcm.flip()
            waveform.add(pcm, start, 44_100, 2, PcmWaveform.PCM_16)
        }
        assertEquals(listOf(.125f, .25f, .375f, .5f), waveform.finish()!!.rms)
    }

    @Test fun sampleClockRetainsFractionalTimeAndSourceSeekAnchor() {
        val clock = PcmTimeline(93_000_000)
        repeat(10_000) { frame ->
            val start = clock.next(0, 1152, 44_100)
            val expected = 93_000_000L + (frame * 1152 * 1_000_000.0 / 44_100).toLong()
            assertTrue("Repeated 44.1kHz frames must not accumulate rounding drift", kotlin.math.abs(expected - start) <= 1)
        }
    }

    @Test fun aggregationHandlesInterleavedFloatAndInt32BuffersWithOffsets() {
        for (encoding in listOf(PcmWaveform.PCM_FLOAT, PcmWaveform.PCM_32)) {
            val pcm = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            pcm.position(8)
            for (value in listOf(-.5f, .25f, -.25f, .5f)) {
                if (encoding == PcmWaveform.PCM_FLOAT) pcm.putFloat(value)
                else pcm.putInt((value * 2147483648.0).toInt())
            }
            pcm.flip(); pcm.position(8)
            val waveform = PcmWaveform(1_000_000, 2)
            waveform.add(pcm, 0, 2, 2, encoding)
            val result = waveform.finish()!!
            assertEquals(listOf(.5f, .5f), result.peaks)
            result.rms.forEach { assertEquals(kotlin.math.sqrt(.15625).toFloat(), it, .00001f) }
        }
    }

    @Test fun binAggregationMatchesIndependentFrameReferenceAcrossIrregularChunks() {
        val rate = 44_100
        val channels = 2
        val duration = 1_000_000L
        val bins = 37
        val samples = ShortArray(rate * channels) { index -> ((index * 7919) % 65_536 - 32_768).toShort() }
        val expectedPeaks = FloatArray(bins)
        val expectedEnergy = DoubleArray(bins)
        val expectedCounts = IntArray(bins)
        val waveform = PcmWaveform(duration, bins)
        var offset = 0
        while (offset < rate) {
            val count = minOf(997, rate - offset)
            val startUs = offset * 1_000_000L / rate
            val data = ByteBuffer.allocate(count * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (frame in 0 until count) {
                val bin = ((startUs.toDouble() * rate + frame * 1_000_000.0) * bins / (duration.toDouble() * rate)).toInt()
                for (channel in 0 until channels) {
                    val sample = samples[(offset + frame) * channels + channel]
                    data.putShort(sample)
                    val amplitude = kotlin.math.abs(sample.toDouble() / 32768)
                    expectedPeaks[bin] = maxOf(expectedPeaks[bin], amplitude.toFloat())
                    expectedEnergy[bin] += amplitude * amplitude / channels
                }
                expectedCounts[bin]++
            }
            data.flip()
            waveform.add(data, startUs, rate, channels, PcmWaveform.PCM_16)
            offset += count
        }
        val actual = waveform.finish()!!
        for (bin in 0 until bins) {
            assertEquals(expectedPeaks[bin], actual.peaks[bin], .00001f)
            assertEquals(kotlin.math.sqrt(expectedEnergy[bin] / expectedCounts[bin]).toFloat(), actual.rms[bin], .00001f)
        }
    }

    @Test fun realSilenceRemainsFlatAndVeryQuietAudioStillHasVisibleDynamics() {
        assertTrue(waveformDisplayLevels(Waveform(1_000_000, List(384) { 0f })).all { it == 0f })
        val levels = waveformDisplayLevels(Waveform(1_000_000, listOf(.0002f, .0008f, .0016f, .0032f)))
        assertTrue(levels.last() > levels.first() + .5f)
    }

    private fun shorts(vararg values: Int) = ByteBuffer.allocate(values.size * 2)
        .order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach { putShort(it.toShort()) }; flip() }
}
