package com.lunaplayer.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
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
@Config(sdk = [35], qualifiers = "w400dp-h780dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class BackupConflictsDialogTest {
    @get:Rule val compose = createComposeRule()

    private fun conflict(section: String, name: String, value: String): BackupConflict {
        val ids = listOf("media:7", "media:8")
        return BackupConflict(BackupConflictKey(section, name, ids), name, "Music/$name.mp3", null,
            ids.map { BackupCandidate(it, "Old/$name.mp3", value) })
    }

    @Test fun importPickerLetsYouBypassConflictsAndWaitsForExplicitConfirmationAfterReview() {
        val target = conflict("history", "Morning", "4 plays")
        val rows = listOf(
            TransferRow("history", "Library and listening", "Listening history",
                BackupSummary("history", "Listening history", "0 tracks"),
                BackupSummary("history", "Listening history", "2 tracks"), changed = true),
            TransferRow("app.theme", "Interface", "Theme", "dark", "light"),
        )
        val review = BackupReview(rows, "1.1", conflicts = listOf(target))
        var resolutions by mutableStateOf<BackupResolutions>(emptyMap())
        var applied: Set<String>? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            LunaTheme(AppSettings()) {
                TransferChoices(rows, review.version, true, false, review, resolutions, { resolutions = it }) {
                    applied = it
                }
            }
        }
        compose.onNodeWithText("Resolve matches (1)").assertIsDisplayed()
        compose.onNodeWithText("Deselect affected sections").performClick()
        compose.onNodeWithText("Library and listening").performClick()
        compose.onNodeWithText("Listening history").assertIsOff()
        compose.onNodeWithText("Apply selected (1)").performClick()
        assertEquals(setOf("app.theme"), applied)
        assertTrue(resolutions.isEmpty())

        applied = null
        compose.onNodeWithText("Listening history").performClick()
        compose.onNodeWithText("Resolve matches (1)").performClick()
        compose.onNodeWithText("Merge history").performClick()
        compose.onNodeWithText("Done").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Review choices").performClick()
        compose.onNodeWithText("Merge history").assertIsSelected()
        compose.onNodeWithText("Skip this item").performClick()
        compose.onNodeWithText("Done").performClick()
        assertNull(applied)
        compose.onNodeWithText("Apply selected (2)").performClick()
        assertEquals(setOf("history", "app.theme"), applied)
        assertEquals(mapOf(target.key to BackupResolution.Skip), resolutions)
    }

    @Test fun identicalFileNamesAndValuesRemainDistinguishableAndDecisionsCanBeChanged() {
        val target = conflict("history", "Morning", "4 plays")
        var resolutions by mutableStateOf<BackupResolutions>(emptyMap())
        var closed = false
        compose.setContent {
            LunaTheme(AppSettings()) {
                BackupConflictsDialog(listOf(target), resolutions, { resolutions = it }, { closed = true })
            }
        }
        val list = compose.onNodeWithTag("Backup matches")
        list.performScrollToNode(hasText("media:8"))
        compose.onNodeWithText("media:8")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick().assertIsSelected()
        compose.onNodeWithText("media:7").assertIsNotSelected()
        assertEquals(BackupResolution.Use("media:8"), resolutions[target.key])
        list.performScrollToNode(hasText("Merge history"))
        compose.onNodeWithText("Merge history").performClick().assertIsSelected()
        assertEquals(BackupResolution.MergeHistory, resolutions[target.key])
        compose.onNodeWithText("Skip this item").performClick().assertIsSelected()
        assertEquals(BackupResolution.Skip, resolutions[target.key])
        assertFalse(closed)
        compose.onNodeWithContentDescription("Back to import review").performClick()
        assertTrue(closed)
    }

    @Test @Config(qualifiers = "w780dp-h300dp-land-mdpi")
    fun bulkChoicesOnlyAffectUnresolvedVisibleMatchesAndStayEditableInLandscape() {
        val chosen = conflict("history", "Morning", "7 plays")
        val pending = conflict("history", "Noon", "3 plays")
        val rule = conflict("rules", "Evening", "Podcast mode")
        val hidden = conflict("positions", "Midnight", "2:03")
        val existing = mapOf(chosen.key to BackupResolution.Use("media:8"), hidden.key to BackupResolution.Skip)
        var resolutions by mutableStateOf<BackupResolutions>(existing)
        var closed = false
        compose.setContent {
            LunaTheme(AppSettings(appearance = AppearancePreferences(textScale = 1.25f))) {
                BackupConflictsDialog(listOf(chosen, pending, rule), resolutions, { resolutions = it }, { closed = true })
            }
        }
        compose.onNodeWithText("Merge remaining histories").performScrollTo().performClick()
        assertEquals(existing + (pending.key to BackupResolution.MergeHistory), resolutions)
        compose.onNodeWithText("Skip remaining").performScrollTo().performClick().assertIsNotEnabled()
        assertEquals(BackupResolution.Skip, resolutions[rule.key])
        val list = compose.onNodeWithTag("Backup matches")
        list.performScrollToNode(hasText("Evening"))
        compose.onNodeWithText("Evening").performClick()
        list.performScrollToNode(hasText("media:7"))
        compose.onNodeWithText("media:7").performClick().assertIsSelected()
        assertEquals(BackupResolution.Use("media:7"), resolutions[rule.key])
        assertEquals(BackupResolution.Use("media:8"), resolutions[chosen.key])
        assertEquals(BackupResolution.Skip, resolutions[hidden.key])
        compose.onNodeWithText("Done").assertIsDisplayed().performClick()
        assertTrue(closed)
    }
}
