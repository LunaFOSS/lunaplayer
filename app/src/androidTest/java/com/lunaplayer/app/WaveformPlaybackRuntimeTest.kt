package com.lunaplayer.app

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.WaveformAnalysis
import com.lunaplayer.app.data.WaveformRepository
import com.lunaplayer.app.playback.PlaybackState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.pow

/** Two real MP3 decoders contend for resources: native playback and background waveform analysis.
 * The long fixture is repeated encoded test audio, not hundreds of distinct recordings. */
@RunWith(AndroidJUnit4::class)
class WaveformPlaybackRuntimeTest {
    @Test fun compressedWaveformAnalysisDoesNotDisruptPlaybackOrCommittedSoundChanges() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        checkRequestedBuild()
        val file = File(context.cacheDir, "waveform-playback-${System.nanoTime()}.mp3")
        val durationMs = instrumentation.context.assets.open("waveforms/dynamics.mp3").use { input ->
            writeRepeatedMp3(input.readBytes(), file, 30 * 60)
        }
        val track = Track("waveform-playback", file.toURI().toString(), "Concurrent MP3 fixture",
            artist = "Instrumentation", durationMs = durationMs, mimeType = "audio/mpeg",
            fileName = file.name, size = file.length())
        var analysis: StateFlow<WaveformAnalysis>? = null
        var analysisDeadline = 0L
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                lateinit var model: LunaViewModel
                activity.onActivity { model = ViewModelProvider(it)[LunaViewModel::class.java] }
                try {
                awaitState(model, "controller connection") { it.connected }
                activity.onActivity {
                    // This test starts its own analysis after settling playback, independently of
                    // the selected screen and any retained waveform preference.
                    model.settings(model.library.value.settings.copy(waveformSeekbar = false))
                    model.player.resetSound()
                    model.player.setShuffle(false)
                    model.player.play(listOf(track), 0)
                }
                awaitState(model, "native MP3 playback") {
                    it.isPlaying && it.positionMs >= 750 && it.speed == 1f && it.pitch == 1f
                }
                val baseline = model.player.state.value
                val startedAt = SystemClock.elapsedRealtime()
                analysisDeadline = startedAt + 60_000
                val observed = WaveformRepository(context).observe(track)
                analysis = observed
                runBlocking {
                    withTimeout(10_000) {
                        observed.first { it.waveform != null || !it.running }
                    }
                }
                assertNull("Waveform decoding must start successfully", observed.value.error)
                assertTrue("Use a source long enough to overlap real native decoding", observed.value.running)

                var previousPosition = model.player.state.value.positionMs
                var lastAdvanceAt = SystemClock.elapsedRealtime()
                var lastObservationAt = lastAdvanceAt
                var maximumStallMs = 0L
                var decodingOverlapMs = 0L
                var overlappingCommits = 0
                val measuredProgress = mutableSetOf<Int>()
                val speeds = floatArrayOf(.5f, .75f, 1f, 1.5f, 2f, 1.25f)
                val semitones = intArrayOf(-12, 12, -6, 6, 0, -9, 9)
                repeat(18) { change ->
                    val speed = speeds[change % speeds.size]
                    val pitch = 2.0.pow(semitones[change % semitones.size] / 12.0).toFloat()
                    if (observed.value.running && observed.value.waveform != null) overlappingCommits++
                    activity.onActivity {
                        model.player.setSpeed(speed)
                        model.player.setPitch(pitch)
                    }
                    val until = SystemClock.elapsedRealtime() + 500
                    while (SystemClock.elapsedRealtime() < until) {
                        SystemClock.sleep(40)
                        val state = model.player.state.value
                        val waveform = observed.value
                        val now = SystemClock.elapsedRealtime()
                        assertNull("Concurrent analysis must not cause a playback error", state.error)
                        assertNull("The compressed waveform decoder must remain healthy", waveform.error)
                        assertEquals("Waveform analysis must not trigger engine recovery", baseline.engineRecoveries, state.engineRecoveries)
                        assertEquals("Waveform analysis must not starve audio output", baseline.audioUnderruns, state.audioUnderruns)
                        assertEquals("Requested speed must not roll back", speed, state.speed, .001f)
                        assertEquals("Requested pitch must not roll back", pitch, state.pitch, .001f)
                        assertTrue("Native audio clock rolled backward: $previousPosition -> ${state.positionMs}",
                            state.positionMs + 40 >= previousPosition)
                        if (state.positionMs > previousPosition + 5) lastAdvanceAt = now
                        maximumStallMs = maxOf(maximumStallMs, now - lastAdvanceAt)
                        assertTrue("Native audio clock stalled ${now - lastAdvanceAt}ms during analysis",
                            now - lastAdvanceAt < 850)
                        val measured = waveform.waveform
                        if (waveform.running && measured != null) {
                            decodingOverlapMs += now - lastObservationAt
                            measuredProgress += measured.measuredBins
                        }
                        lastObservationAt = now
                        previousPosition = state.positionMs
                    }
                }
                assertTrue("Every distinct sound commit must reach the native engine",
                    model.player.state.value.parameterChanges - baseline.parameterChanges >= 18)
                assertTrue("At least four spaced sound commits must overlap background decoding: $overlappingCommits",
                    overlappingCommits >= 4)
                assertTrue("Must observe at least two seconds of actual analysis/playback overlap: ${decodingOverlapMs}ms",
                    decodingOverlapMs >= 2_000)
                assertTrue("Measured PCM must progress while playback is advancing: $measuredProgress",
                    measuredProgress.size >= 3)
                val completed = runBlocking {
                    withTimeout((analysisDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)) {
                        observed.first { !it.running }
                    }
                }
                assertNull("Long compressed analysis must complete successfully", completed.error)
                assertTrue("The entire MP3 source must be measured", completed.waveform?.complete == true)
                assertEquals(384, completed.waveform?.measuredBins)
                assertTrue("Analysis must retain the actual long recording duration", completed.waveform!!.durationUs >= 1_800_000_000)
                val final = model.player.state.value
                assertNull(final.error)
                assertEquals(baseline.engineRecoveries, final.engineRecoveries)
                assertEquals(baseline.audioUnderruns, final.audioUnderruns)
                assertTrue("Native playback must still be running after analysis completes", final.isPlaying)
                Log.i("LunaWaveformPlayback", "48kHz stereo MP3: ${decodingOverlapMs}ms measured decode/playback overlap, " +
                    "$overlappingCommits overlapping commits,18 total distinct commits, max flat clock ${maximumStallMs}ms, " +
                    "stress finished in ${SystemClock.elapsedRealtime() - startedAt}ms; no rollback, underrun or recovery")
                } finally {
                    activity.onActivity {
                        model.player.resetSound()
                        model.player.clearQueue()
                    }
                }
            }
        } finally {
            // Process-owned waveform work outlives its observer. Drain it before removing its
            // source so subsequent acceptance tests do not inherit a second busy decoder.
            try {
                analysis?.takeIf { it.value.running }?.let { pending ->
                    runBlocking {
                        withTimeout((analysisDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)) {
                            pending.first { !it.running }
                        }
                    }
                }
            } finally { file.delete() }
        }
    }

    private fun awaitState(model: LunaViewModel, description: String, predicate: (PlaybackState) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val state = model.player.state.value
            assertNull("Playback error while waiting for $description", state.error)
            if (predicate(state)) return
            SystemClock.sleep(80)
        }
        throw AssertionError("Timed out waiting for $description: ${model.player.state.value}")
    }
}
