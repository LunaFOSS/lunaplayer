package com.lunaplayer.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryPresentationTest {
    @Test fun importedFolderKeepsItsCachedKeyAndShowsTheNewAppName() {
        val cached = Track("import:one", "file:///one.mp3", "One", folder = "Imported into LunaPlayer")
        val added = Track("import:two", "file:///two.mp3", "Two", folder = IMPORTED_FOLDER_KEY)
        val index = LibraryIndex.build(listOf(cached, added))
        val folder = index.groups("Folders").single()
        assertSame(folder, index.group("Folders", cached.folder))
        assertEquals("Imported into Luna Player", folder.name)
        assertEquals(folder.name, folder.subtitle)
        assertEquals(folder.name, LibraryMetadataField.FOLDER.value(cached))
        assertEquals(cached.folder, cached.copy(id = "media:123").folderLabel)
    }

    @Test fun customLabelsRoundTripWithOrderAndExplicitEmptyDistinctFromDefaults() {
        val ordered = listOf(LibraryMetadataField.YEAR, LibraryMetadataField.ALBUM_ARTIST, LibraryMetadataField.FOLDER)
        val settings = mapOf(
            "Tracks" to LibraryPresentation(titleSource = LibraryTitleSource.FILE_NAME, metadataFields = ordered, showDuration = false),
            "Albums:tracks" to LibraryPresentation(metadataFields = emptyList(), titlesOnly = true),
            "Playlists:tracks" to LibraryPresentation(),
        )
        assertEquals(settings, LibraryPresentationCodec.decode(JSONObject(LibraryPresentationCodec.encode(settings).toString())))
        val malformed = LibraryPresentationCodec.decode(JSONObject("""{"Tracks":{"titleSource":"future","titlesOnly":"true",
            "showDuration":17,"metadataFields":["YEAR","future","YEAR","ARTIST"]}}"""))
        assertEquals(LibraryPresentation(metadataFields = listOf(LibraryMetadataField.YEAR, LibraryMetadataField.ARTIST)), malformed["Tracks"])
    }

    @Test fun layoutDefaultsDifferWhileCustomFieldsSkipMissingValues() {
        val track = track("Tagged title", number = 4).copy(fileName = "04 - File name.flac", artist = "Artist", album = "Album",
            albumArtist = "Album artist", year = 2024, genre = "Jazz", folder = "Music/Evening/")
        val defaults = LibraryPresentation()
        assertEquals(LibraryTrackLabels("Tagged title", listOf("Artist · Album"), "2024"), libraryTrackLabels(track, defaults, "compact"))
        assertEquals(LibraryTrackLabels("Tagged title", listOf("Artist")), libraryTrackLabels(track, defaults, "grid"))
        assertEquals(listOf("Artist · Album", "Album artist · Jazz · 1.4", "04 - File name.flac"), libraryTrackLabels(track, defaults, "detailed").lines)
        assertTrue(defaults.showsDuration("compact"))
        assertFalse(defaults.showsDuration("grid"))
        val custom = defaults.copy(titleSource = LibraryTitleSource.FILE_NAME, metadataFields = listOf(
            LibraryMetadataField.YEAR, LibraryMetadataField.FOLDER, LibraryMetadataField.GENRE, LibraryMetadataField.DISC_TRACK))
        assertEquals(LibraryTrackLabels("04 - File name.flac", listOf("2024 · Evening · Jazz · 1.4")), libraryTrackLabels(track, custom, "compact"))
        val incomplete = track.copy(year = 0, genre = " ", trackNumber = 0, fileName = "")
        assertEquals(LibraryTrackLabels("Tagged title", listOf("Evening")), libraryTrackLabels(incomplete, custom, "detailed"))
        assertEquals(LibraryTrackLabels("04 - File name.flac", emptyList()), libraryTrackLabels(track, custom.copy(titlesOnly = true), "detailed"))
        assertFalse(custom.copy(titlesOnly = true, showDuration = true).showsDuration("grid"))
        assertEquals(emptyList<String>(), libraryTrackLabels(track, defaults.copy(metadataFields = emptyList()), "list").lines)
    }

    @Test fun newSortsUseTheirOwnRailLabelsAndNumericOrdersHaveNoAlphabet() = runBlocking {
        val first = track("Alpha").copy(fileName = "Zulu.flac", folder = "Music/Evening", year = 2002)
        val second = track("Zulu").copy(fileName = "Alpha.flac", folder = "Other/Dawn", year = 1999)
        val source = listOf(first, second)
        val cache = LibraryOrderCache()
        listOf("filename", "folder", "year").forEach { sort ->
            assertEquals(listOf(second, first), cache.tracks(source, LibrarySortOrder(sort, false)))
            assertEquals(listOf(first, second), cache.tracks(source, LibrarySortOrder(sort, true)))
        }
        assertEquals("Zulu.flac", libraryTrackAlphabetLabel(first, "filename"))
        assertEquals("Evening", libraryTrackAlphabetLabel(first, "folder"))
        assertTrue(libraryAlphabeticalTrackSorts.containsAll(listOf("filename", "folder")))
        assertTrue(listOf("year", "duration", "track", "added").none { it in libraryAlphabeticalTrackSorts })
    }

    @Test fun independentContextsRoundTripWithoutFreezingLayoutDefaults() {
        val values = mapOf(
            "Tracks" to LibraryPresentation(showArtwork = false, showAlbum = false, showFormat = false,
                showTrackNumber = true, sort = "added", descending = true, tapAction = LibraryTapAction.ENQUEUE),
            "Albums" to LibraryPresentation(sort = "count", descending = false),
            "Albums:tracks" to LibraryPresentation(tapAction = LibraryTapAction.PLAY_STAY),
            "Playlists:tracks" to LibraryPresentation(),
        )
        val decoded = LibraryPresentationCodec.decode(JSONObject(LibraryPresentationCodec.encode(values).toString()))
        assertEquals(values, decoded)
        val settings = AppSettings(libraryPresentation = decoded)
        assertFalse(settings.libraryPresentationFor("Tracks").showArtwork)
        assertTrue(settings.libraryPresentationFor("Folders:tracks").showArtwork)
        assertNull(decoded.getValue("Albums:tracks").showAlbum)
        assertFalse(decoded.getValue("Albums:tracks").showsAlbum("grid"))
        assertTrue(decoded.getValue("Albums:tracks").showsAlbum("compact"))
        assertTrue(decoded.getValue("Albums:tracks").showsTrackNumber("detailed"))
        assertFalse(decoded.getValue("Albums:tracks").showsTrackNumber("list"))
    }

    @Test fun malformedOrFutureValuesFallBackAndUnsupportedContextsAreBounded() {
        val json = JSONObject("""{
            "Tracks":{"sort":"count","descending":true,"showArtwork":"false","tapAction":"future"},
            "Albums":{"sort":"artist","showAlbum":42},
            "Folders:tracks":{"sort":"duration","descending":"true","showFormat":false},
            "Playlists:tracks":{"descending":true},
            "Unknown":{"sort":"title"},"Genres":"invalid"
        }""")
        val values = LibraryPresentationCodec.decode(json)
        assertEquals(setOf("Tracks", "Albums", "Folders:tracks", "Playlists:tracks"), values.keys)
        assertEquals(LibraryPresentation(), values.getValue("Tracks"))
        assertEquals(LibraryPresentation(), values.getValue("Albums"))
        assertEquals(LibraryPresentation(), values.getValue("Playlists:tracks"))
        assertEquals(LibraryPresentation(sort = "duration", showFormat = false), values.getValue("Folders:tracks"))
        assertTrue(LibraryPresentationCodec.decode(null).isEmpty())
        assertEquals(0, LibraryPresentationCodec.encode(mapOf("Unknown" to LibraryPresentation())).length())
    }

    @Test fun defaultsPreserveExactAlbumAndPlaylistSequencesAndInheritOnlyOnExplicitSort() = runBlocking {
        val source = listOf(track("Z", number = 1), track("A", number = 2))
        val defaults = LibraryPresentation()
        val cache = LibraryOrderCache()
        assertNull(defaults.order(tracks = true, globalDescending = true))
        assertSame(source, cache.tracks(source, defaults.order(true, true)))
        assertSame(source, cache.tracks(source, defaults.copy(descending = true).order(true, true)))
        assertEquals(LibrarySortOrder("title", true), defaults.copy(sort = "title").order(true, true))
        assertEquals(LibrarySortOrder("title", false), defaults.copy(sort = "title").order(false, true))
        assertEquals(LibrarySortOrder("title", false), defaults.copy(sort = "title", descending = false).order(true, true))
    }

    @Test fun trackSortsRunOffCallerThreadAndLeaveSourceUntouched() = runBlocking {
        val caller = Thread.currentThread()
        val readThreads = CopyOnWriteArrayList<Thread>()
        val records = listOf(track("Zulu", number = 1, duration = 30), track("alpha", number = 3, duration = 10), track("Beta", number = 2, duration = 20))
        val source = object : AbstractList<Track>() {
            override val size: Int get() = records.size
            override fun get(index: Int): Track { readThreads += Thread.currentThread(); return records[index] }
        }
        val cache = LibraryOrderCache()
        val byTitle = cache.tracks(source, LibrarySortOrder("title", false))
        assertEquals(listOf("alpha", "Beta", "Zulu"), byTitle.map(Track::title))
        assertTrue("Sorting must read records only from a worker", readThreads.isNotEmpty() && readThreads.none { it === caller })
        assertEquals(listOf("alpha", "Beta", "Zulu"), cache.tracks(source, LibrarySortOrder("track", true)).map(Track::title))
        assertEquals(listOf("alpha", "Beta", "Zulu"), cache.tracks(source, LibrarySortOrder("duration", false)).map(Track::title))
        assertEquals(listOf("Zulu", "alpha", "Beta"), records.map(Track::title))
    }

    @Test fun visualEditsReuseSortedListAndSourceIdentityPreventsStaleResults() = runBlocking {
        val source = listOf(track("Z"), track("A"))
        val cache = LibraryOrderCache()
        val preferences = LibraryPresentation(sort = "title")
        val sorted = cache.tracks(source, preferences.order(true, false))
        val changedVisuals = preferences.copy(showArtwork = false, showFormat = false, showAlbum = false,
            showTrackNumber = true, tapAction = LibraryTapAction.ENQUEUE)
        assertSame(sorted, cache.peekTracks(source, changedVisuals.order(true, false)))
        assertSame(sorted, cache.tracks(source, changedVisuals.order(true, false)))
        val equalButRebuiltSource = source.toMutableList()
        assertNull(cache.peekTracks(equalButRebuiltSource, preferences.order(true, false)))
        assertNotSame(sorted, cache.tracks(equalButRebuiltSource, preferences.order(true, false)))
        assertEquals(LibraryListIdentity(source), LibraryListIdentity(source))
        assertNotEquals(LibraryListIdentity(source), LibraryListIdentity(equalButRebuiltSource))
    }

    @Test fun groupSortsApplyToActualCountsAndDurationsWithoutChangingDefaultListeningOrder() = runBlocking {
        val source = listOf(
            LibraryGroup("recent", "Recently played", "", listOf(track("A"), track("B")), 10),
            LibraryGroup("alpha", "Alpha", "", listOf(track("C")), 50),
            LibraryGroup("zulu", "Zulu", "", listOf(track("D"), track("E"), track("F")), 20),
        )
        val cache = LibraryOrderCache()
        assertSame(source, cache.groups(source, null))
        assertEquals(listOf("alpha", "recent", "zulu"), cache.groups(source, LibrarySortOrder("title", false)).map { it.id })
        assertEquals(listOf("zulu", "recent", "alpha"), cache.groups(source, LibrarySortOrder("count", true)).map { it.id })
        assertEquals(listOf("recent", "zulu", "alpha"), cache.groups(source, LibrarySortOrder("duration", false)).map { it.id })
    }

    @Test fun navigationCacheEvictsByEntriesAndRecordCount() = runBlocking {
        val first = listOf(track("C"), track("A"))
        val second = listOf(track("D"), track("B"))
        val third = listOf(track("F"), track("E"))
        val order = LibrarySortOrder("title", false)
        val entryBound = LibraryOrderCache(entryLimit = 2)
        entryBound.tracks(first, order)
        entryBound.tracks(second, order)
        entryBound.peekTracks(first, order) // A recently visited list should survive.
        entryBound.tracks(third, order)
        assertNotNull(entryBound.peekTracks(first, order))
        assertNull(entryBound.peekTracks(second, order))
        val itemBound = LibraryOrderCache(itemLimit = 3)
        itemBound.tracks(first, order)
        itemBound.tracks(second, order)
        assertNull(itemBound.peekTracks(first, order))
        assertNotNull(itemBound.peekTracks(second, order))
        val tooLarge = first + second
        assertEquals(4, itemBound.tracks(tooLarge, order).size)
        assertNull(itemBound.peekTracks(tooLarge, order))
        val nestedGroups = listOf(
            LibraryGroup("one", "One", "", first, 0),
            LibraryGroup("two", "Two", "", second, 0),
        )
        val groupBound = LibraryOrderCache(itemLimit = 5)
        assertEquals(2, groupBound.groups(nestedGroups, order).size)
        assertNull("Group cache must count member-track references too", groupBound.peekGroups(nestedGroups, order))
    }

    private fun track(title: String, number: Int = 0, duration: Long = 0) =
        Track(title, "test:$title", title, trackNumber = number, durationMs = duration)
}
