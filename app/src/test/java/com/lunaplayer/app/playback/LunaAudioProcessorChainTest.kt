package com.lunaplayer.app.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.LunaAudioSink
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LunaAudioProcessorChainTest {
    @Test fun ownedSinkIncludesCustomChainForDecoded16AndHighResolutionFloat() {
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_FLOAT)) {
            val probe = ProbeProcessor()
            val sink = LunaAudioSink.Builder(ApplicationProvider.getApplicationContext())
                .setEnableFloatOutput(true)
                .setAudioProcessorChain(LunaAudioProcessorChain(probe, outputSampleRate = 96_000))
                .build()
            sink.configure(AudioSink.AudioSinkConfig.Builder(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(encoding).setSampleRate(48_000).setChannelCount(2).build()).build())
            assertEquals(C.ENCODING_PCM_FLOAT, probe.configured?.encoding)
            assertEquals(96_000, probe.configured?.sampleRate)
            // Float output must keep speed and pitch processing in the audio chain.
            val parametersAllowed = LunaAudioSink::class.java.getDeclaredMethod("shouldApplyAudioProcessorPlaybackParameters")
                .apply { isAccessible = true }.invoke(sink) as Boolean
            assertTrue(parametersAllowed)
            sink.reset()
        }
    }

    @Test fun floatPathPreservesSignalsBelowOne16BitStep() {
        val chain = LunaAudioProcessorChain(ProbeProcessor())
        val pipeline = pipeline(chain, rate = 48_000, channels = 1)
        val samples = floatArrayOf(.000001f, -.000002f, .00001f, -.00002f)
        val result = process(pipeline, floats(samples)).asFloatBuffer()
        val actual = FloatArray(result.remaining()).also(result::get)
        assertArrayEquals(samples, actual, 0f)
    }

    @Test fun sonicChangesFloatTempoAndSampleRateWithMediaClockMapping() {
        val chain = LunaAudioProcessorChain(ProbeProcessor(), outputSampleRate = 96_000)
        chain.applyPlaybackParameters(PlaybackParameters(1.5f, 1f))
        val pipeline = pipeline(chain, rate = 48_000, channels = 1)
        val samples = FloatArray(48_000) { (.3 * sin(2 * PI * 440 * it / 48_000)).toFloat() }
        val outputFrames = process(pipeline, floats(samples)).remaining() / 4
        assertEquals(96_000, pipeline.outputAudioFormat.sampleRate)
        assertEquals(C.ENCODING_PCM_FLOAT, pipeline.outputAudioFormat.encoding)
        assertEquals(64_000.0, outputFrames.toDouble(), 120.0)
        assertEquals(1_000_000.0, chain.getMediaDuration(outputFrames * 1_000_000L / 96_000).toDouble(), 3_000.0)
    }

    @Test fun skipSilenceScalesRemovedFramesForResampledNativeClock() {
        val chain = LunaAudioProcessorChain(ProbeProcessor(), outputSampleRate = 96_000,
            silenceMinMs = 100, silencePaddingMs = 10)
        chain.applySkipSilenceEnabled(true)
        val pipeline = pipeline(chain, rate = 48_000, channels = 1)
        val samples = FloatArray(48_000) { if (it < 12_000 || it >= 36_000) .25f else 0f }
        val outputFrames = process(pipeline, floats(samples)).remaining() / 4
        assertEquals(46_080L, chain.getSkippedOutputFrameCount()) // 480 ms skipped, expressed at 96 kHz.
        val playedMediaUs = chain.getMediaDuration(outputFrames * 1_000_000L / 96_000)
        val skippedMediaUs = chain.getSkippedOutputFrameCount() * 1_000_000L / 96_000
        assertEquals(1_000_000.0, (playedMediaUs + skippedMediaUs).toDouble(), 3_000.0)
    }

    @Test fun silenceAcrossChunksKeepsShortPausesBothChannelsAndTrailingPadding() {
        for (float in listOf(true, false)) {
            val processor = LunaSilenceAudioProcessor(thresholdDb = -60f, minimumMs = 100, paddingMs = 10)
            processor.setEnabled(true)
            val encoding = if (float) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
            val pipeline = AudioProcessingPipeline(ImmutableList.of(processor))
            pipeline.configure(AudioProcessor.AudioFormat(1000, 2, encoding))
            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
            // The right channel alone is audible. The short 50-frame pause must survive intact.
            val samples = FloatArray(350 * 2) { index ->
                val frame = index / 2
                if ((frame < 50 || frame in 100 until 150) && index % 2 == 1) .5f else 0f
            }
            val input = if (float) floats(samples) else ByteBuffer.allocateDirect(samples.size * 2)
                .order(ByteOrder.nativeOrder()).apply { samples.forEach { putShort((it * 32768).toInt().toShort()) }; flip() }
            val bytesPerFrame = if (float) 8 else 4
            val output = process(pipeline, input, chunkBytes = 37 * bytesPerFrame)
            assertEquals(170, output.remaining() / bytesPerFrame)
            assertEquals(180L, processor.skippedFrames)
            val expected = if (float) floats(samples.copyOf(170 * 2)) else ByteBuffer.allocateDirect(170 * 4)
                .order(ByteOrder.nativeOrder()).apply { samples.take(170 * 2).forEach { putShort((it * 32768).toInt().toShort()) }; flip() }
            assertEquals(expected, output)
        }
    }

    @Test fun finalQuantizerClipsAndSanitizesWithoutIntegerWraparound() {
        val processor = PcmOutputAudioProcessor(outputFloat = false)
        val pipeline = AudioProcessingPipeline(ImmutableList.of(processor))
        pipeline.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_FLOAT))
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val result = process(pipeline, floats(floatArrayOf(-2f, -1f, -.5f, 0f, .5f, 1f, 2f, Float.NaN,
            Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY))).asShortBuffer()
        val actual = ShortArray(result.remaining()).also(result::get)
        assertArrayEquals(shortArrayOf(-32768, -32768, -16384, 0, 16384, 32767, 32767, 0, -32768, 32767), actual)
    }

    @Test fun tpdfDitherIsBoundedAndFloatOutputDoesNotAddNoise() {
        val chain = LunaAudioProcessorChain(ProbeProcessor(), outputFloat = false)
        chain.setDitherEnabled(true)
        val pipeline = pipeline(chain, 48_000, 1)
        val samples = process(pipeline, floats(FloatArray(48_000))).asShortBuffer()
        val counts = IntArray(3)
        while (samples.hasRemaining()) {
            val sample = samples.get().toInt()
            assertTrue(sample in -1..1)
            counts[sample + 1]++
        }
        assertTrue(counts[0] > 4000 && counts[2] > 4000)
        assertTrue(kotlin.math.abs(counts[0] - counts[2]) < 1000)
        val floatChain = LunaAudioProcessorChain(ProbeProcessor(), outputFloat = true)
        floatChain.setDitherEnabled(true)
        val unchanged = process(pipeline(floatChain, 48_000, 1), floats(FloatArray(100)))
        while (unchanged.hasRemaining()) assertEquals(0f, unchanged.float, 0f)
    }

    @Test fun disablingSilenceAfterDrainPreservesEveryFrameAndResetsAccounting() {
        val chain = LunaAudioProcessorChain(ProbeProcessor(), silenceMinMs = 100, silencePaddingMs = 0)
        chain.applySkipSilenceEnabled(true)
        val pipeline = pipeline(chain, 1000, 1)
        assertEquals(0, process(pipeline, floats(FloatArray(200))).remaining())
        assertEquals(200L, chain.getSkippedOutputFrameCount())
        chain.applySkipSilenceEnabled(false)
        pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
        assertEquals(200 * 4, process(pipeline, floats(FloatArray(200))).remaining())
        assertEquals(0L, chain.getSkippedOutputFrameCount())
    }

    private fun pipeline(chain: LunaAudioProcessorChain, rate: Int, channels: Int): AudioProcessingPipeline =
        AudioProcessingPipeline(ImmutableList.copyOf(chain.getAudioProcessors())).apply {
            configure(AudioProcessor.AudioFormat(rate, channels, C.ENCODING_PCM_FLOAT))
            flush(AudioProcessor.StreamMetadata.DEFAULT)
        }

    private fun floats(values: FloatArray): ByteBuffer = ByteBuffer.allocateDirect(values.size * 4)
        .order(ByteOrder.nativeOrder()).apply { values.forEach(::putFloat); flip() }

    private fun process(pipeline: AudioProcessingPipeline, input: ByteBuffer, chunkBytes: Int = 4096): ByteBuffer {
        val result = ByteArrayOutputStream()
        fun collect() {
            val output = pipeline.output
            val bytes = ByteArray(output.remaining())
            output.get(bytes)
            result.write(bytes)
        }
        var iterations = 0
        while (input.hasRemaining()) {
            check(iterations++ < 100_000) { "Pipeline stopped consuming input" }
            val limit = input.limit()
            input.limit(minOf(input.position() + chunkBytes, limit))
            pipeline.queueInput(input)
            input.limit(limit)
            collect()
        }
        pipeline.queueEndOfStream()
        while (!pipeline.isEnded) {
            check(iterations++ < 100_000) { "Pipeline stopped draining" }
            collect()
        }
        return ByteBuffer.wrap(result.toByteArray()).order(ByteOrder.nativeOrder())
    }

    private class ProbeProcessor : BaseAudioProcessor() {
        var configured: AudioProcessor.AudioFormat? = null
        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            configured = inputAudioFormat
            return inputAudioFormat
        }
        override fun queueInput(inputBuffer: ByteBuffer) {
            if (!inputBuffer.hasRemaining()) return
            replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
        }
    }
}
