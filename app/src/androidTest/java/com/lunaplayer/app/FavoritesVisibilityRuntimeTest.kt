package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FavoritesVisibilityRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            LibraryStore(context).saveImportedTracks(AudioFixtures.tracks(context))
        }

        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun clearingFavoritesRestoresTheCurrentLibraryAlbumAndPlaylist() {
        compose.waitUntil(15_000) { model.library.value.let { it.ready && it.tracks.size == 2 } }
        awaitTrack("First track")
        val vm = model
        val first = vm.library.value.tracks.first { it.title == "First track" }
        val second = vm.library.value.tracks.first { it.title == "Second track" }
        compose.runOnUiThread { vm.favorite(first) }
        compose.waitUntil(5_000) { vm.library.value.favorites == setOf(first.id) }
        compose.onNodeWithContentDescription("Show favorites", substring = false).performClick()
        await(hasText("1 favorite track ·", substring = true))
        compose.onNodeWithText("Favorites only").assertIsDisplayed()
        compose.onNodeWithContentDescription("Options for Second track").assertDoesNotExist()
        clearFilter()
        awaitTrack("Second track")

        // An empty favorite filter must stay inside this album, not jump back to all albums.
        compose.onNodeWithText("Albums", substring = false).performClick()
        await(hasText("Test album", substring = false))
        compose.onNodeWithText("Test album", substring = false).performClick()
        awaitTrack("First track")
        compose.runOnUiThread { vm.favorite(first) }
        compose.waitUntil(5_000) { vm.library.value.favorites.isEmpty() }
        compose.onNodeWithContentDescription("Show favorites", substring = false).performClick()
        await(hasText("No favorite tracks", substring = false))
        compose.onNodeWithContentDescription("Back to Albums").assertIsDisplayed()
        compose.onNodeWithText("Favorites only").assertIsDisplayed()
        await(hasText("0 favorite tracks"))
        clearFilter()
        awaitTrack("First track")
        awaitTrack("Second track")
        compose.onNodeWithContentDescription("Back to Albums").performClick()
        compose.onNodeWithContentDescription("Show favorites", substring = false).performClick()
        await(hasText("No favorite tracks", substring = false))
        compose.onNodeWithText("Favorites only").assertIsDisplayed()
        clearFilter()
        await(hasText("Test album", substring = false))

        // The same notice covers playlist groups and the tracks within a selected playlist.
        compose.runOnUiThread { vm.createPlaylist("Filter validation", first) }
        compose.waitUntil(5_000) { vm.library.value.playlists.any { it.name == "Filter validation" } }
        val playlist = vm.library.value.playlists.single { it.name == "Filter validation" }
        compose.runOnUiThread { vm.addToPlaylist(playlist.id, second) }
        compose.waitUntil(5_000) { vm.library.value.playlists.single { it.id == playlist.id }.trackIds.size == 2 }
        compose.runOnUiThread { vm.favorite(first) }
        compose.waitUntil(5_000) { vm.library.value.favorites == setOf(first.id) }
        nav("Playlists")
        await(hasText("Filter validation", substring = false))
        compose.onNodeWithContentDescription("Show favorites", substring = false).performClick()
        compose.onNodeWithText("Favorites only").assertIsDisplayed()
        compose.onNodeWithText("Filter validation", substring = false).performClick()
        await(hasText("1 favorite track ·", substring = true))
        awaitTrack("First track")
        compose.onNodeWithContentDescription("Options for Second track").assertDoesNotExist()
        compose.runOnUiThread { vm.favorite(first) }
        compose.waitUntil(5_000) { vm.library.value.favorites.isEmpty() }
        await(hasText("No favorite tracks", substring = false))
        compose.onNodeWithText("Favorites only").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to Playlists").assertIsDisplayed()
        clearFilter()
        awaitTrack("First track")
        awaitTrack("Second track")
        assertEquals(listOf(first.id, second.id), LibraryStore(context).playlists.single().trackIds)
    }

    private fun clearFilter() {
        compose.onNodeWithText("Show all", substring = false).performClick()
        compose.onNodeWithTag("Favorites filter").assertDoesNotExist()
    }
    private fun awaitTrack(title: String) = await(hasContentDescription("Options for $title", substring = false))
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(matcher).assertIsDisplayed()
    }
    private fun nav(label: String) = compose.onNode(hasContentDescription(label, substring = false) and hasClickAction()).performClick()
}
