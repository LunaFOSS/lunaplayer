package com.lunaplayer.app.ui

import android.content.ComponentName
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.lunaplayer.app.LibraryState
import com.lunaplayer.app.LunaViewModel
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.PlaybackService
import com.lunaplayer.app.playback.PlaybackState
import com.lunaplayer.app.widget.WidgetAppearance
import com.lunaplayer.app.widget.WidgetEditor
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h360dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class LandscapeLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val store = ViewModelStore()
    private val tracks = ('A'..'Z').map {
        Track("test:$it", "content://test/$it", "$it song", artist = "Artist", album = "Record $it",
            fileName = "$it.flac", durationMs = 180_000)
    }

    @After fun clear() = store.clear()

    private fun library(appearance: AppearancePreferences, action: (String) -> Unit = {}) {
        val app = RuntimeEnvironment.getApplication()
        // Keep this synthetic library independent of Media3 and the device media catalog.
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val vm = ViewModelProvider.create(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[LunaViewModel::class]
        val settings = AppSettings(appearance = appearance)
        val nav = appearance.navigation
        val catalog = LibraryIndex.build(tracks, settings)
        val state = LibraryState(catalog = catalog, tracks = catalog.tracks, totalCount = tracks.size,
            ready = true, settingsLoaded = true, settings = settings)
        compose.setContent {
            LunaTheme(settings) {
                Scaffold(bottomBar = {
                    AppDock("Library", nav, {}, miniPlayer = {
                        MiniPlayerLayout(tracks.last(), false, 0, 180_000, nav, { Box(it) }, onAction = action)
                    })
                }) { padding ->
                    LibraryScreen(vm, state, PlaybackState(), {}, {}, {}, {}, {}, Modifier.fillMaxSize().padding(padding))
                }
            }
        }
    }

    @Test fun tabsFillWindowAndAlphabetJumpsKeepTheCatalogOrderAcrossColumns() {
        val categories = listOf("Tracks", "Albums", "Artists")
        library(AppearancePreferences(navigation = NavigationAppearance(libraryCategories = categories)))
        val tabs = categories.map { compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        assertEquals(compose.onRoot().fetchSemanticsNode().boundsInRoot.width, tabs.sumOf { it.width.toDouble() }.toFloat(), 2f)
        val first = compose.onNodeWithText("A song").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText("B song").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(first.right <= second.left && first.top == second.top)
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("Alphabet scrollbar").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Alphabet scrollbar").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        compose.onNodeWithText("Y song").assertIsDisplayed()
        compose.onNodeWithText("Albums").performClick()
        compose.onNodeWithText("Record A").assertIsDisplayed().performClick()
        compose.onNodeWithText("A song").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to Albums").performClick()
        compose.onNodeWithText("Albums").assertIsSelected()
    }

    @Test @Config(qualifiers = "w600dp-h300dp-land-mdpi")
    fun maximumScaleKeepsTracksCategoriesAndExtraPlaybackActionsReachable() {
        var action = ""
        library(AppearancePreferences(uiScale = 1.4f, textScale = 1.25f,
            navigation = NavigationAppearance(miniPlayerControls = miniPlayerControlIds))) { action = it }
        compose.onNodeWithText("A song").assertIsDisplayed()
        val play = compose.onNodeWithContentDescription("Play").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val settings = compose.onNodeWithContentDescription("Settings").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(play.center.y in settings.top..settings.bottom)
        compose.onNodeWithContentDescription("More playback controls").performClick()
        compose.onNodeWithText("Favorite").performClick()
        compose.runOnIdle { assertEquals("favorite", action) }
        compose.onNodeWithContentDescription("Library categories").performClick()
        compose.onNodeWithText("Albums").performClick()
        compose.onNodeWithText("Record A").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w390dp-h240dp-land-mdpi")
    fun narrowDockUsesAllItsWidthWhenIdleAndKeepsEveryDestinationDuringPlayback() {
        var playing by mutableStateOf(false)
        var destination = "Library"
        val nav = NavigationAppearance()
        compose.setContent {
            LunaTheme(AppSettings()) {
                AppDock(destination, nav, { destination = it }, miniPlayer = {
                    if (playing) MiniPlayerLayout(tracks.first(), true, 0, 180_000, nav, { Box(it) })
                })
            }
        }
        nav.destinations.forEach { compose.onNodeWithContentDescription(it).assertIsDisplayed() }
        compose.runOnIdle { playing = true }
        compose.onNodeWithText("A song").assertIsDisplayed()
        compose.onNodeWithContentDescription("Navigation destinations").performClick()
        compose.onNodeWithText("Sound").performClick()
        compose.runOnIdle { assertEquals("Sound", destination) }
    }

    @Test fun settingsSearchAndCategoriesShareTheAvailableWidth() {
        compose.setContent { LunaTheme(AppSettings()) { SettingsScreen(AppSettings(), {}, {}, {}) } }
        val appearance = compose.onNodeWithText("Appearance").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val sound = compose.onNodeWithText("Sound & playback").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(appearance.right < sound.left && appearance.bottom > sound.top)
        compose.onNodeWithText("Search settings").performTextInput("minimum track")
        compose.onNodeWithText("Library & scanning").assertIsDisplayed()
        compose.onNodeWithText("Appearance").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear settings search").performClick()
        compose.onNodeWithText("Appearance").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w600dp-h300dp-land-mdpi")
    fun widgetEditorKeepsPreviewBesideScrollableControlsAndShowsDraftEdits() {
        val settings = AppSettings(appearance = AppearancePreferences(uiScale = 1.4f, textScale = 1.25f))
        compose.setContent {
            LunaTheme(settings) {
                WidgetEditor(1, true, WidgetAppearance.defaultFor(true), false, null, {}, {},
                    preview = { Text(if (it.light) "LIGHT" else "DARK") })
            }
        }
        compose.onNodeWithText("Light").performScrollTo().assertIsDisplayed().performClick()
        val preview = compose.onNodeWithText("LIGHT").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val controls = compose.onNodeWithTag("Widget settings").fetchSemanticsNode().boundsInRoot
        assertTrue(preview.right <= controls.left)
        compose.onNodeWithText("Save").assertIsDisplayed()
    }
}
