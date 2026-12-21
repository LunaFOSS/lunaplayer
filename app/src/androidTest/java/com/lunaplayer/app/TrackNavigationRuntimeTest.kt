package com.lunaplayer.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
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

/** Real browsing surfaces and two distinct generated PCM files, including native queue moves. */
@RunWith(AndroidJUnit4::class)
class TrackNavigationRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var originalSettings: AppSettings
    private lateinit var fixtures: List<Track>
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            checkRequestedBuild()
            originalSettings = LibraryStore(context).settings
            resetTestLibrary()
            fixtures = AudioFixtures.tracks(context).mapIndexed { index, track ->
                if (index == 0) track else track.copy(artist = "Another artist", album = "Another album",
                    folder = "Other files", genre = "Another genre")
            }
            LibraryStore(context).apply {
                saveImportedTracks(fixtures)
                val defaults = AppSettings()
                settings = defaults.copy(appearance = defaults.appearance.copy(
                    navigation = defaults.appearance.navigation.copy(libraryCategories = listOf("Tracks"))))
            }
        }

        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
            LibraryStore(context).settings = originalSettings
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun trackMenusBrowseHiddenCategoriesReturnToTheirOriginAndKeepQueueIdentityAfterMoves() {
        compose.waitUntil(15_000) { model.library.value.let { it.ready && it.settingsLoaded && it.tracks.size == 2 } && model.player.state.value.connected }
        assertOrigin(Origin.LIBRARY)
        exerciseDestinations(Origin.LIBRARY)

        // Decode one of the two real PCM fixtures before inspecting player and queue menus.
        compose.onNodeWithText("First track", substring = false).performClick()
        compose.waitUntil(15_000) {
            model.player.state.value.let { it.currentTrack?.id == fixtures.first().id && it.isPlaying && it.positionMs > 200 }
        }
        compose.onNodeWithContentDescription("Pause", substring = false).performClick()
        compose.waitUntil(5_000) { !model.player.state.value.isPlaying }
        exerciseDestinations(Origin.PLAYER)
        compose.onNodeWithContentDescription("Open queue", substring = false).performClick()
        exerciseDestinations(Origin.QUEUE)

        val first = fixtures.first()
        val second = fixtures.last()
        assertEquals(listOf(first.id, second.id), model.player.state.value.queue.map { it.id })
        openMenu(Origin.QUEUE, first)
        action("move-up").assertIsNotEnabled()
        action("move-down").assertIsEnabled().performClick()
        awaitQueueOrder(second, first)
        compose.onNodeWithTag("Track actions sheet").assertDoesNotExist()
        val upper = compose.onNodeWithContentDescription("Queue options for ${second.title}").fetchSemanticsNode().boundsInRoot
        val lower = compose.onNodeWithContentDescription("Queue options for ${first.title}").fetchSemanticsNode().boundsInRoot
        assertTrue("Rows follow the acknowledged native queue order", upper.top < lower.top)
        openMenu(Origin.QUEUE, first)
        assertIdentity(first)
        action("move-up").assertIsEnabled()
        action("move-down").assertIsNotEnabled()
        closeMenu()

        // The other row now has index zero; reopening it must not retain the moved row's identity.
        openMenu(Origin.QUEUE, second)
        assertIdentity(second)
        action("move-up").assertIsNotEnabled()
        action("move-down").assertIsEnabled().performClick()
        awaitQueueOrder(first, second)
        openMenu(Origin.QUEUE, second)
        assertIdentity(second)
        action("move-up").assertIsEnabled()
        action("move-down").assertIsNotEnabled()
        closeMenu()
        assertEquals("Moving queue rows preserves the paused current track", first.id, model.player.state.value.currentTrack?.id)
        assertFalse(model.player.state.value.isPlaying)
        assertNull(model.player.state.value.error)
        compose.runOnUiThread { model.player.clearQueue() }
        android.util.Log.i("LunaRuntimeAcceptance", "track menus: Library, Player and Queue identity/file entries; all four hidden Browse categories from all three origins; correct singleton groups and truthful Back labels; button/system Back restoration including queue; two acknowledged native queue moves retained correct identity and disabled endpoints")
    }

    private enum class Origin(val backLabel: String) {
        LIBRARY("Back to library"), PLAYER("Back to player"), QUEUE("Back to queue")
    }
    private data class Destination(val action: String, val category: String, val group: String)
    private val destinations = listOf(
        Destination("artist", "Artists", "Test artist"),
        Destination("album", "Albums", "Test album"),
        Destination("folder", "Folders", "Test files"),
        Destination("genre", "Genres", "Test genre"),
    )

    private fun exerciseDestinations(origin: Origin) {
        for ((index, destination) in destinations.withIndex()) {
            assertOrigin(origin)
            openMenu(origin, fixtures.first())
            assertIdentity(fixtures.first())
            if (index == 0) {
                action("details").assertIsDisplayed().assertIsEnabled()
                action("share").assertIsDisplayed().assertIsEnabled()
            }
            action(destination.action).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(origin.backLabel, substring = false).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(origin.backLabel, substring = false).assertIsDisplayed()
            compose.onNodeWithText(destination.category, substring = false).assertIsSelected()
            assertTrue("The requested group identity is visible", compose.onAllNodesWithText(destination.group, substring = false).fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithContentDescription("Options for First track", substring = false).assertIsDisplayed()
            compose.onNodeWithContentDescription("Options for Second track", substring = false).assertDoesNotExist()
            compose.onNodeWithTag("Track actions sheet").assertDoesNotExist()
            if (index % 2 == 0) compose.onNodeWithContentDescription(origin.backLabel, substring = false).performClick()
            else instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            assertOrigin(origin)
        }
    }

    private fun assertOrigin(origin: Origin) {
        val matcher = when (origin) {
            Origin.LIBRARY -> hasContentDescription("Search library", substring = false)
            Origin.PLAYER -> hasTestTag("player-artwork")
            Origin.QUEUE -> hasContentDescription("Close queue", substring = false)
        }
        compose.waitUntil(5_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(matcher).assertIsDisplayed()
        when (origin) {
            Origin.LIBRARY -> {
                compose.onNodeWithText("Tracks", substring = false).assertIsSelected()
                destinations.forEach { compose.onNodeWithText(it.category, substring = false).assertDoesNotExist() }
                fixtures.forEach { compose.onNodeWithContentDescription("Options for ${it.title}", substring = false).assertIsDisplayed() }
            }
            Origin.PLAYER -> compose.onNodeWithContentDescription("Player options", substring = false).assertIsDisplayed()
            Origin.QUEUE -> fixtures.forEach {
                compose.onNodeWithContentDescription("Queue options for ${it.title}", substring = false).assertIsDisplayed()
            }
        }
    }

    private fun openMenu(origin: Origin, track: Track) {
        val label = when (origin) {
            Origin.LIBRARY -> "Options for ${track.title}"
            Origin.PLAYER -> "Player options"
            Origin.QUEUE -> "Queue options for ${track.title}"
        }
        compose.onNodeWithContentDescription(label, substring = false).performClick()
        compose.onNodeWithTag("Track actions header").assertIsDisplayed()
    }

    private fun assertIdentity(track: Track) {
        val header = hasAnyAncestor(hasTestTag("Track actions header"))
        listOf(track.title, track.artist, track.album, "0:30 · WAV").forEach { text ->
            compose.onNode(hasText(text, substring = false) and header).assertIsDisplayed()
        }
    }

    private fun action(id: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action $id"))
        return compose.onNodeWithTag("Track action $id")
    }

    private fun closeMenu() {
        compose.onNodeWithContentDescription("Close track options", substring = false).performClick()
        compose.onNodeWithTag("Track actions sheet").assertDoesNotExist()
    }

    private fun awaitQueueOrder(vararg tracks: Track) {
        compose.waitUntil(5_000) { model.player.state.value.queue.map { it.id } == tracks.map { it.id } }
        compose.onNodeWithContentDescription("Close queue", substring = false).assertIsDisplayed()
    }
}
