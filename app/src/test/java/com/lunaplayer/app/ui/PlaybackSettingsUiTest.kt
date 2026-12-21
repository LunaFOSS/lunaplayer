package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackSettingsUiTest {
    @get:Rule val compose = createComposeRule()
    @Test fun focusedSettingsManageRulesAndResetIndividualOrAllPositions() {
        val rule = PlaybackRule(PlaybackRuleScope.Folder, "Podcasts", "Podcasts", podcast = true, excludeShuffle = true)
        var rules by mutableStateOf(PlaybackRulesState(rules = mapOf("Folder:Podcasts" to rule), positions = mapOf(
            "one" to ResumePosition("one", "Episode one", "Podcasts", 12_000, 60_000),
            "two" to ResumePosition("two", "Episode two", "Podcasts", 23_000, 60_000))))
        val removed = mutableListOf<PlaybackRuleFeature>()
        val resets = mutableListOf<String?>()
        val folderResets = mutableListOf<String>()
        compose.setContent {
            LunaTheme(AppSettings()) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                SettingsScreen(AppSettings(), {}, {}, {}, rules = rules,
                    onRule = { _, _, _, feature, value -> assertNull(value); removed += feature },
                    onClearRules = { removed += it },
                    onResetPosition = { uri -> resets += uri; rules = rules.copy(positions = if (uri == null) emptyMap() else rules.positions - uri) },
                    onResetFolderPositions = folderResets::add)
            } }
        }
        compose.onNodeWithText("Podcast mode").assertDoesNotExist()
        compose.onNodeWithText("Waveform seek bar").assertDoesNotExist()
        compose.onNodeWithText("Playback rules", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Podcast mode").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Podcasts").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("On · includes subfolders").assertExists()
        compose.onNodeWithText("Reset positions").performClick()
        assertEquals(listOf("Podcasts"), folderResets)
        compose.onNodeWithContentDescription("Remove rule for Podcasts").performClick()
        assertEquals(listOf(PlaybackRuleFeature.Podcast), removed)
        compose.onNodeWithText("Remove all rules").performClick()
        compose.onNodeWithText("Remove all").performClick()
        assertEquals(listOf(PlaybackRuleFeature.Podcast, PlaybackRuleFeature.Podcast), removed)
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Remembered positions (2)").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Episode one").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Reset position for Episode one").performClick()
        assertEquals(listOf("one"), resets)
        compose.onNodeWithText("Reset all").performClick()
        compose.onAllNodesWithText("Reset all").filter(hasClickAction()).onLast().performClick()
        assertEquals(listOf("one", null), resets)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("No remembered positions", substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("No remembered positions", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithContentDescription("Back to settings").performClick()
        compose.onNodeWithText("Shuffle exclusions").assertDoesNotExist()
    }
}
