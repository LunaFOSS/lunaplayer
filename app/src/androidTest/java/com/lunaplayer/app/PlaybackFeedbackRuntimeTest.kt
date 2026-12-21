package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File
import java.net.URI

/** Real slow storage and a restored missing PCM file, through the release activity and service. */
@RunWith(AndroidJUnit4::class)
class PlaybackFeedbackRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var fixtures: List<Track>
    private lateinit var originalSettings: AppSettings
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            checkRequestedBuild()
            originalSettings = LibraryStore(context).settings
            resetTestLibrary()
            fixtures = AudioFixtures.tracks(context)
            LibraryStore(context).apply { saveImportedTracks(fixtures); settings = AppSettings() }
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
            LibraryStore(context).settings = originalSettings
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun missingTrackShowsActionableErrorAndOnlyRetriesAfterExplicitRequest() {
        awaitLibrary()
        val source = File(URI(fixtures.first().uri))
        val retained = File(context.cacheDir, "feedback-retained-fixture.wav")
        source.copyTo(retained, overwrite = true)
        check(source.delete())
        try {
            compose.onNodeWithText("First track", substring = false).performClick()
            compose.waitUntil(15_000) { model.player.state.value.error != null }
            compose.onNodeWithContentDescription("Retry playback").assertIsDisplayed()
            compose.onNodeWithContentDescription("Playback error details").assertIsDisplayed().performClick()
            compose.onNodeWithText("Playback error", substring = false).assertIsDisplayed()
            compose.onNode(hasText(model.player.state.value.error!!, substring = false) and
                hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithText("Close", substring = false).performClick()
            val failed = model.player.state.value
            assertFalse(failed.isLoading)
            assertFalse(failed.isPlaying)
            assertFalse(failed.playWhenReady)
            compose.onNodeWithContentDescription("Library", substring = false).performClick()
            compose.onNodeWithText("Playback error · Open player", substring = false).assertIsDisplayed()
            compose.onNodeWithContentDescription("Retry playback").assertIsDisplayed()
            compose.onNodeWithContentDescription("Open player", substring = false).performClick()
            retained.copyTo(source, overwrite = true)
            SystemClock.sleep(650)
            assertNotNull("Returning storage must not trigger a hidden retry", model.player.state.value.error)
            assertFalse(model.player.state.value.isPlaying)
            compose.onNodeWithContentDescription("Retry playback").performClick()
            compose.waitUntil(15_000) { model.player.state.value.let { it.isPlaying && it.positionMs > 350 && !it.isLoading } }
            val recovered = model.player.state.value
            assertNull(recovered.error)
            assertTrue(recovered.playWhenReady)
            assertEquals(failed.queue.map { it.id }, recovered.queue.map { it.id })
            assertEquals(failed.currentTrack?.id, recovered.currentTrack?.id)
            assertEquals(failed.engineRecoveries, recovered.engineRecoveries)
            compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
            compose.onNodeWithContentDescription("Playback error details").assertDoesNotExist()
            compose.onNodeWithContentDescription("Pause").performClick()
            compose.waitUntil(5_000) { !model.player.state.value.playWhenReady && !model.player.state.value.isPlaying }
            val pausedAt = model.player.state.value.positionMs
            SystemClock.sleep(500)
            assertTrue(kotlin.math.abs(model.player.state.value.positionMs - pausedAt) < 100)
            android.util.Log.i("LunaRuntimeAcceptance", "playback feedback: missing PCM source exposed in main/mini player; exact error inspectable; " +
                "restored file stayed stopped until explicit Retry; decoded same queue/track; no engine recovery; paused native clock stable")
        } finally {
            if (retained.exists()) { retained.copyTo(source, overwrite = true); retained.delete() }
            compose.runOnUiThread { model.player.clearQueue() }
        }
    }

    @Test fun bufferingOffersPauseAndCancellationSurvivesDecoderReadiness() {
        awaitLibrary()
        val slow = fixtures.first().copy(id = "feedback:slow", title = "Slow storage fixture",
            uri = "content://com.lunaplayer.app.test.playback/playback-feedback-slow.wav", artworkUri = null,
            durationMs = 24_000)
        compose.runOnUiThread { model.player.play(listOf(slow)) }
        compose.onNodeWithContentDescription("Player", substring = false).performClick()
        compose.waitUntil(5_000) { model.player.state.value.isLoading }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("Playback loading", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(model.player.state.value.playWhenReady)
        assertFalse(model.player.state.value.isPlaying)
        compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.waitUntil(5_000) { !model.player.state.value.playWhenReady }
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        compose.waitUntil(15_000) { !model.player.state.value.isLoading }
        assertFalse("Cancelling while buffering must prevent playback when decoding is ready", model.player.state.value.isPlaying)
        assertNull(model.player.state.value.error)
        compose.onNodeWithTag("Playback loading", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Play").performClick()
        compose.waitUntil(15_000) { model.player.state.value.let { it.isPlaying && it.positionMs > 350 } }
        assertNull(model.player.state.value.error)
        compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
        android.util.Log.i("LunaRuntimeAcceptance", "playback feedback: six-second content-provider delay showed loading with Pause; " +
            "pause during buffering prevented autoplay after readiness; explicit Play decoded 48kHz stereo PCM")
        compose.runOnUiThread { model.player.clearQueue() }
    }

    private fun awaitLibrary() = compose.waitUntil(15_000) {
        model.library.value.let { it.ready && it.settingsLoaded && it.tracks.size == 2 } && model.player.state.value.connected
    }
}
