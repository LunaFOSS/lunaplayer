package com.lunaplayer.app.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.debug.DebugLog
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackOnlyStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences = context.getSharedPreferences("playback-only-storage-test", Context.MODE_PRIVATE)
    private val first = Track("first", "content://library/first", "First")
    private val second = Track("second", "content://library/second", "Second")
    private val external = Track("external:unique", "content://external/private.wav", "Private audio")

    @Test fun unsupportedSourcesCannotDisplaceTheSelectedLocalTrack() {
        val file = second.copy(uri = "file:/library/second.mp3")
        val tracks = listOf(first, Track("invalid:1", "other://invalid/song", "One"), file,
            Track("invalid:2", "", "Two"), Track("invalid:3", "https://example.invalid/3", "Three"))
        // Inject unsupported sources directly because the queue writer redacts them.
        val saved = JSONObject().put("tracks", JSONArray(tracks.map { it.toJson() }))
            .put("order", JSONArray(listOf(3, 2, 1, 4, 0)))
            .put("explicitNext", JSONArray(listOf(1, 0, 4)))
        File(context.filesDir, "playback-queue.json").writeText(saved.toString())

        val restored = read(1)
        assertEquals(listOf(first, file), restored.tracks)
        assertArrayEquals(intArrayOf(1, 0), restored.order)
        assertArrayEquals(intArrayOf(0), restored.explicitNext)
        assertEquals(0, restored.restoreIndex)
        assertTrue(restored.canResumePosition)

        val skipped = read(2)
        assertEquals(1, skipped.restoreIndex)
        assertFalse(skipped.canResumePosition)

        save(tracks)
        val written = File(context.filesDir, "playback-queue.json").readText()
        assertTrue(JSONObject(written).getJSONArray("tracks").isNull(1))
        assertFalse(written.contains("example.invalid"))
    }

    @Test fun invalidQueuesOnlyProduceRedactedOptInDiagnostics() = runBlocking {
        val log = DebugLog.get(context)
        File(context.filesDir, "playback-queue.json").writeText("""{"order":["${external.uri}"]}""")
        try {
            log.setRecording(false)
            log.clear()
            assertTrue(read(0).tracks.isEmpty())
            assertTrue(log.snapshot().isEmpty())
            log.setRecording(true)
            assertTrue(read(0).tracks.isEmpty())
            val snapshot = log.snapshot()
            assertTrue(snapshot.contains("Queue"))
            assertFalse(snapshot.contains(external.uri))
            assertTrue(ShadowLog.getLogsForTag("LunaQueueStorage").isEmpty())
        } finally {
            log.setRecording(false)
            log.clear()
        }
    }

    @Test fun externalEntriesRedactEverythingWhileShuffleAndSelectedOccurrenceSurvive() {
        val tail = Track("last", "content://library/last", "Last")
        // Source 0 is excluded from shuffle, and sources 2 and 4 are duplicate tracks.
        val tracks = listOf(first, external, second, external, second, tail)
        save(tracks, intArrayOf(5, 1, 4, 3, 2), intArrayOf(1, 4, 3, 5))

        val stored = File(context.filesDir, "playback-queue.json").readText()
        assertFalse(stored.contains(external.uri))
        assertFalse(stored.contains(external.id))
        assertFalse(stored.contains(external.title))
        val storedTracks = JSONObject(stored).getJSONArray("tracks")
        assertEquals(tracks.size, storedTracks.length())
        assertTrue(storedTracks.isNull(1))
        assertTrue(storedTracks.isNull(3))

        val restored = read(2)
        assertEquals(listOf(first, second, second, tail), restored.tracks)
        assertArrayEquals(intArrayOf(3, 2, 1), restored.order)
        assertArrayEquals(intArrayOf(2, 3), restored.explicitNext)
        assertEquals(1, restored.restoreIndex)
        assertTrue(restored.canResumePosition)
    }

    @Test fun removingTheCurrentExternalEntryChoosesTheNextOrPreviousSurvivorAtZero() {
        save(listOf(first, external, second, external))
        val withNext = read(1)
        assertEquals(listOf(first, second), withNext.tracks)
        assertNull(withNext.order)
        assertEquals(1, withNext.restoreIndex)
        assertFalse(withNext.canResumePosition)

        val withPrevious = read(3)
        assertEquals(1, withPrevious.restoreIndex)
        assertFalse(withPrevious.canResumePosition)
    }

    @Test fun invalidShuffleOrderFallsBackToSourceOrderAndDoesNotReuseTheOldPosition() {
        save(listOf(first, external, second), intArrayOf(2, 2), intArrayOf(0, 1, 2, 2, 99))
        val restored = read(0)
        assertEquals(listOf(first, second), restored.tracks)
        assertNull(restored.order)
        assertArrayEquals(intArrayOf(0, 1), restored.explicitNext)
        assertEquals(0, restored.restoreIndex)
        assertFalse(restored.canResumePosition)
    }

    @Test fun noVisibleSurvivorsRestoreSourceMembershipOrAnEmptyQueue() {
        save(listOf(external, first), intArrayOf(0))
        val hiddenSurvivor = read(0)
        assertEquals(listOf(first), hiddenSurvivor.tracks)
        assertNull(hiddenSurvivor.order)
        assertEquals(0, hiddenSurvivor.restoreIndex)
        assertFalse(hiddenSurvivor.canResumePosition)

        save(listOf(external), intArrayOf(0), intArrayOf(0))
        val empty = read(0)
        assertTrue(empty.tracks.isEmpty())
        assertTrue(empty.explicitNext.isEmpty())
        assertFalse(empty.canResumePosition)
    }

    private fun save(tracks: List<Track>, order: IntArray? = null, explicitNext: IntArray = intArrayOf()) {
        PlaybackStorage.write(context, preferences, tracks, order, explicitNext)
        PlaybackStorage.awaitIdle()
    }

    private fun read(savedIndex: Int): PlaybackStorage.SavedQueue {
        val result = CompletableFuture<PlaybackStorage.SavedQueue>()
        PlaybackStorage.read(context, preferences, savedIndex) { result.complete(it) }
        return result.get(5, TimeUnit.SECONDS)
    }
}
