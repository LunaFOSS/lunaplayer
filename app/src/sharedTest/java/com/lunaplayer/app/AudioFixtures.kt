package com.lunaplayer.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.lunaplayer.app.data.Track
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Test-only PCM files. Not bundled in the application. */
object AudioFixtures {
    fun tracks(context: Context): List<Track> = listOf("First track", "Second track").mapIndexed { index, title ->
        val file = File(context.cacheDir, "audio-fixture-$index.wav")
        val sampleRate = 8_000
        val durationSeconds = 30
        val pcm = ByteArray(sampleRate * durationSeconds * 2)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size).array()
        file.outputStream().use { it.write(header); it.write(pcm) }
        Track(id = "test:$index", uri = file.toURI().toString(), title = title,
            artist = "Test artist", album = "Test album", genre = "Test genre", composer = "Test composer",
            durationMs = durationSeconds * 1000L, trackNumber = index + 1, mimeType = "audio/wav",
            fileName = file.name, folder = "Test files", size = file.length(),
            artworkUri = artwork(context).toURI().toString())
    }

    private fun artwork(context: Context): File {
        val file = File(context.cacheDir, "test-cover.png")
        if (!file.exists()) {
            val bitmap = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.rgb(35, 71, 83))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = Color.rgb(156, 193, 186)
            canvas.drawCircle(325f, 278f, 188f, paint)
            paint.color = Color.rgb(227, 171, 115)
            canvas.drawRect(86f, 367f, 554f, 420f, paint)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        return file
    }
}
