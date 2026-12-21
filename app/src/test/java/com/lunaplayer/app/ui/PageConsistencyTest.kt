package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.playback.PlaybackState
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
class PageConsistencyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun soundAndSettingsKeepLibraryTitlePositionAndSizeWithDifferentActions() {
        var page by mutableStateOf("Library")
        compose.setContent { LunaTheme(AppSettings()) {
            Column(Modifier.fillMaxSize()) {
                when (page) {
                    "Library" -> PageHeader("Library") {
                        ActionIcon(Icons.Rounded.FavoriteBorder, "Favorites", {})
                        ActionIcon(Icons.Rounded.Search, "Search", {})
                        ActionIcon(Icons.Rounded.Tune, "List options", {})
                    }
                    "Sound" -> SoundPanel(PlaybackState(connected = true), SoundActions())
                    else -> SettingsScreen(AppSettings(), {}, {}, {})
                }
            }
        } }
        val expected = compose.onNodeWithText("Library", substring = false).fetchSemanticsNode().boundsInRoot
        assertEquals(20f, expected.left, .1f)
        for (destination in listOf("Sound", "Settings")) {
            compose.runOnIdle { page = destination }
            val title = compose.onNodeWithText(destination, substring = false).fetchSemanticsNode().boundsInRoot
            assertEquals("$destination leading margin", expected.left, title.left, .1f)
            assertEquals("$destination title top", expected.top, title.top, .1f)
            assertEquals("$destination title height", expected.height, title.height, .1f)
        }
    }

    @Test fun favoriteFilterExplainsTheReducedListAndOffersAnExplicitClearAction() {
        var active by mutableStateOf(true)
        compose.setContent { LunaTheme(AppSettings()) {
            if (active) FavoritesFilterNotice { active = false }
        } }
        compose.onNodeWithText("Favorites only").assertIsDisplayed()
        compose.onNodeWithText("Show all").assertIsDisplayed().performClick()
        compose.onNodeWithTag("Favorites filter").assertDoesNotExist()
        compose.runOnIdle { assertFalse(active) }
    }
}
