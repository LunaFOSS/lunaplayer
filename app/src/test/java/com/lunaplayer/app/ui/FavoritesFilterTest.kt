package com.lunaplayer.app.ui

import com.lunaplayer.app.data.*
import org.junit.Assert.*
import org.junit.Test

class FavoritesFilterTest {
    private val first = Track("first", "content://first", "First", artist = "Artist", album = "Album", folder = "Music/Album", genre = "Rock")
    private val second = first.copy(id = "second", uri = "content://second", title = "Second")
    private val catalog = LibraryIndex.build(listOf(first, second))

    @Test fun emptyFavoritesKeepTheSelectedCollectionOpenAndClearRestoresItsTracks() {
        val filtered = catalog.filtered("", emptySet())
        for (category in listOf("Albums", "Artists", "Folders", "Genres")) {
            val original = catalog.groups(category).single()
            val empty = requireNotNull(filteredLibraryGroup(filtered, catalog, category, original.id))
            assertEquals(original.id, empty.id)
            assertEquals(original.name, empty.name)
            assertTrue(empty.tracks.isEmpty())
            assertEquals(0L, empty.durationMs)
            assertSame(original, filteredLibraryGroup(catalog, catalog, category, original.id))
        }
        assertNull(filteredLibraryGroup(filtered, catalog, "Albums", "missing"))
    }

    @Test fun playlistFavoritesRetainPlaylistScopeAndOrderIncludingEmptyResults() {
        val playlist = Playlist("mix", "My playlist", listOf(second.id, first.id))
        val empty = searchedPlaylists(catalog, listOf(playlist), "", emptySet()).single()
        assertEquals(playlist.id, empty.id)
        assertTrue(empty.tracks.isEmpty())
        val favorite = searchedPlaylists(catalog, listOf(playlist), "", setOf(first.id)).single()
        assertEquals(listOf(first), favorite.tracks)
        val cleared = searchedPlaylists(catalog, listOf(playlist), "", null).single()
        assertEquals(listOf(second, first), cleared.tracks)
    }

    @Test fun searchingInsideAPlaylistKeepsItsIdentityWhenNoTracksMatch() {
        val playlist = Playlist("mix", "My playlist", listOf(second.id, first.id))
        assertTrue(searchedPlaylists(catalog, listOf(playlist), "missing", null).isEmpty())
        val selected = searchedPlaylists(catalog, listOf(playlist), "missing", null, playlist.id).single()
        assertEquals(playlist.id, selected.id)
        assertEquals(playlist.name, selected.name)
        assertEquals("0 tracks", selected.subtitle)
        assertEquals(0L, selected.durationMs)
        assertTrue(selected.tracks.isEmpty())
        assertEquals(listOf(second, first), searchedPlaylists(catalog, listOf(playlist), "", null, playlist.id).single().tracks)
    }

    @Test fun selectedPlaylistNameDoesNotOverrideTrackSearchOrFavorites() {
        val playlist = Playlist("mix", "First", listOf(second.id, first.id))
        // Searching the index discovers the collection by its name and preserves its order.
        assertEquals(listOf(second, first), searchedPlaylists(catalog, listOf(playlist), "First", null).single().tracks)
        // Searching within that collection must only return matching tracks.
        assertEquals(listOf(first), searchedPlaylists(catalog, listOf(playlist), "First", null, playlist.id).single().tracks)
        val filtered = searchedPlaylists(catalog, listOf(playlist), "First", setOf(second.id), playlist.id).single()
        assertEquals(playlist.id, filtered.id)
        assertTrue(filtered.tracks.isEmpty())
        assertEquals("0 tracks", filtered.subtitle)
        assertEquals(0L, filtered.durationMs)
    }

    @Test fun selectedPlaylistNameOnlyMatchKeepsAnEmptyScopeAndClearingRestoresOrder() {
        val playlist = Playlist("mix", "Evening focus", listOf(second.id, first.id))
        val selected = searchedPlaylists(catalog, listOf(playlist), "  EVENING  focus ", null, playlist.id).single()
        assertEquals(playlist.name, selected.name)
        assertTrue(selected.tracks.isEmpty())
        assertEquals(listOf(second, first), searchedPlaylists(catalog, listOf(playlist), "  ", null, playlist.id).single().tracks)
        assertEquals(listOf(second, first), searchedPlaylists(catalog, listOf(playlist), "EVENING focus", null).single().tracks)
    }

    @Test fun openingPlaylistConsumesOnlyNonemptyCollectionNameQueries() {
        assertTrue(effectivePlaylistNameMatch("Evening focus", "  FOCUS\u3000evening  "))
        assertFalse(effectivePlaylistNameMatch("Evening focus", "First"))
        assertFalse(effectivePlaylistNameMatch("Evening focus", "Evening Artist"))
        assertFalse(effectivePlaylistNameMatch("Evening focus", " \t "))
    }

    @Test fun searchAndFavoritePositionSlotsRemainSeparateAndBoundedPerContext() {
        val slots = listOf(false, true).flatMap { search ->
            listOf(false, true).map { favorite -> libraryContentStateKey("Tracks", null, search, favorite) }
        }
        assertEquals(4, slots.toSet().size)
        assertNotEquals(libraryContentStateKey("Playlists", "one", false, false),
            libraryContentStateKey("Playlists", "two", false, false))
    }
}
