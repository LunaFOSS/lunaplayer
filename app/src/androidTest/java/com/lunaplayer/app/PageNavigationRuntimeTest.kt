package com.lunaplayer.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.Playlist
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Ninety-six catalog records point at two generated PCM files. */
@RunWith(AndroidJUnit4::class)
class PageNavigationRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var tracks: List<Track>

    private val library = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            val audio = AudioFixtures.tracks(context)
            tracks = List(96) { index ->
                audio[index % audio.size].copy(id = "page-navigation:$index", title = "Song ${index.toString().padStart(3, '0')}")
            }
            LibraryStore(context).apply {
                settings = AppSettings(artworkBackground = false, waveformSeekbar = false)
                saveImportedTracks(tracks)
                playlists = listOf(Playlist("navigation-mix", PLAYLIST_NAME, tracks.map(Track::id)))
            }
        }

        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }

    @get:Rule val rules: TestRule = RuleChain.outerRule(library).around(compose)

    @Test fun leavingLibraryOrPlaylistResetsSearchWhileBackAndRecreationKeepTheirLocalBehavior() {
        awaitLibrary()
        enterSearch("Nonexistent library song")
        await(hasText("No matches", substring = false))
        dock("Playlists")
        await(hasText(PLAYLIST_NAME, substring = false))
        search().assertDoesNotExist()
        enterSearch("Nonexistent playlist name")
        await(hasText("No matches", substring = false))
        dock("Library")
        await(rowOptions(0))
        search().assertDoesNotExist()

        openFreshSearch()
        search().performTextInput("Song 044")
        submitSearch()
        await(rowOptions(44))
        back()
        await(rowOptions(0))
        search().assertDoesNotExist()

        openPlaylist()
        enterSearch("Nonexistent playlist song")
        await(hasText("No matches", substring = false))
        compose.activityRule.scenario.recreate()
        await(hasTestTag("Library search"))
        search().assertTextContains("Nonexistent playlist song")
        await(hasText("No matches", substring = false))
        compose.onNodeWithContentDescription("Rename playlist").assertIsDisplayed()

        awaitImeVisibility(true)
        dock("Settings")
        await(hasText("Library & scanning", substring = false))
        search().assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        awaitImeVisibility(false)
        back()
        assertPlaylistDetail()
        await(rowOptions(0))
        search().assertDoesNotExist()
        openFreshSearch()
        submitSearch()
        back()
        assertPlaylistDetail()
        search().assertDoesNotExist()
        back()
        await(hasText("New playlist", substring = false))
        Log.i("LunaRuntimeAcceptance", "Page search: Library, Playlists and playlist detail queries reset when visiting another page. Activity recreation retained an active playlist query, and Back closed search before leaving the playlist.")
    }

    @Test fun backAndSwipeReturnToTheOriginalPlaylistViewportAfterPlayingAndBrowsingArtist() {
        awaitLibrary()
        openPlaylist()
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(42)
        list.performSemanticsAction(SemanticsActions.ScrollBy) { assertTrue(it(0f, 39f)) }
        val anchor = compose.onNode(rowOptions(43))
        anchor.assertIsDisplayed()
        val offset = visibleOffset(list, anchor)

        playAndPause(46)
        compose.activityRule.scenario.recreate()
        await(hasTestTag("player-artwork"))
        compose.onNodeWithContentDescription("Open artist: ${tracks[46].artist}", substring = false).performClick()
        await(hasContentDescription("Back to player", substring = false))
        compose.onNodeWithText("Artists", substring = false).assertIsSelected()
        back()
        await(hasTestTag("player-artwork"))
        back()
        assertPlaylistDetail()
        await(rowOptions(43))
        assertViewport(list, anchor, offset)

        playAndPause(47)
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeDown() }
        assertPlaylistDetail()
        await(rowOptions(43))
        assertViewport(list, anchor, offset)
        assertEquals(tracks[47].id, model.player.state.value.currentTrack?.id)
        assertNull(model.player.state.value.error)
        Log.i("LunaRuntimeAcceptance", "Page navigation: two playlist selections decoded on Android. System Back survived Player recreation and an artist visit, then returned to the original playlist at its exact partial scroll offset. Artwork swipe down returned to the same playlist and offset.")
    }

    private fun awaitLibrary() {
        compose.waitUntil(20_000) {
            model.library.value.let { it.ready && it.settingsLoaded && it.tracks.size == tracks.size }
        }
        await(rowOptions(0))
    }

    private fun openPlaylist() {
        dock("Playlists")
        val title = hasText(PLAYLIST_NAME, substring = false)
        await(title and hasClickAction())
        compose.onNode(title and hasClickAction()).performClick()
        assertPlaylistDetail()
    }

    private fun assertPlaylistDetail() {
        await(hasContentDescription("Rename playlist", substring = false))
        compose.onNodeWithText(PLAYLIST_NAME, substring = false).assertIsDisplayed()
    }

    private fun openFreshSearch() {
        compose.onNodeWithContentDescription("Search library", substring = false).performClick()
        // The close action changes to "Clear search" as soon as there is any query.
        compose.onNodeWithContentDescription("Close search", substring = false).assertIsDisplayed()
    }

    private fun enterSearch(text: String) {
        openFreshSearch()
        search().performTextInput(text)
        submitSearch()
    }

    private fun submitSearch() {
        awaitImeVisibility(true)
        search().performImeAction()
        awaitImeVisibility(false)
    }

    private fun awaitImeVisibility(visible: Boolean) {
        compose.waitUntil(5_000) {
            compose.runOnIdle {
                ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == visible
            }
        }
    }

    private fun search() = compose.onNodeWithTag("Library search")
    private fun rowOptions(index: Int) = hasContentDescription("Options for ${tracks[index].title}", substring = false)
    private fun dock(label: String) {
        compose.onNode(hasText(label, substring = false) and hasClickAction()).performClick()
    }

    private fun back() {
        assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    private fun playAndPause(index: Int) {
        compose.onNodeWithText(tracks[index].title, substring = false).performClick()
        compose.waitUntil(15_000) {
            model.player.state.value.let { it.currentTrack?.id == tracks[index].id && it.isPlaying && it.positionMs > 200 }
        }
        compose.runOnUiThread { model.player.togglePlayPause() }
        compose.waitUntil(5_000) { !model.player.state.value.isPlaying && !model.player.state.value.playWhenReady }
        await(hasTestTag("player-artwork"))
    }

    private fun visibleOffset(list: SemanticsNodeInteraction, anchor: SemanticsNodeInteraction): Float =
        anchor.fetchSemanticsNode().boundsInRoot.top - list.fetchSemanticsNode().boundsInRoot.top

    private fun assertViewport(list: SemanticsNodeInteraction, anchor: SemanticsNodeInteraction, offset: Float) {
        anchor.assertIsDisplayed()
        assertEquals("Row offset within the playlist viewport after returning from Player", offset, visibleOffset(list, anchor), 2f)
    }

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private companion object {
        const val PLAYLIST_NAME = "Navigation mix"
    }
}
