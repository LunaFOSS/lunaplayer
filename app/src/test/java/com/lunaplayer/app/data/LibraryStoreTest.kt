package com.lunaplayer.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryStoreTest {
    private lateinit var context: Context
    private lateinit var store: LibraryStore

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("luna_library_v1", Context.MODE_PRIVATE).edit().clear().commit()
        context.filesDir.listFiles()?.filter { it.name.startsWith("library-") }?.forEach { it.delete() }
        store = LibraryStore(context)
    }

    @Test fun selectedAudioAndUserPreferencesSurviveReopeningStore() {
        val track = Track(
            id = "import:example", uri = "content://documents/audio/12", title = "Title with \"quotes\" and ♫",
            artist = "Artist", album = "Album", albumArtist = "Various artists", durationMs = 123_456,
            trackNumber = 4, discNumber = 2, year = 2026, genre = "Ambient", composer = "Composer",
            mimeType = "audio/flac", fileName = "sample.flac", folder = "Selected documents", size = 2_000_000,
            dateAdded = 1_750_000_000, artworkUri = "content://artwork/12",
        )
        val settings = AppSettings(theme = "light",
            minimumDurationSeconds = 30, sort = "album", descending = true, keepScreenOn = true,
            animateArtworkBackground = false, waveformSeekbar = true, playerGestures = false,
            libraryViews = mapOf("Tracks" to "detailed", "Artists" to "grid", "Playlists:tracks" to "compact"),
            scanRules = ScanRules(listOf("Music"), listOf("Music/Voice"), listOf("sample.mp3"), listOf("^voice")))
        store.saveImportedTracks(listOf(track))
        store.settings = settings
        assertTrue(store.toggleFavorite(track.id))

        val reopened = LibraryStore(context)
        assertEquals(listOf(track), reopened.importedTracks)
        assertEquals(settings, reopened.settings)
        assertEquals(setOf(track.id), reopened.favorites)
    }

    @Test fun playlistEditsKeepOrderAndDoNotDuplicateTracks() {
        val first = store.createPlaylist("  Evening listening  ")
        val second = store.createPlaylist("Focus")
        store.addToPlaylist(first.id, listOf("track:3", "track:1", "track:3"))
        store.addToPlaylist(first.id, listOf("track:2", "track:1"))
        store.renamePlaylist(first.id, "Late evening")
        store.addToPlaylist(second.id, listOf("track:2"))
        store.removePlaylistTrackForUndo(first.id, "track:1")
        store.deletePlaylistForUndo(second.id)

        assertEquals(listOf(Playlist(first.id, "Late evening", listOf("track:3", "track:2"))), LibraryStore(context).playlists)
    }

    @Test fun undoTrackRemovalPreservesLaterChangesAndRestoresItsPosition() {
        val list = store.createPlaylist("Evening")
        store.addToPlaylist(list.id, listOf("one", "two", "three"))
        val undo = requireNotNull(store.removePlaylistTrackForUndo(list.id, "two"))
        store.renamePlaylist(list.id, "Renamed")
        store.addToPlaylist(list.id, listOf("four"))
        assertTrue(store.restorePlaylistEdit(undo))
        assertEquals(Playlist(list.id, "Renamed", listOf("one", "two", "three", "four")), LibraryStore(context).playlists.single())
        assertTrue(store.restorePlaylistEdit(undo))
        assertEquals(4, store.playlists.single().trackIds.size)
    }

    @Test fun undoTrackRemovalUsesSurvivingNeighborAndCannotReviveDeletedTrackOrPlaylist() {
        val list = store.createPlaylist("Order")
        store.addToPlaylist(list.id, listOf("one", "two", "three", "four"))
        val undo = requireNotNull(store.removePlaylistTrackForUndo(list.id, "two"))
        store.removePlaylistTrackForUndo(list.id, "three")
        assertFalse(store.restorePlaylistEdit(undo, deletedTrackIds = setOf("two")))
        assertTrue(store.restorePlaylistEdit(undo))
        assertEquals(listOf("one", "two", "four"), store.playlists.single().trackIds)
        store.deletePlaylistForUndo(list.id)
        assertFalse(store.restorePlaylistEdit(undo))
        assertTrue(store.playlists.isEmpty())
    }

    @Test fun undoPlaylistDeletionPreservesUnresolvedEntriesAndOtherCollections() {
        val first = store.createPlaylist("First")
        val removed = store.createPlaylist("To restore")
        store.addToPlaylist(removed.id, listOf("known", "unresolved", "deleted"))
        val third = store.createPlaylist("Third")
        val undo = requireNotNull(store.deletePlaylistForUndo(removed.id))
        store.renamePlaylist(first.id, "Renamed first")
        store.addToPlaylist(third.id, listOf("another"))
        assertTrue(store.restorePlaylistEdit(undo, deletedTrackIds = setOf("deleted")))
        val result = LibraryStore(context).playlists
        assertEquals(listOf(first.id, removed.id, third.id), result.map { it.id })
        assertEquals("Renamed first", result.first().name)
        assertEquals(listOf("known", "unresolved"), result[1].trackIds)
        assertEquals(listOf("another"), result.last().trackIds)
        assertFalse(store.restorePlaylistEdit(undo))
    }

    @Test fun verifiedDeletionRemovesAllAliasesFromPlaylistsAndFavorites() {
        val imported = Track(id = "import:1", uri = "content://audio/1", title = "Old title")
        val alias = imported.copy(id = "import:alias")
        store.saveImportedTracks(listOf(imported, alias))
        store.saveImportedTracks(listOf(imported.copy(title = "Updated title")))
        assertEquals("Updated title", store.importedTracks.first().title)
        store.toggleFavorite(imported.id)
        store.toggleFavorite(alias.id)
        val playlist = store.createPlaylist("Mixed sources")
        store.addToPlaylist(playlist.id, listOf("media:2", imported.id, alias.id, "media:3"))

        store.removeDeletedTracks(setOf(imported.id), setOf(imported.uri))
        val reopened = LibraryStore(context)

        assertTrue(reopened.importedTracks.isEmpty())
        assertTrue(reopened.favorites.isEmpty())
        assertEquals(listOf("media:2", "media:3"), reopened.playlists.single().trackIds)
    }

    @Test fun blankPlaylistNamesAreRejectedBeforeChangingStoredPlaylists() {
        store.createPlaylist("Existing")
        assertThrows(IllegalArgumentException::class.java) { store.createPlaylist("  \n ") }
        assertEquals(listOf("Existing"), store.playlists.map { it.name })
    }

    @Test fun damagedOptionalStateDoesNotPreventOpeningLibrary() {
        context.getSharedPreferences("luna_library_v1", Context.MODE_PRIVATE).edit()
            .putString("settings", "not JSON")
            .putString("playlists", "[{\"name\":\"Missing ID\"}]")
            .commit()
        assertEquals(AppSettings(), store.settings)
        assertTrue(store.playlists.isEmpty())
    }

    @Test fun twelveThousandTrackCatalogIsCachedAndUnchangedByFavoriteOrSettingEdits() {
        val tracks = List(12_000) { Track("track:$it", "content://audio/$it", "Track $it") }
        store.saveImportedTracks(tracks)
        val reopened = LibraryStore(context)
        val snapshot = reopened.importedTracks
        val bytesBefore = java.io.File(context.filesDir, "library-imports-v2.bin").readBytes()
        reopened.toggleFavorite("track:11999")
        reopened.settings = AppSettings(theme = "light")
        assertSame(snapshot, reopened.importedTracks)
        assertEquals(tracks, snapshot)
        assertArrayEquals(bytesBefore, java.io.File(context.filesDir, "library-imports-v2.bin").readBytes())
    }

    @Test fun warmCatalogReusesImportedObjectsButDetectsAnInterruptedSnapshotUpdate() {
        val first = Track("import:one", "content://audio/one", "One")
        val second = Track("import:two", "content://audio/two", "Two")
        store.importedTracks = listOf(first)
        store.cachedTracks = listOf(first)
        val reopened = LibraryStore(context)
        val snapshot = reopened.cachedTracks
        assertSame(snapshot, reopened.importsFromSnapshot(snapshot))
        assertSame(snapshot, reopened.importedTracks)

        // Simulate process death after durable import storage, before the combined snapshot write.
        store.importedTracks = listOf(first, second)
        val afterInterruptedWrite = LibraryStore(context)
        assertNull(afterInterruptedWrite.importsFromSnapshot(afterInterruptedWrite.cachedTracks))
        assertEquals(listOf(first, second), afterInterruptedWrite.importedTracks)
    }

    @Test fun cachedDeviceCatalogRestoresWithoutAnyImportedCatalogFile() {
        val tracks = (1..3).map { Track("media:$it", "content://media/external/audio/media/$it", "Track $it") }
        store.cachedTracks = tracks
        assertFalse(java.io.File(context.filesDir, "library-imports-v2.bin").exists())
        val reopened = LibraryStore(context)
        val snapshot = reopened.cachedTracks
        assertEquals(tracks, snapshot)
        assertEquals(emptyList<Track>(), reopened.importsFromSnapshot(snapshot))
        assertTrue(reopened.importedTracks.isEmpty())
        assertEquals(3, reopened.catalogPreview?.totalCount)
    }

    @Test fun perCategoryLayoutsSurviveUnrelatedSettingsChanges() {
        store.settings = AppSettings(theme = "light", libraryViews = mapOf(
            "Tracks" to "list", "Artists" to "compact", "Playlists:tracks" to "detailed",
        ))
        val reopened = LibraryStore(context)
        reopened.settings = reopened.settings.copy(keepScreenOn = true)
        val restored = LibraryStore(context).settings
        assertEquals("list", restored.libraryView("Tracks"))
        assertEquals("compact", restored.libraryView("Artists"))
        assertEquals("detailed", restored.libraryView("Playlists:tracks"))
        assertEquals("compact", restored.libraryView("Artists:tracks"))
        assertEquals("light", restored.theme)
    }
}
