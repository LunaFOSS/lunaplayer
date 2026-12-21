package com.lunaplayer.app

import android.content.Intent
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.ListeningHistory
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ListeningHistoryRuntimeTest {
    @Test fun nativePlaybackCountsInBackgroundExcludesSeekingAndPersistsToDatabase() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File(context.cacheDir, "history-fixture.mp3")
        instrumentation.context.assets.open("waveforms/dynamics.mp3").use { input -> file.outputStream().use(input::copyTo) }
        val track = Track("history:${System.nanoTime()}", file.toURI().toString(), "History fixture", durationMs = 4_000,
            mimeType = "audio/mpeg", fileName = file.name, size = file.length())
        context.getSharedPreferences("luna_playback", android.content.Context.MODE_PRIVATE).edit().putInt("repeat", 0).commit()
        val history = ListeningHistory.get(context)
        lateinit var model: LunaViewModel
        val activity = ActivityScenario.launch(MainActivity::class.java)
        try {
            activity.onActivity { model = ViewModelProvider(it)[LunaViewModel::class.java] }
            await("controller") { model.player.state.value.connected }
            activity.onActivity {
                model.player.resetSound()
                model.player.setShuffle(false)
                model.player.play(listOf(track), 0)
            }
            await("first playback") { model.player.state.value.isPlaying && model.player.state.value.positionMs >= 200 }
            activity.onActivity { model.player.seekTo(3_500) }
            await("seek then end") { model.player.state.value.positionMs >= 3_900 && !model.player.state.value.isPlaying }
            runBlocking { history.awaitWrites() }
            assertEquals("Seeking to the end cannot count as a play", 0L, runBlocking { history.snapshot() }[track.id]?.playCount ?: 0)
            activity.onActivity { model.player.play(listOf(track), 0) }
            await("restarted playback") { model.player.state.value.isPlaying && model.player.state.value.positionMs in 100..1_500 }
            activity.onActivity { model.player.cycleRepeat() }
            await("repeat all") { model.player.state.value.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ALL }
            activity.onActivity { model.player.cycleRepeat() }
            await("repeat one") { model.player.state.value.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE }
            // Real playback service keeps accounting without the activity or its ViewModel.
            activity.close()
            await("background count", { runBlocking { history.snapshot() }[track.id].toString() }) { runBlocking { history.snapshot() }[track.id]?.playCount == 1L }
            await("background repeat count", { runBlocking { history.snapshot() }[track.id].toString() }) { runBlocking { history.snapshot() }[track.id]?.playCount == 2L }
            SystemClock.sleep(300)
            context.stopService(Intent(context, PlaybackService::class.java))
            SystemClock.sleep(300)
            runBlocking { history.awaitWrites() }
            val stats = requireNotNull(runBlocking { history.snapshot() }[track.id])
            assertEquals(2L, stats.playCount)
            assertTrue("Only time actually listened should accrue: $stats", stats.listenedMs in 6_000..9_500)
            assertTrue(stats.lastPlayedAt > 0)
            // Open an independent read-only connection: this verifies committed on-disk rows.
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("listening-history.db").path,
                null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT plays, listened_ms FROM listening WHERE track_id = ?", arrayOf(track.id)).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(stats.playCount, it.getLong(0))
                    assertEquals(stats.listenedMs, it.getLong(1))
                }
            }
        } finally { activity.close(); context.stopService(Intent(context, PlaybackService::class.java)); file.delete() }
    }

    private fun await(label: String, diagnostics: () -> String = { "" }, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            SystemClock.sleep(100)
        }
        error("Timed out waiting for $label: ${diagnostics()}")
    }
}
