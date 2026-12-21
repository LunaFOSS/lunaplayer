package com.lunaplayer.app

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Media3 decoding and native clock. URI records share the test provider's 24-second WAV. */
@RunWith(AndroidJUnit4::class)
class PodcastRuntimeTest {
    @Test fun inheritedPodcastPositionsResumeResetAndShuffleIndependently() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        checkRequestedBuild()
        val rules = PlaybackRulesStore.get(context)
        rules.awaitReady()
        val folder = "Luna acceptance/Podcasts"
        val tracks = List(3) { index -> Track("podcast-runtime:$index",
            "content://com.lunaplayer.app.test.playback/podcast$index.wav", "Podcast fixture $index",
            folder = if (index < 2) "$folder/Series" else "Luna acceptance/Music", durationMs = 24_000,
            mimeType = "audio/wav", fileName = "podcast$index.wav") }
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            lateinit var model: LunaViewModel
            activity.onActivity { model = ViewModelProvider(it)[LunaViewModel::class.java] }
            await(model, "controller") { it.connected }
            var primary: Throwable? = null
            try {
                rules.setRule(PlaybackRuleScope.Folder, folder, folder, PlaybackRuleFeature.Podcast, true)
                rules.setRule(PlaybackRuleScope.Folder, folder, folder, PlaybackRuleFeature.ExcludeShuffle, true)
                rules.setRule(PlaybackRuleScope.Track, tracks[1].uri, tracks[1].title, PlaybackRuleFeature.Podcast, false)
                rules.awaitWrites()
                activity.onActivity {
                    model.player.resetSound(); model.player.setPlaybackOptions(PlaybackOptions())
                    model.player.setShuffle(false)
                    repeat(model.player.state.value.repeatMode) { model.player.cycleRepeat() }
                    model.player.play(tracks, 0)
                }
                await(model, "podcast decoded") { it.currentTrack?.id == tracks[0].id && it.isPlaying && it.positionMs > 300 }
                activity.onActivity { model.player.seekTo(8_000) }
                await(model, "native seek") { it.positionMs in 8_000..11_000 }
                activity.onActivity { model.player.togglePlayPause() }
                await(model, "paused checkpoint") { !it.isPlaying }
                val saved = model.player.state.value.positionMs
                rules.awaitWrites()
                assertTrue("Paused native position is durable", rules.state.value.resumePosition(tracks[0]) >= 8_000)
                activity.onActivity { model.player.play(tracks, 2) }
                await(model, "ordinary music") { it.currentTrack?.id == tracks[2].id && it.isPlaying }
                activity.onActivity { model.player.play(tracks, 0) }
                await(model, "podcast restored") { it.currentTrack?.id == tracks[0].id && it.isPlaying && it.positionMs >= saved && it.positionMs < saved + 3_000 }
                activity.onActivity { model.player.seekTo(11_000); model.player.play(tracks, 2); model.player.play(tracks, 0) }
                await(model, "rapid switch retains latest native seek before disk checkpoint") { it.currentTrack?.id == tracks[0].id && it.isPlaying && it.positionMs in 11_000..14_000 }
                rules.resetPositions(setOf(tracks[0].uri))
                await(model, "reset seeks current podcast to beginning") { it.currentTrack?.id == tracks[0].id && it.isPlaying && it.positionMs < 2_000 }
                activity.onActivity { model.player.play(tracks, 1) }
                await(model, "override track") { it.currentTrack?.id == tracks[1].id && it.isPlaying }
                activity.onActivity { model.player.seekTo(10_000) }
                await(model, "override seek") { it.positionMs in 10_000..13_000 }
                activity.onActivity { model.player.play(tracks, 2); model.player.play(tracks, 1) }
                await(model, "disabled podcast does not resume") { it.currentTrack?.id == tracks[1].id && it.isPlaying && it.positionMs < 2_000 }
                activity.onActivity { model.player.setShuffle(true) }
                await(model, "excluded selection stays playable, other podcasts omitted") { it.shuffle && it.queue.size == 2 && it.currentTrack?.id == tracks[1].id }
                assertEquals(setOf(tracks[1].id, tracks[2].id), model.player.state.value.queue.map { it.id }.toSet())
                activity.onActivity { model.player.next() }
                await(model, "shuffle advances only eligible music") { it.currentTrack?.id == tracks[2].id && it.isPlaying }
                activity.onActivity { model.player.setShuffle(false) }
                await(model, "unshuffled membership preserved") { !it.shuffle && it.queue.size == 3 }
                activity.onActivity { model.player.setShuffle(true); model.player.addNext(tracks[0]); model.player.cycleRepeat() }
                await(model, "explicit play next survives shuffle filter") { it.shuffle && it.queue.size == 2 && it.repeatMode == 2 }
                activity.onActivity { model.player.next() }
                await(model, "explicit excluded podcast plays next") { it.currentTrack?.id == tracks[0].id && it.isPlaying }
                activity.onActivity { model.player.next() }
                await(model, "repeat all returns to eligible music") { it.currentTrack?.id == tracks[2].id && it.isPlaying }
                activity.onActivity { model.player.next() }
                SystemClock.sleep(400)
                assertEquals("Consumed explicit podcast cannot shuffle in again", tracks[2].id, model.player.state.value.currentTrack?.id)
                activity.onActivity { model.player.setShuffle(false); model.player.cycleRepeat(); model.player.cycleRepeat() }
                await(model, "restore sequential repeat off") { !it.shuffle && it.repeatMode == 0 }
                activity.onActivity { model.player.play(listOf(tracks[0]), 0) }
                await(model, "podcast before completion") { it.currentTrack?.id == tracks[0].id && it.isPlaying }
                activity.onActivity { model.player.seekTo(23_000) }
                await(model, "natural completion clears podcast position") { it.currentTrack?.id == tracks[0].id && !it.isPlaying && it.positionMs >= 23_800 }
                rules.awaitWrites()
                assertEquals(0L, rules.state.value.resumePosition(tracks[0]))
                activity.onActivity { model.player.play(tracks, 2) }
                await(model, "switch away after completion") { it.currentTrack?.id == tracks[2].id && it.isPlaying }
                rules.awaitWrites()
                assertEquals("Switching away cannot resurrect an ended position", 0L, rules.state.value.resumePosition(tracks[0]))
                activity.onActivity { model.player.play(listOf(tracks[0]), 0) }
                await(model, "completed podcast restarts at beginning") { it.isPlaying && it.positionMs in 100..2_000 }
                assertNull(model.player.state.value.error)
                Log.i("LunaPodcastAcceptance", "Native pause/switch/rapid resume/reset/completion passed; folder inheritance and track override independent of shuffle; unshuffled source membership preserved")
            } catch (failure: Throwable) { primary = failure; throw failure }
            finally {
                var cleanup: Throwable? = null
                fun cleanup(action: () -> Unit) { runCatching(action).onFailure { if (cleanup == null) cleanup = it else cleanup!!.addSuppressed(it) } }
                cleanup { activity.onActivity { model.player.clearQueue(); model.player.setShuffle(false); model.player.setPlaybackOptions(PlaybackOptions()) }; await(model, "cleanup queue") { it.queue.isEmpty() } }
                cleanup {
                    PlaybackRuleFeature.entries.forEach { feature ->
                        rules.setRule(PlaybackRuleScope.Folder, folder, folder, feature, null)
                        tracks.forEach { rules.setRule(PlaybackRuleScope.Track, it.uri, it.title, feature, null) }
                    }
                    rules.resetPositions(tracks.mapTo(hashSetOf()) { it.uri }); rules.awaitWrites()
                }
                cleanup?.let { if (primary == null) throw it else primary!!.addSuppressed(it) }
            }
        }
    }
    private fun await(model: LunaViewModel, label: String, predicate: (PlaybackState) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val state = model.player.state.value
            if (predicate(state)) return
            assertNull("$label playback error", state.error)
            SystemClock.sleep(40)
        }
        throw AssertionError("Timed out: $label; ${model.player.state.value}")
    }
}
