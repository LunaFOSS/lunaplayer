package com.lunaplayer.app

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.WaveformRepository
import com.lunaplayer.app.playback.PlaybackState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class PaddedMp3RuntimeTest {
    @Test fun oversizedLeadingPaddingImportsDecodesSeeksAndKeepsQueueOrder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        checkRequestedBuild()
        val directory = File(context.filesDir, "imports").apply { mkdirs() }
        val source = File.createTempFile("padded-mp3-runtime-", ".mp3", directory)
        var importedCopy: File? = null
        try {
            instrumentation.context.assets.open("waveforms/dynamics-44100-no-xing.mp3").use { input ->
                writePaddedFixture(input.readBytes(), source)
            }
            val before = digest(source)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", source)
            val imported = runBlocking { LibraryRepository(context).importUris(listOf(uri)).single() }
            importedCopy = File(requireNotNull(Uri.parse(imported.uri).path))
            assertTrue("Import preserves the exact encoded file bytes", before.contentEquals(digest(importedCopy)))

            val contentTrack = imported.copy(id = "padded-mp3-content", uri = uri.toString())
            val next = Track("padded-mp3-next", "content://com.lunaplayer.app.test.playback/track1.wav",
                "Normal WAV fixture", durationMs = 24_000, mimeType = "audio/wav", fileName = "track1.wav")
            val queue = listOf(imported, contentTrack, next)
            val expectedDuration = 8_046L
            val expectedRate = 44_100
            val seekTo = 4_500L
            assertEquals("audio/mpeg", imported.mimeType)
            assertTrue("Import duration must exclude the leading padding: ${imported.durationMs}ms",
                abs(imported.durationMs - expectedDuration) < 350)
            assertEquals("Padded MP3 fixture", imported.title)
            assertEquals("Luna instrumentation", imported.artist)
            val waveform = runBlocking {
                withTimeout(25_000) { WaveformRepository(context).load(imported) }
            }
            assertNotNull("The waveform decoder must also find the audio after the padding", waveform)
            val analysis = requireNotNull(waveform)
            assertTrue(analysis.complete)
            assertTrue(analysis.peaks.any { it > .1f })
            assertTrue(abs(analysis.durationUs / 1000 - expectedDuration) < 350)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                lateinit var model: LunaViewModel
                activity.onActivity { model = ViewModelProvider(it)[LunaViewModel::class.java] }
                await(model, "controller connection") { it.connected }
                try {
                    activity.onActivity {
                        model.player.resetSound()
                        model.player.setShuffle(false)
                        model.player.play(queue, 0)
                    }
                    val decoded = await(model, "decoded imported MP3") {
                        it.currentTrack?.id == imported.id && it.isPlaying && it.positionMs >= 350 &&
                            it.audioPath.sourceMime == "audio/mpeg" && it.audioPath.sourceRate == expectedRate &&
                            it.audioPath.dspFrames > 0
                    }
                    assertTrue("Duration must exclude the leading padding: ${decoded.durationMs}ms",
                        abs(decoded.durationMs - expectedDuration) < 350)
                    assertEquals(queue.map { it.id }, decoded.queue.map { it.id })
                    assertNull(decoded.error)

                    activity.onActivity { model.player.togglePlayPause() }
                    val paused = await(model, "paused MP3") { !it.isPlaying && !it.playWhenReady }
                    SystemClock.sleep(400)
                    assertTrue("The paused native clock must stay still",
                        abs(model.player.state.value.positionMs - paused.positionMs) < 120)
                    activity.onActivity { model.player.seekTo(seekTo) }
                    await(model, "seek while paused") { !it.isPlaying && abs(it.positionMs - seekTo) < 350 }
                    activity.onActivity { model.player.togglePlayPause() }
                    await(model, "native audio resumes beyond the seek position") {
                        it.currentTrack?.id == imported.id && it.isPlaying && it.positionMs in (seekTo + 350)..(seekTo + 3000)
                    }
                    activity.onActivity { model.player.seekTo(0) }
                    await(model, "native audio resumes near the start after returning from a later position") {
                        it.currentTrack?.id == imported.id && it.isPlaying && it.positionMs in 200..1800
                    }

                    activity.onActivity { model.player.next() }
                    await(model, "decoded MP3 directly from the content URI") {
                        it.currentTrack?.id == contentTrack.id && it.isPlaying && it.positionMs >= 350
                    }
                    activity.onActivity { model.player.next() }
                    val advanced = await(model, "decoded next ordinary WAV") {
                        it.currentTrack?.id == next.id && it.isPlaying && it.positionMs >= 350 && it.audioPath.sourceRate == 48_000
                    }
                    assertEquals(queue.map { it.id }, advanced.queue.map { it.id })
                    assertEquals(decoded.engineRecoveries, advanced.engineRecoveries)
                    assertNull(advanced.error)
                    assertTrue("Playback must preserve the original source bytes", before.contentEquals(digest(source)))
                    Log.i("LunaRuntimeAcceptance", "Padded MP3 generated fixture: " +
                        "imported with ID3 tags and unchanged bytes, Android decoded ${decoded.audioPath.sourceRate} Hz audio, " +
                        "duration=${decoded.durationMs}ms, seek=${seekTo}ms and back to start, pause/resume and both URI types passed, " +
                        "ordinary WAV followed in queue order, no engine recovery")
                } finally {
                    activity.onActivity { model.player.clearQueue() }
                    await(model, "cleared test queue") { it.queue.isEmpty() && !it.isPlaying }
                }
            }
        } finally {
            importedCopy?.delete()
            source.delete()
        }
    }

    private fun writePaddedFixture(encoded: ByteArray, source: File) {
        check(encoded.copyOfRange(0, 3).contentEquals("ID3".toByteArray(Charsets.US_ASCII)))
        val tagSize = (6..9).fold(0) { size, index -> (size shl 7) or (encoded[index].toInt() and 0x7f) }
        val audioOffset = 10 + tagSize
        val id3 = ByteBuffer.allocate(9_610)
        // ID3v2.3 with a 9,600-byte declared tag and valid title/artist frames.
        id3.put(byteArrayOf(0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 0x4b, 0))
        for ((name, value) in listOf("TIT2" to "Padded MP3 fixture", "TPE1" to "Luna instrumentation")) {
            val text = value.toByteArray(Charsets.ISO_8859_1)
            id3.put(name.toByteArray(Charsets.US_ASCII)).putInt(text.size + 1).putShort(0).put(0).put(text)
        }
        source.outputStream().buffered().use { output ->
            output.write(id3.array())
            output.write(ByteArray(846_341))
            output.write(ByteArray(713) { (it % 127 + 1).toByte() })
            output.write(encoded, audioOffset, encoded.size - audioOffset)
        }
    }

    private fun digest(file: File): ByteArray = file.inputStream().use { input ->
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            hash.update(buffer, 0, count)
        }
        hash.digest()
    }

    private fun await(model: LunaViewModel, description: String, predicate: (PlaybackState) -> Boolean): PlaybackState {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val state = model.player.state.value
            if (predicate(state)) return state
            SystemClock.sleep(50)
        }
        val state = model.player.state.value
        throw AssertionError("Timed out waiting for $description: playing=${state.isPlaying}, " +
            "position=${state.positionMs}, duration=${state.durationMs}, index=${state.index}, " +
            "decoder=${state.audioPath.decoder}, error=${state.error}")
    }
}
