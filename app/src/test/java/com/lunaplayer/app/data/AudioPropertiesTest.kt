package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Test

class AudioPropertiesTest {
    @Test fun flacPrecisionComesFromStreamInfo() {
        val bytes = ByteArray(42)
        "fLaC".toByteArray().copyInto(bytes)
        bytes[4] = 0x80.toByte(); bytes[7] = 34
        val sampleRate = 96000
        bytes[18] = (sampleRate shr 12).toByte()
        bytes[19] = (sampleRate shr 4).toByte()
        bytes[20] = (((sampleRate and 15) shl 4) or 2 or 1).toByte()
        bytes[21] = (7 shl 4).toByte()
        assertEquals(AudioProperties(96000, 24), parseFlacProperties(bytes))
        assertEquals("FLAC (96/24)", parseFlacProperties(bytes)!!.badge("FLAC"))
        assertNull(parseFlacProperties(bytes.copyOf(12)))
        bytes[4] = 1
        assertNull(parseFlacProperties(bytes))
    }
    @Test fun lossyBadgeDoesNotInventPcmDepth() {
        assertEquals("MP3 (44.1/320)", AudioProperties(44100, bitrate = 320000).badge("MP3"))
        assertEquals("AAC", AudioProperties().badge("AAC"))
    }
}
