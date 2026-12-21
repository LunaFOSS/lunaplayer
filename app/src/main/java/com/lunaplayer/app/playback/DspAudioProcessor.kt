package com.lunaplayer.app.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

/** PCM measurements at this processor's output, before AudioTrack/device volume. */
data class DspMeters(
    val peakLeftDbfs: Float = -120f,
    val peakRightDbfs: Float = -120f,
    val rmsLeftDbfs: Float = -120f,
    val rmsRightDbfs: Float = -120f,
    val limiterReductionDb: Float = 0f,
    val clippedSamples: Long = 0,
    val processedFrames: Long = 0,
    val sampleRate: Int = 0,
    val channelCount: Int = 0,
    val encoding: Int = C.ENCODING_INVALID,
)

/**
 * Bounded streaming DSP. Coefficients and filter state are prepared on the control caller, then
 * exchanged once per input buffer. No per-sample allocation, locking, I/O, or sink reconfiguration.
 * EQ settings crossfade two independent filter banks over 10 ms. ReplayGain ramps over 10 ms.
 * The processor stays active even at unity, so enabling EQ never drains Sonic or the AudioTrack.
 *
 * Calculations use Double and preserve PCM16/24/32/float encoding.
 * Shelf/peak/pass/notch coefficients follow https://www.w3.org/TR/audio-eq-cookbook/ .
 */
@androidx.annotation.OptIn(UnstableApi::class)
class DspAudioProcessor(initialSettings: AdvancedAudioSettings = AdvancedAudioSettings()) : BaseAudioProcessor() {
    private val configurationLock = Any()
    @Volatile private var settings = initialSettings.sanitized()
    private var configuredFormat: AudioFormat? = null
    private val pendingBank = AtomicReference<FilterBank?>()
    private var bank: FilterBank? = null
    private var fadingBank: FilterBank? = null
    private var fadeRemaining = 0
    private var fadeLength = 1
    private var frame = DoubleArray(0)
    private var oldFrame = DoubleArray(0)
    @Volatile private var requestedReplayGain = 1.0
    private val replayGain = GainRamp()
    private var limiterGain = 1.0
    private var randomState = 0x6d2b79f5
    @Volatile private var meters = DspMeters()
    private var frames = 0L
    private var clipped = 0L
    private var meterFrames = 0
    private var leftPeak = 0.0
    private var rightPeak = 0.0
    private var leftSquares = 0.0
    private var rightSquares = 0.0
    private var minimumLimiterGain = 1.0

    fun updateSettings(value: AdvancedAudioSettings) {
        val safe = value.sanitized()
        synchronized(configurationLock) {
            if (safe == settings) return
            settings = safe
            configuredFormat?.let { pendingBank.set(FilterBank(safe, it)) }
        }
    }

