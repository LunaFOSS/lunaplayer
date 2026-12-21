package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private var launchStarted = 0L
    private val cachedLibrary = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            val tracks = List(150_000) { index ->
                Track(id = "media:$index", uri = "content://com.lunaplayer.app.test.playback/track$index.wav",
                    title = "Track ${index.toString().padStart(6, '0')}",
                    artist = "Artist ${(index % 5_000).toString().padStart(4, '0')}",
                    album = "Album ${(index % 10_000).toString().padStart(5, '0')}",
                    folder = "Music/${index % 100}", genre = "Genre ${index % 20}",
                    durationMs = 24_000, mimeType = "audio/wav", fileName = "track$index.wav")
            }
            LibraryStore(context).cachedTracks = tracks
            launchStarted = SystemClock.elapsedRealtime()
        }

        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
            context.filesDir.listFiles()?.filter { it.name.startsWith("library-") || it.name.startsWith("playback-queue") }
                ?.forEach { it.delete() }
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(cachedLibrary).around(compose)

    @Test fun cached150kCatalogOpensAndNavigatesWithoutRescanningOrRebuildingGroups() {
        awaitText("Track 000000")
        val firstRowsMs = SystemClock.elapsedRealtime() - launchStarted
        lateinit var model: LunaViewModel
        compose.runOnUiThread { model = ViewModelProvider(compose.activity)[LunaViewModel::class.java] }
        compose.waitUntil(60_000) { model.library.value.ready }
        assertEquals(150_000, model.library.value.tracks.size)
        val readyMs = SystemClock.elapsedRealtime() - launchStarted
        val initialCatalog = model.library.value.catalog
        val tabTimes = mutableListOf<Long>()
        val frames = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val frameThread = HandlerThread("LunaTestFrames").apply { start() }
        val frameListener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            frames.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION))
        }
        compose.runOnUiThread { compose.activity.window.addOnFrameMetricsAvailableListener(frameListener, Handler(frameThread.looper)) }
        try {
        repeat(4) {
            val start = SystemClock.elapsedRealtime()
            compose.onNode(hasText("Artists") and hasClickAction()).performClick()
            awaitText("Artist 0000")
            tabTimes += SystemClock.elapsedRealtime() - start
            compose.onNode(hasText("Tracks") and hasClickAction()).performClick()
            awaitText("Track 000000")
            assertTrue("Tab navigation must reuse the built catalog", initialCatalog === model.library.value.catalog)
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(120_000)
        compose.onNodeWithText("Track 120000").assertIsDisplayed()
        // Exercise repeated actual scroll gestures with the full list retained.
        repeat(6) { compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp(durationMillis = 120) } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText("Track 000000").assertIsDisplayed()
        assertTrue("Catalog should remain cached while scrolling", initialCatalog === model.library.value.catalog)
        } finally {
            compose.runOnUiThread { compose.activity.window.removeOnFrameMetricsAvailableListener(frameListener) }
            frameThread.quitSafely()
        }
        val frameTimes = synchronized(frames) { frames.filter { it > 0 }.sorted() }
        if (frameTimes.isNotEmpty()) {
            val p50 = frameTimes[(frameTimes.size - 1) / 2] / 1_000_000.0
            val p95 = frameTimes[((frameTimes.size - 1) * .95).toInt()] / 1_000_000.0
            Log.i("LunaRuntimeAcceptance", "150,000-track navigation/scroll frames: count=${frameTimes.size}, p50=${p50}ms, p95=${p95}ms, max=${frameTimes.last() / 1_000_000.0}ms (software-rendered emulator)")
        }
        compose.runOnUiThread { model.player.play(model.library.value.catalog.tracks, 120_000) }
        compose.waitUntil(30_000) { model.player.state.value.isPlaying }
        // Recreate while a large queue is alive: covers the catalog/queue memory combination,
        // retained playback, and reopening the library without a fresh MediaStore scan.
        val restartAt = SystemClock.elapsedRealtime()
        compose.activityRule.scenario.recreate()
        awaitText("Track 000000")
        compose.runOnUiThread { model = ViewModelProvider(compose.activity)[LunaViewModel::class.java] }
        compose.waitUntil(60_000) { model.library.value.ready }
        assertEquals(150_000, model.library.value.tracks.size)
        assertEquals(150_000, model.player.state.value.queue.size)
        assertTrue("Playback should survive reopening the library", model.player.state.value.isPlaying)
        val restartMs = SystemClock.elapsedRealtime() - restartAt
        compose.onNode(hasContentDescription("Player") and hasClickAction()).performClick()
        val locateAt = SystemClock.elapsedRealtime()
        compose.onNodeWithContentDescription("Open track: Track 120000").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("Options for Track 120000").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Options for Track 120000").assertIsDisplayed()
        compose.onNode(hasText("Tracks") and hasClickAction()).assertIsSelected()
        Log.i("LunaRuntimeAcceptance", "Title-to-all-tracks located item 120,000 in ${SystemClock.elapsedRealtime() - locateAt}ms (includes page fade/instrumentation)")
        compose.runOnUiThread { model.player.clearQueue() }
        Log.i("LunaRuntimeAcceptance", "Cached 150,000-track catalog: first rows ${firstRowsMs}ms, full index ${readyMs}ms, artist-tab round trips ${tabTimes}ms (instrumentation overhead included)")
        Log.i("LunaRuntimeAcceptance", "150,000-track library recreation with active full queue: ${restartMs}ms")
    }

    private fun awaitText(text: String) {
        compose.waitUntil(30_000) {
            compose.waitForIdle()
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
