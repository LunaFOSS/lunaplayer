package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.AudioTagField
import com.lunaplayer.app.data.AudioTagSnapshot
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.TrackDetails
import com.lunaplayer.app.data.TrackListeningStats
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.TagRepository
import com.lunaplayer.app.data.AudioTags
import kotlinx.coroutines.runBlocking
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.mp3.MP3File
import org.jaudiotagger.tag.id3.framebody.FrameBodyPRIV
import org.jaudiotagger.tag.id3.framebody.FrameBodyTXXX
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class TrackInformationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun sectionsCollapseIndependentlyAndRawValuesRemainExact() {
        val garbled = String("SAKURAスキップ".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        val track = Track("test", "file:///track.mp3", garbled, artist = "Pastel*Palettes")
        val literalUri = "file:///$garbled.mp3"
        val details = TrackDetails(listOf("Title" to garbled, "Album" to "Pastel à la mode", "Sample rate" to "48000 Hz", "File name" to "track.mp3", "URI" to literalUri))
        val tags = AudioTagSnapshot("ID3v2.4", listOf(AudioTagField("TXXX:Unrecognized vendor", listOf(garbled))), true,
            "fixture", 10L, commonMetadata = mapOf("Title" to "SAKURAスキップ"))
        compose.setContent {
            LunaTheme(AppSettings()) {
                TrackInformationSheet(track, details, null, artwork = { Box(it) }, onDismiss = {}, tags = tags)
            }
        }
        compose.onAllNodesWithText("SAKURAスキップ").assertCountEquals(2)
        compose.onNodeWithText("Pastel à la mode").assertIsDisplayed()
        compose.onNodeWithText("48000 Hz").assertDoesNotExist()
        compose.onNodeWithText("track.mp3").assertDoesNotExist()
        compose.onNodeWithText(garbled).assertDoesNotExist()
        compose.onNodeWithText("Audio properties", useUnmergedTree = false).performClick()
        compose.onNodeWithText("48000 Hz").assertIsDisplayed()
        compose.onNodeWithText("Track details", useUnmergedTree = false).performClick()
        compose.onNodeWithText("Pastel à la mode").assertDoesNotExist()
        compose.onNodeWithText("48000 Hz").assertIsDisplayed()
        compose.onNodeWithText("File & location", useUnmergedTree = false).performClick()
        compose.onNodeWithText("track.mp3").assertIsDisplayed()
        compose.onNodeWithText(literalUri).assertIsDisplayed()
        compose.onNodeWithTag("track-details-list").performScrollToNode(hasText("Embedded tags"))
        compose.onNodeWithText("Embedded tags").performClick()
        compose.onNodeWithTag("track-details-list").performScrollToNode(hasText(garbled))
        compose.onNodeWithText(garbled).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close track information").assertIsDisplayed()
    }

    @Test fun onlyEditableRawFieldsOfferDirectEditsAndRepeatedValuesStaySeparate() {
        val repeated = AudioTagField("TXXX:Custom contributors", listOf("One", "Two"))
        val binary = AudioTagField("PRIV", listOf("Binary · 5 bytes"), editable = false)
        val unchanged = AudioTagField("TXXX:Unrecognized owner", listOf("Keep exactly"))
        val snapshot = AudioTagSnapshot("ID3v2.4", listOf(repeated, binary, unchanged), true, "fixture", 10)
        var saved: List<AudioTagField>? = null
        compose.setContent {
            var editing by remember { mutableStateOf<AudioTagField?>(null) }
            LunaTheme(AppSettings()) {
                TrackInformationSheet(Track("test", "file:///track.mp3", "Title"), TrackDetails(emptyList()), null,
                    artwork = { Box(it) }, onDismiss = {}, tags = snapshot, onEditField = { editing = it })
                editing?.let { field -> TagFieldEditorDialog(snapshot, field, false, null,
                    onDismiss = { editing = null }, onSave = { saved = it; editing = null }, onGrantDocument = null) }
            }
        }
        compose.onNodeWithText("Embedded tags").performClick()
        compose.onNodeWithContentDescription("Edit PRIV").assertDoesNotExist()
        compose.onNodeWithContentDescription("Edit TXXX:Custom contributors").performClick()
        compose.onNodeWithTag("tag-editor-list").assertDoesNotExist()
        compose.onNodeWithTag("single-tag-value-0").performTextReplacement("Changed")
        compose.onNodeWithTag("single-tag-value-1").assertTextContains("Two")
        compose.onNodeWithText("Add value").performClick()
        compose.onNodeWithTag("single-tag-values").performScrollToNode(hasTestTag("single-tag-value-2"))
        compose.onNodeWithTag("single-tag-value-2").performTextInput("Three")
        assertNull("Typing must not submit a write", saved)
        compose.onNodeWithText("Save").performClick()
        assertEquals(listOf("Changed", "Two", "Three"), saved!!.single { it.key == repeated.key }.values)
        assertSame(binary, saved!!.single { it.key == binary.key })
        assertSame(unchanged, saved!!.single { it.key == unchanged.key })
        compose.onNodeWithTag("single-tag-values").assertDoesNotExist()
    }

    @Test fun singleFieldSaveUsesThePlaybackLeaseAndVerifiedRepositoryTransaction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("luna-inline-tags-", ".mp3", context.cacheDir)
        try {
            requireNotNull(javaClass.getResourceAsStream("/tag-fixtures/tone.mp3")).use { input -> file.outputStream().use { input.copyTo(it) } }
            val source = AudioFileIO.read(file) as MP3File
            val raw = source.getID3v2Tag()
            raw.addField(raw.createFrame("TXXX").apply { body = FrameBodyTXXX(3, "Unrelated custom", "Keep exactly") })
            raw.addField(raw.createFrame("PRIV").apply { body = FrameBodyPRIV("any.owner", byteArrayOf(0, 8, 42, -1)) })
            source.commit()
            val originalBytes = file.readBytes()
            val fingerprint = AudioTags.audioFingerprint(file)
            val track = Track("inline-test", file.toURI().toString(), "Original title", fileName = file.name, mimeType = "audio/mpeg", size = file.length())
            val repository = TagRepository(context)
            val before = runBlocking { repository.read(track) }
            val events = mutableListOf<String>()
            var updated: Track? = null
            compose.setContent {
                LunaTheme(AppSettings()) {
                    InfoSheet(track, LibraryRepository(context), onSaved = { updated = it; events += "saved" },
                        onBeforeSave = { events += "lease"; "single-field-token" },
                        onAfterSave = { token, result ->
                            assertEquals("single-field-token", token)
                            assertEquals("Updated directly", result?.title)
                            events += "release"
                        }, onDismiss = {})
                }
            }
            compose.onNodeWithTag("track-details-list").performScrollToNode(hasText("Embedded tags"))
            compose.onNodeWithText("Embedded tags").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Edit TIT2").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("track-details-list").performScrollToNode(hasContentDescription("Edit TIT2"))
            compose.onNodeWithContentDescription("Edit TIT2").performClick()
            compose.onNodeWithTag("single-tag-value-0").performTextReplacement("Updated directly")
            assertTrue(events.isEmpty())
            assertArrayEquals(originalBytes, file.readBytes())
            compose.onNodeWithText("Save").performClick()
            // The repository resumes on Android's main looper after its IO write. In Robolectric,
            // advancing Compose's frame clock alone does not drain that looper.
            compose.waitUntil(15_000) {
                compose.waitForIdle()
                events.lastOrNull() == "release"
            }
            assertEquals(listOf("lease", "saved", "release"), events)
            assertEquals("Updated directly", updated?.title)
            assertEquals(fingerprint, AudioTags.audioFingerprint(file))
            val after = runBlocking { repository.read(requireNotNull(updated)) }
            assertEquals(before.fields.filterNot { it.key == "TIT2" }, after.fields.filterNot { it.key == "TIT2" })
            assertFalse(runBlocking { repository.hasRecovery(track) })
        } finally { file.delete() }
    }

    @Test fun listeningStatisticsHaveTheirOwnCollapsedSection() {
        compose.setContent {
            LunaTheme(AppSettings()) {
                TrackInformationSheet(Track("test", "file:///track.mp3", "Title"), TrackDetails(emptyList()), null,
                    artwork = { Box(it) }, onDismiss = {}, listening = TrackListeningStats(playCount = 12, listenedMs = 125_000, lastPlayedAt = 0))
            }
        }
        compose.onNodeWithText("Time listened").assertDoesNotExist()
        compose.onNodeWithText("Listening history").performClick()
        compose.onNodeWithText("12").assertIsDisplayed()
        compose.onNodeWithText("2:05").assertIsDisplayed()
        compose.onNodeWithText("Never").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    fun longMetadataStacksAtLargeFontsAndTechnicalValuesRemainReachable() {
        val title = "夜明けの音楽 — A long multilingual title with an extended live recording description"
        val uri = "content://com.android.providers.media.documents/document/audio%3A123456789/example-with-a-long-file-name.flac"
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                LunaTheme(AppSettings()) {
                    TrackInformationSheet(Track("test", uri, title, artist = "Artist", fileName = "song.flac"),
                        TrackDetails(listOf("Title" to title, "Artist" to "Artist", "File name" to "song.flac", "URI" to uri)),
                        null, artwork = { Box(it) }, onDismiss = {})
                }
            }
        }
        val list = compose.onNodeWithTag("track-details-list")
        list.performScrollToNode(hasTestTag("info-value-Title"))
        val label = compose.onNodeWithText("Title").fetchSemanticsNode().boundsInRoot
        val value = compose.onNode(hasText(title) and hasAnyAncestor(hasTestTag("info-value-Title"))).fetchSemanticsNode().boundsInRoot
        assertTrue("Large-font labels must sit above full-width metadata", value.top >= label.bottom)
        assertEquals(label.left, value.left, 1f)
        list.performScrollToNode(hasText("File & location"))
        compose.onNodeWithText("File & location").performClick()
        list.performScrollToNode(hasText(uri))
        val location = compose.onNodeWithText(uri).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val viewport = list.fetchSemanticsNode().boundsInRoot
        assertTrue("Long locations must wrap within the content width", location.left >= viewport.left && location.right <= viewport.right)
        compose.onNodeWithContentDescription("Close track information").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "w720dp-h320dp-land-mdpi")
    fun landscapeKeepsArtworkAndEditActionsReachableAlongsideScrollableMetadata() {
        val track = Track("landscape", "file:///song.flac", "Song", artist = "Artist")
        val tags = AudioTagSnapshot("Vorbis", listOf(AudioTagField("TITLE", listOf("Song"))), true, "fixture", 10)
        var edited = false
        compose.setContent {
            LunaTheme(AppSettings()) {
                TrackInformationSheet(track, TrackDetails(listOf("Title" to track.title, "Artist" to track.artist,
                    "Sample rate" to "48000 Hz", "URI" to track.uri)), null, artwork = { Box(it) },
                    onDismiss = {}, tags = tags, onEdit = { edited = true }, onEditArtwork = {})
            }
        }
        val cover = compose.onNodeWithContentDescription("Edit album art")
        val list = compose.onNodeWithTag("track-details-list")
        assertTrue(cover.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.right <=
            list.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left)
        list.performScrollToNode(hasText("File & location"))
        compose.onNodeWithText("File & location").performClick()
        list.performScrollToNode(hasText(track.uri))
        compose.onNodeWithText(track.uri).assertIsDisplayed()
        cover.assertIsDisplayed()
        compose.onNodeWithContentDescription("Copy track information").assertIsDisplayed()
        compose.onNodeWithContentDescription("Edit tags").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(edited) }
        compose.onNodeWithContentDescription("Close track information").assertIsDisplayed()
    }

    @Test fun recoveryKeepsEditingDisabledAndRestoreDiscoverable() {
        val tags = AudioTagSnapshot("ID3v2.4", listOf(AudioTagField("TIT2", listOf("Original title"))), true, "fixture", 10)
        var restored = false
        compose.setContent {
            LunaTheme(AppSettings()) {
                TrackInformationSheet(Track("test", "file:///track.mp3", "Title"), TrackDetails(emptyList()), null,
                    artwork = { Box(it) }, onDismiss = {}, tags = tags, recovery = true,
                    onEdit = { fail("Recovery must block full tag editing") },
                    onEditArtwork = { fail("Recovery must block cover editing") },
                    onEditField = { fail("Recovery must block individual tag editing") }, onRestore = { restored = true })
            }
        }
        compose.onNodeWithContentDescription("Edit tags").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Edit album art").assertIsNotEnabled()
        compose.onNodeWithText("Restore original").assertIsDisplayed().performClick()
        assertTrue(restored)
        compose.onNodeWithText("Embedded tags").performClick()
        compose.onNodeWithTag("track-details-list").performScrollToNode(hasContentDescription("Edit TIT2"))
        compose.onNodeWithContentDescription("Edit TIT2").assertIsNotEnabled()
    }
}
