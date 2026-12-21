package com.lunaplayer.app.data

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Display-only recovery for Android metadata containing UTF-8 bytes decoded as Latin-1.
 *
 * Ordinary Unicode is left alone. A candidate must contain an otherwise non-printing C1
 * control and must be an exact, valid UTF-8 round trip. Raw embedded tags never use this
 * function, so inspecting or saving an unrelated field cannot rewrite the stored text.
 */
object MetadataText {
    fun display(value: String): String {
        if (value.none { it.code in 0x80..0x9f }) return value
        val result = StringBuilder(value.length)
        var offset = 0
        while (offset < value.length) {
            if (value[offset].code !in 0x80..0xff) {
                result.append(value[offset++])
                continue
            }
            val start = offset
            while (offset < value.length && value[offset].code in 0x80..0xff) offset++
            val candidate = value.substring(start, offset)
            val decoded = if (candidate.any { it.code in 0x80..0x9f }) runCatching {
                val bytes = candidate.toByteArray(Charsets.ISO_8859_1)
                val text = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString()
                text.takeIf { it.none(Char::isISOControl) && it.toByteArray(Charsets.UTF_8).contentEquals(bytes) }
            }.getOrNull() else null
            result.append(decoded ?: candidate)
        }
        return result.toString()
    }
}
