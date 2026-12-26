package com.lunaplayer.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.lunaplayer.app.data.*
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
class AppearanceProfilesScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reviewPreviewsOnlySelectedChangesAndRequiresExplicitApply() {
        val saved = AppSettings(appearance = AppearancePreferences(background = "blurred", accent = "mint",
            navigation = NavigationAppearance(miniPlayerLayout = "comfortable")))
        val profile = AppearanceProfileCodec.capture("Night setup", saved)
        val current = AppSettings(appearance = AppearancePreferences(textScale = 1.2f, accent = "neutral"))
        var applied: Set<AppearanceProfileSection>? = null
        var previewScale = 0f
        compose.setContent { LunaTheme(current) { ProfileReview(profile, current, false, false, {},
            { previewScale = LocalDensity.current.fontScale; Text("Background preview: ${it.appearance.background}; accent: ${it.appearance.accent}") },
            { Text("Mini preview: ${it.appearance.navigation.miniPlayerLayout}") }) { selected, _ -> applied = selected } } }
        for (section in AppearanceProfileSection.entries.filter { it != AppearanceProfileSection.BACKGROUND }) {
            compose.onNodeWithTag("Appearance profile sections").performScrollToNode(hasText(section.label))
            compose.onNodeWithText(section.label).performClick()
        }
        compose.runOnIdle { assertNull(applied) }
        compose.onNodeWithText("Preview player").performClick()
        compose.onNodeWithText("Background preview: blurred; accent: neutral").assertIsDisplayed()
        compose.runOnIdle { assertNull(applied); assertEquals(1.2f, previewScale, .001f) }
        compose.onAllNodesWithContentDescription("Back").onLast().performClick()
        compose.onNodeWithText("Apply selected sections").performClick()
        compose.runOnIdle { assertEquals(setOf(AppearanceProfileSection.BACKGROUND), applied) }
    }

    @Test fun importReviewShowsOnlyPresentSectionsAndCannotApplyEmptySelection() {
        val captured = AppearanceProfileCodec.capture("Mini only", AppSettings())
        val imported = AppearanceProfileCodec.decode(AppearanceProfileCodec.encode(captured, setOf(AppearanceProfileSection.MINI_PLAYER)))
        var result: Pair<Set<AppearanceProfileSection>, Boolean>? = null
        compose.setContent { LunaTheme(AppSettings()) { ProfileReview(imported, AppSettings(), true, false, {}, {}, {}) { scopes, copy -> result = scopes to copy } } }
        compose.onNodeWithText("Review imported appearance").assertIsDisplayed()
        compose.onNodeWithText("Player", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Mini player", substring = false).performClick()
        compose.onNodeWithText("Apply selected sections").assertIsNotEnabled()
        compose.onNodeWithText("Mini player", substring = false).performClick()
        compose.onNodeWithText("Save a copy").performClick()
        compose.onNodeWithText("Apply selected sections").performClick()
        compose.runOnIdle { assertEquals(setOf(AppearanceProfileSection.MINI_PLAYER) to true, result) }
    }

    @Test @Config(qualifiers = "w780dp-h320dp-mdpi")
    fun reviewKeepsSectionsAndApplyReachableInShortLandscapeWithLargeText() {
        val profile = AppearanceProfileCodec.capture("A long named visual setup for evening listening with comfortable readable text", AppSettings())
        val settings = AppSettings(appearance = AppearancePreferences(textScale = 1.25f))
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
            LunaTheme(settings) { ProfileReview(profile, settings, false, false, {}, {}, {}) { _, _ -> } }
        } }
        compose.onNodeWithTag("Appearance profile sections").performScrollToNode(hasText("Interface", substring = false))
        compose.onNodeWithText("Interface", substring = false).assertIsDisplayed().performClick()
        val apply = compose.onNodeWithText("Apply selected sections").assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
        val sections = compose.onNodeWithTag("Appearance profile sections").fetchSemanticsNode().boundsInRoot
        assertTrue(apply.right <= sections.left && apply.bottom > sections.top && apply.top < sections.bottom)
        compose.onNodeWithText("Preview mini player").assertIsDisplayed()
    }
}
