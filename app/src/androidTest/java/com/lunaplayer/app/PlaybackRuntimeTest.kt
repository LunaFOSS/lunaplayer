package com.lunaplayer.app

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real controller/service IPC, WAV decoder, and Android audio output clock. */
@RunWith(AndroidJUnit4::class)
class PlaybackRuntimeTest {
    @Test fun contentAudioActuallyPlaysSeeksPausesAndAdvancesThroughSession() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        checkRequestedBuild()
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            lateinit var model: LunaViewModel
            activity.onActivity { model = ViewModelProvider(it)[LunaViewModel::class.java] }
            val tracks = (1..2).map { number ->
                Track(id = "runtime:$number", uri = "content://com.lunaplayer.app.test.playback/track$number.wav",
                    title = "Runtime fixture $number", artist = "Instrumentation", durationMs = 24_000,
                    mimeType = "audio/wav", fileName = "track$number.wav")
            }
            awaitState(model, "controller connection") { it.connected }
            activity.onActivity {
                // Acceptance can run against an updated installation with retained preferences.
                // Establish this test's sequential/default-sound baseline explicitly.
                model.player.resetSound()
                model.player.setShuffle(false)
                model.player.play(tracks, 0)
            }
            awaitState(model, "decoded audio playback") {
                it.isPlaying && it.positionMs >= 500 && !it.shuffle && it.speed == 1f && it.pitch == 1f
            }
            assertEquals(tracks.first().id, model.player.state.value.currentTrack?.id)
            assertEquals(tracks.map { it.id }, model.player.state.value.queue.map { it.id })
            assertNull(model.player.state.value.error)

            activity.onActivity { model.player.seekTo(8_000) }
            awaitState(model, "seek into audio") { it.positionMs >= 8_000 && it.positionMs < 20_000 }
            activity.onActivity { model.player.togglePlayPause() }
            awaitState(model, "pause") { !it.isPlaying }
            val pausedAt = model.player.state.value.positionMs
            SystemClock.sleep(700)
            assertTrue("Paused audio clock should stop", model.player.state.value.positionMs - pausedAt < 350)

            activity.onActivity { model.player.next() }
            awaitState(model, "next queued item") { it.currentTrack?.id == tracks[1].id }
            activity.onActivity { model.player.togglePlayPause() }
            awaitState(model, "second decoded audio track") { it.isPlaying && it.positionMs >= 500 }
            activity.onActivity { model.player.setSkipSilence(true) }
            awaitState(model, "custom sound command round trip") { it.skipSilence }
            assertNull(model.player.state.value.error)

            val largeQueue = List(150_000) { index -> tracks[index % tracks.size].copy(
                id = "runtime-large:$index", title = "Queue fixture $index") }
            var selectionTimeMs = 0L
            val startPlaybackAt = SystemClock.elapsedRealtime()
            activity.onActivity {
                model.player.setSkipSilence(false)
                val startedAt = SystemClock.elapsedRealtime()
                model.player.play(largeQueue, 76_789)
                selectionTimeMs = SystemClock.elapsedRealtime() - startedAt
            }
            Log.i("LunaRuntimeAcceptance", "150,000-track selection returned on main in ${selectionTimeMs}ms")
            assertTrue("Large queue selection must return promptly, took ${selectionTimeMs}ms", selectionTimeMs < 100)
            awaitState(model, "150,000-track queue playback") {
                it.queue.size == 150_000 && it.currentTrack?.id == "runtime-large:76789" && it.isPlaying && it.positionMs >= 100
            }
            Log.i("LunaRuntimeAcceptance", "150,000-track queue produced advancing decoded audio in ${SystemClock.elapsedRealtime() - startPlaybackAt}ms (includes controller polling)")
            activity.onActivity { model.player.next() }
            awaitState(model, "next within large queue") { it.currentTrack?.id == "runtime-large:76790" && it.isPlaying }
            activity.onActivity { model.player.playQueueIndex(149_999) }
            awaitState(model, "last item of large queue") {
                it.currentTrack?.id == "runtime-large:149999" && it.isPlaying && it.positionMs >= 100
            }
            assertNull(model.player.state.value.error)

            activity.onActivity { model.player.setShuffle(true) }
            awaitState(model, "visible shuffled play order") { it.shuffle && it.queue.size == 150_000 }
            val shuffled = model.player.state.value.queue
            assertEquals(150_000, shuffled.map { it.id }.toSet().size)
            val jumpIndex = 74_000
            val expected = shuffled[jumpIndex].id
            val expectedNext = shuffled[jumpIndex + 1].id
            activity.onActivity { model.player.playQueueIndex(jumpIndex) }
            awaitState(model, "jump to displayed shuffled entry") { it.currentTrack?.id == expected && it.isPlaying }
            activity.onActivity { model.player.next() }
            awaitState(model, "advance in displayed shuffled order") { it.currentTrack?.id == expectedNext && it.isPlaying }

