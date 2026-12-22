package com.lunaplayer.app.playback

import android.content.Context
import android.util.JsonReader
import android.util.JsonWriter
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.session.MediaController
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.BackupDocument
import com.lunaplayer.app.data.BackupLinks
import com.lunaplayer.app.data.BackupSnapshot
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.PlayerSettings
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.localAudioDataSources
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.time.Duration
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackPersistenceTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val sample = Track(
        id = "test:42", uri = "content://com.lunaplayer.playback-fixture/audio/42", title = "Night & Day",
        artist = "Luna", album = "Orbit", albumArtist = "Various", durationMs = 120_000,
        trackNumber = 3, discNumber = 2, year = 2026, genre = "Ambient", composer = "Composer",
        mimeType = "audio/wav", fileName = "test.wav", folder = "Music", size = 42_000,
        dateAdded = 1_000, artworkUri = "content://example/art/42",
    )

    @Before fun clearPersistence() {
        PlaybackStorage.awaitIdle()
        context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteFile("playback-queue.json")
        context.deleteFile("playback-queue.json.bak")
        PlaybackQueue.publish(emptyList(), 0)
        PlaybackClock.clear()
    }

    @Test fun allMetadataSurvivesActualBundleRoundTripWithoutJsonInMediaItems() {
        val persisted = trackFromJson(JSONObject(sample.toJson().toString()))
        val ipcItem = MediaItem.fromBundle(persisted.toMediaItem().toBundle())
        assertNull(ipcItem.localConfiguration)
        assertNull(ipcItem.mediaMetadata.extras?.getString("lunaTrack"))
        assertEquals(sample, ipcItem.toTrack())
        assertEquals(sample.uri, ipcItem.toTrack().toMediaItem().localConfiguration?.uri.toString())
    }

    @Test fun realControllerAcceptsContentUriAndPreparesPlayback() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            controller.setMediaItem(sample.toMediaItem())
            controller.prepare()
            controller.play()
            eventually { fixture.onPlayer { it.mediaItemCount == 1 && it.playWhenReady } }
            fixture.onPlayer {
                assertEquals(sample.uri, it.currentMediaItem?.localConfiguration?.uri.toString())
                assertEquals(sample, it.currentMediaItem?.toTrack())
                assertNotSame(Looper.getMainLooper(), it.applicationLooper)
            }
        }
    }

    @Test fun controllerAndQueueRejectNonLocalSourcesWithoutReplacingPlayback() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val unsupported = sample.copy(id = "other", uri = "https://example.invalid/song")
            fixture.edit(controller, PlaybackQueue.Edit.Play(listOf(sample), 0))
            controller.setMediaItems(listOf(unsupported.toMediaItem(), sample.toMediaItem()), 1, 0)
            val play = PlaybackQueue.offer(PlaybackQueue.Edit.Play(listOf(sample, unsupported), 0))
            val add = PlaybackQueue.offer(PlaybackQueue.Edit.Add(listOf(unsupported)))
            assertEquals(SessionError.ERROR_BAD_VALUE, fixture.sendQueueToken(controller, play).resultCode)
            assertEquals(SessionError.ERROR_BAD_VALUE, fixture.sendQueueToken(controller, add).resultCode)
            assertEquals(listOf(sample), PlaybackQueue.snapshot.value.tracks)
            fixture.onPlayer { assertEquals(sample, it.currentMediaItem?.toTrack()) }
        }
    }

    @Test fun onlyLocalLoadersAreAvailableEvenWhenOpeningDirectly() {
        val loader = localAudioDataSources(context).createDataSource()
        for (uri in listOf("https://example.invalid/audio", "udp://example.invalid/audio", "other://invalid")) {
            try {
                assertThrows(IOException::class.java) { loader.open(DataSpec(android.net.Uri.parse(uri))) }
                assertNull(loader.uri)
            } finally { loader.close() }
        }
        val file = File.createTempFile("local-loader", ".wav", context.cacheDir)
        try {
            file.writeBytes(byteArrayOf(1, 2, 3, 4))
            val spec = DataSpec.Builder().setUri(android.net.Uri.fromFile(file)).setPosition(1).build()
            assertEquals(3L, loader.open(spec))
            val bytes = ByteArray(3)
            assertEquals(3, loader.read(bytes, 0, bytes.size))
            assertArrayEquals(byteArrayOf(2, 3, 4), bytes)
        } finally {
            loader.close()
            file.delete()
        }
    }

    @Test fun controllerReceivesNativeStateAndKeepsUserVolumeIndependentOfDeckFades() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            fixture.edit(controller, PlaybackQueue.Edit.Play(listOf(sample), 0))
            eventually { controller.mediaMetadata.title?.toString() == sample.title }
            fixture.onPlayer { it.volume = .42f }
            eventually { kotlin.math.abs(controller.volume - .42f) < .001f }
            assertEquals(.42f, fixture.onEngine { it.volume }, .001f)
            fixture.onEngine { it.volume = .05f }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Deck fades must not move the user's volume control", .42f, controller.volume, .001f)
            fixture.onEngine { it.stop() }
            eventually { controller.playbackState == Player.STATE_IDLE }
            fixture.onEngine { it.seekTo(8_000) }
            eventually { controller.currentPosition == 8_000L }
        }
    }

    @Test fun progressStartsPromptlyAfterBufferingAndStopsWhilePaused() {
        val native = object : SimpleBasePlayer(Looper.getMainLooper()) {
            var value = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(listOf(MediaItemData.Builder("clock-fixture")
                    .setMediaItem(sample.toMediaItem()).setDurationUs(120_000_000).build()))
                .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(Player.STATE_BUFFERING).setContentPositionMs(0).build()
            override fun getState(): State = value
            override fun handleRelease() = com.google.common.util.concurrent.Futures.immediateVoidFuture()
            fun startAudio() {
                value = value.buildUpon().setPlaybackState(Player.STATE_READY).setContentPositionMs(0).build()
                invalidateState()
            }
            fun pauseAudio() {
                value = value.buildUpon().setContentPositionMs(currentPosition)
                    .setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
                invalidateState()
            }
        }
        val session = MediaSession.Builder(context, native).setId("progress-clock").build()
        PlaybackQueue.publish(listOf(sample), 0)
        val connection = PlayerConnection(context, session.token)
        try {
            eventually { connection.state.value.connected }
            assertTrue("Preparing audio must be observable while the native player buffers", connection.state.value.isLoading)
            assertTrue("The requested Play state survives buffering", connection.state.value.playWhenReady)
            assertFalse(connection.state.value.isPlaying)
            val main = shadowOf(Looper.getMainLooper())
            // The buffering poll has scheduled the one-second idle interval.
            main.idleFor(Duration.ofMillis(100))
            native.startAudio()
            eventually { connection.state.value.isPlaying }
            assertFalse(connection.state.value.isLoading)
            main.idleFor(Duration.ofMillis(300))
            assertTrue("Active audio progress must not wait for the idle poll",
                connection.state.value.positionMs >= 250)
            native.pauseAudio()
            eventually { !connection.state.value.isPlaying }
            assertFalse(connection.state.value.playWhenReady)
            val paused = connection.state.value.positionMs
            main.idleFor(Duration.ofMillis(1_200))
            assertEquals(paused, connection.state.value.positionMs)
        } finally {
            connection.release()
            session.release()
            native.release()
        }
    }

    @Test fun pausedBufferingAndFailedSourceDoNotPretendPlaybackIsRequested() {
        val native = object : SimpleBasePlayer(Looper.getMainLooper()) {
            var value = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(listOf(MediaItemData.Builder("feedback-fixture")
                    .setMediaItem(sample.toMediaItem()).setDurationUs(120_000_000).build()))
                .setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(Player.STATE_BUFFERING).build()
            override fun getState(): State = value
            override fun handleRelease() = com.google.common.util.concurrent.Futures.immediateVoidFuture()
            fun fail() {
                value = value.buildUpon().setPlaybackState(Player.STATE_IDLE)
                    .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                    .setPlayerError(PlaybackException("File unavailable", null, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)).build()
                invalidateState()
            }
        }
        val session = MediaSession.Builder(context, native).setId("feedback-state").build()
        PlaybackQueue.publish(listOf(sample), 0)
        val connection = PlayerConnection(context, session.token)
        try {
            eventually { connection.state.value.connected }
            assertTrue(connection.state.value.isLoading)
            assertFalse("Loading while paused still offers Play", connection.state.value.playWhenReady)
            native.fail()
            eventually { connection.state.value.error != null }
            assertFalse(connection.state.value.isLoading)
            assertFalse("An idle failure retains native playWhenReady but needs an explicit retry", connection.state.value.playWhenReady)
            assertEquals(sample.id, connection.state.value.currentTrack?.id)
            assertEquals(listOf(sample), connection.state.value.queue)
        } finally { connection.release(); session.release(); native.release() }
    }

    @Test fun hundredFiftyThousandTrackQueueUsesBoundedNativeWindow() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(150_000) { sample.copy(id = "track:$it", title = "Track $it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 6_789))
            fixture.onPlayer {
                assertTrue(it.mediaItemCount <= 4)
                assertEquals(6_789, PlaybackQueue.snapshot.value.index)
                assertEquals(tracks[6_789].id, it.currentMediaItem?.mediaId)
            }
            eventually { PlaybackQueue.snapshot.value.index == 6_789 }
            assertEquals(tracks, PlaybackQueue.snapshot.value.tracks)
            assertFalse(controller.isCommandAvailable(Player.COMMAND_GET_TIMELINE))
            assertTrue("Controller receives only the current window", controller.mediaItemCount <= 1)
            controller.seekToNextMediaItem()
            eventually { fixture.onPlayer { PlaybackQueue.snapshot.value.index == 6_790 } }
            controller.seekToPreviousMediaItem()
            eventually { fixture.onPlayer { PlaybackQueue.snapshot.value.index == 6_789 } }
            controller.shuffleModeEnabled = true
            controller.repeatMode = Player.REPEAT_MODE_ALL
            eventually { fixture.onPlayer { it.shuffleModeEnabled && it.repeatMode == Player.REPEAT_MODE_ALL } }
            controller.seekToNextMediaItem()
            eventually { fixture.onPlayer { PlaybackQueue.snapshot.value.index == 1 } }
            assertEquals(150_000, PlaybackQueue.snapshot.value.tracks.size)
        }
    }

    @Test fun actualNativePositionRemainsAuthoritativeWhenControllerChangesSpeedOrStalls() {
        val source = listOf(sample)
        val native = object : SimpleBasePlayer(Looper.getMainLooper()) {
            var value = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(listOf(MediaItemData.Builder("native-clock")
                    .setMediaItem(sample.toMediaItem()).setDurationUs(120_000_000).build()))
                .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(Player.STATE_READY).setContentPositionMs(1_000).build()
            override fun getState(): State = value
            override fun handleRelease() = com.google.common.util.concurrent.Futures.immediateVoidFuture()
            fun changeSpeed() {
                value = value.buildUpon().setPlaybackParameters(PlaybackParameters(.5f))
                    .setContentPositionMs(1_100).build()
                invalidateState()
            }
        }
        val session = MediaSession.Builder(context, native).setId("actual-clock").build()
        PlaybackQueue.publish(source, 0)
        PlaybackClock.publish(source, 0, 1_000)
        val connection = PlayerConnection(context, session.token)
        try {
            eventually { connection.state.value.connected }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            assertEquals("An advancing controller estimate must not conceal a stopped native clock", 1_000L, connection.state.value.positionMs)
            PlaybackClock.publish(source, 0, 1_250)
            eventually { connection.state.value.positionMs == 1_250L }
            native.changeSpeed()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertEquals("A changed controller estimate must not move actual progress backward", 1_250L, connection.state.value.positionMs)
            PlaybackClock.publish(source, 0, 1_500)
            eventually { connection.state.value.positionMs == 1_500L }
            PlaybackClock.publish(source, 0, 300)
            eventually { connection.state.value.positionMs == 300L }
            assertEquals("An explicit native seek must remain visible; positions are never clamped", 300L, connection.state.value.positionMs)
        } finally {
            connection.release(); session.release(); native.release(); PlaybackClock.clear()
        }
    }

    @Test fun fullQueueEditsUseLogicalIndicesAndPreserveSelectedTrack() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(120) { sample.copy(id = "track:$it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 70))
            fixture.edit(controller, PlaybackQueue.Edit.Move(70, 5))
            fixture.onPlayer { assertEquals(5, PlaybackQueue.snapshot.value.index); assertEquals("track:70", it.currentMediaItem?.mediaId) }
            fixture.edit(controller, PlaybackQueue.Edit.Remove(0))
            fixture.onPlayer { assertEquals(4, PlaybackQueue.snapshot.value.index); assertEquals(119, PlaybackQueue.snapshot.value.tracks.size) }
            val inserted = sample.copy(id = "inserted")
            fixture.edit(controller, PlaybackQueue.Edit.Add(listOf(inserted), next = true))
            controller.seekToNextMediaItem()
            eventually { fixture.onPlayer { it.currentMediaItem?.mediaId == "inserted" } }
            fixture.edit(controller, PlaybackQueue.Edit.Seek(100))
            fixture.onPlayer { assertEquals(100, PlaybackQueue.snapshot.value.index) }
            fixture.edit(controller, PlaybackQueue.Edit.Clear)
            fixture.onPlayer { assertEquals(0, it.mediaItemCount) }
            assertTrue(PlaybackQueue.snapshot.value.tracks.isEmpty())
        }
    }

    @Test fun restoresQueuePositionAndSoundWithoutAutoplayAndMigratesOldQueue() {
        val second = sample.copy(id = "test:43", title = "Second")
        context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE).edit()
            .putString("queue", JSONArray().put(sample.toJson()).put(second.toJson()).toString())
            .putInt("index", 1).putLong("positionMs", 18_000)
            .putBoolean("shuffle", true).putInt("repeat", Player.REPEAT_MODE_ALL)
            .putFloat("speed", 1.25f).putFloat("pitch", .9f).commit()
        Fixture().use { fixture ->
            eventually { PlaybackQueue.snapshot.value.tracks.size == 2 }
            fixture.onPlayer {
                assertEquals(second, it.currentMediaItem?.toTrack())
                assertEquals(18_000L, it.currentPosition)
                assertFalse(it.playWhenReady)
                assertTrue(it.shuffleModeEnabled)
                assertEquals(Player.REPEAT_MODE_ALL, it.repeatMode)
                assertEquals(1.25f, it.playbackParameters.speed, .001f)
                assertEquals(.9f, it.playbackParameters.pitch, .001f)
                assertEquals(listOf(CommandButton.ICON_REPEAT_ALL, CommandButton.ICON_SHUFFLE_ON),
                    fixture.session.mediaButtonPreferences.map { button -> button.icon })
            }
            val preferences = context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE)
            assertTrue("Publishing notification controls must not overwrite restored shuffle", preferences.getBoolean("shuffle", false))
            assertEquals(Player.REPEAT_MODE_ALL, preferences.getInt("repeat", -1))
        }
        assertTrue(context.getFileStreamPath("playback-queue.json").exists())
        assertFalse(context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE).contains("queue"))
    }

    @Test fun fullBackupReviewsAndAppliesSelectedSectionsOnARescannedLibrary() {
        val library = LibraryStore(context)
        library.favorites = setOf(sample.id)
        val playlist = library.createPlaylist("Travel")
        library.addToPlaylist(playlist.id, listOf(sample.id))
        val presets = AudioPresetStore(context)
        val audio = AdvancedAudioSettings(preampDb = -3f)
        presets.save("Travel", audio)
        val original = PlayerSettings(AppSettings(theme = "dark", keepScreenOn = true), audio, PlaybackOptions(), false)
        val rescanned = sample.copy(id = "media:101", uri = "content://media/audio/101")
        Fixture().use { fixture ->
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                onBackupWorker {
                    val source = BackupSnapshot.capture(context, library, connection, original, listOf(sample))
                    val all = source.rows.map { it.id }.toSet()
                    val file = ByteArrayOutputStream().apply { source.write(this, all, "1.0") }
                    val document = BackupDocument.read(file.toByteArray().inputStream())
                    library.favorites = setOf("other")
                    library.playlists = emptyList()
                    presets.delete("Travel")
                    val local = original.copy(app = AppSettings(theme = "light"))
                    suspend fun snapshot(settings: PlayerSettings) =
                        BackupSnapshot.capture(context, library, connection, settings, listOf(rescanned))
                    val current = snapshot(local)
                    val review = document.review(current)
                    assertEquals(all, review.rows.map { it.id }.toSet())
                    // This fixture supplies one track. Older history entries outside it stay
                    // unmatched, but a new MediaStore ID must not lose another song.
                    assertEquals(document.review(source).missing, review.missing)
                    assertEquals(0, review.skippedPlaylists)
                    val selected = setOf("favorites", "playlists", "presets", "app.keepScreenOn")
                    assertTrue(review.rows.filter { it.changed }.map { it.id }.containsAll(selected))
                    val applied = document.apply(context, library, connection, current, selected)
                    assertTrue(applied.app.keepScreenOn)
                    assertEquals("light", applied.app.theme)
                    assertEquals(setOf("other", rescanned.id), library.favorites)
                    assertEquals(playlist.copy(trackIds = listOf(rescanned.id)), library.playlists.single())
                    assertEquals(audio, presets.load("Travel"))
                    val refreshed = document.review(snapshot(applied))
                    assertTrue(refreshed.rows.none { it.id in selected && it.changed })
                    assertTrue(refreshed.rows.single { it.id == "app.theme" }.changed)
                }
                eventually { "Travel" in connection.state.value.presets }
            } finally { connection.release() }
        }
    }

    @Test fun backupRestoresMatchedQueueOccurrencesAndMergedPresetsWithoutStartingPlayback() {
        val prefs = context.getSharedPreferences("luna_playback", 0)
        prefs.edit().putLong("positionMs", 8_000).putInt("index", 1)
            .putBoolean("shuffle", true).putInt("repeat", Player.REPEAT_MODE_ALL)
            .putFloat("speed", 1.25f).putFloat("pitch", .9f).putFloat("volume", .75f).commit()
        val unavailable = sample.copy(id = "missing")
        val other = sample.copy(id = "other")
        PlaybackStorage.write(context, prefs, listOf(sample, unavailable, sample, other),
            order = intArrayOf(3, 2, 1, 0), explicitNext = intArrayOf(0))
        PlaybackStorage.awaitIdle()
        val audio = AdvancedAudioSettings(preampDb = -3.5f)
        val output = PlaybackOptions(bufferMs = 400)
        val store = AudioPresetStore(context)
        store.save("Speaker", audio)
        store.bind("22:USB", audio, output)
        store.addBookmark(sample.id, "Verse", 12_000)
        val now = sample.copy(id = "new:42", uri = "content://example/new-track")
        val links = BackupLinks(ids = mapOf(sample.id to now.id), tracks = listOf(now, other).associateBy { it.id })
        Fixture().use { fixture ->
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                eventually { connection.state.value.connected && connection.state.value.queue.size == 4 }
                val backup = onBackupWorker { PlaybackBackup.capture(context, connection) }
                val parts = backup.summaries.map { it.id }.toSet()
                val text = StringWriter().apply { JsonWriter(this).use { backup.write(it, parts) } }.toString()
                assertFalse(text.contains(sample.uri))
                val imported = JsonReader(text.reader()).use(PlaybackBackup::read)
                for (id in parts) assertTrue(id, imported.matches(backup, id))
                store.delete("Speaker")
                store.save("Other preset", AdvancedAudioSettings())
                store.unbind("22:USB")
                store.deleteBookmark(store.bookmarks(sample.id).single().id)
                store.addBookmark(other.id, "Other track", 750)
                fixture.onPlayer {
                    it.clearMediaItems()
                    it.repeatMode = Player.REPEAT_MODE_OFF
                    it.shuffleModeEnabled = false
                    it.volume = 1f
                    it.playbackParameters = PlaybackParameters.DEFAULT
                }
                repeat(2) {
                    onBackupWorker { imported.restore(context, connection, parts, links) }
                }
                eventually {
                    connection.state.value.let {
                        it.queue == listOf(other, now, now) && it.index == 1 && it.bookmarks.singleOrNull()?.positionMs == 12_000L &&
                            it.presets.containsAll(listOf("Other preset", "Speaker"))
                    }
                }
                fixture.onPlayer {
                    assertEquals(now.uri, it.currentMediaItem?.localConfiguration?.uri.toString())
                    assertEquals(8_000L, it.currentPosition)
                    assertFalse(it.playWhenReady)
                    assertTrue(it.shuffleModeEnabled)
                    assertEquals(Player.REPEAT_MODE_ALL, it.repeatMode)
                    assertEquals(PlaybackParameters(1.25f, .9f), it.playbackParameters)
                    assertEquals(.75f, it.volume, 0f)
                }
                assertEquals(audio, store.load("Speaker"))
                assertEquals(audio to output, store.profile("22:USB"))
                assertEquals("Other track", store.bookmarks(other.id).single().title)
                val restored = onBackupWorker { connection.capturePlayback().first }
                assertArrayEquals(intArrayOf(0), restored.explicitNext)
                assertArrayEquals(intArrayOf(2, 1, 0), restored.order)
                val merged = onBackupWorker { PlaybackBackup.capture(context, connection) }
                for (id in parts) assertTrue(id, imported.matches(merged, id, links))
            } finally { connection.release() }
        }
        Fixture().use { fixture ->
            eventually { fixture.onPlayer { it.currentMediaItem?.mediaId == now.id } }
            fixture.onPlayer {
                assertEquals(8_000L, it.currentPosition)
                assertFalse(it.playWhenReady)
            }
        }
    }

    @Test fun backupWithNoDurableSourcesKeepsTheQueueAndDoesNotReactivateAnExpiredTimer() {
        val prefs = context.getSharedPreferences("luna_playback", 0)
        prefs.edit().putLong("positionMs", 5_000).commit()
        PlaybackStorage.write(context, prefs, listOf(sample))
        PlaybackStorage.awaitIdle()
        val json = """{"queue":{"tracks":[],"next":[],"index":0,"positionMs":0,"shuffle":true,"repeat":2},
            "transport":{"volume":1,"speed":1,"pitch":1,"sleepEndTimeMs":1,"sleepFinishingTrack":false}}"""
        val incoming = JsonReader(json.reader()).use(PlaybackBackup::read)
        Fixture().use { fixture ->
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                eventually { connection.state.value.queue == listOf(sample) }
                val current = onBackupWorker {
                    incoming.restore(context, connection, setOf("queue", "transport"), BackupLinks())
                    PlaybackBackup.capture(context, connection)
                }
                assertEquals(listOf(sample.id), current.queueIds)
                assertTrue(incoming.matches(current, "queue"))
                assertTrue(incoming.matches(current, "transport"))
                fixture.onPlayer {
                    assertEquals(5_000L, it.currentPosition)
                    assertTrue(it.shuffleModeEnabled)
                    assertEquals(Player.REPEAT_MODE_ALL, it.repeatMode)
                }
                assertEquals(0L, prefs.getLong("sleepEndTimeMs", 0))
            } finally { connection.release() }
        }
    }

    @Test fun restoredLocalQueueAndIndexAreRewrittenTogetherBeforeServiceShutdown() {
        val last = sample.copy(id = "last", uri = "file:/private/last.wav")
        val obsolete = sample.copy(id = "obsolete", uri = "other://old/song")
        val preferences = context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE)
        preferences.edit().putInt("index", 1).putLong("positionMs", 17_000)
            .putString("queue", JSONArray().put(obsolete.toJson()).put(sample.toJson()).put(last.toJson()).toString())
            .commit()
        Fixture().use { fixture ->
            eventually { fixture.onPlayer { it.currentMediaItem?.mediaId == sample.id } }
            PlaybackStorage.awaitIdle()
            val saved = JSONObject(context.getFileStreamPath("playback-queue.json").readText()).getJSONArray("tracks")
            assertEquals(2, saved.length())
            assertEquals(sample.id, saved.getJSONObject(0).getString("id"))
            assertEquals(last.id, saved.getJSONObject(1).getString("id"))
            assertEquals(0, preferences.getInt("index", -1))
            assertEquals(17_000L, preferences.getLong("positionMs", -1))
        }
        Fixture().use { restored ->
            eventually { restored.onPlayer { it.currentMediaItem?.mediaId == sample.id } }
            restored.onPlayer { assertEquals(17_000L, it.currentPosition) }
        }
    }

    @Test fun finalQueueEditPersistsEvenBeforeAggregatedEvents() {
        Fixture().use { fixture ->
            fixture.onPlayer {
                it.setMediaItems(listOf(sample.toMediaItem(), sample.copy(id = "second").toMediaItem()), 1, 9_000)
            }
        }
        Fixture().use { restored ->
            eventually { PlaybackQueue.snapshot.value.tracks.size == 2 }
            restored.onPlayer {
                assertEquals("second", it.currentMediaItem?.mediaId)
                assertEquals(9_000L, it.currentPosition)
                assertFalse(it.playWhenReady)
            }
        }
    }

    @Test fun slowRestoreNeverReplacesANewUserSelection() {
        context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE).edit()
            .putString("queue", JSONArray().put(sample.copy(id = "old").toJson()).toString()).commit()
        val storage = PlaybackStorage::class.java.getDeclaredField("executor").let {
            it.isAccessible = true
            it.get(PlaybackStorage) as ExecutorService
        }
        val entered = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        storage.execute { entered.countDown(); releaseRead.await(20, TimeUnit.SECONDS) }
        assertTrue(entered.await(1, TimeUnit.SECONDS))
        try {
            Fixture().use { fixture ->
                val controller = fixture.connect()
                fixture.edit(controller, PlaybackQueue.Edit.Play(listOf(sample.copy(id = "new")), 0))
                releaseRead.countDown()
                PlaybackStorage.awaitIdle()
                fixture.onPlayer {
                    assertEquals("new", it.currentMediaItem?.mediaId)
                    assertTrue(it.mediaItemCount in 1..4)
                }
                assertEquals("new", PlaybackQueue.snapshot.value.tracks.single().id)
            }
        } finally { releaseRead.countDown() }
    }

    @Test fun malformedAndRemovedDemoEntriesDoNotBlockRestoration() {
        val encoded = JSONArray().put(JSONObject().put("broken", true))
            .put(sample.copy(id = "demo:old").toJson())
            .put(sample.copy(id = "legacy").toJson().put("isDemo", true))
            .put(sample.toJson())
        context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE).edit()
            .putString("queue", encoded.toString()).commit()
        Fixture().use { fixture ->
            eventually { PlaybackQueue.snapshot.value.tracks.size == 1 }
            fixture.onPlayer { assertEquals(sample.id, it.currentMediaItem?.mediaId) }
        }
    }

    @Test fun customSoundAndSleepCommandsRoundTripThroughRealController() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            assertEquals(SessionResult.RESULT_SUCCESS, await(controller.sendCustomCommand(
                SessionCommand(PlaybackCommands.SOUND, Bundle.EMPTY),
                Bundle().apply { putBoolean(PlaybackCommands.SKIP_SILENCE, true) })).resultCode)
            eventually { controller.sessionExtras.getBoolean("skipSilence") }
            assertEquals(SessionResult.RESULT_SUCCESS, await(controller.sendCustomCommand(
                SessionCommand(PlaybackCommands.SLEEP, Bundle.EMPTY),
                Bundle().apply { putInt(PlaybackCommands.SLEEP_MINUTES, 20) })).resultCode)
            eventually { controller.sessionExtras.getLong("sleepEndTimeMs") > System.currentTimeMillis() }
            val deadline = controller.sessionExtras.getLong("sleepEndTimeMs")
            assertTrue(deadline > System.currentTimeMillis())
            assertEquals(SessionResult.RESULT_SUCCESS, await(controller.sendCustomCommand(
                SessionCommand(PlaybackCommands.SLEEP, Bundle.EMPTY),
                Bundle().apply { putInt(PlaybackCommands.SLEEP_MINUTES, 0) })).resultCode)
            eventually { controller.sessionExtras.getLong("sleepEndTimeMs") == 0L }
        }
    }

    @Test fun invalidQueueHandoffIsReportedAsFailure() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val result = await(controller.sendCustomCommand(SessionCommand(PlaybackCommands.QUEUE, Bundle.EMPTY),
                Bundle().apply { putString(PlaybackCommands.QUEUE_TOKEN, "missing") }))
            assertEquals(SessionError.ERROR_BAD_VALUE, result.resultCode)
        }
    }

    @Test fun shuffledQueueIsExactlyTheOrderTransportAndJumpUse() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(100) { sample.copy(id = "same-id", title = "Distinct $it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 65))
            controller.shuffleModeEnabled = true
            eventually { controller.shuffleModeEnabled && PlaybackQueue.snapshot.value.index == 0 }
            val shuffled = PlaybackQueue.snapshot.value.tracks
            assertEquals(tracks[65], shuffled[0])
            assertEquals(tracks.toSet(), shuffled.toSet())
            fixture.edit(controller, PlaybackQueue.Edit.Seek(48))
            fixture.onPlayer { assertEquals(shuffled[48], it.currentMediaItem?.toTrack()) }
            controller.seekToNextMediaItem()
            eventually { PlaybackQueue.snapshot.value.index == 49 }
            fixture.onPlayer { assertEquals(shuffled[49], it.currentMediaItem?.toTrack()) }
            fixture.edit(controller, PlaybackQueue.Edit.Move(49, 12))
            fixture.onPlayer { assertEquals(shuffled[49], it.currentMediaItem?.toTrack()) }
            assertEquals(12, PlaybackQueue.snapshot.value.index)
            fixture.edit(controller, PlaybackQueue.Edit.Remove(12))
            fixture.onPlayer { assertEquals(PlaybackQueue.snapshot.value.tracks[12], it.currentMediaItem?.toTrack()) }
            controller.shuffleModeEnabled = false
            eventually { !controller.shuffleModeEnabled && fixture.onPlayer { !it.shuffleModeEnabled } }
            assertEquals(tracks.filter { it != shuffled[49] }, PlaybackQueue.snapshot.value.tracks)
        }
    }

    @Test fun queueClickKeepsTheDisplayedOccurrenceWhenShuffleChangesBeforeDispatch() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(100) { sample.copy(id = "same-id", title = "Entry $it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 60))
            val displayed = PlaybackQueue.snapshot.value
            controller.shuffleModeEnabled = true
            eventually { PlaybackQueue.snapshot.value.shuffle }
            fixture.edit(controller, PlaybackQueue.Edit.Seek(22, displayed.source, 22))
            fixture.onPlayer { assertEquals(tracks[22], it.currentMediaItem?.toTrack()) }
            val snapshot = PlaybackQueue.snapshot.value
            assertTrue(snapshot.shuffle)
            assertEquals(tracks[22], snapshot.tracks[snapshot.index])
        }
    }

    @Test fun staleRemoveAndMoveTokensAreRejectedAfterReorderAndShuffle() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(12) { sample.copy(id = "repeated-id", title = "Occurrence $it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 4))
            fixture.onPlayer { it.pause() }
            val displayed = PlaybackQueue.snapshot.value.tracks
            // These requests were created against the old view, just before another queued
            // command changed the order. Validation must happen when each token executes.
            val remove = PlaybackQueue.offer(PlaybackQueue.Edit.Remove(2, displayed))
            val move = PlaybackQueue.offer(PlaybackQueue.Edit.Move(3, 1, displayed))
            fixture.edit(controller, PlaybackQueue.Edit.Move(0, 10))
            val reordered = PlaybackQueue.snapshot.value
            assertNotSame(displayed, reordered.tracks)
            assertEquals(SessionError.ERROR_INVALID_STATE, fixture.sendQueueToken(controller, remove).resultCode)
            assertEquals(SessionError.ERROR_INVALID_STATE, fixture.sendQueueToken(controller, move).resultCode)
            assertSame(reordered, PlaybackQueue.snapshot.value)
            fixture.onPlayer {
                assertEquals(tracks[4], it.currentMediaItem?.toTrack())
                assertFalse(it.playWhenReady)
            }

            val beforeShuffle = PlaybackQueue.snapshot.value.tracks
            val removeBeforeShuffle = PlaybackQueue.offer(PlaybackQueue.Edit.Remove(5, beforeShuffle))
            val moveBeforeShuffle = PlaybackQueue.offer(PlaybackQueue.Edit.Move(6, 2, beforeShuffle))
            controller.shuffleModeEnabled = true
            eventually { PlaybackQueue.snapshot.value.shuffle }
            val shuffled = PlaybackQueue.snapshot.value
            assertEquals(SessionError.ERROR_INVALID_STATE, fixture.sendQueueToken(controller, removeBeforeShuffle).resultCode)
            assertEquals(SessionError.ERROR_INVALID_STATE, fixture.sendQueueToken(controller, moveBeforeShuffle).resultCode)
            assertSame(shuffled, PlaybackQueue.snapshot.value)
            assertEquals(tracks[4], shuffled.tracks[shuffled.index])
            fixture.onPlayer { assertFalse(it.playWhenReady) }
        }
    }

    @Test fun guardedDuplicateEditsUseOccurrencesAndAcceptAnUnchangedPublishedView() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val first = sample.copy(id = "first", title = "First")
            val other = sample.copy(id = "other", title = "Other")
            val tracks = listOf(first, sample, sample, other, sample)
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 0))
            fixture.onPlayer { it.pause() }
            fixture.edit(controller, PlaybackQueue.Edit.Move(1, 2, PlaybackQueue.snapshot.value.tracks))
            // Identical duplicate entries exchanged places away from the current track.
            // The published StateFlow may keep its equal old list; it must remain actionable.
            assertEquals(tracks, PlaybackQueue.snapshot.value.tracks)
            fixture.edit(controller, PlaybackQueue.Edit.Remove(2, PlaybackQueue.snapshot.value.tracks))
            assertEquals(listOf(first, sample, other, sample), PlaybackQueue.snapshot.value.tracks)
            assertEquals(0, PlaybackQueue.snapshot.value.index)

            fixture.edit(controller, PlaybackQueue.Edit.Seek(1))
            fixture.onPlayer { it.pause() }
            fixture.edit(controller, PlaybackQueue.Edit.Move(3, 2, PlaybackQueue.snapshot.value.tracks))
            assertEquals(listOf(first, sample, sample, other), PlaybackQueue.snapshot.value.tracks)
            assertEquals(1, PlaybackQueue.snapshot.value.index)
            fixture.edit(controller, PlaybackQueue.Edit.Remove(2, PlaybackQueue.snapshot.value.tracks))
            assertEquals(listOf(first, sample, other), PlaybackQueue.snapshot.value.tracks)
            assertEquals("Removing another occurrence must retain the playing duplicate", 1, PlaybackQueue.snapshot.value.index)
            fixture.onPlayer {
                assertEquals(sample, it.currentMediaItem?.toTrack())
                assertFalse(it.playWhenReady)
            }
        }
    }

    @Test fun controllerRejectsAnOldDisplayedQueueWithActionableFeedback() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                val tracks = List(8) { sample.copy(id = "entry:$it", title = "Entry $it") }
                fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 4))
                fixture.onPlayer { it.pause() }
                eventually { connection.state.value.let { it.connected && it.queue === PlaybackQueue.snapshot.value.tracks } }
                val displayed = connection.state.value
                fixture.edit(controller, PlaybackQueue.Edit.Move(0, 6))
                val reordered = PlaybackQueue.snapshot.value
                connection.remove(2, displayed)
                eventually { connection.state.value.error == "The queue changed. Try that action again." }
                assertSame(reordered, PlaybackQueue.snapshot.value)
                assertFalse(connection.state.value.retryablePlaybackError)
                fixture.onPlayer {
                    assertEquals(tracks[4], it.currentMediaItem?.toTrack())
                    assertFalse(it.playWhenReady)
                }
            } finally { connection.release() }
        }
    }

    @Test fun repeatAllAndPreviousNavigateBeyondPreparedWindow() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(30) { sample.copy(id = "entry:$it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 29))
            controller.repeatMode = Player.REPEAT_MODE_ALL
            eventually { fixture.onPlayer { it.repeatMode == Player.REPEAT_MODE_ALL } &&
                controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM) }
            controller.seekToNextMediaItem()
            eventually { PlaybackQueue.snapshot.value.index == 0 }
            controller.seekToPreviousMediaItem()
            eventually { PlaybackQueue.snapshot.value.index == 29 }
            controller.repeatMode = Player.REPEAT_MODE_ONE
            eventually { fixture.onPlayer { it.repeatMode == Player.REPEAT_MODE_ONE } }
            fixture.onPlayer { assertTrue(it.mediaItemCount <= 4) }
        }
    }

    @Test fun nativeWindowTransitionsRefillWithoutLosingLogicalOrder() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(24) { sample.copy(id = "duplicate", title = "Position $it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 5))
            for (expected in 6..20) {
                eventually { fixture.onEngine { it.mediaItemCount >= 2 && it.currentMediaItemIndex == 0 } }
                fixture.onEngine { it.seekToDefaultPosition(1) }
                eventually { PlaybackQueue.snapshot.value.index == expected }
                fixture.onPlayer { assertEquals(tracks[expected], it.currentMediaItem?.toTrack()); assertTrue(it.mediaItemCount <= 4) }
            }
        }
    }

    @Test fun shuffledOrderAndOriginalOrderSurviveServiceRecreation() {
        val tracks = List(50) { sample.copy(id = "persist:$it") }
        lateinit var shuffled: List<Track>
        Fixture().use { fixture ->
            val controller = fixture.connect()
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 19))
            controller.shuffleModeEnabled = true
            eventually { controller.shuffleModeEnabled && PlaybackQueue.snapshot.value.index == 0 }
            shuffled = PlaybackQueue.snapshot.value.tracks
            fixture.edit(controller, PlaybackQueue.Edit.Seek(30))
        }
        Fixture().use { restored ->
            val controller = restored.connect()
            eventually { PlaybackQueue.snapshot.value.tracks.size == 50 }
            assertEquals(shuffled, PlaybackQueue.snapshot.value.tracks)
            assertEquals(30, PlaybackQueue.snapshot.value.index)
            restored.onPlayer { assertEquals(shuffled[30], it.currentMediaItem?.toTrack()) }
            controller.shuffleModeEnabled = false
            eventually { !controller.shuffleModeEnabled && restored.onPlayer { !it.shuffleModeEnabled } }
            assertEquals(tracks, PlaybackQueue.snapshot.value.tracks)
        }
    }

    @Test fun parameterBurstsAreConflatedAndTimeoutRecoveryClassificationIsSpecific() {
        Fixture().use { fixture ->
            val observed = mutableListOf<PlaybackParameters>()
            fixture.onEngine { it.addListener(object : Player.Listener {
                override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) { observed.add(playbackParameters) }
            }) }
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                eventually { connection.state.value.connected }
                repeat(500) {
                    connection.setSpeed(1f + (it % 10) * .1f)
                    connection.setPitch(.8f + (it % 5) * .1f)
                }
                connection.setSpeed(1.3f); connection.setPitch(1.1f)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                fixture.advance(Duration.ofMillis(110))
                eventually { fixture.onEngine { it.playbackParameters == PlaybackParameters(1.3f, 1.1f) } }
                fixture.onEngine { assertEquals(1, observed.size) }
            } finally { connection.release() }
        }
        assertTrue(requiresEngineReset(PlaybackException("stuck", null, PlaybackException.ERROR_CODE_TIMEOUT)))
        assertFalse(requiresEngineReset(PlaybackException("missing", null, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)))
    }

    @Test fun presetActionsPreserveAdvancedAcknowledgementAndRestoreCompleteObservableSettings() {
        val name = "Complete DSP acknowledgement regression"
        val saved = AdvancedAudioSettings(preampDb = -6f, graphicEnabled = true,
            graphicBandCount = 17, graphicGainsDb = List(17) { it / 4f },
            graphicFirstFrequencyHz = 10f, graphicLastFrequencyHz = 19_000f, graphicQ = 2.4f,
            parametricEnabled = true, parametricBands = listOf(
                ParametricBand("left", DspFilterType.LowShelf, 120f, 3f, .8f, DspChannel.Left),
                ParametricBand("right", DspFilterType.Notch, 3500f, 0f, 4f, DspChannel.Right)),
            toneEnabled = true, bassDb = 2f, trebleDb = -2f, balance = -.2f, stereoWidth = 1.3f,
            limiterCeilingDb = -1f, limiterReleaseMs = 150f, ditherEnabled = true,
            replayGain = ReplayGainSettings(ReplayGainMode.Album, -2f, -5f, false))
        try {
            Fixture().use { fixture ->
                val controller = fixture.connect()
                val command = SessionCommand(PlaybackCommands.ADVANCED, Bundle.EMPTY)
                // Enqueue all three before awaiting any response. Preset actions carry no token
                // and must not erase the immediately preceding settings acknowledgement.
                val settings = controller.sendCustomCommand(command, Bundle().apply {
                    putString(PlaybackCommands.ADVANCED_TOKEN, "settings-before-preset")
                    putString(PlaybackCommands.AUDIO, saved.serialize())
                })
                val save = controller.sendCustomCommand(command, Bundle().apply {
                    putString(PlaybackCommands.ACTION, "savePreset"); putString(PlaybackCommands.VALUE, name)
                })
                val apply = controller.sendCustomCommand(command, Bundle().apply {
                    putString(PlaybackCommands.ACTION, "applyPreset"); putString(PlaybackCommands.VALUE, name)
                })
                listOf(settings, save, apply).forEach { assertEquals(SessionResult.RESULT_SUCCESS, await(it).resultCode) }
                fixture.onPlayer {
                    assertEquals("Actions without a settings token must retain the last exact acknowledgement",
                        "settings-before-preset", fixture.session.sessionExtras.getString(PlaybackCommands.ADVANCED_TOKEN))
                }
                eventually { controller.sessionExtras.getString(PlaybackCommands.ADVANCED_TOKEN) == "settings-before-preset" }
                assertEquals(saved, AdvancedAudioSettings.deserialize(controller.sessionExtras.getString(PlaybackCommands.AUDIO)))

                val connection = PlayerConnection(context, fixture.session.token)
                try {
                    eventually { connection.state.value.connected && connection.state.value.audio == saved }
                    val temporary = saved.copy(preampDb = -15f, mono = true)
                    connection.setAdvancedAudio(temporary)
                    assertEquals(temporary, connection.state.value.audio)
                    // applyPreset flushes the pending gesture first. When its action completes,
                    // the retained acknowledgement must release the optimistic temporary value.
                    connection.applyAudioPreset(name)
                    eventually { fixture.onPlayer {
                        AdvancedAudioSettings.deserialize(fixture.session.sessionExtras.getString(PlaybackCommands.AUDIO)) == saved
                    } }
                    eventually { connection.state.value.audio == saved && name in connection.state.value.presets }
                    assertNull(connection.state.value.error)
                } finally { connection.release() }
            }
            Fixture().use { restored ->
                val connection = PlayerConnection(context, restored.session.token)
                try {
                    eventually { connection.state.value.connected && connection.state.value.audio == saved }
                    assertTrue(name in connection.state.value.presets)
                    assertEquals(saved, AdvancedAudioSettings.deserialize(context.getSharedPreferences("luna_playback", 0)
                        .getString("advancedAudio", null)))
                } finally { connection.release() }
            }
        } finally { context.getSharedPreferences("luna_audio_presets", 0).edit().remove("preset:$name").commit() }
    }

    @Test fun disabledPreviousRestartAndItsThresholdSurviveServiceRecreation() {
        val options = PlaybackOptions(previousRestartsTrack = false, previousRestartMs = 8_500)
        val tracks = listOf(sample, sample.copy(id = "previous:second", uri = "content://fixture/second"))
        Fixture().use { fixture ->
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                eventually { connection.state.value.connected }
                connection.setPlaybackOptions(options)
                // The controller deliberately coalesces settings for 60ms; advance the
                // paused Robolectric main clock so that request can actually be sent.
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                eventually { fixture.onPlayer {
                    PlaybackOptions.deserialize(fixture.session.sessionExtras.getString(PlaybackCommands.OPTIONS)) == options
                } }
                val controller = fixture.connect()
                fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 1))
                fixture.onPlayer { it.seekTo(12_000) }
                eventually { connection.state.value.currentTrack?.id == tracks[1].id }
                connection.previous()
                eventually { fixture.onPlayer { it.currentMediaItem?.mediaId == sample.id } }
            } finally { connection.release() }
        }
        Fixture().use { restored ->
            val connection = PlayerConnection(context, restored.session.token)
            try {
                eventually { connection.state.value.connected && connection.state.value.options == options }
                assertEquals(options, PlaybackOptions.deserialize(context.getSharedPreferences("luna_playback", 0)
                    .getString("playbackOptions", null)))
                val controller = restored.connect()
                restored.edit(controller, PlaybackQueue.Edit.Play(tracks, 1))
                restored.onPlayer { it.seekTo(12_000) }
                eventually { connection.state.value.currentTrack?.id == tracks[1].id }
                connection.previous()
                eventually { restored.onPlayer { it.currentMediaItem?.mediaId == sample.id } }
            } finally { connection.release() }
        }
    }

    @Test fun immediateSoundResetThenOptionsChangeCannotResubmitUnacknowledgedOldAudio() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                eventually { connection.state.value.connected }
                val oldAudio = AdvancedAudioSettings(preampDb = -8f, toneEnabled = true, bassDb = 3f,
                    replayGain = ReplayGainSettings(ReplayGainMode.Track, noTagsPreampDb = -6f))
                val oldOptions = PlaybackOptions(manualCrossfadeMs = 1500)
                connection.setAdvancedAudio(oldAudio)
                connection.setPlaybackOptions(oldOptions)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                eventually {
                    AdvancedAudioSettings.deserialize(controller.sessionExtras.getString(PlaybackCommands.AUDIO)) == oldAudio &&
                        PlaybackOptions.deserialize(controller.sessionExtras.getString(PlaybackCommands.OPTIONS)) == oldOptions
                }
                assertEquals(oldAudio, connection.state.value.audio)

                // Both calls occur in the same UI turn. The reset command's service reply has
                // not reached the main looper; publishing old extras must not overwrite the
                // requested neutral audio, which setPlaybackOptions reads for its command.
                connection.resetSound()
                connection.setPlaybackOptions(PlaybackOptions())
                assertEquals("Reset audio must remain requested until its token is acknowledged",
                    AdvancedAudioSettings(), connection.state.value.audio)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                eventually {
                    AdvancedAudioSettings.deserialize(controller.sessionExtras.getString(PlaybackCommands.AUDIO)) == AdvancedAudioSettings() &&
                        PlaybackOptions.deserialize(controller.sessionExtras.getString(PlaybackCommands.OPTIONS)) == PlaybackOptions()
                }
                eventually { connection.state.value.audio == AdvancedAudioSettings() && connection.state.value.options == PlaybackOptions() }
                val preferences = context.getSharedPreferences("luna_playback", 0)
                assertEquals("An immediately following options change must not persist the old ReplayGain/DSP again",
                    AdvancedAudioSettings(), AdvancedAudioSettings.deserialize(preferences.getString("advancedAudio", null)))
                assertEquals(PlaybackOptions(), PlaybackOptions.deserialize(preferences.getString("playbackOptions", null)))
                assertNull(connection.state.value.error)
            } finally { connection.release() }
        }
    }

    @Test fun applyingPresetImmediatelyBeforeOptionsChangeCannotResubmitOldDsp() {
        val name = "Preset and independent output update regression"
        val preset = AdvancedAudioSettings(preampDb = -7f, toneEnabled = true, bassDb = 4f,
            parametricEnabled = true, parametricBands = listOf(ParametricBand(id = "notch", type = DspFilterType.Notch,
                frequencyHz = 2800f, q = 3f)), replayGain = ReplayGainSettings(ReplayGainMode.Album, preampDb = -2f))
        AudioPresetStore(context).save(name, preset)
        try {
            Fixture().use { fixture ->
                val controller = fixture.connect()
                val connection = PlayerConnection(context, fixture.session.token)
                try {
                    eventually { connection.state.value.connected && name in connection.state.value.presets }
                    assertEquals(AdvancedAudioSettings(), connection.state.value.audio)
                    val output = PlaybackOptions(outputSampleRate = 96_000, bufferMs = 180, manualCrossfadeMs = 850)
                    // Do not drain the UI looper between these calls: the preset's new audio
                    // state is still unknown to the client when it requests an output change.
                    connection.applyAudioPreset(name)
                    connection.setPlaybackOptions(output)
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                    eventually {
                        AdvancedAudioSettings.deserialize(controller.sessionExtras.getString(PlaybackCommands.AUDIO)) == preset &&
                            PlaybackOptions.deserialize(controller.sessionExtras.getString(PlaybackCommands.OPTIONS)) == output
                    }
                    eventually { connection.state.value.audio == preset && connection.state.value.options == output }
                    val preferences = context.getSharedPreferences("luna_playback", 0)
                    assertEquals(preset, AdvancedAudioSettings.deserialize(preferences.getString("advancedAudio", null)))
                    assertEquals(output, PlaybackOptions.deserialize(preferences.getString("playbackOptions", null)))
                    assertNull(connection.state.value.error)
                } finally { connection.release() }
            }
        } finally { AudioPresetStore(context).delete(name) }
    }

    @Test fun pendingOutputChangeThenAudioEditCoalesceWithoutLosingEitherRequestedField() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                eventually { connection.state.value.connected }
                val output = PlaybackOptions(outputFloat = false, outputSampleRate = 48_000,
                    bufferMs = 300, silenceMinMs = 400, silencePaddingMs = 80)
                val audio = AdvancedAudioSettings(preampDb = -4f, graphicEnabled = true,
                    graphicGainsDb = listOf(1f, 2f, 3f, 2f, 1f, 0f, -1f, -2f, -1f, 0f), stereoWidth = 1.2f)
                connection.setPlaybackOptions(output)
                connection.setAdvancedAudio(audio)
                assertEquals("The second field edit must retain the pending output choice", output, connection.state.value.options)
                assertEquals(audio, connection.state.value.audio)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                eventually {
                    AdvancedAudioSettings.deserialize(controller.sessionExtras.getString(PlaybackCommands.AUDIO)) == audio &&
                        PlaybackOptions.deserialize(controller.sessionExtras.getString(PlaybackCommands.OPTIONS)) == output
                }
                eventually { connection.state.value.audio == audio && connection.state.value.options == output }
                val preferences = context.getSharedPreferences("luna_playback", 0)
                assertEquals(audio, AdvancedAudioSettings.deserialize(preferences.getString("advancedAudio", null)))
                assertEquals(output, PlaybackOptions.deserialize(preferences.getString("playbackOptions", null)))
                assertNull(connection.state.value.error)
            } finally { connection.release() }
        }
    }

    @Test fun resettingSoundPreservesPendingOutputOptionsAndDiscardsPendingDspEdit() {
        val oldAudio = AdvancedAudioSettings(preampDb = -9f, toneEnabled = true, trebleDb = -3f)
        context.getSharedPreferences("luna_playback", 0).edit().putString("advancedAudio", oldAudio.serialize()).commit()
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                eventually { connection.state.value.connected && connection.state.value.audio == oldAudio }
                val output = PlaybackOptions(outputSampleRate = 88_200, bufferMs = 120,
                    silenceThresholdDb = -60f, seekJumpSeconds = 25)
                connection.setPlaybackOptions(output)
                connection.setAdvancedAudio(oldAudio.copy(preampDb = -18f, mono = true))
                connection.resetSound()
                assertEquals(AdvancedAudioSettings(), connection.state.value.audio)
                assertEquals("Reset sound does not reset the user's output configuration", output, connection.state.value.options)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                eventually {
                    AdvancedAudioSettings.deserialize(controller.sessionExtras.getString(PlaybackCommands.AUDIO)) == AdvancedAudioSettings() &&
                        PlaybackOptions.deserialize(controller.sessionExtras.getString(PlaybackCommands.OPTIONS)) == output
                }
                eventually { connection.state.value.audio == AdvancedAudioSettings() && connection.state.value.options == output }
                val preferences = context.getSharedPreferences("luna_playback", 0)
                assertEquals(AdvancedAudioSettings(), AdvancedAudioSettings.deserialize(preferences.getString("advancedAudio", null)))
                assertEquals(output, PlaybackOptions.deserialize(preferences.getString("playbackOptions", null)))
                assertNull(connection.state.value.error)
            } finally { connection.release() }
        }
    }

    @Test fun failedSourceReleasePreventsGrantingAnySubsequentTagWriteLease() {
        val file = java.io.File(context.cacheDir, "release-failure-tag-source.bin")
        val original = byteArrayOf(82, 73, 70, 70, 1, 2, 3, 4)
        file.writeBytes(original)
        try {
            Fixture().use { fixture ->
                val controller = fixture.connect()
                val track = sample.copy(uri = file.toURI().toString())
                fixture.edit(controller, PlaybackQueue.Edit.Play(listOf(track), 0))
                val originalEngine = fixture.engine()
                val service = fixture.javaClass.getDeclaredField("service").let { field ->
                    field.isAccessible = true; field.get(fixture)
                }
                fixture.onPlayer {
                    PlaybackService::class.java.getDeclaredField("sourceReleaseFailure").let { field ->
                        field.isAccessible = true
                        field.set(service, PlaybackException("Decoder release timed out", null, PlaybackException.ERROR_CODE_TIMEOUT))
                    }
                }
                val queueToken = PlaybackQueue.offer(PlaybackQueue.Edit.BeginTagEdit("must-not-be-granted", track.uri))
                val result = await(controller.sendCustomCommand(SessionCommand(PlaybackCommands.QUEUE, Bundle.EMPTY),
                    Bundle().apply { putString(PlaybackCommands.QUEUE_TOKEN, queueToken) }))
                // This models the writer's contract: provider mutation can begin only after
                // an acknowledged source lease, never merely because a decoder left the deck list.
                if (result.resultCode == SessionResult.RESULT_SUCCESS) file.writeBytes(byteArrayOf(9, 9, 9))
                assertEquals(SessionError.ERROR_BAD_VALUE, result.resultCode)
                assertArrayEquals("A release failure must keep the original provider bytes intact", original, file.readBytes())
                assertSame("Reject before swapping or reopening any source", originalEngine, fixture.engine())
                fixture.onPlayer {
                    val token = PlaybackService::class.java.getDeclaredField("tagEditToken").let { field ->
                        field.isAccessible = true; field.get(service)
                    }
                    assertNull("Rejected acquisition must not strand an owned lease", token)
                    assertEquals(listOf(track), PlaybackQueue.snapshot.value.tracks)
                }
            }
        } finally { file.delete() }
    }

    @Test fun cancelingOrReplacingSleepTimerClearsPendingFinishTrackStop() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            fixture.edit(controller, PlaybackQueue.Edit.Play(listOf(sample, sample.copy(id = "sleep-next")), 0))
            val service = fixture.javaClass.getDeclaredField("service").let { field ->
                field.isAccessible = true; field.get(fixture)
            }
            val sleepField = PlaybackService::class.java.getDeclaredField("sleepAfterTrack").apply { isAccessible = true }
            val queueField = PlaybackService::class.java.getDeclaredField("queue").apply { isAccessible = true }
            val updateEndPolicy = PlaybackService::class.java.getDeclaredMethod("updateEndPolicy").apply { isAccessible = true }
            val publishSound = PlaybackService::class.java.getDeclaredMethod("publishSoundState").apply { isAccessible = true }
            val options = await(controller.sendCustomCommand(SessionCommand(PlaybackCommands.ADVANCED, Bundle.EMPTY), Bundle().apply {
                putString(PlaybackCommands.OPTIONS, PlaybackOptions(sleepFinishTrack = true).serialize())
            }))
            assertEquals(SessionResult.RESULT_SUCCESS, options.resultCode)
            for (minutes in listOf(0, 5)) {
                fixture.onPlayer {
                    // This is the state after the old timer has elapsed and is waiting for
                    // the current track's end. No real five-minute wait or fake decoder needed.
                    sleepField.setBoolean(service, true)
                    updateEndPolicy.invoke(service)
                    publishSound.invoke(service)
                    assertTrue((queueField.get(service) as WindowedQueue).stopAfterCurrent)
                }
                eventually { controller.sessionExtras.getBoolean("sleepFinishingTrack") }
                val result = await(controller.sendCustomCommand(SessionCommand(PlaybackCommands.SLEEP, Bundle.EMPTY), Bundle().apply {
                    putInt(PlaybackCommands.SLEEP_MINUTES, minutes)
                }))
                assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
                fixture.onPlayer {
                    assertFalse("Replacing or canceling a timer must cancel its pending end-of-track stop", sleepField.getBoolean(service))
                    assertFalse((queueField.get(service) as WindowedQueue).stopAfterCurrent)
                    assertFalse(fixture.session.sessionExtras.getBoolean("sleepFinishingTrack"))
                }
                eventually { !controller.sessionExtras.getBoolean("sleepFinishingTrack") }
                if (minutes == 0) assertEquals(0L, controller.sessionExtras.getLong("sleepEndTimeMs"))
                else assertTrue(controller.sessionExtras.getLong("sleepEndTimeMs") > System.currentTimeMillis())
            }
            assertEquals(SessionResult.RESULT_SUCCESS, await(controller.sendCustomCommand(
                SessionCommand(PlaybackCommands.SLEEP, Bundle.EMPTY), Bundle().apply { putInt(PlaybackCommands.SLEEP_MINUTES, 0) })).resultCode)
        }
    }

    @Test fun parameterPreviewNeverRollsBackWhileAnOlderRequestIsAcknowledged() {
        Fixture().use { fixture ->
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                eventually { connection.state.value.connected }
                connection.setSpeed(1.3f); connection.setPitch(1.1f)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                // A second gesture finishes before the first native request is acknowledged.
                connection.setSpeed(1.6f); connection.setPitch(1.2f)
                fixture.advance(Duration.ofMillis(110))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1.6f, connection.state.value.speed, .001f)
                assertEquals(1.2f, connection.state.value.pitch, .001f)
                fixture.onEngine { it.volume = .4f }
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1.6f, connection.state.value.speed, .001f)
                assertEquals(1.2f, connection.state.value.pitch, .001f)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(70))
                fixture.advance(Duration.ofMillis(110))
                eventually { fixture.onEngine { it.playbackParameters == PlaybackParameters(1.6f, 1.2f) } }
                connection.resetSound()
                eventually { fixture.onEngine { it.playbackParameters == PlaybackParameters.DEFAULT } }
                assertEquals(1f, connection.state.value.speed, .001f)
                assertEquals(1f, connection.state.value.pitch, .001f)
            } finally { connection.release() }
        }
    }

    @Test fun standardPlayerParameterSetterUpdatesItsGetterBeforeReturning() {
        Fixture().use { fixture ->
            fixture.onPlayer {
                val requested = PlaybackParameters(1.4f, .9f)
                it.playbackParameters = requested
                assertEquals(requested, it.playbackParameters)
                it.setPlaybackSpeed(1.7f)
                assertEquals(PlaybackParameters(1.7f, .9f), it.playbackParameters)
            }
        }
    }

    @Test fun tagWriteReleasesPreparedSourceAndReopensUpdatedMetadataPausedAtSamePosition() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = listOf(sample, sample.copy(id = "other", uri = "content://fixture/other"))
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 0))
            fixture.onPlayer { it.seekTo(8_000); it.playbackParameters = PlaybackParameters(1.2f, .9f) }
            val oldEngine = fixture.engine()
            fixture.edit(controller, PlaybackQueue.Edit.BeginTagEdit("tag-lease", sample.uri))
            assertNotSame("The decoder holding the source must be released before the writer runs", oldEngine, fixture.engine())
            fixture.onPlayer {
                assertEquals(0, it.mediaItemCount)
                it.prepare(); it.play(); it.seekToNextMediaItem()
                assertEquals(0, it.mediaItemCount)
                assertFalse(it.playWhenReady)
            }
            val updated = sample.copy(title = "Retagged title", artist = "Retagged artist")
            fixture.edit(controller, PlaybackQueue.Edit.CompleteTagEdit("tag-lease", updated))
            fixture.onPlayer {
                assertEquals(updated, it.currentMediaItem?.toTrack())
                assertEquals(8_000L, it.currentPosition)
                assertFalse(it.playWhenReady)
                assertEquals(PlaybackParameters(1.2f, .9f), it.playbackParameters)
                assertEquals(listOf(updated, tracks[1]), PlaybackQueue.snapshot.value.tracks)
            }
            fixture.edit(controller, PlaybackQueue.Edit.BeginTagEdit("tag-lease", sample.uri))
            fixture.edit(controller, PlaybackQueue.Edit.CompleteTagEdit("tag-lease", null))
            fixture.onPlayer {
                assertEquals(updated, it.currentMediaItem?.toTrack())
                assertEquals(8_000L, it.currentPosition)
                assertFalse(it.playWhenReady)
            }
        }
    }

    @Test fun tagWriteProtectsItemsOutsidePreparedWindowAndRejectsAnotherLeaseCompletion() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(20) { sample.copy(id = "track:$it", uri = "content://fixture/$it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 0))
            fixture.onPlayer { it.seekTo(4_000); assertTrue(it.mediaItemCount <= 4) }
            val oldEngine = fixture.engine()
            fixture.edit(controller, PlaybackQueue.Edit.BeginTagEdit("owner", tracks[19].uri))
            assertNotSame(oldEngine, fixture.engine())
            fixture.edit(controller, PlaybackQueue.Edit.CompleteTagEdit("unrelated", null))
            fixture.onPlayer {
                it.play(); it.seekToNextMediaItem(); it.shuffleModeEnabled = true
                assertEquals(0, it.mediaItemCount)
                assertFalse(it.playWhenReady)
                assertFalse(it.shuffleModeEnabled)
            }
            fixture.edit(controller, PlaybackQueue.Edit.CompleteTagEdit("owner", tracks[19].copy(title = "Edited later item")))
            fixture.onPlayer {
                assertEquals(tracks.first(), it.currentMediaItem?.toTrack())
                assertEquals(4_000L, it.currentPosition)
                assertFalse(it.playWhenReady)
                assertEquals("Edited later item", PlaybackQueue.snapshot.value.tracks[19].title)
            }
        }
    }

    @Test fun firstPlayAfterTagEditUsesReopenedNativeSourceBeforeControllerTimelineArrives() {
        // This test crosses asynchronous prepare/play boundaries. An unregistered content URI
        // can fail between the two taps, correctly turning the second tap into Retry, not Pause.
        val source = File.createTempFile("source-swap-", ".wav", context.cacheDir).apply {
            val dataSize = 48_000 * 2 * 30
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(dataSize + 36); put("WAVEfmt ".toByteArray())
                putInt(16); putShort(1); putShort(1); putInt(48_000); putInt(96_000)
                putShort(2); putShort(16); put("data".toByteArray()); putInt(dataSize)
            }
            outputStream().use { output -> output.write(header.array()); output.write(ByteArray(dataSize)) }
        }
        val playable = sample.copy(uri = android.net.Uri.fromFile(source).toString(), durationMs = 30_000, size = source.length())
        try {
            Fixture().use { fixture ->
                val connection = PlayerConnection(context, fixture.session.token)
                try {
                    eventually { connection.state.value.connected }
                    // Run the complete source swap without draining the main looper. The session's
                    // native queue is now populated while its UI controller still has an empty one.
                    fixture.editDirect(PlaybackQueue.Edit.Play(listOf(playable), 0))
                    fixture.onPlayer { it.seekTo(8_000) }
                    fixture.editDirect(PlaybackQueue.Edit.BeginTagEdit("resume-lease", playable.uri))
                    fixture.editDirect(PlaybackQueue.Edit.TogglePlayback)
                    fixture.onPlayer {
                        assertEquals("A held source must remain closed after Play", 0, it.mediaItemCount)
                        assertFalse(it.playWhenReady)
                    }
                    val updated = playable.copy(title = "Edited before the controller catches up")
                    fixture.editDirect(PlaybackQueue.Edit.CompleteTagEdit("resume-lease", updated))
                    assertNull("The regression requires the controller's old empty snapshot", connection.state.value.currentTrack)
                    fixture.onPlayer {
                        assertEquals(updated, it.currentMediaItem?.toTrack())
                        assertEquals(8_000L, it.currentPosition)
                        assertFalse(it.playWhenReady)
                    }
                    connection.togglePlayPause()
                    eventually {
                        // PAUSED Robolectric time does not advance ExoPlayer's scheduled work.
                        fixture.advance(Duration.ofMillis(10))
                        fixture.onEngine {
                            assertNull("The valid WAV must prepare without a source or renderer error", it.playerError)
                            it.playWhenReady && it.playbackState == Player.STATE_READY
                        }
                    }
                    fixture.onEngine { assertNull("The source must remain playable before the Pause tap", it.playerError) }
                    fixture.onPlayer { assertEquals(updated, it.currentMediaItem?.toTrack()) }
                    connection.togglePlayPause()
                    eventually { fixture.onEngine { !it.playWhenReady } }
                } finally { connection.release() }
            }
        } finally { source.delete() }
    }

    @Test fun recoveryReplacesEngineAndPreservesQueueWhileResettingProcessing() {
        Fixture().use { fixture ->
            val controller = fixture.connect()
            val tracks = List(20) { sample.copy(id = "recover:$it") }
            fixture.edit(controller, PlaybackQueue.Edit.Play(tracks, 12))
            fixture.onPlayer { it.seekTo(8_000) }
            val before = fixture.engine()
            fixture.recover()
            assertNotSame(before, fixture.engine())
            assertEquals(tracks, PlaybackQueue.snapshot.value.tracks)
            assertEquals(12, PlaybackQueue.snapshot.value.index)
            fixture.onPlayer {
                assertEquals(tracks[12], it.currentMediaItem?.toTrack())
                assertEquals(8_000L, it.currentPosition)
                assertEquals(1f, it.playbackParameters.speed, .001f)
                assertEquals(1f, it.playbackParameters.pitch, .001f)
            }
            eventually { controller.currentMediaItem?.mediaId == tracks[12].id }
            fixture.edit(controller, PlaybackQueue.Edit.Play(listOf(sample.copy(id = "after-recovery")), 0))
            fixture.onPlayer { assertEquals("after-recovery", it.currentMediaItem?.mediaId) }
        }
    }

    @Test fun playRetriesIdleQueueEvenWhenPlayWhenReadyWasRetained() {
        Fixture().use { fixture ->
            fixture.onPlayer {
                it.setMediaItem(sample.toMediaItem())
                it.playWhenReady = true
                it.stop()
                assertEquals(Player.STATE_IDLE, it.playbackState)
                togglePlayback(it)
                assertTrue(it.playWhenReady)
                assertNotEquals(Player.STATE_IDLE, it.playbackState)
            }
        }
    }

    @Test fun immediatePauseAfterSelectingTrackIsOrderedAfterPlayEvenBeforeConnection() {
        Fixture().use { fixture ->
            val connection = PlayerConnection(context, fixture.session.token)
            try {
                // Both commands are enqueued before the new controller has connected. The
                // displayed selection is already present, so its Pause must affect that source.
                connection.play(listOf(sample))
                assertTrue(connection.state.value.isLoading)
                assertTrue(connection.state.value.playWhenReady)
                connection.togglePlayPause()
                eventually {
                    connection.state.value.connected && fixture.onPlayer {
                        it.currentMediaItem?.mediaId == sample.id && !it.playWhenReady
                    }
                }
                eventually { !connection.state.value.playWhenReady }
                assertEquals(sample.id, connection.state.value.currentTrack?.id)

                // Repeat with a connected controller but without yielding for its Play reply.
                val next = sample.copy(id = "immediate-pause:next")
                connection.play(listOf(next))
                connection.togglePlayPause()
                eventually { fixture.onPlayer { it.currentMediaItem?.mediaId == next.id && !it.playWhenReady } }
                eventually { connection.state.value.currentTrack?.id == next.id && !connection.state.value.playWhenReady }
                assertFalse(connection.state.value.isPlaying)
            } finally { connection.release() }
        }
    }

    private inner class Fixture : AutoCloseable {
        private val serviceController = Robolectric.buildService(PlaybackService::class.java).create()
        private val service = serviceController.get()
        val session: MediaSession = requireNotNull(service.onGetSession(controllerInfo()))
        private val controllers = mutableListOf<MediaController>()
        private val playbackThread = PlaybackService::class.java.getDeclaredField("playbackThread").let {
            it.isAccessible = true
            it.get(service) as HandlerThread
        }
        private val handler = Handler(playbackThread.looper)

        fun connect(): MediaController = await(MediaController.Builder(context, session.token).buildAsync())
            .also { controllers.add(it) }

        fun edit(controller: MediaController, edit: PlaybackQueue.Edit) {
            val token = PlaybackQueue.offer(edit)
            val result = sendQueueToken(controller, token)
            assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
        }

        fun sendQueueToken(controller: MediaController, token: String): SessionResult =
            await(controller.sendCustomCommand(SessionCommand(PlaybackCommands.QUEUE, Bundle.EMPTY),
                Bundle().apply { putString(PlaybackCommands.QUEUE_TOKEN, token) }))

        fun editDirect(edit: PlaybackQueue.Edit) = onPlayer {
            PlaybackService::class.java.getDeclaredMethod("applyQueueEdit", PlaybackQueue.Edit::class.java).let { method ->
                method.isAccessible = true
                method.invoke(service, edit)
            }
        }

        fun <T> onPlayer(action: (Player) -> T): T {
            val future = CompletableFuture<T>()
            handler.post { runCatching { action(session.player) }.fold(future::complete, future::completeExceptionally) }
            return future.get(20, TimeUnit.SECONDS)
        }

        fun <T> onEngine(action: (Player) -> T): T = onPlayer {
            val raw = PlaybackService::class.java.getDeclaredField("player").let { field -> field.isAccessible = true; field.get(service) as Player }
            action(raw)
        }
        fun advance(duration: Duration) { shadowOf(playbackThread.looper).idleFor(duration) }

        fun engine(): Any = onPlayer {
            PlaybackService::class.java.getDeclaredField("player").let { field -> field.isAccessible = true; field.get(service) }
        }
        fun recover() = onPlayer { service.recoverEngine(resume = false) }

        override fun close() {
            controllers.forEach(MediaController::release)
            serviceController.destroy()
            playbackThread.join(20_000)
            PlaybackStorage.awaitIdle()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun controllerInfo(): MediaSession.ControllerInfo =
        MediaSession.ControllerInfo.createTestOnlyControllerInfo(context.packageName, Process.myPid(), Process.myUid(),
            0, 0, true, Bundle.EMPTY, true)

    // Keep the test looper pumping MediaController callbacks while backup IO suspends.
    private fun <T> onBackupWorker(block: suspend () -> T): T =
        await(CompletableFuture.supplyAsync { runBlocking { block() } })

    private fun <T> await(future: Future<T>): T {
        eventually { future.isDone }
        return future.get(1, TimeUnit.SECONDS)
    }

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        fail("Playback operation did not complete")
    }
}