    fun setReplayGainDb(db: Float) { requestedReplayGain = 10.0.pow(db.finite(0f, -120f, 60f) / 20.0) }
    fun latestMeters(): DspMeters = meters

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.channelCount !in 1..32 || inputAudioFormat.sampleRate !in 1..768_000 ||
            inputAudioFormat.encoding !in SUPPORTED_ENCODINGS) throw UnhandledAudioFormatException(inputAudioFormat)
        synchronized(configurationLock) {
            configuredFormat = inputAudioFormat
            pendingBank.set(FilterBank(settings, inputAudioFormat))
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        synchronized(configurationLock) {
            bank = configuredFormat?.let { FilterBank(settings, it) }
            pendingBank.set(null)
        }
        fadingBank = null
        fadeRemaining = 0
        fadeLength = (inputAudioFormat.sampleRate / 100).coerceAtLeast(1)
        frame = DoubleArray(inputAudioFormat.channelCount.coerceAtLeast(0))
        oldFrame = DoubleArray(frame.size)
        replayGain.reset(requestedReplayGain)
        limiterGain = 1.0
        resetMeterWindow()
        meters = DspMeters(processedFrames = frames, clippedSamples = clipped, sampleRate = inputAudioFormat.sampleRate,
            channelCount = inputAudioFormat.channelCount, encoding = inputAudioFormat.encoding)
    }

    override fun onReset() {
        synchronized(configurationLock) { configuredFormat = null; pendingBank.set(null) }
        bank = null
        fadingBank = null
        frame = DoubleArray(0)
        oldFrame = DoubleArray(0)
        frames = 0
        clipped = 0
        meters = DspMeters()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        check(!hasPendingOutput()) { "Consume DSP output before queuing more input" }
        val active = bank ?: return
        // Finish the current crossfade before accepting another bank. Interrupting it with the
        // previous target alone would jump away from the mixed output during rapid edits.
        val replacement = if (fadingBank == null) pendingBank.getAndSet(null) else null
        if (replacement != null && replacement.format == inputAudioFormat) {
            fadingBank = active
            bank = replacement
            fadeRemaining = fadeLength
        }
        val target = requireNotNull(bank)
        val format = inputAudioFormat
        val channelCount = format.channelCount
        val bytesPerFrame = format.bytesPerFrame
        val inputFrames = inputBuffer.remaining() / bytesPerFrame
        if (inputFrames == 0) return
        val output = replaceOutputBuffer(inputFrames * bytesPerFrame)
        val dither16 = target.dither && (format.encoding == C.ENCODING_PCM_16BIT || format.encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN)
        val order = if (format.encoding in BIG_ENDIAN_ENCODINGS) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        inputBuffer.order(order)
        output.order(order)
        replayGain.target(requestedReplayGain, fadeLength)
        repeat(inputFrames) {
            val gain = replayGain.next()
            for (channel in 0 until channelCount) {
                val value = readPcm(inputBuffer, format.encoding) * gain
                frame[channel] = value
                oldFrame[channel] = value
            }
            target.process(frame)
            fadingBank?.let { previous ->
                previous.process(oldFrame)
                val amount = 1.0 - fadeRemaining.toDouble() / fadeLength
                for (channel in 0 until channelCount) frame[channel] = oldFrame[channel] + (frame[channel] - oldFrame[channel]) * amount
                if (--fadeRemaining <= 0) fadingBank = null
            }
            var peak = 0.0
            for (channel in 0 until channelCount) {
                if (!frame[channel].isFinite()) frame[channel] = 0.0
                peak = max(peak, abs(frame[channel]))
            }
            if (target.limiter) {
                val needed = if (peak > target.ceiling) target.ceiling / peak else 1.0
                // Immediate linked attack guarantees the sample ceiling without lookahead/delay.
                limiterGain = if (needed < limiterGain) needed else min(needed, 1.0 - (1.0 - limiterGain) * target.release)
            } else limiterGain = 1.0
            minimumLimiterGain = min(minimumLimiterGain, limiterGain)
            val changed = target.changesSamples || fadingBank != null || gain != 1.0 || limiterGain != 1.0
            for (channel in 0 until channelCount) {
                var value = frame[channel] * limiterGain
                if (value > 1.0 || value < -1.0) clipped++
                value = value.coerceIn(-1.0, 1.0)
                if (dither16 && changed) value += (randomUnit() - randomUnit()) / 32768.0
                val actual = writePcm(output, format.encoding, value)
                if (channel == 0) { leftPeak = max(leftPeak, abs(actual)); leftSquares += actual * actual }
                if (channel == 1) { rightPeak = max(rightPeak, abs(actual)); rightSquares += actual * actual }
            }
            frames++
            meterFrames++
            if (meterFrames >= (format.sampleRate / 20).coerceAtLeast(1)) publishMeters()
        }
        output.flip()
    }

    override fun onQueueEndOfStream() { if (meterFrames > 0) publishMeters() }

    private fun publishMeters() {
        val mono = inputAudioFormat.channelCount == 1
        meters = DspMeters(amplitudeDb(leftPeak), amplitudeDb(if (mono) leftPeak else rightPeak),
            amplitudeDb(sqrt(leftSquares / meterFrames)), amplitudeDb(sqrt((if (mono) leftSquares else rightSquares) / meterFrames)),
            -amplitudeDb(minimumLimiterGain), clipped, frames, inputAudioFormat.sampleRate, inputAudioFormat.channelCount, inputAudioFormat.encoding)
        resetMeterWindow()
    }

    private fun resetMeterWindow() {
        meterFrames = 0; leftPeak = 0.0; rightPeak = 0.0; leftSquares = 0.0; rightSquares = 0.0; minimumLimiterGain = 1.0
    }

    private fun randomUnit(): Double {
        var value = randomState
        value = value xor (value shl 13); value = value xor (value ushr 17); value = value xor (value shl 5)
        randomState = value
        return (value.toLong() and 0xffffffffL) / 4294967296.0
    }

    private class GainRamp {
        private var current = 1.0
        private var target = 1.0
        private var remaining = 0
        fun reset(value: Double) { current = value; target = value; remaining = 0 }
        fun target(value: Double, length: Int) { if (target != value) { target = value; remaining = length } }
        fun next(): Double { if (remaining > 0) { current += (target - current) / remaining; remaining-- }; return current }
    }

    private class FilterBank(val settings: AdvancedAudioSettings, val format: AudioFormat) {
        private val filters: Array<Array<Biquad>>
        private val preamp = if (settings.enabled) 10.0.pow(settings.preampDb / 20.0) else 1.0
        private val width = if (settings.enabled) if (settings.mono) 0.0 else settings.stereoWidth.toDouble() else 1.0
        private val leftGain = if (settings.enabled) 1.0 - settings.balance.coerceAtLeast(0f) else 1.0
        private val rightGain = if (settings.enabled) 1.0 + settings.balance.coerceAtMost(0f) else 1.0
        private val swap = settings.enabled && settings.swapChannels
        val limiter = settings.enabled && settings.limiterEnabled
        val ceiling = 10.0.pow(settings.limiterCeilingDb / 20.0)
        val release = exp(-1.0 / (format.sampleRate * settings.limiterReleaseMs / 1000.0))
        val dither = settings.enabled && settings.ditherEnabled
        val changesSamples: Boolean

        init {
            val bands = mutableListOf<ParametricBand>()
            if (settings.enabled) {
                if (settings.graphicEnabled) {
                    val centers = settings.graphicFrequencies()
                    val q = settings.graphicQ
                    centers.forEachIndexed { index, frequency ->
                        if (frequency < format.sampleRate * .49 && settings.graphicGainsDb[index] != 0f)
                            bands += ParametricBand("graphic-$index", frequencyHz = frequency, gainDb = settings.graphicGainsDb[index], q = q)
                    }
                }
                if (settings.parametricEnabled) bands += settings.parametricBands.filter { it.enabled }
                if (settings.toneEnabled) {
                    bands += ParametricBand("bass", DspFilterType.LowShelf, settings.bassFrequencyHz, settings.bassDb, settings.bassQ)
                    bands += ParametricBand("treble", DspFilterType.HighShelf, settings.trebleFrequencyHz, settings.trebleDb, settings.trebleQ)
                }
            }
            val stages = bands.filter { it.gainDb != 0f || it.type in PASS_FILTERS }.map { it to coefficients(it, format.sampleRate) }
            filters = Array(format.channelCount) { channel ->
                stages.filter { (band, _) -> band.channel == DspChannel.Both ||
                    band.channel == DspChannel.Left && channel == 0 || band.channel == DspChannel.Right && channel == 1 }
                    .map { (_, coefficients) -> Biquad(coefficients) }.toTypedArray()
            }
            changesSamples = preamp != 1.0 || stages.isNotEmpty() || width != 1.0 || leftGain != 1.0 || rightGain != 1.0 || swap
        }

        fun process(values: DoubleArray) {
            for (channel in values.indices) {
                var sample = values[channel] * preamp
                for (filter in filters[channel]) sample = filter.process(sample)
                values[channel] = sample
            }
            if (values.size >= 2) {
                var left = values[0]
                var right = values[1]
                if (width != 1.0) {
                    val mid = (left + right) * .5
                    val side = (left - right) * .5 * width
                    left = mid + side; right = mid - side
                }
                if (swap) { val original = left; left = right; right = original }
                values[0] = left * leftGain
                values[1] = right * rightGain
            }
        }

        fun responseDb(frequency: Float, channel: Int): Float {
            val omega = 2 * PI * frequency.coerceIn(0f, format.sampleRate / 2f) / format.sampleRate
            var gain = preamp * preamp
            for (filter in filters[channel.coerceIn(0, filters.lastIndex)]) gain *= filter.magnitudeSquared(omega)
            return (10 * log10(gain.coerceAtLeast(1e-12))).toFloat()
        }
    }

    private class Biquad(private val c: DoubleArray) {
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0
        fun process(x: Double): Double {
            val raw = c[0] * x + c[1] * x1 + c[2] * x2 - c[3] * y1 - c[4] * y2
            // Zero denormals and guard the state against malformed upstream nonfinite samples.
            val y = if (!raw.isFinite() || abs(raw) < 1e-30) 0.0 else raw
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }

        fun magnitudeSquared(omega: Double): Double {
            val realN = c[0] + c[1] * cos(omega) + c[2] * cos(2 * omega)
            val imaginaryN = -c[1] * sin(omega) - c[2] * sin(2 * omega)
            val realD = 1 + c[3] * cos(omega) + c[4] * cos(2 * omega)
            val imaginaryD = -c[3] * sin(omega) - c[4] * sin(2 * omega)
            return (realN * realN + imaginaryN * imaginaryN) / (realD * realD + imaginaryD * imaginaryD).coerceAtLeast(1e-30)
        }
    }

    companion object {
        /** Actual EQ/preamp magnitude, excluding nonlinear limiter and stereo/ReplayGain controls. */
        fun frequencyResponseDb(settings: AdvancedAudioSettings, frequenciesHz: List<Float>, sampleRate: Int = 48_000,
            channel: Int = 0): List<Float> {
            val filters = FilterBank(settings.sanitized(), AudioFormat(sampleRate.coerceIn(8_000, 768_000), 2, C.ENCODING_PCM_FLOAT))
            return frequenciesHz.map { filters.responseDb(it.finite(0f, 0f, 384_000f), channel) }
        }

        private val PASS_FILTERS = setOf(DspFilterType.LowPass, DspFilterType.HighPass, DspFilterType.Notch)
        private val PCM16_ENCODINGS = setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN)
        private val BIG_ENDIAN_ENCODINGS = setOf(C.ENCODING_PCM_16BIT_BIG_ENDIAN, C.ENCODING_PCM_24BIT_BIG_ENDIAN,
            C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT_BIG_ENDIAN)
        private val SUPPORTED_ENCODINGS = PCM16_ENCODINGS + setOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN,
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT_BIG_ENDIAN)

        private fun amplitudeDb(value: Double): Float = if (value <= 1e-6) -120f else (20.0 * log10(value)).toFloat()

        private fun readPcm(input: ByteBuffer, encoding: Int): Double = when (encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> input.short / 32768.0
            C.ENCODING_PCM_24BIT -> {
                val low = input.get().toInt() and 255; val middle = input.get().toInt() and 255
                (low or (middle shl 8) or (input.get().toInt() shl 16)) / 8388608.0
            }
            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
                val high = input.get().toInt(); val middle = input.get().toInt() and 255
                ((high shl 16) or (middle shl 8) or (input.get().toInt() and 255)) / 8388608.0
            }
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> input.int / 2147483648.0
            else -> input.float.toDouble().let { if (it.isFinite()) it else 0.0 }
        }

        private fun writePcm(output: ByteBuffer, encoding: Int, value: Double): Double = when (encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> {
                val quantized = (value * 32768.0).roundToInt().coerceIn(-32768, 32767)
                output.putShort(quantized.toShort()); quantized / 32768.0
            }
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
                val quantized = (value * 8388608.0).roundToInt().coerceIn(-8388608, 8388607)
                if (encoding == C.ENCODING_PCM_24BIT) {
                    output.put(quantized.toByte()); output.put((quantized shr 8).toByte()); output.put((quantized shr 16).toByte())
                } else { output.put((quantized shr 16).toByte()); output.put((quantized shr 8).toByte()); output.put(quantized.toByte()) }
                quantized / 8388608.0
            }
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
                val quantized = (value * 2147483648.0).roundToLong().coerceIn(-2147483648L, 2147483647L)
                output.putInt(quantized.toInt()); quantized / 2147483648.0
            }
            else -> { val sample = value.toFloat(); output.putFloat(sample); sample.toDouble() }
        }

        private fun coefficients(band: ParametricBand, sampleRate: Int): DoubleArray {
            val frequency = band.frequencyHz.toDouble().coerceIn(min(1.0, sampleRate * .1), sampleRate * .49)
            val omega = 2.0 * PI * frequency / sampleRate
            val cosine = cos(omega); val alpha = sin(omega) / (2.0 * band.q)
            val a = 10.0.pow(band.gainDb / 40.0)
            val beta = 2.0 * sqrt(a) * alpha
            val raw = when (band.type) {
                DspFilterType.Peak -> doubleArrayOf(1 + alpha * a, -2 * cosine, 1 - alpha * a, 1 + alpha / a, -2 * cosine, 1 - alpha / a)
                DspFilterType.LowPass -> doubleArrayOf((1 - cosine) / 2, 1 - cosine, (1 - cosine) / 2, 1 + alpha, -2 * cosine, 1 - alpha)
                DspFilterType.HighPass -> doubleArrayOf((1 + cosine) / 2, -(1 + cosine), (1 + cosine) / 2, 1 + alpha, -2 * cosine, 1 - alpha)
                DspFilterType.Notch -> doubleArrayOf(1.0, -2 * cosine, 1.0, 1 + alpha, -2 * cosine, 1 - alpha)
                DspFilterType.LowShelf -> doubleArrayOf(a * ((a + 1) - (a - 1) * cosine + beta),
                    2 * a * ((a - 1) - (a + 1) * cosine), a * ((a + 1) - (a - 1) * cosine - beta),
                    (a + 1) + (a - 1) * cosine + beta, -2 * ((a - 1) + (a + 1) * cosine), (a + 1) + (a - 1) * cosine - beta)
                DspFilterType.HighShelf -> doubleArrayOf(a * ((a + 1) + (a - 1) * cosine + beta),
                    -2 * a * ((a - 1) + (a + 1) * cosine), a * ((a + 1) + (a - 1) * cosine - beta),
                    (a + 1) - (a - 1) * cosine + beta, 2 * ((a - 1) - (a + 1) * cosine), (a + 1) - (a - 1) * cosine - beta)
            }
            return doubleArrayOf(raw[0] / raw[3], raw[1] / raw[3], raw[2] / raw[3], raw[4] / raw[3], raw[5] / raw[3])
        }
    }
}
