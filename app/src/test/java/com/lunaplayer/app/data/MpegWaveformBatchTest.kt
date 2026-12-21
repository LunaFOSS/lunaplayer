package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Test

class MpegWaveformBatchTest {
    private val stereo44100 = 0xfffb9000.toInt()

    @Test fun bitrateAndPaddingChangesKeepCompleteVbrFramesInOneBatch() {
        assertTrue(compatibleMpegFrames(stereo44100, stereo44100 xor (7 shl 12)))
        assertTrue(compatibleMpegFrames(stereo44100, stereo44100 xor (1 shl 9)))
        assertTrue(compatibleMpegFrames(stereo44100, stereo44100 xor (1 shl 16))) // CRC protection.
    }

    @Test fun sampleRateChannelLayoutAndMpegVersionChangesStartANewBatch() {
        assertFalse(compatibleMpegFrames(stereo44100, stereo44100 xor (1 shl 10)))
        assertFalse(compatibleMpegFrames(stereo44100, stereo44100 or (3 shl 6)))
        assertFalse(compatibleMpegFrames(stereo44100, stereo44100 xor (1 shl 19)))
        assertFalse(compatibleMpegFrames(stereo44100, stereo44100 xor (1 shl 17)))
        assertFalse(compatibleMpegFrames(stereo44100, 0))
    }
}
