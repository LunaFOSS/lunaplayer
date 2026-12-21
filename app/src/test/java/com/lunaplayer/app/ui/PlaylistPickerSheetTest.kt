package com.lunaplayer.app.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.Playlist
import com.lunaplayer.app.data.Track
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PlaylistPickerSheetTest {
    @get:Rule val compose = createComposeRule()
    private val track = Track("song", "file:///song.wav", "星の音 — Evening light", artist = "Selected artist")
    private val repository = LibraryRepository(ApplicationProvider.getApplicationContext<Context>())

    @Test @Config(qualifiers = "w720dp-h320dp-mdpi")
    fun largeTextLandscapeKeepsCloseFixedAndEveryChoiceReachable() {
        val playlists = List(30) { Playlist("playlist-$it", "Playlist $it", emptyList()) }
        val added = mutableListOf<String>()
        var dismissed = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f), LocalArtworkLoading provides false) {
                LunaTheme(AppSettings()) {
                    PlaylistPickerSheet(track, repository, playlists, { dismissed++ }, { added += it }, {})
                }
            }
        }
        val content = compose.onNodeWithTag("Playlist choices")
        val header = compose.onNodeWithTag("Playlist picker header")
        val originalHeader = header.fetchSemanticsNode().boundsInRoot
        assertTrue("The choices must retain a usable scrolling viewport", content.fetchSemanticsNode().boundsInRoot.height > 100f)
        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Add to playlist").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
        assertEquals(1.6f, titleLayouts.single().layoutInput.density.fontScale, .001f)

        for (target in listOf(hasText(track.title), hasTestTag("Playlist search"), hasText("New playlist"))) {
            content.performScrollToNode(target)
            compose.onNode(target).assertIsDisplayed()
            compose.onNodeWithContentDescription("Close playlist picker").assertIsDisplayed()
            assertEquals(originalHeader, header.fetchSemanticsNode().boundsInRoot)
        }
        awaitChoice("playlist-29")
        compose.onNodeWithTag("Playlist choice playlist-29").assertIsDisplayed().performClick().assertIsNotEnabled()
        content.performScrollToNode(hasText("New playlist"))
        compose.onNodeWithText("New playlist").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close playlist picker").performClick()
        compose.runOnIdle { assertEquals(listOf("playlist-29"), added); assertEquals(1, dismissed) }
    }

    @Test fun searchKeepsMembershipExplicitAndEmptyResultsRetainCreation() {
        val playlists = listOf(
            Playlist("member", "Evening mix", listOf(track.id, "other-song")),
            Playlist("available", "Morning mix", emptyList()),
        ) + List(6) { Playlist("other-$it", "Collection $it", emptyList()) }
        val added = mutableListOf<String>()
        var created = 0
        compose.setContent {
            CompositionLocalProvider(LocalArtworkLoading provides false) {
                LunaTheme(AppSettings()) {
                    PlaylistPickerSheet(track, repository, playlists, {}, { added += it }, { created++ })
                }
            }
        }
        compose.onNodeWithTag("Playlist search").performTextReplacement("  MIX  ")
        awaitChoice("member")
        compose.onNodeWithTag("Playlist choice member").assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Already in playlist"))
            .assertTextContains("2 tracks · Already in playlist")
        compose.onNodeWithTag("Playlist choice available").assertIsEnabled()
        compose.onAllNodesWithText("Collection 0").assertCountEquals(0)

        compose.onNodeWithTag("Playlist choices").performScrollToNode(hasTestTag("Playlist search"))
        compose.onNodeWithTag("Playlist search").performTextReplacement("No matching collection")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("No playlists found").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("New playlist").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Clear search").performClick()
        awaitChoice("member")
        compose.onNodeWithTag("Playlist choices").performScrollToNode(hasTestTag("Playlist search"))
        compose.onNodeWithTag("Playlist search")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithTag("Playlist choice member").assertIsNotEnabled()
        compose.onNodeWithText("New playlist").performClick().assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, created); assertTrue(added.isEmpty()) }
    }

    @Test fun searchQuerySurvivesDensityRecreationAndRemainsEditableInBothLayouts() {
        var fontScale by mutableStateOf(1f)
        val playlists = List(8) { Playlist("playlist-$it", "Collection $it", emptyList()) }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale), LocalArtworkLoading provides false) {
                LunaTheme(AppSettings()) { PlaylistPickerSheet(track, repository, playlists, {}, {}, {}) }
            }
        }
        compose.onNodeWithTag("Playlist search").performClick().assertIsFocused().performTextInput("Collection 7")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        // Material3 keys its dialog window by Density, so changing font scale creates a
        // new window and legitimately loses focus. This tests draft preservation across
        // that recreation; the release device test covers focus during real IME resizing.
        compose.runOnIdle { fontScale = 2f }
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithTag("Playlist search")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Collection 7")))
            .performClick().assertIsFocused().performTextReplacement("Collection 6")
        compose.onNodeWithTag("Playlist search").assertIsDisplayed().assertIsFocused()
        compose.runOnIdle { fontScale = 1f }
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithTag("Playlist search")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Collection 6")))
            .performClick().assertIsFocused()
    }

    private fun awaitChoice(id: String) {
        compose.waitUntil(10_000) {
            runCatching {
                compose.onNodeWithTag("Playlist choices").performScrollToNode(hasTestTag("Playlist choice $id"))
                compose.onNodeWithTag("Playlist choice $id").fetchSemanticsNode()
            }.isSuccess
        }
    }
}
