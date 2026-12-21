package com.lunaplayer.app.ui

import com.lunaplayer.app.data.LibraryListIdentity
import com.lunaplayer.app.data.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueueSearchTest {
    private val song = Track("song", "file:///song.flac", "Northern Lights", artist = "夜明け Quartet",
        album = "Evening Sessions", fileName = "take-seven.flac", genre = "Jazz", year = 2026)

    @Test fun searchCombinesMetadataTermsAndRetainsEveryOriginalOccurrence() = runBlocking {
        val other = song.copy(id = "other", title = "Another song", artist = "Different artist", album = "Other album")
        val queue = listOf(other, song, other, song)
        assertArrayEquals(intArrayOf(1, 3), searchQueueIndices(queue, "  NORTHERN\t夜明け\nSESSIONS  "))
        assertArrayEquals(intArrayOf(0, 1, 2, 3), searchQueueIndices(queue, "FLAC 2026"))
        assertArrayEquals(intArrayOf(), searchQueueIndices(queue, "Northern missing"))
        assertEquals(listOf(other, song, other, song), queue)
    }

    @Test fun matchesFollowQueueOrderAndOldResultsRejectChangedSourcesOrQueries() = runBlocking {
        val queue = listOf(song.copy(id = "last", title = "Last light"), song, song.copy(id = "first", title = "First light"))
        val indices = searchQueueIndices(queue, "light")
        assertArrayEquals(intArrayOf(0, 1, 2), indices)
        assertEquals(listOf("last", "song", "first"), indices.map { queue[it].id })
        val result = QueueSearchResult(LibraryListIdentity(queue), "light", indices)
        assertTrue(result.isCurrent(queue, "light"))
        assertFalse(result.isCurrent(queue.toMutableList(), "light"))
        assertFalse(result.isCurrent(queue, "northern"))
    }

    @Test fun largeLogicalQueueKeepsFirstMiddleAndLastOccurrencesAtTheirRealIndices() = runBlocking {
        val ordinary = song.copy(id = "ordinary", title = "Ordinary track")
        val queue = List(150_000) { index -> if (index == 0 || index == 76_789 || index == 149_999) song else ordinary }
        assertArrayEquals(intArrayOf(0, 76_789, 149_999), searchQueueIndices(queue, "Northern"))
        assertEquals(150_000, queue.size)
        assertSame(song, queue.first())
        assertSame(song, queue[76_789])
        assertSame(song, queue.last())
        assertSame(ordinary, queue[76_788])
    }
}
