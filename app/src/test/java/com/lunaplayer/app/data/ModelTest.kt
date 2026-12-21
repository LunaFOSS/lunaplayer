package com.lunaplayer.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelTest {
    @Test fun searchCombinesWordsAcrossTagsWithoutDependingOnCaseOrExtraWhitespace() {
        val wanted = Track("1", "content://1", "A Quiet Room", artist = "Juniper", albumArtist = "Various artists",
            composer = "Ada North", genre = "Ambient", year = 2026, folder = "Music/Lossless", fileName = "room.flac")
        val other = Track("2", "content://2", "A Quiet Room", artist = "Juniper", composer = "Another composer", genre = "Ambient")
        val index = LibraryIndex.build(listOf(other, wanted))
        assertEquals(listOf(wanted), index.filtered("  JUNIPER   north\nLOSSLESS 2026 ambient ").tracks)
        assertEquals(listOf(wanted), index.filtered("various flac quiet").tracks)
        assertEquals(emptyList<Track>(), index.filtered("juniper missing").tracks)
    }

    @Test fun durationFilterIncludesExactThresholdAndKeepsUnknownDurationsByDefault() {
        val tracks = listOf(
            Track("0", "content://0", "A", durationMs = 0),
            Track("1", "content://1", "B", durationMs = 29_999),
            Track("2", "content://2", "C", durationMs = 30_000),
            Track("3", "content://3", "D", durationMs = 90_000),
        )
        assertEquals(tracks, LibraryIndex.build(tracks).tracks)
        assertEquals(listOf("2", "3"), LibraryIndex.build(tracks, AppSettings(minimumDurationSeconds = 30)).tracks.map { it.id })
    }

    @Test fun albumSortPreservesDiscAndTrackSequence() {
        val tracks = listOf(
            Track("d2t1", "content://1", "First on disc two", album = "Night", discNumber = 2, trackNumber = 1),
            Track("d1t3", "content://2", "Third", album = "Night", discNumber = 1, trackNumber = 3),
            Track("d1t1", "content://3", "First", album = "Night", discNumber = 1, trackNumber = 1),
            Track("dawn", "content://4", "Morning", album = "Dawn", discNumber = 1, trackNumber = 1),
        )
        assertEquals(listOf("dawn", "d1t1", "d1t3", "d2t1"), LibraryIndex.build(tracks, AppSettings(sort = "album")).tracks.map { it.id })
    }

    @Test fun descendingTitleAndRecentAddedSortUseTheSelectedDirection() {
        val tracks = listOf(
            Track("b", "content://1", "Beta", dateAdded = 300),
            Track("a", "content://2", "alpha", dateAdded = 100),
            Track("c", "content://3", "charlie", dateAdded = 200),
        )
        assertEquals(listOf("c", "b", "a"), LibraryIndex.build(tracks, AppSettings(descending = true)).tracks.map { it.id })
        assertEquals(listOf("b", "c", "a"), LibraryIndex.build(tracks, AppSettings(sort = "added", descending = true)).tracks.map { it.id })
    }

    @Test fun elapsedTimeHandlesLongRecordingsAndMissingDuration() {
        assertEquals("0:00", formatDuration(-1))
        assertEquals("0:59", formatDuration(59_999))
        assertEquals("1:01", formatDuration(61_000))
        assertEquals("2:03:04", formatDuration(7_384_000))
    }
}
