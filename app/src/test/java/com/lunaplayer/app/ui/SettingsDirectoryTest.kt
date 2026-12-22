package com.lunaplayer.app.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.content.pm.PackageInfoCompat
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.BackupReview
import com.lunaplayer.app.data.BackupSummary
import com.lunaplayer.app.data.TransferRow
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
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsDirectoryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun buildSearchShowsInstalledVersionAndLicense() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        compose.setContent { LunaTheme(AppSettings()) { SettingsScreen(AppSettings(), {}, {}, {}) } }
        val search = compose.onNode(hasSetTextAction())
        search.performTextReplacement("build number")
        compose.onNodeWithText("App version").performClick()
        compose.onNodeWithText("Luna Player ${info.versionName}").assertIsDisplayed()
        compose.onNodeWithText("Build ${PackageInfoCompat.getLongVersionCode(info)}", substring = true).assertIsDisplayed()
        compose.onNodeWithText("GPL-3.0-only").assertIsDisplayed()
        compose.onNodeWithText("Local logging").assertDoesNotExist()
    }

    @Test fun logsAndTransferAreIndependentOfAbout() {
        val routes = mutableListOf<String>()
        compose.setContent { LunaTheme(AppSettings()) { SettingsScreen(AppSettings(), {}, {}, {}, onNavigateSetting = routes::add) } }
        compose.onNodeWithText("Local logging").performScrollTo().performClick()
        compose.onNodeWithText("Export and import").performScrollTo().performClick()
        assertEquals(listOf("Diagnostics", "Transfer"), routes)
    }

    @Test fun thirdPartySearchReadsActualBundledNoticesAndAppLicense() {
        compose.setContent { LunaTheme(AppSettings()) { SettingsScreen(AppSettings(), {}, {}, {}) } }
        compose.onNode(hasSetTextAction()).performTextInput("third-party notices")
        compose.onNodeWithText("Open source licenses").performClick()
        compose.onNodeWithContentDescription("Find").performClick()
        compose.onNodeWithTag("findField").performTextInput("jaudiotagger")
        compose.waitUntil(5000) {
            compose.onAllNodes(hasAnyAncestor(hasTestTag("licenses-list")) and
                hasText("jaudiotagger", substring = true, ignoreCase = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("App license").performClick()
        compose.onNodeWithTag("findField").performTextReplacement("GPL-3.0-only")
        compose.waitUntil(5000) {
            compose.onAllNodes(hasAnyAncestor(hasTestTag("licenses-list")) and
                hasText("GPL-3.0-only", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun importPreviewAppliesOnlySelectedSettings() {
        val rows = listOf(
            TransferRow("theme", "Interface", "Theme", "dark", "light"),
            TransferRow("font", "Interface", "Font", "mono", "serif"),
            TransferRow("accent", "Interface", "Accent", "mint", "mint"),
        )
        var selected: Set<String>? = null
        compose.setContent { LunaTheme(AppSettings()) { TransferChoices(rows, "1.0", true, false) { selected = it } } }
        compose.onNodeWithText("Interface").performClick()
        compose.onNodeWithText("Dark → Light").assertIsDisplayed()
        compose.onNodeWithText("Accent").assertDoesNotExist()
        compose.onNodeWithText("Font").performClick()
        assertNull(selected)
        compose.onNodeWithText("Apply selected (1)").performClick()
        assertEquals(setOf("theme"), selected)
    }

    @Test fun favoritesAndRecordingAreSelectableIndependentlyWhenCountsMatch() {
        val favorites = BackupSummary("favorites", "Favorites", "1 track")
        val rows = listOf(
            TransferRow("favorites", "Library and listening", "Favorites", favorites, favorites, changed = true),
            TransferRow("logs.recording", "Local logging", "Record local log", false, true),
        )
        var selected: Set<String>? = null
        compose.setContent { LunaTheme(AppSettings()) {
            TransferChoices(rows, "1.0", true, false, BackupReview(rows, "1.0")) { selected = it }
        } }
        compose.onNodeWithText("Local logging will be enabled", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Local logging").performClick()
        compose.onNodeWithText("Record local log").performClick()
        compose.onNodeWithText("Local logging will be enabled", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Library and listening").performClick()
        compose.onNodeWithText("1 track · Contents differ").assertIsDisplayed()
        compose.onNodeWithText("Apply selected (1)").performClick()
        assertEquals(setOf("favorites"), selected)
    }

    @Test fun searchFindsAppearanceGroupsAudioBehaviorAndProfilesWithoutMutatingSettings() {
        val routes = mutableListOf<String>()
        compose.setContent { LunaTheme(AppSettings()) {
            SettingsScreen(AppSettings(), { error("Navigation must not change preferences") }, {}, {}, onNavigateSetting = routes::add)
        } }
        val search = compose.onNode(hasSetTextAction())
        search.performTextInput("blur brightness")
        compose.onNodeWithText("Player background", substring = false).performClick()
        assertEquals("Appearance/BACKGROUND/0", routes.last())
        search.performTextReplacement("restart")
        compose.onNodeWithText("Playback behavior", substring = false).performClick()
        assertEquals("Sound/Playback", routes.last())
        search.performTextReplacement("export setup")
        compose.onNodeWithText("Appearance profiles", substring = false).performClick()
        assertEquals("Appearance/Profiles", routes.last())
        search.performTextReplacement("github source")
        compose.onNodeWithText("App version").assertIsDisplayed()
        search.performTextReplacement("no-match-setting")
        compose.onNodeWithText("0 results").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear settings search").performClick()
        compose.onNodeWithText("Appearance").assertIsDisplayed()
    }

    @Test fun focusedCategoryAndSearchSurviveRestorationAndBackReturnsToResults() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { LunaTheme(AppSettings()) { SettingsScreen(AppSettings(), {}, {}, {}) } }
        compose.onNode(hasSetTextAction()).performTextInput("scan")
        compose.onNodeWithText("Library & scanning", substring = false).performClick()
        compose.onNodeWithText("Scan folders and exclusions").assertIsDisplayed()
        compose.onNodeWithText("Add compact widget").assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Scan folders and exclusions").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to settings").performClick()
        compose.onNode(hasSetTextAction()).assertTextContains("scan")
        compose.onNodeWithText("Library & scanning", substring = false).assertIsDisplayed()
    }

    @Test fun appearanceDeepLinkOpensTargetGroupAndStillAllowsSectionNavigation() {
        compose.setContent { LunaTheme(AppSettings()) {
            AppearanceScreen(AppSettings(), {}, {}, initialSection = AppearanceSection.PLAYER, initialGroup = 3)
        } }
        compose.onNodeWithText("Quick actions", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Mini player", substring = false).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Mini player preview").assertExists()
    }
}
