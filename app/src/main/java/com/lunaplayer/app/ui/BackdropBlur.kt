package com.lunaplayer.app.ui

import android.graphics.Bitmap

/** Bounded separable blur, also available before Android 12. Call on a worker dispatcher. */
internal fun blurredBackdrop(source: Bitmap, amount: Int): Bitmap {
    val scale = minOf(1f, 256f / maxOf(source.width, source.height))
    val width = (source.width * scale).toInt().coerceAtLeast(1)
    val height = (source.height * scale).toInt().coerceAtLeast(1)
    val small = Bitmap.createScaledBitmap(source, width, height, true)
    val pixels = IntArray(width * height)
    small.getPixels(pixels, 0, width, 0, 0, width, height)
    if (small !== source) small.recycle()
    val scratch = IntArray(pixels.size)
    val radius = (amount / 3).coerceIn(1, 16)
    fun pass(input: IntArray, output: IntArray, horizontal: Boolean) {
        val count = if (horizontal) height else width
        val length = if (horizontal) width else height
        fun index(line: Int, pos: Int) = if (horizontal) line * width + pos else pos * width + line
        val divisor = radius * 2 + 1
        repeat(count) { line ->
            var red = 0; var green = 0; var blue = 0
            for (offset in -radius..radius) {
                val pixel = input[index(line, offset.coerceIn(0, length - 1))]
                red += pixel ushr 16 and 255; green += pixel ushr 8 and 255; blue += pixel and 255
            }
            repeat(length) { position ->
                output[index(line, position)] = (255 shl 24) or ((red / divisor) shl 16) or
                    ((green / divisor) shl 8) or (blue / divisor)
                val removed = input[index(line, (position - radius).coerceIn(0, length - 1))]
                val added = input[index(line, (position + radius + 1).coerceIn(0, length - 1))]
                red += (added ushr 16 and 255) - (removed ushr 16 and 255)
                green += (added ushr 8 and 255) - (removed ushr 8 and 255)
                blue += (added and 255) - (removed and 255)
            }
        }
    }
    repeat(3) { pass(pixels, scratch, true); pass(scratch, pixels, false) }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}
