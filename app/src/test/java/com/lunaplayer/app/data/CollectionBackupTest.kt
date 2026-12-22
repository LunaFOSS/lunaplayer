package com.lunaplayer.app.data

import android.content.Context
import android.util.JsonReader
import android.util.JsonWriter
import androidx.test.core.app.ApplicationProvider
import java.io.StringReader
import java.io.StringWriter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CollectionBackupTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun read(text: String) = JsonReader(StringReader(text)).use { CollectionBackup.read(it) }

    private fun CollectionBackup.export(selected: Set<String>): CollectionBackup {
        val output = StringWriter()
        JsonWriter(output).use { write(it, selected) }
        return read(output.toString())
    }

    @Test fun largePlaylistsAndFavoritesCanBeTransferredIndependentlyAndMoreThanOnce() = runBlocking {
        val store = LibraryStore(context)
        val ids = List(15_000) { "media:$it" }
        val original = Playlist("travel", "夜の音楽", ids.reversed())
        val empty = Playlist("empty", "Empty", emptyList())
        store.favorites = ids.toSet()
        store.playlists = listOf(original, empty)
        val source = CollectionBackup.capture(context, store)
        val selected = setOf("playlists", "favorites")
        val links = BackupLinks(ids = mapOf("media:0" to "import:new"))
        val incoming = source.export(selected).linked(links)
        assertEquals(selected, incoming.summaries.map { it.id }.toSet())
        assertTrue(source.export(setOf("favorites")).trackIds(setOf("playlists")).none())
        assertTrue(source.export(setOf("playlists")).trackIds(setOf("favorites")).none())
        assertEquals("import:new", incoming.trackIds(setOf("playlists")).last())

        val local = Playlist("local", original.name, listOf("untouched"))
        val changed = original.copy(name = "Unfinished", trackIds = emptyList())
        store.favorites = setOf("untouched")
        store.playlists = listOf(local, changed)
        incoming.restore(context, store, setOf("favorites"))
        assertEquals(ids.drop(1).toSet() + "import:new" + "untouched", store.favorites)
        assertEquals(listOf(local, changed), store.playlists)
        assertFalse(incoming.matches(CollectionBackup.capture(context, store), "playlists"))

        repeat(2) { incoming.restore(context, store, selected) }
        val expected = original.copy(trackIds = original.trackIds.dropLast(1) + "import:new")
        assertEquals(listOf(local, expected, empty), LibraryStore(context).playlists)
        val restored = CollectionBackup.capture(context, store)
        assertTrue(selected.all { incoming.matches(restored, it) })
    }

    @Test fun historyRulesAndPositionsFollowRelinkedSongsWithoutLosingNewerPlaysOrUnrelatedRules() = runBlocking {
        val store = LibraryStore(context)
        val playback = PlaybackRulesStore.get(context)
        val history = ListeningHistory.get(context)
        val track = Track("media:1", "content://music/1", "Episode", folder = "Podcasts", durationMs = 600_000L)
        val newTrack = track.copy(id = "media:8", uri = "content://music/8", folder = "Audio/Podcasts")
        val selected = setOf("history", "rules", "positions")
        playback.setRule(PlaybackRuleScope.Folder, track.folder, "Series", PlaybackRuleFeature.Podcast, true)
        playback.setRule(PlaybackRuleScope.Track, track.uri, track.title, PlaybackRuleFeature.ExcludeShuffle, false)
        playback.checkpoint(track, 90_000L)
        history.record(track.id, 4_321_000_000L, 7, 1_740_000_000_000L)
        val backup = CollectionBackup.capture(context, store).export(selected)
        assertEquals(setOf(track.uri), backup.trackUris(selected).toSet())
        assertTrue(backup.trackUris(setOf("history")).none())
        val incoming = backup.linked(BackupLinks(ids = mapOf(track.id to newTrack.id),
            uris = mapOf(track.uri to newTrack.uri), folders = mapOf(track.folder to newTrack.folder)))

        playback.setRule(PlaybackRuleScope.Folder, "Audio", "Other", PlaybackRuleFeature.ExcludeShuffle, true)
        history.record(newTrack.id, 3_000L, 10, 1_760_000_000_000L)
        val stale = playback.resetRevision
        val oldRevision = history.revision.value
        repeat(2) { incoming.restore(context, store, selected) }
        playback.checkpoint(newTrack, 120_000L, revision = stale)
        val after = CollectionBackup.capture(context, store)
        assertTrue(selected.all { incoming.matches(after, it) })
        val stats = history.snapshot()
        assertTrue(history.revision.value > oldRevision)
        assertEquals(TrackListeningStats(10L, 4_321_000_000L, 1_760_000_000_000L), stats[newTrack.id])
        assertEquals(7L, stats[track.id]?.playCount)
        val rules = playback.state.value
        assertTrue(rules.enabled(newTrack, PlaybackRuleFeature.Podcast))
        assertFalse(rules.enabled(newTrack, PlaybackRuleFeature.ExcludeShuffle))
        assertTrue(rules.enabled(newTrack.copy(uri = "content://music/other"), PlaybackRuleFeature.ExcludeShuffle))
        assertEquals(90_000L, rules.resumePosition(newTrack))
        assertEquals(90_000L, rules.resumePosition(track))
    }

    @Test fun storedImportsPreserveIndependentOverridesAfterReopeningTheDatabase() {
        val track = Track("media:2", "content://music/2", "Series")
        val key = ruleId(PlaybackRuleScope.Track, track.uri)
        val imported = PlaybackRule(PlaybackRuleScope.Track, track.uri, track.title, podcast = true)
        val position = ResumePosition(track.uri, track.title, "", 3_000L, 80_000L)
        val database = PlaybackRulesStore.openForTest(context)
        try {
            database.setRule(PlaybackRuleScope.Track, track.uri, track.title, PlaybackRuleFeature.ExcludeShuffle, true)
            database.merge(mapOf(key to imported), mapOf(track.uri to position))
        } finally {
            database.closeForTest()
        }
        val reopened = PlaybackRulesStore.openForTest(context)
        try {
            reopened.awaitReady()
            val rules = reopened.state.value
            assertTrue(rules.enabled(track, PlaybackRuleFeature.ExcludeShuffle))
            assertEquals(3_000L, rules.resumePosition(track))
        } finally {
            reopened.closeForTest()
        }
    }

    @Test fun malformedCollectionsAndAmbiguousMatchesAreRejectedBeforeRestore() {
        for (json in listOf(
            """{"favorites":["a"],"favorites":[]}""",
            """{"favorites":["external:123"]}""",
            """{"history":[["a",-1,0,0]]}""",
            """{"history":[["a",2,"12",1]]}""",
            """{"positions":[["https://example.org/audio","Title","",10,100]]}""",
            """{"positions":[["content://music/1","Title","",9223372036854775807,0]]}""",
            """{"playlists":[["smart:most-played","Fake",[]]]}""",
            """{"playlists":[["abc","List",["a","a"]]]}""",
            """{"rules":[["Folder","Series","Series",null,null]]}""",
            """{"favorites":[],"unknown":[]}""",
        )) assertThrows(IllegalArgumentException::class.java) { read(json) }
        val source = read("""{"history":[["a",1,10,100],["b",1,20,200]]}""")
        assertThrows(IllegalArgumentException::class.java) { source.linked(BackupLinks(ids = mapOf("a" to "b"))) }
    }
}
