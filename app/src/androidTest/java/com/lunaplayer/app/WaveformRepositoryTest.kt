package com.lunaplayer.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.WaveformRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.cancelAndJoin
import java.io.RandomAccessFile
import com.lunaplayer.app.data.readWaveformCache
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import kotlin.math.sin

/** Uses Android's real extractor with independently known PCM amplitudes. */
@RunWith(AndroidJUnit4::class)
class WaveformRepositoryTest {
    @Test fun realPcmWaveformIsAccurateAndWritesReusableDiskCache() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "waveform-runtime-${System.nanoTime()}.wav")
        val pcm = ByteBuffer.allocate(8_000 * 4 * 2).order(ByteOrder.LITTLE_ENDIAN)
        val levels = intArrayOf(0, 8192, 16384, 32767)
        repeat(32_000) { sample -> pcm.putShort((levels[sample / 8_000] * if (sample % 2 == 0) 1 else -1).toShort()) }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + pcm.capacity()).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.capacity()).array()
        file.outputStream().use { it.write(header); it.write(pcm.array()) }
        val track = Track("waveform-runtime", file.toURI().toString(), "Waveform fixture", durationMs = 4_000, size = file.length())
        try {
            val cachedBefore = File(context.cacheDir, "waveforms-v3").listFiles().orEmpty().map { it.name }.toSet()
            val actual = WaveformRepository(context).load(track)
            assertNotNull("Native PCM extraction must yield a complete waveform", actual)
            actual!!
            assertEquals(4_000_000L, actual.durationUs)
            assertEquals(384, actual.peaks.size)
            listOf(0f, .25f, .5f, 1f).forEachIndexed { index, expected ->
                assertEquals("Each second must reflect its real PCM amplitude", expected, actual.peaks[48 + index * 96], .001f)
            }
            val cache = File(context.cacheDir, "waveforms-v3").listFiles().orEmpty().filter { it.extension == "wave" }
            assertTrue("Analysis is saved for later playback", cache.isNotEmpty())
            val written = cache.single { it.name !in cachedBefore }
            assertEquals("Disk reload must preserve the full measured waveform independently of the process cache",
                actual, readWaveformCache(written))
            // Keep URI/size/mtime stable while making a second native decode impossible.
            assertTrue(file.setReadable(false, false))
            assertTrue("Fixture must now be unreadable", runCatching { file.inputStream().use { it.read() } }.isFailure)
            assertEquals(actual, WaveformRepository(context).load(track))
        } finally { file.setReadable(true, true); file.delete() }
    }

    @Test fun unavailableAudioFallsBackWithoutInventingPeaks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertNull(WaveformRepository(context).load(Track("missing", "file:///no-such-audio.wav", "Missing", durationMs = 1000)))
    }

    @Test fun compressedAacIsDecodedToItsActualDynamics() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "waveform-codec-${System.nanoTime()}.m4a")
        try {
            encodeAac(file)
            val waveform = WaveformRepository(context).load(Track("waveform-codec", file.toURI().toString(),
                "AAC fixture", durationMs = 4_000, size = file.length()))
            assertNotNull("Compressed audio must traverse Android's PCM decoder", waveform)
            val peaks = waveform!!.peaks
            assertTrue("The silent first second must stay silent", peaks[48] < .02f)
            assertTrue("The quiet signal must remain measurable", peaks[144] > .08f)
            assertTrue("Middle section must be louder", peaks[240] > peaks[144] * 1.5f)
            assertTrue("Final section must be louder", peaks[336] > peaks[240] * 1.5f)
        } finally { file.delete() }
    }

    @Test fun realMp3AndFlacUseNativeDecodersAndPreserveDynamics() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        for (extension in listOf("mp3", "flac")) {
            val file = File(context.cacheDir, "waveform-$extension-${System.nanoTime()}.$extension")
            try {
                instrumentation.context.assets.open("waveforms/dynamics.$extension").use { input ->
                    file.outputStream().use(input::copyTo)
                }
                val start = SystemClock.elapsedRealtime()
                val result = withTimeout(30_000) { WaveformRepository(context).load(Track(
                    "real-$extension", file.toURI().toString(), "Real $extension", durationMs = 4_000, size = file.length())) }
                assertNotNull("$extension must produce measured PCM", result)
                result!!
                assertTrue(result.complete)
                assertEquals(384, result.measuredBins)
                assertTrue("$extension silence must remain silent", result.rms[40] < .02f)
                assertTrue("$extension quiet section is measurable", result.rms[140] > .08f)
                assertTrue("$extension dynamics must survive decoding", result.rms[330] > result.rms[140] * 3)
                if (extension == "flac") assertTrue("FLAC's real final frame must be decoded before EOF", result.rms.last() > .4f)
                android.util.Log.i("LunaWaveformTest", "$extension 48 kHz stereo decoded in ${SystemClock.elapsedRealtime() - start} ms")
            } finally { file.delete() }
        }
    }

    @Test fun mp3VariantsProduceVisibleWholeTrackWaveformsIncludingContentUris() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val variants = listOf("dynamics-44100-cbr", "dynamics-44100-vbr", "dynamics-44100-no-xing", "dynamics-22050-mono")
        for (variant in variants) {
            val file = File(context.cacheDir, "$variant-${System.nanoTime()}.mp3")
            try {
                instrumentation.context.assets.open("waveforms/$variant.mp3").use { input -> file.outputStream().use(input::copyTo) }
                val started = SystemClock.elapsedRealtime()
                val result = withTimeout(30_000) { WaveformRepository(context).load(Track(
                    variant, file.toURI().toString(), variant, durationMs = 8_000, size = file.length())) }
                assertNotNull("$variant must produce real PCM", result)
                result!!
                assertTrue(result.complete)
                assertTrue("$variant duration is in microseconds", result.durationUs in 7_800_000..8_400_000)
                assertTrue("$variant silence stays silent", result.rms[40] < .01f)
                // Independent ffmpeg float-PCM measurements of these test fixtures. Mono
                // downmixing lowers RMS; sampling just one point in its rhythm envelope gave
                // an invalid .025 lower bound even though native decoding was correct.
                val quietRms = kotlin.math.sqrt(result.rms.subList(120, 169).sumOf { it.toDouble() * it } / 49).toFloat()
                val expectedQuietRms = when (variant) {
                    "dynamics-22050-mono" -> .033525f
                    "dynamics-44100-no-xing" -> .049143f
                    else -> .05053f
                }
                assertEquals("$variant quiet-section RMS must match independently decoded PCM", expectedQuietRms, quietRms, .002f)
                assertTrue("$variant loud section is decoded", result.rms[330] > result.rms[140] * 3)
                val display = com.lunaplayer.app.data.waveformDisplayLevels(result)
                assertTrue("$variant must not render as a completed dotted line", display.count { it > .2f } > 100)
                assertTrue("$variant bars retain audible dynamics", display[330] > display[140] + .4f)
                android.util.Log.i("LunaWaveformTest", "$variant decoded in ${SystemClock.elapsedRealtime() - started} ms; " +
                    "${display.count { it > .2f }} visible bins")
            } finally { file.delete() }
        }
        // Exercise the exact URI family returned by the user's library, without broad storage permission.
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, "luna-waveform-${System.nanoTime()}.mp3")
            put(android.provider.MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH, "Music/LunaPlayerTests")
                put(android.provider.MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val uri = checkNotNull(context.contentResolver.insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values))
            try {
                instrumentation.context.assets.open("waveforms/dynamics-44100-cbr.mp3").use { input ->
                    checkNotNull(context.contentResolver.openOutputStream(uri)).use(input::copyTo)
                }
                val result = withTimeout(30_000) { WaveformRepository(context).load(Track(
                    "content-waveform", uri.toString(), "MediaStore MP3", durationMs = 8_000)) }
                assertNotNull("content:// MediaStore MP3 must decode", result)
                assertTrue(result!!.rms[330] > .1f)
            } finally { context.contentResolver.delete(uri, null, null) }
        }
    }

    @Test fun silentShortMp3ProducesACompleteWaveformWithoutInventedPeaks() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, "silent-short-${System.nanoTime()}.mp3")
        try {
            instrumentation.context.assets.open("waveforms/short-silent.mp3").use { input -> file.outputStream().use(input::copyTo) }
            val result = withTimeout(30_000) { WaveformRepository(context).load(Track(
                "short-silent", file.toURI().toString(), "Silent audio", durationMs = 150, size = file.length())) }
            assertNotNull("Silence is valid measured audio, not a decoder error", result)
            assertTrue(result!!.complete)
            assertTrue("Never invent waveform peaks for silence", result.peaks.all { it < .0001f })
        } finally { file.delete() }
    }

    @Test fun longAudioContinuesAfterObserverCancellationAndNewTracksTakePriority() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "waveform-long-${System.nanoTime()}.wav")
        val small = File(context.cacheDir, "waveform-priority-${System.nanoTime()}.mp3")
        val rate = 8_000
        val seconds = 31 * 60
        val byteCount = rate * seconds * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + byteCount).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(byteCount).array()
        RandomAccessFile(file, "rw").use { output ->
            output.write(header); output.setLength(44L + byteCount)
            output.seek(44L + byteCount - rate * 2L)
            val tail = ByteBuffer.allocate(rate * 2).order(ByteOrder.LITTLE_ENDIAN)
            repeat(rate) { tail.putShort(16384) }
            output.write(tail.array())
        }
        val repository = WaveformRepository(context)
        val track = Track("long-waveform", file.toURI().toString(), "Long audio", durationMs = seconds * 1000L, size = file.length())
        try {
            val state = repository.observe(track)
            val observer = launch { repository.load(track) }
            withTimeout(30_000) { state.first { it.waveform != null } }
            observer.cancelAndJoin()
            InstrumentationRegistry.getInstrumentation().context.assets.open("waveforms/dynamics.mp3").use { input ->
                small.outputStream().use(input::copyTo)
            }
            val smallTrack = Track("priority-waveform", small.toURI().toString(), "Current selection", durationMs = 4_000, size = small.length())
            val priorityResult = withTimeout(30_000) { repository.load(smallTrack) }
            assertNotNull("New selections must be analyzed while previous work is retained", priorityResult)
            val completed = withTimeout(120_000) { state.first { !it.running } }
            assertNull(completed.error)
            assertTrue("Closing its observer must not discard the long recording's analysis", completed.waveform!!.complete)
            assertTrue("No 30-minute cap", completed.waveform!!.durationUs > 30L * 60 * 1_000_000)
            assertEquals("The real non-silent tail must be decoded", .5f, completed.waveform!!.peaks.last(), .001f)

            // Separately flood the bounded queue with logical versions of one real MP3.
            // They are not distinct real audio files in performance results. The long-source
            // assertions above finish first because pruning may legitimately defer older work.
            val requests = List(20) { smallTrack.copy(id = "priority-$it", dateAdded = it + 1L) }
            val queued = requests.map(repository::observe)
            val deferred = queued.indexOfFirst { it.value.error?.startsWith("Analysis deferred") == true }
            assertTrue("Rapid skips must prune old pending work", deferred >= 0)
            val selectedState = repository.observe(requests[deferred])
            assertSame("Revisiting resumes the same observable state", queued[deferred], selectedState)
            assertNull("Deferred work must restart automatically when selected", selectedState.value.error)
            val selected = withTimeout(30_000) { selectedState.first { !it.running } }
            assertNotNull("Deferred selection must finish successfully", selected.waveform)
            assertNull(selected.error)
            // Drain all retained work before the playback instrumentation starts.
            withTimeout(120_000) { queued.forEach { flow -> flow.first { !it.running } } }
        } finally { file.delete(); small.delete() }
    }

    /** Generates test-only compressed audio with four independently known amplitude sections. */
    private fun encodeAac(file: File) {
        val sampleRate = 44_100
        val format = MediaFormat.createAudioFormat("audio/mp4a-latm", sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, 2)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
        }
        val codec = MediaCodec.createEncoderByType("audio/mp4a-latm")
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val deadline = SystemClock.elapsedRealtime() + 15_000
            val info = MediaCodec.BufferInfo()
            var sample = 0
            val levels = floatArrayOf(0f, .2f, .4f, .8f)
            var inputDone = false
            var outputTrack = -1
            while (true) {
                check(SystemClock.elapsedRealtime() < deadline) { "Fixture AAC encoding timed out" }
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(5_000)
                    if (index >= 0) {
                        val input = codec.getInputBuffer(index)!!.order(ByteOrder.LITTLE_ENDIAN)
                        input.clear()
                        val frames = minOf(input.capacity() / 2, sampleRate * 4 - sample)
                        val first = sample
                        repeat(frames) {
                            val amplitude = levels[sample / sampleRate]
                            input.putShort((sin(sample * 2 * Math.PI * 440 / sampleRate) * amplitude * 32767).toInt().toShort())
                            sample++
                        }
                        inputDone = frames == 0
                        codec.queueInputBuffer(index, 0, frames * 2, first * 1_000_000L / sampleRate,
                            if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                when (val index = codec.dequeueOutputBuffer(info, 5_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        outputTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start(); muxerStarted = true
                    }
                    else -> if (index >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            muxer.writeSampleData(outputTrack, codec.getOutputBuffer(index)!!, info)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }; codec.release()
            if (muxerStarted) muxer.stop()
            muxer.release()
        }
    }
}
