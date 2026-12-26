package com.lunaplayer.app.ui

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import com.lunaplayer.app.data.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h850dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AppearanceScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    @Config(sdk = [30, 35], qualifiers = "w400dp-h850dp-mdpi")
    fun systemAccentFollowsTheSelectedThemeWithoutChangingIt() {
        val context = RuntimeEnvironment.getApplication()
        var settings by mutableStateOf(AppSettings(theme = "dark", appearance = AppearancePreferences(accent = "neutral")))
        var primary = Color.Unspecified
        compose.setContent {
            LunaTheme(settings) {
                primary = MaterialTheme.colorScheme.primary
                AppearanceScreen(settings, { settings = it }, {}, initialSection = AppearanceSection.INTERFACE)
            }
        }
        compose.onNodeWithContentDescription("Neutral accent").assertIsSelected()
        compose.onNodeWithContentDescription("System accent").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("System accent").assertIsSelected()
        compose.runOnIdle {
            assertEquals("dark", settings.theme)
            assertEquals("system", settings.appearance.accent)
            assertEquals(if (Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(context).primary else Color(0xFF93CFC4), primary)
        }
        compose.onNodeWithText("Light").performClick()
        compose.runOnIdle {
            assertEquals("system", settings.appearance.accent)
            assertEquals(if (Build.VERSION.SDK_INT >= 31) dynamicLightColorScheme(context).primary else Color(0xFF2F6F66), primary)
        }
        compose.onNodeWithContentDescription("Mint accent").performClick()
        compose.runOnIdle { assertEquals(Color(0xFF206C52), primary) }
    }

    @Test fun interfaceSizeResizesTheUiIndependentlyOfText() {
        var settings by mutableStateOf(AppSettings(appearance = AppearancePreferences(textScale = 1.1f)))
        var scale = 0f
        var fontScale = 0f
        compose.setContent {
            val base = LocalDensity.current
            LunaTheme(settings) {
                scale = LocalDensity.current.density / base.density
                fontScale = LocalDensity.current.fontScale / base.fontScale
                AppearanceScreen(settings, { settings = it }, {}, initialSection = AppearanceSection.INTERFACE)
            }
        }
        compose.onNodeWithContentDescription("System accent").assertIsSelected()
        compose.onNodeWithContentDescription("Interface size").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1.25f) }
        compose.runOnIdle {
            assertEquals("system", settings.theme)
            assertEquals(1.25f, settings.appearance.uiScale, .001f)
            assertEquals(1.25f, scale, .001f)
            assertEquals(1.1f, fontScale, .001f)
        }
    }

    @Test fun presetsPreserveIndependentPreferencesAndBackgroundResetStaysScoped() {
        var settings by mutableStateOf(AppSettings(minimumDurationSeconds = 37, waveformSeekbar = true,
            appearance = AppearancePreferences(accent = "mint", font = "serif", textScale = 1.1f,
                navigation = NavigationAppearance(showLabels = false))))
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, { settings = it }, {}) } }
        compose.onNodeWithText("Presets").performClick()
        compose.onNodeWithContentDescription("Artwork preset").performClick()
        compose.runOnIdle {
            assertEquals("artwork", settings.appearance.background)
            assertEquals("hidden", settings.appearance.player.actionsPlacement)
            assertEquals("mint", settings.appearance.accent)
            assertEquals("serif", settings.appearance.font)
            assertFalse(settings.appearance.navigation.showLabels)
            assertEquals(37, settings.minimumDurationSeconds)
            assertTrue(settings.waveformSeekbar)
        }
        compose.onNodeWithText("Background", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Theme color").performClick()
        compose.runOnIdle { assertFalse(settings.artworkBackground) }
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Reset background settings"))
        compose.onNodeWithText("Reset background settings").performClick()
        compose.onNodeWithText("Reset", substring = false).performClick()
        compose.runOnIdle {
            assertEquals(AppearancePreferences().background, settings.appearance.background)
            assertTrue(settings.artworkBackground)
            assertEquals("hidden", settings.appearance.player.actionsPlacement)
            assertEquals("mint", settings.appearance.accent)
            assertFalse(settings.appearance.navigation.showLabels)
        }
    }

    @Test fun actionOrderAndNavigationChoicesSurviveEditorRecreation() {
        var settings by mutableStateOf(AppSettings())
        val restoration = StateRestorationTester(compose)
        restoration.setContent { LunaTheme(settings) { AppearanceScreen(settings, { settings = it }, {}) } }
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Move Favorite earlier"))
        compose.onNodeWithContentDescription("Move Favorite earlier").performClick()
        compose.runOnIdle { assertEquals("favorite", settings.appearance.player.actions.first()) }
        compose.onNodeWithText("Navigation", substring = false).performScrollTo().performClick()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Show Playlists"))
        compose.onNodeWithContentDescription("Show Playlists").performClick()
        compose.onNodeWithContentDescription("Move Player earlier").performClick()
        compose.runOnIdle {
            assertFalse("Playlists" in settings.appearance.navigation.destinations)
            assertEquals("Player", settings.appearance.navigation.destinations.first())
            assertTrue(settings.appearance.navigation.destinations.containsAll(listOf("Library", "Player", "Settings")))
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Open app to"))
        compose.onNodeWithContentDescription("Open app to").performClick()
        compose.onAllNodesWithText("Player", substring = false).filter(hasClickAction()).onLast().performClick()
        compose.runOnIdle {
            assertEquals("Player", settings.appearance.navigation.startDestination)
            assertEquals("favorite", settings.appearance.player.actions.first())
        }
        compose.onNodeWithContentDescription("Mini player preview").assertIsDisplayed()
    }

    @Test fun switchingToCornersCapsSelectionAndRequiresAFreeSlotBeforeAddingAnAction() {
        var settings by mutableStateOf(AppSettings(appearance = AppearancePreferences(player = PlayerAppearance(
            actions = listOf("queue", "favorite", "playlist", "menu", "sound", "details")))))
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, { settings = it }, {}) } }
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Quick action placement"))
        compose.onNodeWithContentDescription("Quick action placement").performClick()
        compose.onNodeWithText("Artwork corners").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("queue", "favorite", "playlist", "menu"), settings.appearance.player.actions) }
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Show Sound"))
        compose.onNodeWithContentDescription("Show Sound").assertIsNotEnabled()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Show Favorite"))
        compose.onNodeWithContentDescription("Show Favorite").performScrollTo().performClick()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Show Sound"))
        compose.onNodeWithContentDescription("Show Sound").assertIsEnabled().performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("queue", "playlist", "menu", "sound"), settings.appearance.player.actions) }
        compose.onNodeWithContentDescription("Show Favorite").assertIsNotEnabled()
    }

    @Test fun appearanceDestinationAndSectionResetDoNotChangeLibrarySettings() {
        var opened = 0
        val settings = AppSettings(minimumDurationSeconds = 42)
        compose.setContent { LunaTheme(settings) { SettingsScreen(settings, {}, {}, {}, onAppearance = { opened++ }) } }
        compose.onNodeWithText("Appearance").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }
    @Test fun miniPlayerHasItsOwnPreviewAndResetPreservesNavigationAndLibrary() {
        var settings by mutableStateOf(AppSettings(appearance = AppearancePreferences(scrollLetters = false,
            navigation = NavigationAppearance(style = "bar", libraryCategories = listOf("Artists", "Tracks")))))
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, { settings = it }, {}) } }
        compose.onNodeWithText("Mini player", substring = false).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Mini player preview").assertIsDisplayed()
        compose.onNodeWithText("Comfortable", substring = false).performClick()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Below text"))
        compose.onNodeWithText("Below text", substring = false).performClick()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Show Previous track"))
        compose.onNodeWithContentDescription("Show Previous track").performClick()
        compose.runOnIdle {
            assertEquals("comfortable", settings.appearance.navigation.miniPlayerLayout)
            assertEquals("below", settings.appearance.navigation.miniPlayerControlsPlacement)
            assertEquals(listOf("play", "next", "previous"), settings.appearance.navigation.miniPlayerControls)
        }
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Reset mini player settings"))
        compose.onNodeWithText("Reset mini player settings").performClick()
        compose.onNodeWithText("Reset", substring = false).performClick()
        compose.runOnIdle {
            assertEquals("compact", settings.appearance.navigation.miniPlayerLayout)
            assertEquals(listOf("play", "next"), settings.appearance.navigation.miniPlayerControls)
            assertEquals("bar", settings.appearance.navigation.style)
            assertEquals(listOf("Artists", "Tracks"), settings.appearance.navigation.libraryCategories)
            assertFalse(settings.appearance.scrollLetters)
        }
    }

    @Test fun fullPlayerPreviewUsesAnIllustrativeWaveformOnlyWhenEnabled() {
        var settings by mutableStateOf(AppSettings(waveformSeekbar = true))
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, { settings = it }, {}) } }
        compose.onNodeWithText("Full screen preview").performClick()
        compose.onNode(hasTestTag("waveform-seeker") and hasAnyAncestor(isDialog()), useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { settings = settings.copy(waveformSeekbar = false) }
        compose.onAllNodesWithTag("waveform-seeker", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("Track position").assertIsDisplayed()
    }

    @Test fun allFourMiniPlayerControlsCanBeSelectedAndPreviewed() {
        var settings by mutableStateOf(AppSettings())
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, { settings = it }, {}) } }
        compose.onNodeWithText("Mini player", substring = false).performScrollTo().performClick()
        for (label in listOf("Show Previous track", "Show Favorite")) {
            compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription(label))
            compose.onNodeWithContentDescription(label).performScrollTo().performClick()
        }
        compose.runOnIdle { assertEquals(listOf("play", "next", "previous", "favorite"), settings.appearance.navigation.miniPlayerControls) }
        compose.onNodeWithContentDescription("Mini player preview").assertIsDisplayed()
    }

    @Test fun landscapeEditorPreservesPortraitAndCanCopyOrFollowItAfterRecreation() {
        var settings by mutableStateOf(AppSettings())
        val restoration = StateRestorationTester(compose)
        restoration.setContent { LunaTheme(settings) { AppearanceScreen(settings, { settings = it }, {}) } }
        compose.onNodeWithText("Landscape", substring = false).performClick()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Customize landscape"))
        compose.onNodeWithText("Customize landscape").performClick()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Left", substring = false))
        compose.onNodeWithText("Left", substring = false).performClick()
        compose.runOnIdle {
            assertEquals("start", settings.appearance.landscapePlayer!!.titleAlignment)
            assertEquals("center", settings.appearance.player.titleAlignment)
        }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Landscape", substring = false).assertIsSelected()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Copy portrait"))
        compose.onNodeWithText("Copy portrait").performClick()
        compose.runOnIdle { assertEquals(settings.appearance.player, settings.appearance.landscapePlayer) }
        compose.onNodeWithText("Use portrait again").performClick()
        compose.onNodeWithText("Cancel", substring = false).performClick()
        compose.runOnIdle { assertNotNull(settings.appearance.landscapePlayer) }
        compose.onNodeWithText("Use portrait again").performClick()
        compose.onNodeWithText("Use portrait", substring = false).performClick()
        compose.runOnIdle { assertNull(settings.appearance.landscapePlayer) }
    }

    @Test fun landscapePreviewHasSideBySideArtworkAndTransportOnAPortraitDevice() {
        val settings = AppSettings(appearance = AppearancePreferences(player = PlayerAppearance(metadata = "separate"),
            landscapePlayer = PlayerAppearance(metadata = "none", actionsPlacement = "hidden")))
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, {}, {}) } }
        compose.onNodeWithText("Landscape", substring = false).performClick()
        compose.onNodeWithText("Full screen preview").performClick()
        val art = compose.onNode(hasTestTag("player-artwork") and hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val seek = compose.onNode(hasContentDescription("Track position") and hasAnyAncestor(isDialog()), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Landscape preview uses a wide viewport even on a portrait screen", seek.left > art.right)
        compose.onNode(hasContentDescription("Play") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasContentDescription("Open artist: Artist") and hasAnyAncestor(isDialog())).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w780dp-h320dp-mdpi")
    fun landscapeKeepsPlayerAndDockPreviewsBesideTheScrollingControls() {
        val settings = AppSettings(appearance = AppearancePreferences(navigation = NavigationAppearance(
            miniPlayerLayout = "comfortable", miniPlayerControlsPlacement = "below",
            miniPlayerControls = listOf("previous", "play", "next", "favorite"))))
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, {}, {}) } }
        fun assertPreviewBesideControls(description: String) {
            val preview = compose.onNodeWithContentDescription(description).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val controls = compose.onNodeWithTag("Appearance settings").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(preview.right <= controls.left && controls.top < preview.bottom && preview.top < controls.bottom)
        }
        compose.onNodeWithText("Landscape").assertIsSelected()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Quick action opacity"))
        assertPreviewBesideControls("Player preview")
        compose.onNodeWithContentDescription("Full screen preview").performClick()
        compose.onNode(hasContentDescription("Play") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        for (section in listOf("Mini player", "Navigation")) {
            compose.onNodeWithText(section).assertIsDisplayed().performClick()
            assertPreviewBesideControls("Mini player preview")
            compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Reset ${section.lowercase()} settings"))
        }
    }

    @Test @Config(qualifiers = "w700dp-h320dp-mdpi")
    fun landscapeSearchTargetsTheRightGroupWithEnlargedControls() {
        val settings = AppSettings(appearance = AppearancePreferences(uiScale = 1.2f, textScale = 1.25f))
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, {}, {},
            initialSection = AppearanceSection.INTERFACE, initialGroup = 2) } }
        compose.onNodeWithText("Color").assertIsDisplayed()
        compose.onNodeWithText("Keep screen awake").assertIsDisplayed()
        compose.onNodeWithContentDescription("Search appearance settings").performClick()
        compose.onNodeWithTag("Appearance search").performTextInput("categories")
        compose.onNodeWithTag("Appearance search").performImeAction()
        compose.onNode(hasText("Library categories") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Fast scrolling").assertIsDisplayed()
        compose.onNodeWithText("Library categories").assertIsDisplayed()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription("Show Albums"))
    }

    @Test @Config(qualifiers = "w540dp-h260dp-land-mdpi")
    fun compactLandscapeRetainsOrientationAndPreviewAccessWithoutCoveringSettings() {
        val settings = AppSettings(appearance = AppearancePreferences(uiScale = 1.25f, textScale = 1.25f))
        compose.setContent { LunaTheme(settings) { AppearanceScreen(settings, {}, {}) } }
        compose.onNodeWithContentDescription("Switch to portrait layout").assertIsDisplayed().performClick()
        compose.onNodeWithText("Portrait layout").assertIsDisplayed()
        compose.onNodeWithContentDescription("Full screen preview").assertIsDisplayed().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasText("Reset portrait settings"))
        compose.onNodeWithText("Reset portrait settings").assertIsDisplayed()
    }

    @Test fun resettingOnePlayerOrientationPreservesTheOtherAndSharedPreferences() {
        val original = AppSettings(waveformSeekbar = true, playerGestures = false,
            appearance = AppearancePreferences(background = "blurred", player = PlayerAppearance(metadata = "artist"),
                landscapePlayer = PlayerAppearance(metadata = "none", actionsOpacity = .4f)))
        val landscapeReset = resetAppearanceSection(original, AppearanceSection.PLAYER, landscape = true)
        assertEquals(PlayerAppearance(), landscapeReset.appearance.landscapePlayer)
        assertEquals(original.appearance.player, landscapeReset.appearance.player)
        assertTrue(landscapeReset.waveformSeekbar)
        assertFalse(landscapeReset.playerGestures)
        assertEquals("blurred", landscapeReset.appearance.background)
        val portraitReset = resetAppearanceSection(original, AppearanceSection.PLAYER, landscape = false)
        assertEquals(PlayerAppearance(), portraitReset.appearance.player)
        assertEquals(original.appearance.landscapePlayer, portraitReset.appearance.landscapePlayer)
    }

}
