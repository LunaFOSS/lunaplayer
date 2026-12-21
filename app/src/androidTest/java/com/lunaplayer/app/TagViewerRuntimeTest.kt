package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.PlaybackService
import kotlinx.coroutines.runBlocking
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.mp3.MP3File
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.id3.framebody.FrameBodyPRIV
import org.jaudiotagger.tag.id3.framebody.FrameBodyTXXX
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File

/** Real release UI, native playback source lease, and staged MP3 write from one field's editor. */
@RunWith(AndroidJUnit4::class)
class TagViewerRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private lateinit var file: File
    private lateinit var track: Track
    private lateinit var baseline: AudioTagSnapshot
    private lateinit var audioHash: String

    private val fixture = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            check(context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE).edit().putInt("repeat", Player.REPEAT_MODE_ONE).commit())
            file = File.createTempFile("inline-tag-runtime-", ".mp3", context.filesDir)
            instrumentation.context.assets.open("waveforms/dynamics-44100-cbr.mp3").use { input -> file.outputStream().use { input.copyTo(it) } }
            TagOptionSingleton.getInstance().isAndroid = true
            val audio = AudioFileIO.read(file) as MP3File
            audio.tag.setField(FieldKey.TITLE, "Inline tag fixture")
            val raw = audio.getID3v2Tag()
            raw.addField(raw.createFrame("TXXX").apply { body = FrameBodyTXXX(3, "Unrelated vendor", "Keep exactly") })
            raw.addField(raw.createFrame("PRIV").apply { body = FrameBodyPRIV("any.owner", byteArrayOf(0, 42, -1, 8)) })
            audio.commit()
            track = AudioTags.updatedTrack(file, Track("import:inline-tag-runtime", file.toURI().toString(), "Inline tag fixture",
                fileName = file.name, mimeType = "audio/mpeg", durationMs = 8_000, size = file.length()))
            baseline = runBlocking { TagRepository(context).read(track) }
            audioHash = AudioTags.audioFingerprint(file)
            LibraryStore(context).saveImportedTracks(listOf(track))
        }

        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }

    @get:Rule val rules: TestRule = RuleChain.outerRule(fixture).around(compose)

    @Test fun directTagEditPreservesTheFileAndReopensPlaybackPaused() {
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Inline tag fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Inline tag fixture").performClick()
        val model = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        awaitPlaying(model, "initial playback")
        compose.onNodeWithContentDescription("Player options").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action details"))
        compose.onNodeWithTag("Track action details").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Track details").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasContentDescription("Edit tags") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("track-details-list").performScrollToNode(hasText("Embedded tags"))
        compose.onNodeWithText("Embedded tags").performClick()
        // Expanded fields remain lazy. At phone height TIT2 is below the viewport, so
        // scroll to materialize it instead of waiting for an off-screen node to exist.
        compose.onNodeWithTag("track-details-list").performScrollToNode(hasContentDescription("Edit TIT2"))
        compose.onNodeWithContentDescription("Edit TIT2").performClick()
        compose.onNodeWithTag("tag-editor-list").assertDoesNotExist()
        compose.onNodeWithTag("single-tag-value-0").performTextReplacement("Saved in the viewer")
        assertEquals("Draft must not change the file", baseline.sourceHash, AudioTags.hash(file))
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(20_000) {
            val state = model.player.state.value
            state.currentTrack?.title == "Saved in the viewer" && !state.isPlaying
        }
        val state = model.player.state.value
        assertNull(state.error)
        assertEquals("Encoded audio must be unchanged", audioHash, AudioTags.audioFingerprint(file))
        val after = runBlocking { TagRepository(context).read(track) }
        assertEquals(listOf("Saved in the viewer"), after.fields.single { it.key == "TIT2" }.values)
        assertEquals(baseline.fields.filterNot { it.key == "TIT2" }, after.fields.filterNot { it.key == "TIT2" })
        assertFalse(runBlocking { TagRepository(context).hasRecovery(track) })
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasContentDescription("Close track information") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Close track information").assertIsEnabled().performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("track-information-surface").fetchSemanticsNodes().isEmpty() }
        // Dialog window/input-channel exit runs outside Compose's idling clock. Let that native
        // transition finish before the single physical tap.
        SystemClock.sleep(400)
        compose.waitForIdle()
        val play = compose.onNodeWithContentDescription("Play").assertIsDisplayed().assertIsEnabled()
        if (compose.onAllNodesWithText("Tags saved").fetchSemanticsNodes().isNotEmpty()) {
            val playerNotice = compose.onNodeWithTag("player-snackbar").assertIsDisplayed().fetchSemanticsNode()
            val control = play.fetchSemanticsNode().boundsInWindow
            assertFalse("Player notices must not cover Play", playerNotice.boundsInWindow.overlaps(control))
        }
        play.performClick()
        awaitPlaying(model, "explicit resume after the saved field")
        compose.runOnUiThread { model.player.clearQueue() }
    }

    @Test fun coverEditorUsesTheNativeSourceLeaseAndRefreshesAnUnchangedTrackImmediately() {
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Inline tag fixture").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Inline tag fixture").performClick()
        val model = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        awaitPlaying(model, "before cover edit")
        compose.onNodeWithContentDescription("Player options").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action details"))
        compose.onNodeWithTag("Track action details").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Edit album art") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Edit album art").performClick()
        compose.onNodeWithText("Choose image").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Close").performClick()
        val image = File.createTempFile("playing-cover-", ".png", context.cacheDir)
        try {
            val bitmap = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.CYAN) }
            image.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
            val repository = TagRepository(context)
            val cover = runBlocking { repository.readCover(android.net.Uri.fromFile(image)) }
            val token = runBlocking { model.player.prepareForTagEdit(track) }
            var updated: Track? = null
            try {
                assertFalse("Source guard must close the audio descriptor before writing the cover", File("/proc/self/fd").listFiles().orEmpty()
                    .any { runCatching { it.canonicalPath == file.absolutePath }.getOrDefault(false) })
                // The lease's short-lived controller acknowledges native source release before
                // the activity controller necessarily receives its paused-state event.
                compose.waitUntil(15_000) {
                    !model.player.state.value.isPlaying && model.player.state.value.audioPath.audibleDecks == 0
                }
                updated = runBlocking { repository.saveArtwork(track, baseline, cover) }
                compose.runOnUiThread { model.refreshEditedTrack(requireNotNull(updated)) }
            } finally { runBlocking { model.player.completeTagEdit(token, updated) } }
            compose.waitUntil(15_000) {
                model.player.state.value.currentTrack?.artworkRevision == updated?.artworkRevision && !model.player.state.value.isPlaying
            }
            assertFalse(model.player.state.value.isPlaying)
            assertNull(model.player.state.value.error)
            assertEquals(audioHash, AudioTags.audioFingerprint(file))
            assertArrayEquals(cover.bytes, AudioFileIO.read(file).tag.firstArtwork.binaryData)
            val cached = runBlocking { model.repository.thumbnail(requireNotNull(updated), 64) }
            assertNotNull("New revision invalidates a formerly missing cover", cached)
            compose.onNodeWithContentDescription("Close track information").performClick()
            compose.runOnUiThread { model.player.togglePlayPause() }
            awaitPlaying(model, "resume after cover edit")
            compose.runOnUiThread { model.player.clearQueue() }
        } finally { image.delete() }
    }

    private fun awaitPlaying(model: LunaViewModel, stage: String) {
        try { compose.waitUntil(15_000) { model.player.state.value.isPlaying } }
        catch (failure: ComposeTimeoutException) {
            val state = model.player.state.value
            throw AssertionError("Timed out during $stage: connected=${state.connected}, playing=${state.isPlaying}, loading=${state.isLoading}, " +
                "position=${state.positionMs}, queue=${state.queue.size}, title=${state.currentTrack?.title}, error=${state.error}", failure)
        }
    }
}
