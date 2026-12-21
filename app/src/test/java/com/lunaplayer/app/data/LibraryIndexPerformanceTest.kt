package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Test
import kotlin.system.measureNanoTime

class LibraryIndexPerformanceTest {
    @Test fun oneHundredFiftyThousandTracksHaveConstantTimeWarmCategoryAccess() {
        val tracks = largeLibrary()
        val index = LibraryIndex.build(tracks)
        assertEquals(150_000, index.tracks.size)
        assertEquals(1_000, index.groups("Artists").size)
        assertEquals(15_000, index.groups("Albums").size)
        val artists = index.groups("Artists")
        val albums = index.groups("Albums")
        val firstArtist = artists.first()
        val navigationMs = measureNanoTime {
            repeat(20_000) {
                assertSame(artists, index.groups("Artists"))
                assertSame(albums, index.groups("Albums"))
                assertSame(firstArtist, index.group("Artists", firstArtist.id))
                assertEquals("track:149999", index.byId["track:149999"]?.id)
            }
        } / 1_000_000
        // This catches accidental full-list filtering/grouping during tab lookup without a tight device budget.
        assertTrue("Warm lookups must not traverse 150k tracks ($navigationMs ms)", navigationMs < 1_000)
        assertEquals(150, firstArtist.tracks.size)
    }

    @Test fun filteredIndexPreservesSearchTagsAndPlaylistOrder() {
        val wanted = Track("wanted", "content://wanted", "A quiet song", artist = "Juniper",
            composer = "Ada North", folder = "Music/Lossless", year = 2026, durationMs = 120_000)
        val other = Track("other", "content://other", "Another song", artist = "Juniper", durationMs = 30_000)
        val index = LibraryIndex.build(listOf(other, wanted))
        assertSame(index, index.filtered(""))
        val searched = index.filtered("NORTH lossless 2026")
        assertEquals(listOf(wanted), searched.tracks)
        assertEquals(listOf(wanted), index.filtered("", setOf("wanted")).tracks)
        val playlist = index.playlistGroups(listOf(Playlist("list", "Ordered", listOf("wanted", "missing", "other")))).single()
        assertEquals(listOf(wanted, other), playlist.tracks)
        assertEquals(150_000L, playlist.durationMs)
    }

    companion object {
        fun largeLibrary(): List<Track> = List(150_000) { index ->
            Track(id = "track:$index", uri = "content://media/external/audio/media/$index",
                title = "Track ${index.toString().padStart(6, '0')}", artist = "Artist ${index % 1_000}",
                album = "Album ${index / 10}", albumArtist = "Various artists",
                durationMs = 180_000 + index.toLong(), trackNumber = index % 10 + 1, discNumber = 1,
                year = 2026, genre = "Genre ${index % 20}", composer = "Composer ${index % 40}",
                mimeType = "audio/flac", fileName = "$index.flac", folder = "Music/${index % 128}",
                size = 10_000_000L + index, artworkUri = "content://media/external/audio/albumart/${index / 10}")
        }
    }
}
