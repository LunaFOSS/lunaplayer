package com.lunaplayer.app.widget

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.ui.LunaTheme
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
class WidgetEditorUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun editedDraftSurvivesRecreationAndOnlySaveChangesItsWidget() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val first = 9072
        val second = 9073
        val initial = WidgetAppearance.defaultFor(true).copy(title = WidgetTextStyle(sizeSp = 18, bold = true, color = 0x80CC6600.toInt()))
        val other = WidgetPreset.COMPACT.appearance(false)
        WidgetPreferences.save(context, first, initial)
        WidgetPreferences.save(context, second, other)
        var saved: WidgetAppearance? = null
        val restoration = StateRestorationTester(compose)
        try {
            restoration.setContent {
                LunaTheme(AppSettings()) {
                    WidgetEditor(first, true, initial, false, null, {}, {
                        saved = it; WidgetPreferences.save(context, first, it)
                    }, preview = {
                        Box(Modifier.fillMaxWidth().height(90.dp).semantics { contentDescription = "Widget preview" })
                    })
                }
            }
            // Dialog text entry runs on Android in WidgetRuntimeTest: native Robolectric
            // cannot idle text-field cursors (the same limitation as SoundPanelTest).
            compose.onNodeWithContentDescription("Background opacity", substring = false)
                .performSemanticsAction(SemanticsActions.SetProgress) { it(37f) }
            compose.onNodeWithText("Text", substring = false).performClick()
            compose.onNodeWithContentDescription("Title font").performClick()
            compose.onNodeWithText("Serif").performClick()
            compose.onNodeWithContentDescription("Title italic").performClick()
            compose.onNodeWithText("Layout", substring = false).performClick()
            compose.onNodeWithText("Above text", substring = false).performClick()
            compose.onNodeWithTag("Widget settings").performScrollToNode(hasContentDescription("Button spacing"))
            compose.onNodeWithContentDescription("Button spacing").performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
            compose.onNodeWithText("Buttons", substring = false).performClick()
            compose.onNodeWithText("Rounded", substring = false).performClick()
            compose.onNodeWithTag("Widget settings").performScrollToNode(hasText("Next track"))
            compose.onNodeWithText("Next track").performClick()
            compose.onNodeWithTag("Widget settings").performScrollToNode(hasContentDescription("Move Play / pause earlier"))
            compose.onNodeWithContentDescription("Move Play / pause earlier").performClick()
            compose.onNodeWithContentDescription("Widget preview").assertIsDisplayed()
            compose.onNodeWithText("Artwork", substring = false).performClick()
            compose.onNodeWithText("No artwork").performClick()

            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithText("No artwork").assertIsDisplayed()
            assertEquals("Draft edits must not update preferences before Save", initial, WidgetPreferences.read(context, first, true))
            compose.onNodeWithText("Save", substring = false).performClick()
            compose.runOnIdle {
                val result = requireNotNull(saved)
                assertEquals(37, result.opacity)
                assertEquals(WidgetFont.SERIF, result.title.font)
                assertTrue(result.title.italic)
                assertEquals(0x80CC6600.toInt(), result.title.color)
                assertEquals(WidgetButtonStyle.ROUNDED, result.buttonStyle)
                assertFalse(result.showNext)
                assertEquals(WidgetControlsPlacement.ABOVE, result.controlsPlacement)
                assertEquals(12, result.buttonSpacing)
                assertEquals(listOf(WidgetControl.SHUFFLE, WidgetControl.PLAY, WidgetControl.PREVIOUS, WidgetControl.NEXT, WidgetControl.REPEAT), result.controlsOrder)
                assertEquals(WidgetArtwork.NONE, result.artwork)
                assertEquals(result, WidgetPreferences.read(context, first, true))
                assertEquals("Other widget instances keep their own settings", other, WidgetPreferences.read(context, second, false))
            }
        } finally {
            WidgetPreferences.delete(context, intArrayOf(first, second))
        }
    }

    @Test fun cancelPreservesSavedAppearanceAndRevertRestoresOriginalDraft() {
        val initial = WidgetPreset.GLASS.appearance(true).copy(iconColor = 0xFFFF8844.toInt())
        var backCount = 0
        var saved: WidgetAppearance? = null
        compose.setContent {
            LunaTheme(AppSettings()) {
                WidgetEditor(9074, true, initial, false, null, { backCount++ }, { saved = it }, preview = {})
            }
        }
        compose.onNodeWithText("Presets").performClick()
        compose.onNodeWithContentDescription("Minimal preset").performClick()
        compose.onNodeWithContentDescription("Back", substring = false).performClick()
        compose.onNodeWithText("Keep editing").performClick()
        compose.runOnIdle { assertEquals(0, backCount); assertNull(saved) }
        compose.onNodeWithContentDescription("Widget options").performClick()
        compose.onNodeWithText("Revert changes").performClick()
        compose.onNodeWithText("Save", substring = false).performClick()
        compose.runOnIdle { assertEquals(initial, saved) }
        compose.onNodeWithText("Presets").performClick()
        compose.onNodeWithContentDescription("Bold preset").performClick()
        compose.onNodeWithContentDescription("Back", substring = false).performClick()
        compose.onNodeWithText("Discard", substring = false).performClick()
        compose.runOnIdle { assertEquals(1, backCount); assertEquals(initial, saved) }
    }
}
