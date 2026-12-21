package com.lunaplayer.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.PlaybackRuleFeature
import com.lunaplayer.app.data.PlaybackRuleScope
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsDirectoryRuntimeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun searchLinksToExactAppearanceGroupAndPlaybackAndReturnsToResults() {
        val context = instrumentation.targetContext
        checkRequestedBuild()
        val model = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        compose.waitUntil(15_000) { model.library.value.settingsLoaded }
        val original = model.library.value.settings
        val ruleKey = "Runtime settings ${System.nanoTime()}"
        try {
            val settings = AppSettings()
            compose.runOnUiThread { model.settings(settings) }
            compose.onNode(hasContentDescription("Settings", substring = false) and hasClickAction()).performClick()
            compose.onNode(hasSetTextAction()).performTextInput("quick actions")
            compose.onNodeWithText("Quick actions", substring = false).performClick()
            compose.onNodeWithText("Quick action placement").assertIsDisplayed()
            compose.onNodeWithText("Mini player", substring = false).performScrollTo().performClick()
            compose.onNodeWithContentDescription("Back", substring = false).performClick()
            compose.onNode(hasSetTextAction()).assertTextContains("quick actions")
            compose.onNodeWithText("Quick actions", substring = false).performClick()
            compose.onNodeWithText("Quick action placement").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back", substring = false).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("restart")
            compose.onNodeWithText("Playback behavior", substring = false).performClick()
            compose.onNodeWithContentDescription("Sound tab Playback").assertIsSelected()
            compose.onNodeWithContentDescription("Previous restarts current track").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Sound tab Tone").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Back", substring = false).performClick()
            compose.onNode(hasSetTextAction()).assertTextContains("restart")
            compose.onNodeWithText("Playback behavior", substring = false).performClick()
            compose.onNodeWithContentDescription("Sound tab Playback").assertIsSelected()
            compose.onNodeWithContentDescription("Back", substring = false).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("appearance profiles")
            repeat(2) {
                compose.onNodeWithText("Appearance profiles", substring = false).performClick()
                compose.onNodeWithText("Save current", substring = false).assertIsDisplayed()
                compose.onNode(hasContentDescription("Back", substring = false) and hasAnyAncestor(isDialog())).performClick()
                compose.onNodeWithContentDescription("Back", substring = false).performClick()
            }
            compose.onNodeWithContentDescription("Clear settings search").performClick()
            compose.onNodeWithText("Library & scanning", substring = false).performScrollTo().performClick()
            compose.onNodeWithText("Scan folders and exclusions").assertIsDisplayed()
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("Scan folders and exclusions").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back to settings").performClick()
            compose.onNodeWithText("Appearance").assertIsDisplayed()
            compose.runOnUiThread {
                model.setPlaybackRule(PlaybackRuleScope.Folder, ruleKey, ruleKey, PlaybackRuleFeature.Podcast, true)
            }
            compose.onNodeWithText("Playback rules", substring = false).performScrollTo().performClick()
            compose.onNodeWithText("Podcast mode", substring = false).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(ruleKey, substring = false).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("On · includes subfolders").assertIsDisplayed()
            compose.onNodeWithContentDescription("Remove rule for $ruleKey").performClick()
            compose.waitUntil(10_000) { model.playbackRules.value.rules.values.none { it.key == ruleKey } }
            compose.onNodeWithText("Done", substring = false).performClick()
            assertEquals(settings, model.library.value.settings)
            android.util.Log.i("LunaRuntimeAcceptance", "settings directory: search routed to quick actions and playback navigation; Back retained query; library category survived recreation; seeded podcast rule manager displayed and removed its rule; navigation did not mutate preferences")
        } finally {
            compose.runOnUiThread { model.setPlaybackRule(PlaybackRuleScope.Folder, ruleKey, ruleKey, PlaybackRuleFeature.Podcast, null) }
            compose.runOnUiThread { model.settings(original) }
            compose.waitUntil(10_000) { LibraryStore(context).settings == original }
        }
    }
}
