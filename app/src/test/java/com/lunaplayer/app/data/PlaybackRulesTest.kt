package com.lunaplayer.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.playback.LogicalQueue
import com.lunaplayer.app.playback.PlaybackStorage
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackRulesTest {
    private val track = Track("podcast:1", "content://test/1", "Episode one", folder = "Audio/Podcasts/Series", durationMs = 60_000)
    private fun state(vararg rules: PlaybackRule) = PlaybackRulesState(rules.associateBy { ruleId(it.scope, it.key) })

    @Test fun nearestFolderAndTrackOverridesAreIndependentAndBoundarySafe() {
        val rules = state(
            PlaybackRule(PlaybackRuleScope.Folder, "Audio/Podcasts", "Podcasts", podcast = true, excludeShuffle = true),
            PlaybackRule(PlaybackRuleScope.Folder, "Audio/Podcasts/Series", "Series", excludeShuffle = false),
            PlaybackRule(PlaybackRuleScope.Track, track.uri, track.title, podcast = false),
        )
        assertFalse(rules.enabled(track, PlaybackRuleFeature.Podcast))
        assertFalse(rules.enabled(track, PlaybackRuleFeature.ExcludeShuffle))
        assertTrue(rules.enabled(track.copy(uri = "content://test/2"), PlaybackRuleFeature.Podcast))
        assertTrue(rules.enabled(track.copy(uri = "content://test/3", folder = "Audio/Podcasts/Other"), PlaybackRuleFeature.ExcludeShuffle))
        assertFalse(rules.enabled(track.copy(folder = "Audio/PodcastsExtra"), PlaybackRuleFeature.ExcludeShuffle))
        assertFalse(rules.enabled(track.copy(folder = "Other/Audio/Podcasts"), PlaybackRuleFeature.ExcludeShuffle))
        assertEquals("Audio/Podcasts/Series", normalizePlaybackFolder("/Audio//Podcasts/Series/"))
    }

    @Test fun shuffledExclusionsKeepSelectedItemAndSourceButNeverRepeatExcludedSelection() {
        val tracks = List(150_000) { track.copy(id = "$it", uri = "content://test/$it") }
        val queue = LogicalQueue()
        queue.replace(tracks, 8)
        queue.excludedFromShuffle = { it.id.toInt() % 2 == 0 }
        queue.setShuffle(true, Random(3))
        assertSame(tracks, queue.source)
        assertEquals("8", queue.current?.id)
        assertEquals(75_001, queue.tracks.size)
        assertTrue(queue.tracks.drop(1).all { it.id.toInt() % 2 == 1 })
        assertEquals(-1, queue.visibleIndex(2))
        assertEquals(0, queue.visibleIndex(8))
        assertEquals(1, queue.nextIndex(queue.tracks.lastIndex, repeat = true))
        queue.setShuffle(false)
        assertSame(tracks, queue.tracks)
        assertEquals(8, queue.index)
        assertEquals(150_000, queue.tracks.size)
    }

    @Test fun changingExclusionsKeepsOrderAndDoesNotMakeExcludedOnlyQueuesLoop() {
        val tracks = List(4) { track.copy(id = "$it", uri = "content://test/$it") }
        val queue = LogicalQueue()
        queue.replace(tracks, 0)
        queue.setShuffle(true, Random(7))
        val before = queue.tracks.toList()
        queue.excludedFromShuffle = { it.id == before[2].id }
        queue.refreshExclusions()
        assertEquals(before.filterIndexed { index, _ -> index != 2 }, queue.tracks)
        queue.excludedFromShuffle = { true }
        queue.refreshExclusions()
        assertEquals(listOf(tracks[0]), queue.tracks)
        assertNull(queue.nextIndex(0, repeat = true))
        queue.add(listOf(track.copy(id = "new", uri = "content://test/new")), next = false)
        assertEquals(1, queue.tracks.size)
        queue.setShuffle(false)
        assertEquals(5, queue.tracks.size)
    }

    @Test fun explicitPlayNextSurvivesShuffleAndRestoreButCannotRepeat() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val music = track.copy(id = "music", uri = "content://music")
        val queue = LogicalQueue()
        queue.replace(listOf(music), 0)
        queue.excludedFromShuffle = { it.id == track.id }
        queue.setShuffle(true, Random(1))
        queue.add(listOf(track), next = true)
        assertEquals(listOf(music, track), queue.tracks)
        assertEquals(1, queue.nextIndex(0, repeat = true))
        val preferences = context.getSharedPreferences("explicit-next-test", Context.MODE_PRIVATE)
        PlaybackStorage.write(context, preferences, queue.source, queue.order, queue.explicitNext)
        PlaybackStorage.awaitIdle()
        val restored = CompletableFuture<PlaybackStorage.SavedQueue>()
        PlaybackStorage.read(context, preferences) { restored.complete(it) }
        val saved = restored.get(5, TimeUnit.SECONDS)
        val restoredQueue = LogicalQueue()
        restoredQueue.restoreShuffle(true)
        restoredQueue.replace(saved.tracks, 0, saved.order, saved.explicitNext)
        restoredQueue.excludedFromShuffle = queue.excludedFromShuffle
        restoredQueue.refreshExclusions()
        assertEquals(listOf(music, track), restoredQueue.tracks)
        restoredQueue.leaveCurrent(1); restoredQueue.index = 1
        assertEquals(0, restoredQueue.nextIndex(1, repeat = true))
        restoredQueue.leaveCurrent(0); restoredQueue.index = 0
        assertEquals("An explicit podcast is consumed once, even with repeat all", 0, restoredQueue.nextIndex(0, repeat = true))
        assertTrue(restoredQueue.explicitNext.isEmpty())
    }

    @Test fun filteredShuffleOrderRestoresWithoutLosingUnshuffledMembership() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tracks = List(3) { track.copy(id = "$it", uri = "content://test/$it") }
        val preferences = context.getSharedPreferences("podcast-queue-test", Context.MODE_PRIVATE)
        PlaybackStorage.write(context, preferences, tracks, intArrayOf(2, 0))
        PlaybackStorage.awaitIdle()
        val restored = CompletableFuture<PlaybackStorage.SavedQueue>()
        PlaybackStorage.read(context, preferences) { restored.complete(it) }
        val saved = restored.get(5, TimeUnit.SECONDS)
        assertEquals(tracks, saved.tracks)
        assertArrayEquals(intArrayOf(2, 0), saved.order)
        val queue = LogicalQueue()
        queue.restoreShuffle(true)
        queue.replace(saved.tracks, 1, saved.order)
        queue.excludedFromShuffle = { it.id == "1" }
        queue.refreshExclusions()
        assertEquals(listOf(tracks[2], tracks[0]), queue.tracks)
        assertEquals(tracks[0], queue.current)
        queue.setShuffle(false)
        assertEquals(tracks, queue.tracks)
        assertEquals(tracks[0], queue.current)
    }

    @Test fun playNextBeforeShuffleSurvivesRepeatedTogglesAndStaysAheadOfRandomMusic() {
        val music = List(8) { track.copy(id = "music:$it", uri = "content://music/$it") }
        val queue = LogicalQueue()
        queue.replace(music, 2)
        queue.excludedFromShuffle = { it.id == track.id }
        // The two MediaSession command paths can deliver Add before setShuffle.
        queue.add(listOf(track), next = true)
        repeat(3) {
            queue.setShuffle(true, Random(it))
            assertEquals(music[2], queue.current)
            assertEquals(track, queue.tracks[1])
            assertEquals(1, queue.nextIndex(0, repeat = true))
            queue.setShuffle(false)
        }
        queue.setShuffle(true, Random(4))
        queue.leaveCurrent(1); queue.index = 1
        queue.leaveCurrent(2); queue.index = 2
        assertTrue(queue.explicitNext.isEmpty())
        queue.setShuffle(false); queue.setShuffle(true, Random(5))
        assertFalse(queue.tracks.contains(track))
    }

    @Test fun unshuffledInsertMoveAndRemoveKeepExplicitIntentOnTheCorrectSources() {
        val music = List(4) { track.copy(id = "music:$it", uri = "content://music/$it") }
        val second = track.copy(id = "podcast:2", uri = "content://podcast/2")
        val queue = LogicalQueue()
        queue.replace(music, 0)
        queue.excludedFromShuffle = { it.id.startsWith("podcast:") }
        queue.add(listOf(track), next = true)
        queue.add(listOf(second), next = true)
        assertEquals(listOf(second, track), queue.explicitNext.sorted().map { queue.source[it] })
        queue.move(2, 4)
        queue.remove(2)
        assertEquals(setOf(second, track), queue.explicitNext.map { queue.source[it] }.toSet())
        queue.setShuffle(true, Random(1))
        assertEquals(listOf(music[0], second, track), queue.tracks.take(3))
        val third = track.copy(id = "podcast:3", uri = "content://podcast/3")
        queue.add(listOf(third), next = true)
        queue.setShuffle(false); queue.setShuffle(true, Random(2))
        assertEquals(listOf(music[0], third, second, track), queue.tracks.take(4))
        queue.remove(1)
        queue.remove(1)
        assertEquals(listOf(track), queue.explicitNext.map { queue.source[it] })
        queue.replace(music, 0)
        assertTrue(queue.explicitNext.isEmpty())
    }

    @Test fun persistentPositionsResetAndCompletionRespectRulesAndRejectStaleCheckpoints() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("playback-rules.db")
        var store = PlaybackRulesStore.openForTest(context)
        try {
            store.awaitReady()
            store.setRule(PlaybackRuleScope.Folder, "Audio/Podcasts", "Podcasts", PlaybackRuleFeature.Podcast, true)
            store.setRule(PlaybackRuleScope.Track, track.uri, track.title, PlaybackRuleFeature.ExcludeShuffle, true)
            store.checkpoint(track, 12_345)
            store.awaitWrites()
            assertEquals(12_345, store.state.value.resumePosition(track))
            store.closeForTest()
            store = PlaybackRulesStore.openForTest(context)
            store.awaitReady()
            assertEquals(12_345, store.state.value.resumePosition(track))
            assertTrue(store.state.value.enabled(track, PlaybackRuleFeature.ExcludeShuffle))
            val staleRevision = store.resetRevision
            store.resetPositions(setOf(track.uri))
            store.checkpoint(track, 23_456, revision = staleRevision)
            store.awaitWrites()
            assertEquals(0, store.state.value.resumePosition(track))
            store.checkpoint(track, 7_000)
            store.checkpoint(track, 60_000, completed = true)
            store.awaitWrites()
            assertFalse(store.state.value.positions.containsKey(track.uri))
            store.checkpoint(track, 9_000)
            store.setRule(PlaybackRuleScope.Track, track.uri, track.title, PlaybackRuleFeature.Podcast, false)
            store.awaitWrites()
            assertEquals(0, store.state.value.resumePosition(track))
            assertEquals(9_000L, store.state.value.positions[track.uri]?.positionMs)
            store.clearRules(PlaybackRuleFeature.Podcast)
            store.awaitWrites()
            assertFalse(store.state.value.enabled(track, PlaybackRuleFeature.Podcast))
            assertTrue("Clearing podcast rules cannot clear independent shuffle exclusions", store.state.value.enabled(track, PlaybackRuleFeature.ExcludeShuffle))
            store.resetPositions()
            store.awaitWrites()
            assertTrue(store.state.value.positions.isEmpty())
        } finally { store.closeForTest() }
    }

    @Test fun folderPositionResetIsBoundarySafe() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("playback-rules.db")
        val store = PlaybackRulesStore.openForTest(context)
        try {
            store.awaitReady()
            store.setRule(PlaybackRuleScope.Folder, "Audio", "Audio", PlaybackRuleFeature.Podcast, true)
            val other = track.copy(uri = "content://other", folder = "Audio/PodcastsExtra")
            store.checkpoint(track, 4_000); store.checkpoint(other, 8_000)
            store.resetFolder("Audio/Podcasts")
            store.awaitWrites()
            assertEquals(0, store.state.value.resumePosition(track))
            assertEquals(8_000, store.state.value.resumePosition(other))
        } finally { store.closeForTest() }
    }
}
