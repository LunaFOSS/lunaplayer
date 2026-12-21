package com.lunaplayer.app

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.WaveformRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Generated test audio is repeated at complete MP3 frame boundaries. */
@RunWith(AndroidJUnit4::class)
class WaveformPerformanceRuntimeTest {
    @Test fun uncachedWholeFileAnalysisTimingsAndMeasuredFidelity() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        for ((asset, seconds) in listOf("dynamics-44100-cbr.mp3" to 180, "dynamics.mp3" to 600)) {
            val encoded = instrumentation.context.assets.open("waveforms/$asset").use { it.readBytes() }
            val timings = ArrayList<Long>()
            repeat(3) { run ->
                val source = File(context.cacheDir, "benchmark-$seconds-$run-${System.nanoTime()}.mp3")
                try {
                    val durationMs = writeRepeatedMp3(encoded, source, seconds)
                    val track = Track("benchmark-$seconds-$run", source.toURI().toString(), "Waveform benchmark",
                        durationMs = durationMs, mimeType = "audio/mpeg", fileName = source.name, size = source.length())
                    val start = SystemClock.elapsedRealtimeNanos()
                    val result = withTimeout(90_000) { WaveformRepository(context).load(track) }
                    val elapsedNs = SystemClock.elapsedRealtimeNanos() - start
                    assertNotNull("An uncached complete recording must decode", result)
                    result!!
                    assertTrue(result.complete)
                    assertEquals(384, result.measuredBins)
                    assertTrue(result.durationUs >= seconds * 1_000_000L)
                    assertTrue("Recorded dynamics must survive the full source", result.rms.max() - result.rms.min() > .1f)
                    timings += elapsedNs / 1_000_000
                    Log.i("LunaWaveformBenchmark", "$version $seconds seconds $asset run=$run uncached=${elapsedNs / 1_000_000}ms")
                } finally { source.delete() }
            }
            Log.i("LunaWaveformBenchmark", "$version $seconds seconds median=${timings.sorted()[1]}ms; samples=$timings")
        }
    }

    @Test fun selectedMp3PreemptsLongAnalysisAndResumePreservesMeasuredDynamics() = runBlocking<Unit> {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val suffix = System.nanoTime()
        val interrupted = File(context.cacheDir, "waveform-interrupted-$suffix.mp3")
        val reference = File(context.cacheDir, "waveform-reference-$suffix.mp3")
        val selections = List(3) { File(context.cacheDir, "waveform-selected-$suffix-$it.mp3") }
        val repository = WaveformRepository(context)
        try {
            val bytes = instrumentation.context.assets.open("waveforms/dynamics.mp3").use { it.readBytes() }
            // Long enough that the current selection must actually interrupt native decoding.
            val durationMs = writeRepeatedMp3(bytes, interrupted, 30 * 60)
            interrupted.copyTo(reference)
            selections.forEach { selected ->
                instrumentation.context.assets.open("waveforms/dynamics-44100-cbr.mp3").use { input -> selected.outputStream().use(input::copyTo) }
            }
            val track = Track("interrupted-$suffix", interrupted.toURI().toString(), "Interrupted MP3",
                durationMs = durationMs, size = interrupted.length())
            val observation = repository.observe(track)
            selections.forEachIndexed { index, selected ->
                // Exercise distinct boundaries instead of relying on one scheduler-dependent
                // interruption happening to land in a quiet part of the encoded fixture.
                val minimumBins = intArrayOf(1, 80, 160)[index]
                withTimeout(30_000) { observation.first { it.running && (it.waveform?.measuredBins ?: 0) >= minimumBins } }
                val selectedResult = withTimeout(30_000) { repository.load(Track("selected-$suffix-$index", selected.toURI().toString(),
                    "Selected MP3", durationMs = 8_000, size = selected.length())) }
                assertTrue("The selected MP3 must finish while the older MP3 remains resumable", selectedResult?.complete == true)
                assertTrue("The older decoder must be preempted, not allowed to block selection until EOF", observation.value.running)
            }
            val resumed = withTimeout(90_000) { observation.first { !it.running } }
            assertNull(resumed.error)
            val actual = requireNotNull(resumed.waveform)
            val expected = withTimeout(90_000) { repository.load(track.copy(id = "reference-$suffix", uri = reference.toURI().toString())) }!!
            assertTrue(actual.complete)
            assertEquals(expected.durationUs, actual.durationUs)
            val peakError = actual.peaks.indices.maxOf { kotlin.math.abs(actual.peaks[it] - expected.peaks[it]) }
            val rmsError = actual.rms.indices.maxOf { kotlin.math.abs(actual.rms[it] - expected.rms[it]) }
            // Seeking a compressed source needs decoder pre-roll. Its brief boundary can vary
            // by a frame, but cannot drop a section, shift later bins or flatten the waveform.
            assertTrue("Resumed peak error $peakError must remain below 1% full scale", peakError < .01f)
            assertTrue("Resumed RMS error $rmsError must remain below 1% full scale", rmsError < .01f)
            Log.i("LunaWaveformBenchmark", "MP3 priority/three resumes vs uninterrupted: max peak error=$peakError RMS error=$rmsError")
        } finally { interrupted.delete(); reference.delete(); selections.forEach { it.delete() } }
    }
}
