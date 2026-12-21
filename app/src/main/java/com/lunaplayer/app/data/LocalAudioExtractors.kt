package com.lunaplayer.app.data

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.MpegAudioUtil
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mp3.Mp3Extractor
import java.io.EOFException

/** Keep Media3's normal format selection first. Only failed local opens get the longer MP3 probe. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalAudioExtractors(
    private val standard: DefaultExtractorsFactory = DefaultExtractorsFactory(),
) : ExtractorsFactory by standard {
    override fun createExtractors(): Array<Extractor> = standard.createExtractors()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val extractors = standard.createExtractors(uri, responseHeaders)
        if (uri.scheme != "file" && uri.scheme != "content") return extractors
        val mp3 = extractors.firstOrNull { it is Mp3Extractor } as? Mp3Extractor ?: return extractors
        // Reuse the normal MP3 probe's parsed ID3/gapless metadata when the audio starts late.
        return extractors + PrefixedMp3Extractor(mp3)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class PrefixedMp3Extractor(private val mp3: Mp3Extractor) : Extractor by mp3 {
    private var audioStart = 0

    override fun sniff(input: ExtractorInput): Boolean {
        audioStart = findMp3AudioStart(input) ?: return false
        return true
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        // Keep the original byte coordinate system for the seek map and subsequent opens.
        if (input.position < audioStart) input.skipFully(audioStart - input.position.toInt())
        return mp3.read(input, seekPosition)
    }
}

internal const val MP3_PROBE_LIMIT = 1024 * 1024
private const val ID3_HEADER_SIZE = 10
private const val MAX_LEADING_TAGS = 8
private const val REQUIRED_FRAMES = 4
private const val MPEG_STREAM_MASK = 0xfffe0c00.toInt() // Sync, version, layer and sample rate.
private const val LAYER_BITS = 0x00060000
private const val LAYER_III = 0x00020000

/** Peek only, and require four complete consecutive Layer III frames. Moving in blocks avoids
 * issuing a peek per byte of padding. The overlap permits frames spanning a block boundary. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun findMp3AudioStart(input: ExtractorInput): Int? {
    if (input.position != 0L) return null
    input.resetPeekPosition()
    try {
        val start = skipId3Tags(input) ?: return null
        val overlap = REQUIRED_FRAMES * MpegAudioUtil.MAX_FRAME_SIZE_BYTES - 1
        val buffer = ByteArray(32 * 1024 + overlap)
        var base = start
        var size = 0
        while (base + size < MP3_PROBE_LIMIT) {
            val end = minOf(buffer.size, MP3_PROBE_LIMIT - base)
            while (size < end) {
                val read = input.peek(buffer, size, end - size)
                if (read <= 0) break
                size += read
            }
            val lastBlock = size < buffer.size || base + size == MP3_PROBE_LIMIT
            val candidates = if (lastBlock) size - 3 else size - overlap
            for (offset in 0 until candidates) {
                if (buffer[offset] == 0xff.toByte() && hasMp3FrameRun(buffer, offset, size)) return base + offset
            }
            if (lastBlock) break
            buffer.copyInto(buffer, 0, candidates, size)
            base += candidates
            size -= candidates
        }
        return null
    } catch (_: EOFException) {
        return null
    } finally {
        input.resetPeekPosition()
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun skipId3Tags(input: ExtractorInput): Int? {
    val header = ByteArray(ID3_HEADER_SIZE)
    var start = 0
    var tags = 0
    while (start <= MP3_PROBE_LIMIT - ID3_HEADER_SIZE) {
        if (!input.peekFully(header, 0, header.size, true)) return null
        if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
            input.resetPeekPosition()
            input.advancePeekPosition(start)
            return start
        }
        if (tags++ == MAX_LEADING_TAGS || !validId3Header(header)) return null
        var payload = 0
        for (index in 6..9) {
            val digit = header[index].toInt()
            if (digit < 0) return null
            payload = (payload shl 7) or digit
        }
        val footer = if (header[3].toInt() == 4 && header[5].toInt() and 0x10 != 0) ID3_HEADER_SIZE else 0
        val tagEnd = start + ID3_HEADER_SIZE + payload + footer
        if (tagEnd >= MP3_PROBE_LIMIT) return null
        input.advancePeekPosition(payload)
        if (footer != 0) {
            val bytes = ByteArray(ID3_HEADER_SIZE)
            input.peekFully(bytes, 0, bytes.size)
            if (bytes[0] != '3'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != 'I'.code.toByte() ||
                (3 until bytes.size).any { bytes[it] != header[it] }) return null
        }
        start = tagEnd
    }
    return null
}

private fun validId3Header(header: ByteArray): Boolean {
    val allowedFlags = when (header[3].toInt()) {
        2 -> 0xc0
        3 -> 0xe0
        4 -> 0xf0
        else -> return false
    }
    return header[4] != 0xff.toByte() && (header[5].toInt() and 0xff and allowedFlags.inv()) == 0
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun hasMp3FrameRun(bytes: ByteArray, start: Int, size: Int): Boolean {
    val stream = headerAt(bytes, start) and MPEG_STREAM_MASK
    var offset = start
    repeat(REQUIRED_FRAMES) {
        if (offset > size - 4) return false
        val header = headerAt(bytes, offset)
        if ((header and MPEG_STREAM_MASK) != stream || (header and LAYER_BITS) != LAYER_III) return false
        val frameSize = MpegAudioUtil.getFrameSize(header)
        if (frameSize <= 0 || frameSize > size - offset) return false
        offset += frameSize
    }
    return true
}

private fun headerAt(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xff) shl 24) or
        ((bytes[offset + 1].toInt() and 0xff) shl 16) or
        ((bytes[offset + 2].toInt() and 0xff) shl 8) or (bytes[offset + 3].toInt() and 0xff)
