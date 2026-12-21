package com.lunaplayer.app.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Final output conversion. PCM16 quantization happens after resampling and all DSP, exactly once. */
@UnstableApi
class PcmOutputAudioProcessor(private val outputFloat: Boolean = true) : BaseAudioProcessor() {
    @Volatile private var ditherEnabled = false
    private var randomState = 0x13579bdf

    /** TPDF is only applied while converting float to integer; float output is never dithered. */
    fun setDitherEnabled(enabled: Boolean) { ditherEnabled = enabled }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT && inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        val encoding = if (outputFloat) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
        return if (encoding == inputAudioFormat.encoding) AudioProcessor.AudioFormat.NOT_SET
        else AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, inputAudioFormat.channelCount, encoding)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val floatInput = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val sampleBytes = if (floatInput) 4 else 2
        check(inputBuffer.remaining() % inputAudioFormat.bytesPerFrame == 0) { "PCM input must contain complete frames" }
        val samples = minOf(inputBuffer.remaining() / sampleBytes, 32_768 / inputAudioFormat.channelCount * inputAudioFormat.channelCount)
        val output = replaceOutputBuffer(samples * if (outputFloat) 4 else 2)
        val dither = ditherEnabled
        repeat(samples) {
            if (outputFloat) {
                output.putFloat(inputBuffer.short / 32768f)
            } else {
                val sample = inputBuffer.float
                val bounded = when {
                    sample.isNaN() -> 0.0
                    sample <= -1f -> -32768.0
                    sample >= 1f -> 32767.0
                    else -> sample.toDouble() * 32768.0
                }
                val noise = if (dither) uniform() - uniform() else 0.0
                output.putShort((bounded + noise).roundToInt().coerceIn(-32768, 32767).toShort())
            }
        }
        output.flip()
    }

    private fun uniform(): Double {
        var next = randomState
        next = next xor (next shl 13)
        next = next xor (next ushr 17)
        next = next xor (next shl 5)
        randomState = next
        return (next ushr 8) / 16_777_216.0
    }
}
