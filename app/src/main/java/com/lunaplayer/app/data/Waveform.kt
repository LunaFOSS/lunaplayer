package com.lunaplayer.app.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** Measured PCM amplitudes. Unmeasured bins are explicitly separate from real silence. */
data class Waveform(
    val durationUs: Long,
    val peaks: List<Float>,
    val rms: List<Float> = peaks,
    val measuredBins: Int = peaks.size,
    val complete: Boolean = true,
)

data class WaveformAnalysis(
    val waveform: Waveform? = null,
    val running: Boolean = true,
    val error: String? = null,
)

/** Constant-memory aggregation. RMS preserves musical dynamics that maximum-only bins obscure. */
internal class PcmWaveform(durationUs: Long, bins: Int = 384) {
    private val unknownDuration = durationUs <= 0
    private var duration = durationUs.takeIf { it > 0 } ?: 60_000_000L
    private var peaks = FloatArray(bins)
    private var energy = DoubleArray(bins)
    private var counts = LongArray(bins)
    private var frames = 0L
    var decodedUntilUs: Long = 0
        private set

    fun add(data: ByteBuffer, presentationTimeUs: Long, sampleRate: Int, channels: Int, encoding: Int,
        ignoreBeforeUs: Long = 0): Long {
        require(sampleRate > 0 && channels in 1..32)
        val bytesPerFrame = pcmBytesPerSample(encoding) * channels
        data.order(ByteOrder.LITTLE_ENDIAN)
        val frameCount = data.remaining() / bytesPerFrame
        val end = presentationTimeUs + frameCount * 1_000_000L / sampleRate
        if (unknownDuration) while (end > duration) rebin(duration * 2)
        // Work a whole bin at a time to keep timestamp division out of the per-frame loop.
        var frame = ceil((maxOf(ignoreBeforeUs, 0) - presentationTimeUs).toDouble() * sampleRate / 1_000_000)
            .toInt().coerceIn(0, frameCount)
        data.position(data.position() + frame * bytesPerFrame)
        while (frame < frameCount) {
            val bin = ((presentationTimeUs.toDouble() * sampleRate + frame * 1_000_000.0) *
                peaks.size / (duration.toDouble() * sampleRate)).toInt().coerceIn(peaks.indices)
            val nextFrame = if (bin == peaks.lastIndex) frameCount else
                ceil(((bin + 1).toDouble() * duration * sampleRate / peaks.size -
                    presentationTimeUs.toDouble() * sampleRate) / 1_000_000).toInt()
                    .coerceIn(frame + 1, frameCount)
            val count = nextFrame - frame
            addBin(data, encoding, count * channels, channels, bin)
            counts[bin] += count
            frames += count
            frame = nextFrame
        }
        decodedUntilUs = maxOf(decodedUntilUs, end)
        return end
    }

    private fun addBin(data: ByteBuffer, encoding: Int, samples: Int, channels: Int, bin: Int) {
        var peak = peaks[bin]
        var power = 0.0
        // Keep the encoding dispatch outside the hot sample loop. Every sample still contributes
        // to the peak and RMS; downsampling by skipping samples would miss short transients.
        when (encoding) {
            PCM_16 -> repeat(samples) {
                val amplitude = abs(data.short.toInt()) / 32768.0
                peak = maxOf(peak, amplitude.toFloat()); power += amplitude * amplitude
            }
            PCM_8 -> repeat(samples) {
                val amplitude = abs((data.get().toInt() and 255) - 128) / 128.0
                peak = maxOf(peak, amplitude.toFloat()); power += amplitude * amplitude
            }
            PCM_24 -> repeat(samples) {
                val low = data.get().toInt() and 255
                val mid = data.get().toInt() and 255
                val high = data.get().toInt()
                val amplitude = abs((low or (mid shl 8) or (high shl 16)) / 8388608.0)
                peak = maxOf(peak, amplitude.toFloat()); power += amplitude * amplitude
            }
            PCM_32 -> repeat(samples) {
                val amplitude = abs(data.int / 2147483648.0)
                peak = maxOf(peak, amplitude.toFloat()); power += amplitude * amplitude
            }
            PCM_FLOAT -> repeat(samples) {
                val value = data.float
                if (value.isFinite()) {
                    val amplitude = abs(value).coerceAtMost(1f)
                    peak = maxOf(peak, amplitude); power += amplitude.toDouble() * amplitude
                }
            }
        }
        peaks[bin] = peak
        // Counts are frames, so divide by the number of interleaved channels once per bin.
        // The sample count is an exact multiple of the frame count for this chunk.
        energy[bin] += power / channels
    }

