package com.lunaplayer.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.Playlist
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** A long queue of synthetic catalog records backed by two distinct real PCM fixtures. */
@RunWith(AndroidJUnit4::class)
class QueueNavigationRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var originalSettings: AppSettings
    private lateinit var tracks: List<Track>
    private val fixture = object : ExternalResource() {
        override fun before() {
            checkRequestedBuild()
            originalSettings = LibraryStore(context).settings
            resetTestLibrary()
            val audio = AudioFixtures.tracks(context)
            tracks = List(240) { index -> audio[index % audio.size].copy(
                id = "queue-viewport-$index", title = "Queue track ${index.toString().padStart(3, '0')}") }
            LibraryStore(context).apply {
                saveImportedTracks(tracks); settings = AppSettings()
                playlists = listOf(Playlist("queue-target", "Queue destination", emptyList()))
            }
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
            LibraryStore(context).settings = originalSettings
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(fixture).around(compose)

    @Test fun queueKeepsExactViewportAcrossDestinationsAndRecreationButFreshOpenFindsCurrentTrack() {
        val launchIntent = Intent(compose.activity.intent)
        compose.waitUntil(15_000) { model.library.value.ready && model.library.value.tracks.size == tracks.size && model.player.state.value.connected }
        compose.runOnUiThread { model.player.play(tracks, 3) }
        compose.waitUntil(15_000) { model.player.state.value.let { it.currentTrack?.id == tracks[3].id && it.isPlaying && it.positionMs > 250 } }
        compose.runOnUiThread { model.player.togglePlayPause() }
        compose.waitUntil(5_000) { !model.player.state.value.isPlaying }
        compose.onNodeWithContentDescription("Player", substring = false).performClick()
        compose.onNodeWithContentDescription("Open queue", substring = false).performClick()
        awaitQueue()
        row(3).assertIsDisplayed()
        try {
            val expectedTop = scrollAwayFromCurrent()
            openTrackAction("artist")
            await(hasContentDescription("Back to queue", substring = false))
            // Recreating while browsing also has to retain the hidden queue's saved viewport.
            compose.activityRule.scenario.recreate()
            await(hasContentDescription("Back to queue", substring = false))
            compose.onNodeWithContentDescription("Back to queue", substring = false).performClick()
            assertViewport(expectedTop)

            // An already visible queue survives activity recreation instead of silently closing.
            compose.activityRule.scenario.recreate()
            assertViewport(expectedTop)

            openTrackAction("details")
            await(hasContentDescription("Close track information", substring = false))
            compose.onNodeWithContentDescription("Close track information", substring = false).performClick()
            assertViewport(expectedTop)

            openTrackAction("playlist")
            await(hasText("Add to playlist", substring = false))
            pressBack()
            assertViewport(expectedTop)

            // The New playlist subdialog is part of the same excursion, not a new origin.
            openTrackAction("playlist")
            await(hasText("New playlist", substring = false))
            compose.onNodeWithText("New playlist", substring = false).performClick()
            await(hasText("Cancel", substring = false))
            compose.onNodeWithText("Cancel", substring = false).performClick()
            assertViewport(expectedTop)

            openTrackAction("playlist")
            await(hasTestTag("Playlist choice queue-target"))
            compose.onNodeWithTag("Playlist choice queue-target").performClick()
            assertViewport(expectedTop)
            await(hasText("Added to Queue destination", substring = false))
            compose.onNodeWithText("Added to Queue destination", substring = false).assertIsDisplayed()
            compose.waitUntil(5_000) { model.library.value.playlists.single().trackIds == listOf(tracks[122].id) }

            compose.onNodeWithContentDescription("Show current track", substring = false).performClick()
            row(3).assertIsDisplayed()
            row(122).assertDoesNotExist()
            scrollAwayFromCurrent()
            compose.onNodeWithContentDescription("Close queue", substring = false).performClick()
            compose.onNodeWithContentDescription("Open queue", substring = false).performClick()
            awaitQueue()
            row(3).assertIsDisplayed()
            row(122).assertDoesNotExist()

            // A notification's explicit Player destination cancels an outstanding return.
            scrollAwayFromCurrent()
            openTrackAction("details")
            await(hasContentDescription("Close track information", substring = false))
            compose.runOnUiThread {
                compose.activity.startActivity(Intent(compose.activity, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_OPEN_PLAYER)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }
            await(hasTestTag("player-layout"))
            compose.onNodeWithContentDescription("Close queue", substring = false).assertDoesNotExist()
            compose.onNodeWithContentDescription("Close track information", substring = false).assertDoesNotExist()
            assertEquals(tracks[3].id, model.player.state.value.currentTrack?.id)
            assertFalse(model.player.state.value.isPlaying)
            assertNull(model.player.state.value.error)
            android.util.Log.i("LunaRuntimeAcceptance", "queue continuity: 240 synthetic records backed by two real PCM files; partial viewport retained through artist browse, visible/hidden activity recreation, track information, playlist cancel/new-playlist cancel/add with visible in-queue feedback; explicit current/fresh open reveal native current track; notification cancels obsolete return; paused native track preserved")
        } finally { compose.runOnUiThread {
            model.player.clearQueue()
            // ActivityScenario matches lifecycle callbacks against its launch intent. The
            // notification deliberately replaces that intent; restore it only for teardown.
            compose.activity.intent = launchIntent
        } }
    }

    private fun scrollAwayFromCurrent(): Float {
        compose.onNodeWithTag("play-queue-list").performScrollToIndex(120)
        compose.onNodeWithTag("play-queue-list").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 37f) }
        compose.waitForIdle()
        row(122).assertIsDisplayed()
        return row(122).fetchSemanticsNode().boundsInRoot.top
    }
    private fun assertViewport(expectedTop: Float) {
        awaitQueue()
        compose.waitForIdle()
        row(122).assertIsDisplayed()
        val actualTop = row(122).fetchSemanticsNode().boundsInRoot.top
        assertEquals("Returning to the queue preserves the row and its partial scroll offset", expectedTop, actualTop, 2f)
    }
    private fun openTrackAction(action: String) {
        row(122).performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action $action"))
        compose.onNodeWithTag("Track action $action").performClick()
    }
    private fun row(index: Int) = compose.onNodeWithContentDescription("Queue options for ${tracks[index].title}", substring = false)
    private fun awaitQueue() = await(hasTestTag("play-queue-list"))
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }
    private fun pressBack() {
        instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitForIdle()
    }
}
