package com.lunaplayer.app

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** Real decoder/AudioTrack acceptance. Generated WAVs are distinct test signals, not a music library. */
@RunWith(AndroidJUnit4::class)
class AdvancedPlaybackRuntimeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val fixtures = mutableListOf<File>()

    @Test fun highResolutionOutputResamplingAndSpacedDspCommitsUseNativeAudio() = withPlayer { model ->
        val quiet = wave("low-bits", 48_000, 24, 9000, .000003, 1000.0)
        main { model.player.play(listOf(quiet), 0) }
        await(model, "24-bit source decoded to float output") {
            it.isPlaying && it.positionMs > 250 && it.audioPath.sourceRate == 48_000 &&
                it.audioPath.outputEncoding == "PCM float32" && it.audioPath.dspFrames > 4800
        }
        val precision = model.player.state.value.audioPath
        assertEquals("The WAV extractor must retain the source precision", "PCM 24-bit", precision.decodedEncoding)
        assertTrue("A signal below one PCM16 LSB must survive the software path: $precision", precision.peakLeft in .000002f.. .000004f)
        assertTrue("Measured PCM output cannot be synthesized metadata", precision.rmsLeft in .0000012f.. .000003f)
        Log.i(TAG, "24-bit low-bit signal retained: peak=${precision.peakLeft}, rms=${precision.rmsLeft}; ${precision.outputEncoding}/${precision.outputRate}Hz software output")

        main { model.player.setPlaybackOptions(PlaybackOptions(outputSampleRate = 96_000)) }
        await(model, "actual 96kHz output after resampling") {
            it.isPlaying && it.audioPath.outputRate == 96_000 && it.audioPath.outputEncoding == "PCM float32" && it.audioPath.dspFrames > 4800
        }
        main {
            model.player.setAdvancedAudio(AdvancedAudioSettings(ditherEnabled = true))
            model.player.setPlaybackOptions(PlaybackOptions(outputFloat = false, outputSampleRate = 48_000))
        }
        await(model, "actual PCM16 output with configured dither") {
            it.isPlaying && it.audioPath.outputRate == 48_000 && it.audioPath.outputEncoding == "PCM 16-bit" && it.audio.ditherEnabled
        }

        val music = wave("dsp-signal", 48_000, 24, 16_000, .25, 1000.0)
        main { model.player.play(listOf(music), 0) }
        await(model, "audible DSP fixture") { it.isPlaying && it.positionMs > 250 && it.audioPath.peakLeft > .15f }
        val baseline = model.player.state.value
        var previous = baseline.positionMs
        var lastAdvance = SystemClock.elapsedRealtime()
        var minPeak = 1f
        var maxPeak = 0f
        var longestFlatClock = 0L
        repeat(12) { change ->
            val requested = AdvancedAudioSettings(preampDb = if (change % 2 == 0) -12f else 0f,
                parametricEnabled = true, parametricBands = listOf(ParametricBand("runtime-peak", frequencyHz = 2000f + change * 100f,
                    gainDb = if (change % 3 == 0) 3f else -3f, q = 1.5f)), stereoWidth = 1f + change % 3 * .1f,
                balance = if (change % 2 == 0) -.1f else .1f, ditherEnabled = true)
            main { model.player.setAdvancedAudio(requested) }
            val began = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - began < 400) {
                SystemClock.sleep(35)
                val state = model.player.state.value
                assertNull("DSP change produced an error", state.error)
                assertEquals("DSP changes must not require engine recovery", baseline.engineRecoveries, state.engineRecoveries)
                assertEquals("DSP changes must not starve AudioTrack", baseline.audioUnderruns, state.audioUnderruns)
                assertEquals("Requested DSP state must survive older acknowledgements", requested, state.audio)
                assertTrue("Native position rolled back: $previous -> ${state.positionMs}", state.positionMs + 40 >= previous)
                val now = SystemClock.elapsedRealtime()
                if (state.positionMs > previous + 5) lastAdvance = now
                longestFlatClock = maxOf(longestFlatClock, now - lastAdvance)
                assertTrue("DSP commit stalled audio for ${now - lastAdvance}ms", now - lastAdvance < 850)
                previous = state.positionMs
                if (now - began > 250) { minPeak = minOf(minPeak, state.audioPath.peakLeft); maxPeak = maxOf(maxPeak, state.audioPath.peakLeft) }
            }
        }
        assertTrue("Distinct gain commits must actually alter PCM, not just UI values: min=$minPeak max=$maxPeak", minPeak < .1f && maxPeak > .15f)
        Log.i(TAG, "12 spaced DSP commits over 4.8s: peak range $minPeak–$maxPeak, max flat native clock ${longestFlatClock}ms, no rollback/underrun/recovery")
        main { model.player.setAdvancedAudio(AdvancedAudioSettings(replayGain = ReplayGainSettings(ReplayGainMode.Track, noTagsPreampDb = -6f))) }
        await(model, "untagged ReplayGain fallback reaches native processing") {
            abs(it.audioPath.replayGainDb + 6f) < .001f && it.audioPath.peakLeft in .10f.. .15f
        }
    }

    @Test fun mixedRateManualAutomaticOverlapAndTagLeaseReleaseBothDecoders() = withPlayer { model ->
        val tracks = listOf(wave("crossfade-44100", 44_100, 16, 6500, .2, 220.0),
            wave("crossfade-48000", 48_000, 24, 6500, .2, 660.0))
        main {
            model.player.setPlaybackOptions(PlaybackOptions(manualCrossfadeMs = 1500))
            model.player.play(tracks, 0)
        }
        await(model, "first mixed-rate source") { it.isPlaying && it.positionMs > 300 && it.audioPath.sourceRate == 44_100 }
        val fadesBefore = model.player.state.value.audioPath.crossfades
        main { model.player.next() }
        await(model, "two genuinely audible native decks") {
            it.currentTrack?.id == tracks[1].id && it.audioPath.audibleDecks == 2 && it.audioPath.overlapMs >= 100
        }
        val overlap = model.player.state.value
        SystemClock.sleep(180)
        val later = model.player.state.value
        assertTrue("Incoming native clock must advance during overlap", later.positionMs > overlap.positionMs + 40)
        assertTrue("Outgoing native clock must advance during overlap", later.audioPath.tailPositionMs > overlap.audioPath.tailPositionMs + 40)
        assertTrue(later.audioPath.crossfades > fadesBefore)
        assertTrue(later.audioPath.overlapMs > overlap.audioPath.overlapMs)

        val current = requireNotNull(later.currentTrack)
        val lease = runBlocking { model.player.prepareForTagEdit(current) }
        try {
            await(model, "tag guard stops every overlapping decoder") { !it.isPlaying && it.audioPath.audibleDecks == 0 }
            val held = model.player.state.value.positionMs
            val openFiles = File("/proc/self/fd").listFiles().orEmpty().mapNotNull { runCatching { it.canonicalPath }.getOrNull() }
            fixtures.forEach { assertFalse("Tag source guard left fixture open: $it", it.absolutePath in openFiles) }
            main { model.player.next(); model.player.togglePlayPause() }
            SystemClock.sleep(250)
            assertFalse(model.player.state.value.isPlaying)
            assertEquals(current.id, model.player.state.value.currentTrack?.id)
            assertEquals(held, model.player.state.value.positionMs)
        } finally { runBlocking { model.player.completeTagEdit(lease, current.copy(title = "Tag-guarded source")) } }
        await(model, "edited source reopened paused") { !it.isPlaying && it.currentTrack?.title == "Tag-guarded source" }
        main {
            model.player.setPlaybackOptions(PlaybackOptions(autoCrossfade = AutoCrossfade.Always, crossfadeMs = 1000))
            model.player.play(tracks, 0)
        }
        await(model, "automatic crossfade source") { it.currentTrack?.id == tracks[0].id && it.isPlaying && it.positionMs > 200 }
        val beforeAuto = model.player.state.value.audioPath
        // Seek first: seeking cancels the standby source. Change parameters only after its
        // replacement is ready, then let the fade begin naturally to test propagation into an
        // already-prepared decoder rather than a newly created decoder inheriting settings.
        main { model.player.seekTo(3500) }
        await(model, "standby prepared before speed and pitch commit") {
            it.currentTrack?.id == tracks[0].id && it.audioPath.preloadedTrackId == tracks[1].id && it.positionMs >= 3500
        }
        val beforeParameters = model.player.state.value
        main { model.player.setSpeed(1.25f); model.player.setPitch(.8f) }
        await(model, "speed and pitch committed to active decoder") {
            it.parameterChanges > beforeParameters.parameterChanges && abs(it.speed - 1.25f) < .001f && abs(it.pitch - .8f) < .001f
        }
        await(model, "automatic native overlap across sample rates") {
            it.currentTrack?.id == tracks[1].id && it.audioPath.audibleDecks == 2 &&
                it.audioPath.crossfades > beforeAuto.crossfades && it.audioPath.overlapMs > beforeAuto.overlapMs + 100
        }
        assertEquals("Adopted standby must retain committed speed", 1.25f, model.player.state.value.speed, .001f)
        assertEquals("Adopted standby must retain committed pitch", .8f, model.player.state.value.pitch, .001f)
        assertEquals("Crossfades must not hide a recovery", beforeParameters.engineRecoveries, model.player.state.value.engineRecoveries)
        await(model, "outgoing deck retired after crossfade") {
            it.currentTrack?.id == tracks[1].id && it.isPlaying && it.audioPath.audibleDecks == 1 && it.audioPath.tailPositionMs == -1L
        }
        assertNull(model.player.state.value.error)
        Log.i(TAG, "44.1k/48k manual+automatic crossfades: advancing incoming/outgoing clocks, overlap=${model.player.state.value.audioPath.overlapMs}ms; prepared standby retained1.25x/.8pitch; tag guard released both native decks")
    }

    @Test fun loopBookmarksStopGapPresetsOutputBindingAndResetRoundTrip() = withPlayer { model ->
        val tracks = listOf(wave("policy-a", 48_000, 16, 6000, .2, 440.0), wave("policy-b", 48_000, 16, 6000, .2, 880.0))
        val presetName = "Runtime complete sound"
        try {
            main { model.player.play(tracks, 0) }
            await(model, "policy source") { it.isPlaying && it.positionMs > 200 }
            main { model.player.togglePlayPause(); model.player.seekTo(1000) }
            await(model, "paused A point") { !it.isPlaying && it.positionMs in 1000..1100 }
            main { model.player.setLoopA() }
            await(model, "A marker") { it.loop?.startMs?.let { position -> position in 1000L..1100L } == true }
            main { model.player.seekTo(1800) }
            await(model, "B point") { it.positionMs in 1800..1900 }
            main { model.player.setLoopB() }
            await(model, "B marker") { it.loop?.endMs?.let { position -> position in 1800L..1900L } == true }
            main { model.player.togglePlayPause() }
            var last = 1800L
            var loops = 0
            val until = SystemClock.elapsedRealtime() + 2200
            while (SystemClock.elapsedRealtime() < until) {
                SystemClock.sleep(50)
                val state = model.player.state.value
                if (state.positionMs + 250 < last) loops++
                last = state.positionMs
                assertTrue("A-B playback must stay in its region", state.positionMs in 950..2050)
                assertNull(state.error)
            }
            assertTrue("Actual native clock must wrap around A-B at least twice", loops >= 2)
            main { model.player.clearLoop(); model.player.togglePlayPause(); model.player.seekTo(2500) }
            await(model, "bookmark position") { !it.isPlaying && it.positionMs in 2500..2600 && it.loop == null }
            main { model.player.addBookmark("Runtime cue") }
            await(model, "saved bookmark") { it.bookmarks.any { bookmark -> bookmark.title == "Runtime cue" } }
            val bookmark = model.player.state.value.bookmarks.first { it.title == "Runtime cue" }
            main { model.player.seekTo(4000) }
            await(model, "away from bookmark") { it.positionMs >= 4000 }
            main { model.player.playBookmark(bookmark.id) }
            await(model, "bookmark native seek") { it.positionMs in bookmark.positionMs..bookmark.positionMs + 100 }
            main { model.player.deleteBookmark(bookmark.id) }
            await(model, "bookmark deleted") { it.bookmarks.none { saved -> saved.id == bookmark.id } }

            val saved = AdvancedAudioSettings(preampDb = -4f, toneEnabled = true, bassDb = 3f, stereoWidth = 1.2f)
            main { model.player.setAdvancedAudio(saved); model.player.saveAudioPreset(presetName) }
            await(model, "preset persisted") { presetName in it.presets }
            assertEquals(saved, AdvancedAudioSettings.deserialize(context.getSharedPreferences("luna_audio_presets", 0).getString("preset:$presetName", null)))
            main { model.player.setAdvancedAudio(AdvancedAudioSettings()); model.player.applyAudioPreset(presetName) }
            await(model, "complete preset restored") { it.audio == saved }
            main { model.player.bindOutputPreset(presetName) }
            await(model, "current output profile saved") { it.outputProfile != null }
            main { model.player.bindOutputPreset(null); model.player.resetSound() }
            await(model, "sound and output binding reset") { it.outputProfile == null && it.audio == AdvancedAudioSettings() && it.speed == 1f && it.pitch == 1f }

            main { model.player.setPlaybackOptions(PlaybackOptions(stopAfterCurrent = true)); model.player.play(tracks, 0) }
            await(model, "stop-after playback") { it.isPlaying && it.currentTrack?.id == tracks[0].id }
            main { model.player.seekTo(5500) }
            await(model, "stopped at current source end") { !it.isPlaying && it.currentTrack?.id == tracks[0].id && it.positionMs >= 5800 }
            SystemClock.sleep(300)
            assertEquals(tracks[0].id, model.player.state.value.currentTrack?.id)
            assertFalse(model.player.state.value.isPlaying)

            main { model.player.setPlaybackOptions(PlaybackOptions(gapMs = 600)); model.player.play(tracks, 0) }
            await(model, "gap source plays") { it.isPlaying && it.positionMs < 2000 }
            main { model.player.seekTo(5500) }
            await(model, "configured silent track gap") { it.audioPath.transition == "Track gap" && !it.isPlaying }
            val gapObserved = SystemClock.elapsedRealtime()
            await(model, "next track resumes after gap") { it.currentTrack?.id == tracks[1].id && it.isPlaying }
            assertTrue("The configured gap must not become immediate gapless playback", SystemClock.elapsedRealtime() - gapObserved >= 350)
            Log.i(TAG, "A-B native wraps=$loops, bookmark seek, persistent preset/profile/reset, stop-after-current and 600ms gap passed")
        } finally { main {
            model.player.state.value.bookmarks.filter { it.title == "Runtime cue" }.forEach { model.player.deleteBookmark(it.id) }
            model.player.deleteAudioPreset(presetName)
        } }
    }

    private fun withPlayer(block: (LunaViewModel) -> Unit) {
        checkRequestedBuild()
        val activity = ActivityScenario.launch(MainActivity::class.java)
        lateinit var model: LunaViewModel
        var primaryFailure: Throwable? = null
        try {
            activity.onActivity { model = ViewModelProvider(it)[LunaViewModel::class.java] }
            await(model, "controller") { it.connected }
            main {
                model.player.clearLoop(); model.player.cancelSleepTimer(); model.player.bindOutputPreset(null)
                model.player.resetSound(); model.player.setPlaybackOptions(PlaybackOptions()); model.player.setShuffle(false)
            }
            repeat(2) {
                if (model.player.state.value.repeatMode != 0) {
                    val before = model.player.state.value.repeatMode
                    main { model.player.cycleRepeat() }
                    await(model, "repeat baseline") { it.repeatMode != before }
                }
            }
            block(model)
        } catch (failure: Throwable) {
            primaryFailure = failure
            Log.e(TAG, "Advanced acceptance failed; final state=${runCatching { describe(model.player.state.value) }.getOrNull()}", failure)
            throw failure
        } finally {
            var cleanupFailure: Throwable? = null
            fun recordCleanupFailure(failure: Throwable) {
                Log.e(TAG, "Cleanup failed", failure)
                val existing = cleanupFailure
                if (existing == null) cleanupFailure = failure else existing.addSuppressed(failure)
            }
            runCatching {
                main {
                    model.player.clearLoop(); model.player.cancelSleepTimer(); model.player.bindOutputPreset(null)
                    model.player.resetSound(); model.player.setPlaybackOptions(PlaybackOptions()); model.player.clearQueue()
                }
                await(model, "default settings cleanup") {
                    it.queue.isEmpty() && it.audio == AdvancedAudioSettings() && it.options == PlaybackOptions() &&
                        AdvancedAudioSettings.deserialize(context.getSharedPreferences("luna_playback", 0).getString("advancedAudio", null)) == AdvancedAudioSettings() &&
                        PlaybackOptions.deserialize(context.getSharedPreferences("luna_playback", 0).getString("playbackOptions", null)) == PlaybackOptions()
                }
            }.onFailure(::recordCleanupFailure)
            runCatching { activity.close() }.onFailure(::recordCleanupFailure)
            fixtures.forEach { file ->
                runCatching { assertTrue("Could not remove test fixture $file", !file.exists() || file.delete()) }
                    .onFailure(::recordCleanupFailure)
            }
            fixtures.clear()
            cleanupFailure?.let { failure ->
                val primary = primaryFailure
                if (primary != null) primary.addSuppressed(failure) else throw failure
            }
        }
    }

    private fun wave(name: String, rate: Int, bits: Int, durationMs: Int, amplitude: Double, frequency: Double): Track {
        val file = File(context.cacheDir, "advanced-$name-${System.nanoTime()}.wav")
        fixtures += file
        val frames = rate * durationMs / 1000
        val bytesPerFrame = 2 * bits / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + frames * bytesPerFrame).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * bytesPerFrame)
            .putShort(bytesPerFrame.toShort()).putShort(bits.toShort()).put("data".toByteArray()).putInt(frames * bytesPerFrame)
        val pcm = ByteBuffer.allocate(frames * bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
        val scale = if (bits == 24) 8_388_607 else 32_767
        repeat(frames) { frame ->
            val sample = (sin(2 * PI * frequency * frame / rate) * amplitude * scale).roundToInt()
            repeat(2) {
                if (bits == 16) pcm.putShort(sample.toShort())
                else { pcm.put(sample.toByte()); pcm.put((sample shr 8).toByte()); pcm.put((sample shr 16).toByte()) }
            }
        }
        file.outputStream().use { it.write(header.array()); it.write(pcm.array()) }
        return Track("advanced:$name", file.toURI().toString(), name, artist = "Generated test signal", durationMs = durationMs.toLong(),
            size = file.length(), mimeType = "audio/wav", fileName = file.name)
    }
    private fun <T> main(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return requireNotNull(result).getOrThrow()
    }
    private fun await(model: LunaViewModel, label: String, predicate: (PlaybackState) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < end) {
            val state = model.player.state.value
            if (predicate(state)) return
            state.error?.let { throw AssertionError("$label: $it") }
            SystemClock.sleep(40)
        }
        throw AssertionError("Timed out: $label; ${describe(model.player.state.value)}")
    }
    private fun describe(state: PlaybackState) = "connected=${state.connected}, playing=${state.isPlaying}, current=${state.currentTrack?.id}, " +
        "position=${state.positionMs}, queue=${state.queue.size}, error=${state.error}, path=${state.audioPath}, loop=${state.loop}, " +
        "recoveries=${state.engineRecoveries}, underruns=${state.audioUnderruns}, audio=${state.audio}, options=${state.options}"
    companion object { private const val TAG = "LunaAdvancedAcceptance" }
}
