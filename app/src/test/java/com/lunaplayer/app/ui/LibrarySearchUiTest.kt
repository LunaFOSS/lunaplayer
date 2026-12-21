package com.lunaplayer.app.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.lunaplayer.app.data.AppSettings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class LibrarySearchUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun emptySearchExplainsPlaylistScopeAndOffersIndependentRecoveryActions() {
        var clearedSearch = 0
        var clearedFavorites = 0
        compose.setContent { LunaTheme(AppSettings()) {
            LibraryNoResults("Absent title", true, "Playlists", "Evening playlist", "evening",
                { clearedSearch++ }, { clearedFavorites++ })
        } }
        compose.onNodeWithText("No matching favorites").assertIsDisplayed()
        compose.onNodeWithText("Nothing matches “Absent title” in Evening playlist.").assertIsDisplayed()
        compose.onNodeWithText("Clear search").performClick()
        compose.onNodeWithText("Show all tracks").performClick()
        compose.runOnIdle { assertEquals(1, clearedSearch); assertEquals(1, clearedFavorites) }
    }

    @Test fun emptyPlaylistExplainsHowToAddMusicWithoutSuggestingTheFilesAreMissing() {
        compose.setContent { LunaTheme(AppSettings()) {
            LibraryNoResults("", false, "Playlists", "Evening playlist", "evening", {}, {})
        } }
        compose.onNodeWithText("This playlist is empty").assertIsDisplayed()
        compose.onNodeWithText("Add tracks from their options menu.").assertIsDisplayed()
        compose.onNodeWithText("Clear search").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w520dp-h280dp-mdpi")
    fun longNoResultExplanationKeepsRecoveryReachableWithLargeTextInLandscape() {
        var cleared = false
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
            LunaTheme(AppSettings()) {
                LibraryNoResults("A very long search with several words and multilingual metadata 夜明けの音楽", true,
                    "Playlists", "An evening playlist with a long name", "evening", { cleared = true }, {})
            }
        } }
        compose.onNodeWithText("Clear search").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(cleared) }
    }

}
