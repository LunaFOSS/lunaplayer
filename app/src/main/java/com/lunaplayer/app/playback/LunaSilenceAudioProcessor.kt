package com.lunaplayer.app.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.pow

/**
 * Frame-aligned silence removal for float and PCM16, with unmodified leading/trailing padding.
 * Short quiet passages are retained byte-for-byte. A multichannel frame is quiet only when every
 * channel is below the threshold. Storage is bounded by the minimum silence duration, never track
 * length. This processor runs before Sonic, so durations and skipped frames refer to source audio.
 */
@UnstableApi
class LunaSilenceAudioProcessor(
    thresholdDb: Float = -50f,
    minimumMs: Int = 200,
    paddingMs: Int = 30,
) : BaseAudioProcessor() {
    private val threshold = 10.0.pow((if (thresholdDb.isFinite()) thresholdDb.coerceIn(-100f, 0f) else -50f) / 20.0)
    private val minimumMs = minimumMs.coerceIn(10, 2000)
    private val paddingMs = paddingMs.coerceIn(0, this.minimumMs / 2)
    private var enabled = false
    private var candidate = ByteArray(0)
    private var tail = ByteArray(0)
    private var candidateBytes = 0
    private var tailStart = 0
    private var skipping = false
    private var frameBytes = 0
    var skippedFrames: Long = 0L
        private set
    var sampleRate: Int = 0
        private set

    /** Only change after the pipeline drains; the sink will then flush the new active processors. */
    fun setEnabled(value: Boolean) { enabled = value }

    override fun isActive(): Boolean = super.isActive() && enabled

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT && inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        val requiredBytes = inputAudioFormat.sampleRate.toLong() * minimumMs / 1000 * inputAudioFormat.bytesPerFrame
        if (inputAudioFormat.sampleRate <= 0 || inputAudioFormat.channelCount <= 0 || requiredBytes > MAX_BUFFER_BYTES) {
            throw AudioProcessor.UnhandledAudioFormatException("Silence lookahead exceeds the bounded buffer", inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        frameBytes = inputAudioFormat.bytesPerFrame
        sampleRate = inputAudioFormat.sampleRate
        if (isActive()) {
            val minimumFrames = (inputAudioFormat.sampleRate.toLong() * minimumMs / 1000).coerceAtLeast(1).toInt()
            val paddingFrames = (inputAudioFormat.sampleRate.toLong() * paddingMs / 1000).toInt().coerceAtMost(minimumFrames / 2)
            if (candidate.size != minimumFrames * frameBytes) candidate = ByteArray(minimumFrames * frameBytes)
            if (tail.size != paddingFrames * frameBytes) tail = ByteArray(paddingFrames * frameBytes)
        }
        candidateBytes = 0
        tailStart = 0
        skipping = false
        skippedFrames = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        check(frameBytes > 0 && inputBuffer.remaining() % frameBytes == 0) { "PCM input must contain complete frames" }
        val inputBytes = minOf(inputBuffer.remaining() / frameBytes, MAX_BATCH_FRAMES) * frameBytes
        val output = replaceOutputBuffer(inputBytes + candidateBytes + if (skipping) tail.size else 0)
        val end = inputBuffer.position() + inputBytes
        while (inputBuffer.position() < end) {
            if (!isQuiet(inputBuffer)) {
                if (skipping) writeTail(output) else output.put(candidate, 0, candidateBytes)
                candidateBytes = 0
                skipping = false
                copyFrame(inputBuffer, output)
            } else if (skipping) {
                if (tail.isNotEmpty()) {
                    inputBuffer.get(tail, tailStart, frameBytes)
                    tailStart = (tailStart + frameBytes) % tail.size
                } else {
                    inputBuffer.position(inputBuffer.position() + frameBytes)
                }
                skippedFrames++
            } else {
                inputBuffer.get(candidate, candidateBytes, frameBytes)
                candidateBytes += frameBytes
                if (candidateBytes == candidate.size) {
                    output.put(candidate, 0, tail.size)
                    candidate.copyInto(tail, 0, candidate.size - tail.size, candidate.size)
                    skippedFrames += (candidate.size - 2 * tail.size) / frameBytes
                    candidateBytes = 0
                    tailStart = 0
                    skipping = true
                }
            }
        }
        output.flip()
    }

    override fun onQueueEndOfStream() {
        val output = replaceOutputBuffer(if (skipping) tail.size else candidateBytes)
        if (skipping) writeTail(output) else output.put(candidate, 0, candidateBytes)
        candidateBytes = 0
        skipping = false
        output.flip()
    }

    override fun onReset() {
        enabled = false
        candidate = ByteArray(0)
        tail = ByteArray(0)
        sampleRate = 0
        skippedFrames = 0
    }

    private fun isQuiet(input: ByteBuffer): Boolean {
        val width = if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        for (channel in 0 until inputAudioFormat.channelCount) {
            val offset = input.position() + channel * width
            val value = if (width == 4) input.getFloat(offset).toDouble() else input.getShort(offset) / 32768.0
            // NaN and infinity must never turn malformed or audible material into skipped time.
            if (!value.isFinite() || abs(value) > threshold) return false
        }
        return true
    }

    private fun copyFrame(input: ByteBuffer, output: ByteBuffer) {
        val previousLimit = input.limit()
        input.limit(input.position() + frameBytes)
        output.put(input)
        input.limit(previousLimit)
    }

    private fun writeTail(output: ByteBuffer) {
        output.put(tail, tailStart, tail.size - tailStart)
        output.put(tail, 0, tailStart)
        tailStart = 0
    }

    private companion object {
        const val MAX_BATCH_FRAMES = 4096
        const val MAX_BUFFER_BYTES = 16 * 1024 * 1024
    }
}
