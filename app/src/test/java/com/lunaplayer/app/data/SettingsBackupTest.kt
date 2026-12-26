package com.lunaplayer.app.data

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.SettingsTransfers
import com.lunaplayer.app.playback.AdvancedAudioSettings
import com.lunaplayer.app.playback.PlaybackBackup
import com.lunaplayer.app.playback.PlaybackOptions
import com.lunaplayer.app.widget.AppearanceBackup
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsBackupTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val settings = PlayerSettings(AppSettings(scanRules = ScanRules(listOf("Music/Personal"))),
        AdvancedAudioSettings(), PlaybackOptions(), skipSilence = true, recordingLog = true)

    private suspend fun snapshot(library: List<Track> = emptyList()) = BackupSnapshot(
        settings, CollectionBackup.capture(context, LibraryStore(context)),
        JsonReader("""{"presets":[],"bookmarks":[]}""".reader()).use(PlaybackBackup::read),
        AppearanceBackup.capture(context), library,
    )

    private fun BackupSnapshot.export(vararg ids: String): String = ByteArrayOutputStream().also {
        write(it, ids.toSet(), "test")
    }.toString("UTF-8")

    @Test fun loggingOnlyDocumentTransfersJustTheSwitchAfterConfirmation() = runBlocking {
        val uri = Uri.parse("content://picker/settings.json")
        val resolver = shadowOf(context.contentResolver)
        val bytes = ByteArrayOutputStream()
        resolver.registerOutputStreamSupplier(uri) { bytes }
        resolver.registerInputStreamSupplier(uri) { bytes.toByteArray().inputStream() }
        val source = snapshot()
        var local = settings
        val transfers = SettingsTransfers(context, this,
            snapshot = { BackupSnapshot(local, source.collections, source.playback, source.appearance, source.library) },
            apply = { document, ids, _ -> local = SettingsTransfer.apply(local, document.settings, ids) })
        suspend fun idle() = transfers.state.first { !it.busy }.also { assertNull(it.error) }
        transfers.prepareExport()
        val switch = checkNotNull(idle().review).rows.single { it.id == "logs.recording" }
        assertEquals("Record local log", switch.title)
        val selected = setOf(switch.id)
        transfers.export(uri, selected)
        assertNull(idle().review)
        val json = JSONObject(bytes.toString("UTF-8"))
        assertEquals(setOf("format", "version", "app", "values"), json.keys().asSequence().toSet())
        val values = json.getJSONObject("values")
        assertEquals(1, values.length())
        assertEquals(true, values.get("logs.recording"))

        local = settings.copy(recordingLog = false, skipSilence = false)
        transfers.read(uri)
        assertTrue(checkNotNull(idle().review).rows.single().changed)
        assertFalse(local.recordingLog)
        transfers.restore(selected)
        assertNull(idle().review)
        assertEquals(settings.copy(skipSilence = false), local)
    }

    @Test fun favoritesOnlyIncludesMatchingHintsForJustThoseSongs() = runBlocking {
        val store = LibraryStore(context)
        val song = Track("media:5", "content://media/5", "Song", fileName = "愛.m4a", folder = "/storage/emulated/0/Music", size = 456)
        val other = song.copy(id = "import:3", uri = "content://provider/private", fileName = "Other.flac")
        store.favorites = setOf(song.id)
        store.playlists = listOf(Playlist("id", "Private playlist", listOf(other.id)))
        val backup = snapshot(listOf(song, other))
        val json = backup.export("favorites")
        for (hidden in listOf("Other.flac", "content://", "Private playlist", "Personal", "logs.recording", "playback")) {
            assertFalse(hidden, json.contains(hidden))
        }
        val file = BackupDocument.read(json.byteInputStream())
        val replacement = song.copy(id = "media:712", uri = "content://media/712", folder = "/storage/SD/Music")
        store.favorites = setOf(replacement.id)
        val review = file.review(snapshot(listOf(replacement)))
        assertEquals(0, review.missing)
        assertFalse(review.rows.single().changed)
        assertEquals(1, file.review(snapshot()).missing)
        val reused = song.copy(fileName = "Different song.m4a")
        val collision = snapshot(listOf(reused))
        val conflict = file.review(collision)
        assertEquals(1, conflict.missing)
        assertFalse(conflict.rows.single().changed)
        assertEquals(setOf(replacement.id), store.favorites)
        val themeOnly = JSONObject(backup.export("app.theme"))
        assertFalse(themeOnly.has("tracks"))
        assertFalse(themeOnly.has("collections"))
    }

    @Test fun missingSongsAndReusedIdsNeverReplaceAPlaylistOrBlockOtherImports() = runBlocking {
        val store = LibraryStore(context)
        val song = Track("media:3", "content://music/3", "Track", fileName = "Track.mp3",
            folder = "Music", durationMs = 40_000, size = 1234)
        store.favorites = setOf(song.id, "media:4")
        store.playlists = listOf(Playlist("saved", "Saved", listOf(song.id, "media:4")))
        val json = snapshot(listOf(song)).export("favorites", "playlists", "logs.recording")
        store.favorites = emptySet()
        store.playlists = emptyList()
        val retagged = song.copy(size = 1432)
        val unknown = song.copy(id = "media:4", fileName = "Different.mp3", uri = "content://music/4")
        val local = snapshot(listOf(retagged, unknown))
        val preview = BackupDocument.read(json.byteInputStream()).review(BackupSnapshot(
            local.settings.copy(recordingLog = false), local.collections, local.playback, local.appearance, local.library))
        assertEquals(1, preview.missing)
        assertEquals(1, preview.skippedPlaylists)
        assertEquals(setOf("favorites", "logs.recording"), preview.rows.filter { it.changed }.map { it.id }.toSet())
        assertEquals("1 track", (preview.rows.single { it.id == "favorites" }.incoming as BackupSummary).detail)
    }

    @Test fun folderRulesMatchUniqueParentPathsOnChangedStorage() {
        val track = Track("media:1", "content://music/1", "Track", folder = "/storage/SD/Podcasts/Series")
        val old = "storage/emulated/0/Podcasts"
        fun resolve(vararg songs: Track) = TrackReference.link(emptyList(), songs.toList(), emptySequence(),
            emptySequence(), setOf(old)).folder(old)
        assertEquals("storage/SD/Podcasts", resolve(track))
        assertEquals(old, resolve(track, track.copy(id = "media:2", folder = "/storage/USB/Podcasts")))
    }

    @Test fun largeMixedExportCanBeReviewedWithoutChangingDeviceData() = runBlocking {
        val store = LibraryStore(context)
        val songs = List(6_000) { Track("media:$it", "content://media/$it", "Song $it", fileName = "$it.mp3") }
        store.favorites = songs.mapTo(hashSetOf()) { it.id }
        store.playlists = listOf(Playlist("playlist", "Morning", songs.map { it.id }))
        val source = snapshot(songs)
        val selected = setOf("favorites", "playlists", "scan.includedFolders", "logs.recording", "profiles", "presets")
        val json = source.export(*selected.toTypedArray())
        assertTrue(json.length > 128 * 1024)
        val document = BackupDocument.read(json.byteInputStream())
        val roundTrip = document.review(source)
        assertEquals(selected, roundTrip.rows.map { it.id }.toSet())
        assertFalse(roundTrip.rows.any { it.changed })
        store.favorites = emptySet()
        val current = snapshot(songs)
        val review = document.review(current)
        assertEquals("favorites", review.rows.single { it.changed }.id)
        assertTrue(store.favorites.isEmpty())
        assertEquals("Morning", store.playlists.single().name)
    }

    @Test fun preferenceFilesRemainReadableAndBrokenSectionsNeverReachApply() = runBlocking {
        val source = snapshot()
        val v1 = """{"format":"lunaplayer.settings","version":1,"app":"test","values":{"app.theme":"dark"}}"""
        val preview = BackupDocument.read(v1.byteInputStream()).review(source)
        assertTrue(preview.rows.single().changed)
        val base = source.export("app.theme", "favorites")
        for (invalid in listOf(
            base.dropLast(1), base + "{}", base.replace("\"favorites\":[]", "\"favorites\":[],\"favorites\":[]"),
            base.replace("\"favorites\":[]", "\"favorites\":[\"external:temp\"]"),
            base.replace("\"app.theme\"", "\"unknown\""), v1.replace("\"version\":1", "\"version\":3"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { BackupDocument.read(invalid.byteInputStream()).review(source) }
        }
    }
}
