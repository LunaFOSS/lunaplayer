package com.lunaplayer.app.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.LunaAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

@androidx.annotation.OptIn(UnstableApi::class)
internal class LunaRenderersFactory(
    context: Context,
    private val options: PlaybackOptions,
    private val chain: LunaAudioProcessorChain,
    private val handler: Handler,
    private val decoded: (Format) -> Unit,
    private val route: (AudioDeviceInfo?) -> Unit,
) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
        setEnableAudioOutputPlaybackParameters(false)
        if (options.preferSoftwareDecoder) setMediaCodecSelector { mime, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
        }
    }

    @Suppress("DEPRECATION")
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParameters: Boolean): AudioSink {
        val sink = LunaAudioSink.Builder(context).setEnableFloatOutput(true)
            .setEnableAudioOutputPlaybackParameters(false).setAudioProcessorChain(chain)
            .setAudioTrackBufferSizeProvider(DefaultAudioTrackBufferSizeProvider.Builder()
                .setTargetPcmBufferDurationUs(options.bufferMs * 1000).build())
            .setAudioTrackProvider { config, attributes, sessionId, trackContext ->
                DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, sessionId, trackContext).also { track ->
                    track.addOnRoutingChangedListener({ audio -> route(audio.routedDevice) }, handler)
                    handler.post { route(track.routedDevice) }
                }
            }.build()
        return object : ForwardingAudioSink(sink) {
            override fun configure(audioSinkConfig: AudioSinkConfig) {
                handler.post { decoded(audioSinkConfig.format) }
                super.configure(audioSinkConfig)
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun pcmLabel(encoding: Int): String = when (encoding) {
    C.ENCODING_PCM_8BIT -> "PCM 8-bit"
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> "PCM 16-bit"
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> "PCM 24-bit"
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> "PCM 32-bit"
    C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT_BIG_ENDIAN -> "PCM float32"
    C.ENCODING_PCM_DOUBLE, C.ENCODING_PCM_DOUBLE_BIG_ENDIAN -> "PCM float64"
    else -> "Encoding $encoding"
}