    fun snapshot(complete: Boolean = false): Waveform? {
        if (frames == 0L) return null
        if (complete && unknownDuration && decodedUntilUs > 0 && decodedUntilUs != duration) rebin(decodedUntilUs)
        val measured = if (complete) peaks.size else ceil(decodedUntilUs.toDouble() * peaks.size / duration).toInt().coerceIn(0, peaks.size)
        return Waveform(duration, peaks.toList(), List(peaks.size) { index ->
            if (counts[index] == 0L) 0f else sqrt(energy[index] / counts[index]).toFloat()
        }, measured, complete)
    }

    fun finish(): Waveform? = snapshot(complete = true)

    private fun rebin(newDuration: Long) {
        val oldPeaks = peaks; val oldEnergy = energy; val oldCounts = counts
        peaks = FloatArray(oldPeaks.size); energy = DoubleArray(oldEnergy.size); counts = LongArray(oldCounts.size)
        for (index in oldPeaks.indices) {
            if (oldCounts[index] == 0L) continue
            val oldStart = index.toDouble() * duration / oldPeaks.size
            val oldEnd = (index + 1).toDouble() * duration / oldPeaks.size
            val first = floor(oldStart * peaks.size / newDuration).toInt().coerceIn(peaks.indices)
            val last = ceil(oldEnd * peaks.size / newDuration).toInt().coerceIn(1, peaks.size) - 1
            for (dest in first..last) {
                val newStart = dest.toDouble() * newDuration / peaks.size
                val newEnd = (dest + 1).toDouble() * newDuration / peaks.size
                val fraction = (minOf(oldEnd, newEnd) - maxOf(oldStart, newStart)).coerceAtLeast(0.0) / (oldEnd - oldStart)
                peaks[dest] = maxOf(peaks[dest], oldPeaks[index])
                // Preserve the measured average, including when a partial bin is split.
                val count = (oldCounts[index] * fraction).roundToLong().coerceAtLeast(1)
                energy[dest] += oldEnergy[index] / oldCounts[index] * count
                counts[dest] += count
            }
        }
        duration = newDuration
    }

    companion object {
        const val PCM_16 = 2
        const val PCM_8 = 3
        const val PCM_FLOAT = 4
        const val PCM_24 = 21
        const val PCM_32 = 22
    }
}

internal fun pcmBytesPerSample(encoding: Int): Int = when (encoding) {
    PcmWaveform.PCM_8 -> 1
    PcmWaveform.PCM_16 -> 2
    PcmWaveform.PCM_24 -> 3
    PcmWaveform.PCM_32, PcmWaveform.PCM_FLOAT -> 4
    else -> error("Unsupported PCM encoding: $encoding")
}

/** A continuous decoded stream is timed by sample count, not vendor codec output timestamps.
 * Some MP3 decoders repeat or offset those timestamps, which otherwise puts an entire song in
 * one bin. A source seek establishes the anchor; fractional microseconds are retained. */
internal class PcmTimeline(private val sourceStartUs: Long) {
    private var timeUs = sourceStartUs.coerceAtLeast(0).toDouble()
    private var started = false

    fun next(presentationTimeUs: Long, frames: Int, sampleRate: Int): Long {
        require(frames >= 0 && sampleRate > 0)
        if (!started) {
            // A small initial adjustment accommodates normal codec delay/gapless trimming.
            if (abs(presentationTimeUs.toDouble() - sourceStartUs) <= 100_000)
                timeUs = presentationTimeUs.coerceAtLeast(0).toDouble()
            started = true
        }
        val start = timeUs.toLong()
        timeUs += frames * 1_000_000.0 / sampleRate
        return start
    }
}

/** Percentile scaling exposes quieter sections of heavily mastered music without inventing peaks. */
internal fun waveformDisplayLevels(waveform: Waveform): List<Float> {
    val measured = waveform.measuredBins.coerceIn(0, waveform.peaks.size)
    val levels = List(waveform.peaks.size) { index ->
        if (index >= measured) 0f else waveform.rms[index] * .9f + waveform.peaks[index] * .1f
    }
    val audible = levels.take(measured).filter { it > .0001f }.sorted()
    if (audible.isEmpty()) return levels
    val low = audible[(audible.lastIndex * .1f).toInt()]
    val high = audible[(audible.lastIndex * .98f).toInt()].coerceAtLeast(.001f)
    val floor = low * .75f
    val range = (high - floor).coerceAtLeast(.001f)
    return levels.map { if (it <= 0f) 0f else ((it - floor) / range).coerceIn(0f, 1f).pow(1.25f) }
}
