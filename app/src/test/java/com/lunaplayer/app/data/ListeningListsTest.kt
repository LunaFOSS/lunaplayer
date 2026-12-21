package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Test

class ListeningListsTest {
    @Test fun listsRankCountsAndRecencyAndIncludeTrulyUnplayedTracks() {
        val tracks = listOf("a", "b", "c", "d").map { Track(it, "content://$it", it, durationMs = 60_000) }
        val catalog = LibraryIndex.build(tracks)
        val stats = mapOf("a" to TrackListeningStats(2, 90_000, 50), "b" to TrackListeningStats(5, 180_000, 20),
            "c" to TrackListeningStats(0, 3_000, 0), "removed" to TrackListeningStats(99, 999_999, 100))
        val lists = listeningLists(catalog, stats)
        assertEquals(listOf("b", "a"), lists[0].tracks.map { it.id })
        assertEquals(listOf("a", "b"), lists[1].tracks.map { it.id })
        assertEquals(listOf("c", "d"), lists[2].tracks.map { it.id })
        assertEquals(120_000L, lists[2].durationMs)
    }

    @Test fun largeLibraryListsKeepCatalogOrderForTies() {
        val catalog = LibraryIndex.build(LibraryIndexPerformanceTest.largeLibrary())
        val stats = catalog.tracks.take(50_000).associate { it.id to TrackListeningStats(1, 30_000, 1) }
        val lists = listeningLists(catalog, stats)
        assertEquals(50_000, lists[0].tracks.size)
        assertEquals(100_000, lists[2].tracks.size)
        assertSame(catalog.tracks[0], lists[0].tracks[0])
        assertSame(catalog.tracks[50_000], lists[2].tracks[0])
    }
}