            // Distinct gesture commits over sustained playback, not a same-frame burst that
            // disappears into conflation. Every requested pair must reach the native engine.
            awaitState(model, "settled audio before sound changes") { it.isPlaying && it.positionMs >= 300 }
            val beforeSound = model.player.state.value
            val nativeChangesBefore = beforeSound.parameterChanges
            val recoveriesBefore = beforeSound.engineRecoveries
            val underrunsBefore = beforeSound.audioUnderruns
            var previousPosition = beforeSound.positionMs
            var lastAdvanceAt = SystemClock.elapsedRealtime()
            var maximumStallMs = 0L
            val speedSteps = floatArrayOf(.5f, .75f, 1f, 1.5f, 2f, 1.25f)
            val pitchSteps = intArrayOf(-12, 12, -6, 6, 0, -9, 9)
            repeat(18) { change ->
                val speed = speedSteps[change % speedSteps.size]
                val pitch = Math.pow(2.0, pitchSteps[change % pitchSteps.size] / 12.0).toFloat()
                activity.onActivity {
                    model.player.setSpeed(speed)
                    model.player.setPitch(pitch)
                }
                val until = SystemClock.elapsedRealtime() + 500
                while (SystemClock.elapsedRealtime() < until) {
                    SystemClock.sleep(40)
                    val sound = model.player.state.value
                    assertNull("A committed sound change must not produce a playback error", sound.error)
                    assertEquals("Sound changes must not rely on rebuilding the engine", recoveriesBefore, sound.engineRecoveries)
                    assertEquals("Sound changes must not starve the native audio output", underrunsBefore, sound.audioUnderruns)
                    assertEquals("The latest speed must not bounce to an earlier acknowledgement", speed, sound.speed, .001f)
                    assertEquals("The latest pitch must not bounce to an earlier acknowledgement", pitch, sound.pitch, .001f)
                    assertTrue("Audio position moved backward: $previousPosition -> ${sound.positionMs}",
                        sound.positionMs + 40 >= previousPosition)
                    val now = SystemClock.elapsedRealtime()
                    if (sound.positionMs > previousPosition + 5) lastAdvanceAt = now
                    maximumStallMs = maxOf(maximumStallMs, now - lastAdvanceAt)
                    assertTrue("Audio clock stalled for ${now - lastAdvanceAt}ms during sound changes", now - lastAdvanceAt < 850)
                    previousPosition = sound.positionMs
                }
            }
            assertTrue("Every distinct committed change must reach the native engine",
                model.player.state.value.parameterChanges - nativeChangesBefore >= 18)
            Log.i("LunaRuntimeAcceptance", "48kHz stereo sound changes: 18 distinct commits over 9s, speed0.5–2×/pitch±12st, max flat-clock interval ${maximumStallMs}ms, no rollback, audio underrun or recovery")
            activity.onActivity {
                model.player.resetSound()
                model.player.setShuffle(false)
                model.player.play(tracks, 0)
            }
            awaitState(model, "new playback after rapid pitch/speed changes") {
                it.currentTrack?.id == tracks[0].id && it.isPlaying && it.positionMs >= 500 &&
                    it.speed == 1f && it.pitch == 1f
            }
            val stressPosition = model.player.state.value.positionMs
            SystemClock.sleep(1_000)
            assertTrue("Audio must continue advancing after rapid changes", model.player.state.value.positionMs > stressPosition + 400)
            assertNull(model.player.state.value.error)
            Log.i("LunaRuntimeAcceptance", "Committed sound stress: sustained clock, reset and new track passed without recovery")

            val beforeEdit = model.player.state.value
            val editedTrack = requireNotNull(beforeEdit.currentTrack).copy(title = "Retagged runtime fixture")
            val lease = runBlocking { model.player.prepareForTagEdit(requireNotNull(beforeEdit.currentTrack)) }
            awaitState(model, "released source for tag editing") {
                !it.isPlaying && it.currentTrack?.id == editedTrack.id && it.positionMs >= beforeEdit.positionMs
            }
            val editPosition = model.player.state.value.positionMs
            activity.onActivity {
                model.player.togglePlayPause()
                model.player.next()
            }
            SystemClock.sleep(400)
            assertFalse("Transport must not reopen the source while the writer holds its lease", model.player.state.value.isPlaying)
            assertEquals("Editing preserves the selected queued item", editedTrack.id, model.player.state.value.currentTrack?.id)
            assertEquals("The held audio clock must stay paused", editPosition, model.player.state.value.positionMs)
            runBlocking { model.player.completeTagEdit(lease, editedTrack) }
            awaitState(model, "edited metadata reopened paused") {
                it.currentTrack?.title == editedTrack.title && !it.isPlaying && it.positionMs == editPosition
            }
            assertEquals(beforeEdit.queue.map { it.id }, model.player.state.value.queue.map { it.id })
            activity.onActivity { model.player.togglePlayPause() }
            awaitState(model, "explicit resume after tag editing") { it.isPlaying && it.positionMs > editPosition + 300 }
            assertNull(model.player.state.value.error)
            Log.i("LunaRuntimeAcceptance", "Tag edit lease: source held closed, position/queue preserved, updated metadata reopened paused, explicit resume passed")

            activity.onActivity {
                model.player.setSkipSilence(false)
                model.player.togglePlayPause()
                model.player.clearQueue()
            }
        }
    }

    private fun awaitState(model: LunaViewModel, description: String, predicate: (PlaybackState) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 60_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate(model.player.state.value)) return
            SystemClock.sleep(100)
        }
        val state = model.player.state.value
        throw AssertionError("Timed out waiting for $description: connected=${state.connected}, " +
            "playing=${state.isPlaying}, position=${state.positionMs}, queue=${state.queue.size}, " +
            "index=${state.index}, id=${state.currentTrack?.id}, shuffle=${state.shuffle}, error=${state.error}")
    }
}
