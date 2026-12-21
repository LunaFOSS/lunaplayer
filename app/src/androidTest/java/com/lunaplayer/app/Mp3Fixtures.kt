package com.lunaplayer.app

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.ceil

/**
 * Repeat complete MPEG-1 Layer III frames and return the resulting duration in milliseconds.
 * Strip ID3 and Info/Xing first so players measure the entire file. Each repetition must
 * begin with an independent frame because MP3 can use data from the preceding frame.
 */
internal fun writeRepeatedMp3(source: ByteArray, file: File, minimumSeconds: Int): Long {
    var offset = 0
    if (source.copyOfRange(0, 3).toString(Charsets.US_ASCII) == "ID3") {
        var size = 0
        for (index in 6..9) size = (size shl 7) or (source[index].toInt() and 0x7f)
        offset = 10 + size + if (source[5].toInt() and 0x10 != 0) 10 else 0
    }
    val encoded = ByteArrayOutputStream()
    var frames = 0
    var sampleRate = 0
    val bitrates = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    while (offset + 4 <= source.size) {
        val header = ((source[offset].toInt() and 255) shl 24) or ((source[offset + 1].toInt() and 255) shl 16) or
            ((source[offset + 2].toInt() and 255) shl 8) or (source[offset + 3].toInt() and 255)
        check(header ushr 21 == 0x7ff && (header ushr 19) and 3 == 3 && (header ushr 17) and 3 == 1)
        check((header ushr 16) and 1 == 1) { "Fixture must not use CRC" }
        val rate = intArrayOf(44_100, 48_000, 32_000)[(header ushr 10) and 3]
        if (sampleRate == 0) sampleRate = rate else check(sampleRate == rate)
        val bitRate = bitrates[(header ushr 12) and 15] * 1000
        check(bitRate > 0)
        val size = 144 * bitRate / sampleRate + ((header ushr 9) and 1)
        check(offset + size <= source.size)
        val sideInfo = if ((header ushr 6) and 3 == 3) 17 else 32
        val signature = source.copyOfRange(offset + 4 + sideInfo, offset + 8 + sideInfo).toString(Charsets.US_ASCII)
        if (signature != "Info" && signature != "Xing") {
            if (frames == 0) {
                val reservoir = ((source[offset + 4].toInt() and 255) shl 1) or ((source[offset + 5].toInt() and 255) ushr 7)
                check(reservoir == 0) { "First retained frame must decode independently" }
            }
            encoded.write(source, offset, size)
            frames++
        }
        offset += size
    }
    check(offset == source.size && frames > 0)
    val repetitions = ceil(minimumSeconds.toDouble() * sampleRate / (frames * 1152)).toInt()
    val data = encoded.toByteArray()
    file.outputStream().buffered(64 * 1024).use { output -> repeat(repetitions) { output.write(data) } }
    return frames * 1152L * repetitions * 1000 / sampleRate
}
