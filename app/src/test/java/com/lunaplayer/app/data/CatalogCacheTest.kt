package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatalogCacheTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun streamedCatalogAndSmallPreviewSurviveReopeningAt150kTracks() {
        val tracks = LibraryIndexPerformanceTest.largeLibrary()
        val cache = CatalogCache(directory.root)
        cache.write(tracks)
        val reopened = CatalogCache(directory.root)
        val preview = requireNotNull(reopened.readPreview())
        assertEquals(150_000, preview.totalCount)
        assertEquals(256, preview.tracks.size)
        assertEquals(tracks.take(256), preview.tracks)
        val restored = reopened.read()
        assertEquals(tracks, restored)
        // Repeated artist/genre/folder strings are shared when deserializing the large catalog.
        assertSame(restored[0].artist, restored[1_000].artist)
    }

    @Test fun catalogAndPreviewRepairAndroidMetadataEncoding() {
        val cache = CatalogCache(directory.root)
        val title = "月の光"
        val garbled = String(title.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        val track = Track("japanese", "content://fixture/11806", garbled,
            artist = "Lune", album = "Nuit étoilée", fileName = "月の光.mp3")
        cache.write(listOf(track))
        val expected = track.copy(title = title)
        assertEquals(expected, CatalogCache(directory.root).read().single())
        assertEquals(expected, CatalogCache(directory.root).readPreview()!!.tracks.single())
    }

    @Test fun catalogAndPreviewExcludeNonLocalSources() {
        val cache = CatalogCache(directory.root)
        val kept = Track("document", "content://audio/doc", "Document")
        cache.write(listOf(Track("invalid", "https://example.invalid/audio", "Invalid"), kept))
        assertEquals(listOf(kept), cache.read())
        assertEquals(CatalogPreview(listOf(kept), 1), cache.readPreview())
    }

    @Test fun emptyCatalogAndUnicodeMetadataRoundTrip() {
        val cache = CatalogCache(directory.root)
        assertFalse(cache.exists)
        cache.write(emptyList())
        assertTrue(cache.exists)
        assertEquals(emptyList<Track>(), cache.read())
        val track = Track("unicode", "content://fixture/雪", "🌙 · Étoile", artist = "Björk", durationMs = 900_000, artworkRevision = 1_800_000_000_000)
        cache.write(listOf(track))
        assertEquals(listOf(track), CatalogCache(directory.root).read())
    }
}
