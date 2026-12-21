package com.lunaplayer.app.playback

import com.lunaplayer.app.data.Track
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class QueueDeletionTest {
    @Test fun allAliasesDisappearAndNextSurvivorBecomesCurrent() {
        val tracks = List(5) { Track("$it", if (it == 1 || it == 3) "file:///deleted.wav" else "file:///$it.wav", "$it") }
        val queue = LogicalQueue().apply { replace(tracks, 1) }
        assertTrue(queue.removeSources(setOf("file:///deleted.wav")))
        assertEquals(listOf("0", "2", "4"), queue.tracks.map { it.id })
        assertEquals("2", queue.current?.id)
        assertFalse(queue.removeSources(setOf("file:///absent.wav")))
    }
    @Test fun shuffleOrderCurrentAndExplicitNextSurviveUnrelatedDeletion() {
        val tracks = List(20) { Track("$it", "file:///$it.wav", "$it") }
        val queue = LogicalQueue().apply { replace(tracks, 7); setShuffle(true, Random(12)); add(listOf(Track("next", "file:///next.wav", "Next")), true) }
        val old = queue.tracks.map { it.id }
        val current = queue.current
        assertTrue(queue.removeSources(setOf("file:///3.wav", "file:///11.wav")))
        assertEquals(old.filterNot { it == "3" || it == "11" }, queue.tracks.map { it.id })
        assertEquals(current, queue.current)
        assertTrue(queue.shuffle)
        assertEquals(listOf("next"), queue.explicitNext.map { queue.source[it].id })
    }
    @Test fun removingLastSourceProducesAnEmptyQueue() {
        val queue = LogicalQueue().apply { replace(listOf(Track("one", "file:///one", "One")), 0) }
        queue.removeSources(setOf("file:///one"))
        assertTrue(queue.source.isEmpty()); assertTrue(queue.tracks.isEmpty()); assertNull(queue.current)
    }
}
