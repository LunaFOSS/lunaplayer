package com.lunaplayer.app.data

import android.content.ComponentName
import android.net.Uri
import android.util.JsonReader
import com.lunaplayer.app.SettingsTransfers
import com.lunaplayer.app.playback.AdvancedAudioSettings
import com.lunaplayer.app.playback.PlaybackBackup
import com.lunaplayer.app.playback.PlaybackOptions
import com.lunaplayer.app.playback.PlaybackService
import com.lunaplayer.app.playback.PlayerConnection
import com.lunaplayer.app.widget.AppearanceBackup
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupConflictTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store by lazy { LibraryStore(app) }
    private val history by lazy { ListeningHistory.get(app) }
    private val playback by lazy { PlaybackRulesStore.get(app) }
    private lateinit var player: PlayerConnection

    private val episode = Track("media:97002", "content://backup-fixture/2", "Episode", fileName = "Episode.mp3",
        folder = "/storage/SD/BackupFixture/Podcasts", durationMs = 600_000, size = 1000)
    private val other = episode.copy(id = "media:97003", uri = "content://backup-fixture/3", title = "Other", fileName = "Other.mp3")

    @Before fun setUp() {
        // The backup has no queue or transport commands and requires no live media session.
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        player = PlayerConnection(app)
    }

    @After fun tearDown() {
        player.release()
        // The app's rule store outlives each Robolectric application in this sandbox.
        playback.resetPositions(setOf(episode.uri, other.uri))
        for (feature in PlaybackRuleFeature.entries) {
            playback.setRule(PlaybackRuleScope.Track, episode.uri, episode.title, feature, null)
            playback.setRule(PlaybackRuleScope.Folder, episode.folder, "Podcasts", feature, null)
        }
        playback.awaitWrites()
    }

    private suspend fun snapshot(track: Track = episode) = BackupSnapshot(
        PlayerSettings(AppSettings(theme = "light"), AdvancedAudioSettings(), PlaybackOptions(), false),
        CollectionBackup.capture(app, store), JsonReader("{}".reader()).use(PlaybackBackup::read),
        AppearanceBackup.capture(app), listOf(track, other),
    )

    // The first episode moved from internal storage. The second already has its current
    // ID and URI. Both old folders also match the same parent of the local recordings.
    private val json = """
        {
          "format":"lunaplayer.settings","version":2,"app":"test","values":{"app.theme":"dark"},
          "tracks":[
            {"id":"media:97001","uri":"content://backup-fixture/1","name":"Episode.mp3","folder":"/storage/emulated/0/BackupFixture/Podcasts","duration":600000,"size":1000},
            {"id":"media:97002","uri":"content://backup-fixture/2","name":"Episode.mp3","folder":"/storage/SD/BackupFixture/Podcasts","duration":600000,"size":1000},
            {"id":"media:97003","uri":"content://backup-fixture/3","name":"Other.mp3","folder":"/storage/SD/BackupFixture/Podcasts","duration":600000,"size":1000}
          ],
          "collections":{
            "favorites":["media:97001"],
            "history":[["media:97001",10,4000,200],["media:97002",3,8000,300]],
            "rules":[
              ["Track","content://backup-fixture/1","A",true,null],
              ["Track","content://backup-fixture/2","B",false,false],
              ["Folder","/storage/emulated/0/BackupFixture/Podcasts","Old folder",false,null],
              ["Folder","/storage/SD/BackupFixture/Podcasts","New folder",true,null]
            ],
            "positions":[
              ["content://backup-fixture/1","A","/storage/emulated/0/BackupFixture/Podcasts",12000,600000],
              ["content://backup-fixture/2","B","/storage/SD/BackupFixture/Podcasts",33000,600000],
              ["content://backup-fixture/3","Other","/storage/SD/BackupFixture/Podcasts",91000,600000]
            ]
          }
        }
    """

    private fun document() = BackupDocument.read(json.byteInputStream())

    @Test fun collisionsStayVisibleAndAllowIndependentSettingsAndFavoritesImports() = runBlocking {
        val previousHistory = history.snapshot()
        val file = document()
        val current = snapshot()
        val review = file.review(current)
        assertEquals(setOf("app.theme", "favorites", "history", "rules", "positions"),
            review.rows.filter { it.changed }.map { it.id }.toSet())
        assertEquals(4, review.conflicts.size)
        val conflict = review.conflicts.single { it.key.section == "history" }
        assertEquals(setOf("media:97001", "media:97002"), conflict.candidates.map { it.source }.toSet())
        assertEquals(2, conflict.candidates.map { it.value }.distinct().size)
        assertTrue(store.favorites.isEmpty())

        val result = file.apply(app, store, player, current, setOf("app.theme"))
        assertEquals(current.settings.copy(app = current.settings.app.copy(theme = "dark")), result)
        assertTrue(store.favorites.isEmpty())
        file.apply(app, store, player, current, setOf("favorites"))
        assertEquals(setOf(episode.id), store.favorites)
        assertEquals(previousHistory, history.snapshot())
        assertNull(playback.state.value.rule(PlaybackRuleScope.Track, episode.uri))
        assertFalse(playback.state.value.positions.containsKey(episode.uri))
    }

    @Test fun historyCanUseOneSourceOrMergeHighsWithoutDoubleCountingOrLosingNewerLocalActivity() = runBlocking {
        val before = history.snapshot()
        history.merge(mapOf(episode.id to TrackListeningStats(1, 1000, 500)))
        val file = document()
        val key = file.review(snapshot()).conflicts.single { it.key.section == "history" }.key
        file.apply(app, store, player, snapshot(), setOf("history"), mapOf(key to BackupResolution.Use("media:97001")))
        assertEquals(before + (episode.id to TrackListeningStats(10, 4000, 500)), history.snapshot())
        repeat(2) {
            file.apply(app, store, player, snapshot(), setOf("history"), mapOf(key to BackupResolution.MergeHistory))
        }
        assertEquals(before + (episode.id to TrackListeningStats(10, 8000, 500)), history.snapshot())
    }

    @Test fun trackAndFolderChoicesAreIndependentAndSkippingOnlyPreservesTheDisputedPosition() = runBlocking {
        val existing = ResumePosition(episode.uri, episode.title, normalizePlaybackFolder(episode.folder), 7_000, episode.durationMs)
        playback.setRule(PlaybackRuleScope.Track, episode.uri, episode.title, PlaybackRuleFeature.ExcludeShuffle, true)
        playback.merge(emptyMap(), mapOf(episode.uri to existing))
        val file = document()
        val current = snapshot()
        val conflicts = file.review(current).conflicts.map { it.key }
        val track = conflicts.single { it.section == "rules" && episode.uri in it.sources }
        val folder = conflicts.single { it.section == "rules" && normalizePlaybackFolder(episode.folder) in it.sources }
        val position = conflicts.single { it.section == "positions" }
        val choices = mapOf(track to BackupResolution.Use("content://backup-fixture/1"),
            folder to BackupResolution.Use("storage/emulated/0/BackupFixture/Podcasts"), position to BackupResolution.Skip)
        file.apply(app, store, player, current, setOf("rules", "positions"), choices)

        val state = playback.state.value
        assertTrue(state.enabled(episode, PlaybackRuleFeature.Podcast))
        assertTrue(state.enabled(episode, PlaybackRuleFeature.ExcludeShuffle))
        assertEquals(false, state.rule(PlaybackRuleScope.Folder, episode.folder)?.podcast)
        assertEquals(existing, state.positions[episode.uri])
        assertEquals(91_000L, state.positions[other.uri]?.positionMs)

        file.apply(app, store, player, snapshot(), setOf("positions"), mapOf(position to BackupResolution.Use("content://backup-fixture/1")))
        assertEquals(12_000L, playback.state.value.positions[episode.uri]?.positionMs)
        assertFalse("Old keys must stay out of the local store", playback.state.value.positions.containsKey("content://backup-fixture/1"))
    }

    @Test fun pickerRefreshesStaleMatchesBeforeApplyingAnySelection() = runBlocking {
        val uri = Uri.parse("content://picker/backup.json")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { json.byteInputStream() }
        var local = episode
        val transfers = SettingsTransfers(app, this, snapshot = { snapshot(local) },
            apply = { file, selected, choices -> file.apply(app, store, player, snapshot(local), selected, choices) })
        suspend fun idle() = transfers.state.first { !it.busy }
        transfers.read(uri)
        val review = checkNotNull(idle().review)
        val conflict = review.conflicts.single { it.key.section == "history" }
        transfers.resolve(mapOf(conflict.key to BackupResolution.Skip))
        assertTrue(store.favorites.isEmpty())

        local = episode.copy(id = "media:97004")
        transfers.restore(setOf("favorites", "history"))
        val refreshed = idle()
        assertTrue(store.favorites.isEmpty())
        assertNotNull(refreshed.error)
        assertTrue(refreshed.resolutions.isEmpty())
        val updated = checkNotNull(refreshed.review).conflicts.single { it.key.section == "history" }
        assertEquals(local.id, updated.key.target)

        transfers.resolve(mapOf(updated.key to BackupResolution.Skip))
        transfers.restore(setOf("favorites", "history"))
        val result = idle()
        assertNull(result.error)
        assertNull(result.review)
        assertTrue(result.resolutions.isEmpty())
        assertEquals(setOf(local.id), store.favorites)
        assertFalse(history.snapshot().containsKey(local.id))
    }

    @Test fun unresolvedInvalidOrStaleChoicesStopAllSelectedWritesBeforeRestoringFavorites() = runBlocking {
        val previousHistory = history.snapshot()
        val file = document()
        val current = snapshot()
        val key = file.review(current).conflicts.single { it.key.section == "history" }.key
        suspend fun reject(snapshot: BackupSnapshot, choices: BackupResolutions) {
            try {
                file.apply(app, store, player, snapshot, setOf("favorites", "history"), choices)
                fail("Expected the conflicting selection to require a new choice")
            } catch (_: IllegalArgumentException) {
                assertTrue(store.favorites.isEmpty())
                assertEquals(previousHistory, history.snapshot())
            }
        }
        reject(current, emptyMap())
        reject(current, mapOf(key to BackupResolution.Use(other.id)))
        val changed = snapshot(episode.copy(id = "media:97004", uri = "content://backup-fixture/4"))
        reject(changed, mapOf(key to BackupResolution.Use("media:97001")))
        reject(snapshot(episode.copy(fileName = "Replaced.mp3")), mapOf(key to BackupResolution.Skip))
    }
}
