package com.lunaplayer.app.data

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.mp3.Mp3Extractor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@androidx.annotation.OptIn(UnstableApi::class)
class PrefixedMp3ExtractorTest {
    @Test fun findsLateFramesAcrossProbeBlocksWithoutConsumingInputOrSearchingInsideTags() {
        val tagLength = 9_610
        val audioStart = tagLength + 26 * 32_768 - 12
        val bytes = ByteArray(audioStart + 4 * FRAME_SIZE)
        writeId3Header(bytes, tagLength - 10)
        // A plausible frame run inside a declared tag must not become the playback start.
        writeFrames(bytes, 100)
        writeFrames(bytes, audioStart)
        val input = input(bytes, knownLength = false)
        val stock = Mp3Extractor()
        assertFalse(stock.sniff(input))
        assertEquals(0L, input.position)
        assertEquals(audioStart, findMp3AudioStart(input))
        assertEquals(0L, input.position)
        assertEquals(0L, input.peekPosition)
    }

    @Test fun rejectsPartialAndIncompatibleFrameRuns() {
        val start = 850_000
        val bytes = ByteArray(start + 4 * FRAME_SIZE)
        writeFrames(bytes, start)
        assertNull(findMp3AudioStart(input(bytes.copyOf(bytes.size - 1))))
        // The fourth header differs from the preceding 48 kHz stream.
        bytes[start + 3 * FRAME_SIZE + 2] = 0xe0.toByte()
        assertNull(findMp3AudioStart(input(bytes)))
        assertNull(findMp3AudioStart(input(byteArrayOf(0x49, 0x44, 0x33))))
    }

    @Test fun refusesOversizedTagsAndDoesNotReadBeyondItsProbeLimit() {
        val beyondLimit = ByteArray(MP3_PROBE_LIMIT + 4 * FRAME_SIZE)
        writeFrames(beyondLimit, MP3_PROBE_LIMIT)
        var read = 0
        assertNull(findMp3AudioStart(input(beyondLimit, knownLength = false) { read += it }))
        assertEquals(MP3_PROBE_LIMIT, read)
        writeId3Header(beyondLimit, MP3_PROBE_LIMIT)
        read = 0
        assertNull(findMp3AudioStart(input(beyondLimit) { read += it }))
        assertEquals(10, read)
    }

    @Test fun validatesId3v24FooterBeforeLookingForAudio() {
        val audioStart = 850_000
        val bytes = ByteArray(audioStart + 4 * FRAME_SIZE)
        writeId3Header(bytes, 0)
        bytes[3] = 4
        bytes[5] = 0x10
        bytes.copyInto(bytes, 10, 0, 10)
        bytes[10] = '3'.code.toByte()
        bytes[12] = 'I'.code.toByte()
        writeFrames(bytes, audioStart)
        assertEquals(audioStart, findMp3AudioStart(input(bytes)))
        bytes[10] = 'I'.code.toByte()
        assertNull(findMp3AudioStart(input(bytes)))
    }

    private fun input(bytes: ByteArray, knownLength: Boolean = true, onRead: (Int) -> Unit = {}): DefaultExtractorInput {
        var position = 0
        return DefaultExtractorInput(DataReader { buffer, offset, length ->
            if (position == bytes.size) return@DataReader C.RESULT_END_OF_INPUT
            val count = minOf(length, bytes.size - position, 1_027)
            bytes.copyInto(buffer, offset, position, position + count)
            position += count
            onRead(count)
            count
        }, 0, if (knownLength) bytes.size.toLong() else C.LENGTH_UNSET.toLong())
    }

    private fun writeId3Header(bytes: ByteArray, size: Int) {
        byteArrayOf(0x49, 0x44, 0x33, 3, 0, 0).copyInto(bytes)
        for (index in 0..3) bytes[6 + index] = ((size shr (21 - 7 * index)) and 0x7f).toByte()
    }

    private fun writeFrames(bytes: ByteArray, position: Int) {
        val header = byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0xe4.toByte(), 0x44)
        repeat(4) { header.copyInto(bytes, position + FRAME_SIZE * it) }
    }

    private companion object { const val FRAME_SIZE = 960 }
}
