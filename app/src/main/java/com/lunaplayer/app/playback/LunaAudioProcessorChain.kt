package com.lunaplayer.app.playback

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util

/**
 * Per-player processor instances; never share a chain between decks. The owned sink converts decoded
 * PCM to float, trims encoder padding, and applies its channel map before entering this chain.
 * Output format/rate and silence detection settings take effect on sink configuration, so changing
 * them requires a controlled reconfiguration. Live DSP, dither and transport parameters do not.
 */
@UnstableApi
class LunaAudioProcessorChain(
    dsp: AudioProcessor,
    private val outputSampleRate: Int = 0,
    outputFloat: Boolean = true,
    silenceThresholdDb: Float = -50f,
    silenceMinMs: Int = 200,
    silencePaddingMs: Int = 30,
) : AudioProcessorChain {
    private val silence = LunaSilenceAudioProcessor(silenceThresholdDb, silenceMinMs, silencePaddingMs)
    private val sonic = SonicAudioProcessor()
    private val output = PcmOutputAudioProcessor(outputFloat)
    private val processors = arrayOf<AudioProcessor>(silence, sonic, dsp, output)

    init {
        require(outputSampleRate in SUPPORTED_OUTPUT_SAMPLE_RATES) { "Unsupported requested sample rate: $outputSampleRate" }
        sonic.setOutputSampleRateHz(if (outputSampleRate == 0) SonicAudioProcessor.SAMPLE_RATE_NO_CHANGE else outputSampleRate)
    }

    fun setDitherEnabled(enabled: Boolean) = output.setDitherEnabled(enabled)

    override fun getAudioProcessors(): Array<AudioProcessor> = processors.copyOf()

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        sonic.setSpeed(playbackParameters.speed)
        sonic.setPitch(playbackParameters.pitch)
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean {
        silence.setEnabled(skipSilenceEnabled)
        return skipSilenceEnabled
    }

    override fun getMediaDuration(playoutDuration: Long): Long =
        if (sonic.isActive) sonic.getMediaDuration(playoutDuration) else playoutDuration

    override fun getSkippedOutputFrameCount(): Long {
        val sourceRate = silence.sampleRate
        // The sink adds these frames AFTER converting played duration back to media time. Silence
        // is measured before Sonic, so scale sample rate only, never the playback-speed factor.
        return if (outputSampleRate == 0 || sourceRate <= 0 || outputSampleRate == sourceRate) silence.skippedFrames
        else Util.scaleLargeTimestamp(silence.skippedFrames, outputSampleRate.toLong(), sourceRate.toLong())
    }

    companion object {
        val SUPPORTED_OUTPUT_SAMPLE_RATES = setOf(0, 44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
    }
}
