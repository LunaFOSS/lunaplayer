package com.lunaplayer.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryPresentation
import com.lunaplayer.app.data.LibraryMetadataField
import com.lunaplayer.app.data.LibraryTitleSource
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
class ListOptionsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun previewFollowsTitleFieldOrderAndTitlesOnlyWithoutDiscardingChoices() {
        var presentation by mutableStateOf(LibraryPresentation())
        compose.setContent { LunaTheme(AppSettings()) {
            LibraryListOptionsSheet("Tracks in playlists", true, "compact", presentation, false,
                "Playlist order", {}, { presentation = it }, { presentation = LibraryPresentation() }, {}, {}, {})
        } }
        compose.onNodeWithTag("List title FILE_NAME").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Custom fields", substring = false).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Remove Album field").performScrollTo().performClick()
        compose.onNodeWithTag("Add metadata FOLDER").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Move Folder earlier").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(LibraryTitleSource.FILE_NAME, presentation.titleSource)
            assertEquals(listOf(LibraryMetadataField.ARTIST, LibraryMetadataField.FOLDER, LibraryMetadataField.YEAR), presentation.metadataFields)
        }
        compose.onNodeWithTag("List presentation preview").performScrollTo()
        compose.onNodeWithText("03 - Northern lights.flac", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Mira Sol · After hours · 2025", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Titles only", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Mira Sol · After hours · 2025", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Show duration", substring = false).assertDoesNotExist()
        compose.onNodeWithText("Custom fields", substring = false).performClick()
        compose.runOnIdle { assertEquals(listOf(LibraryMetadataField.ARTIST, LibraryMetadataField.FOLDER, LibraryMetadataField.YEAR), presentation.metadataFields) }
        compose.onNodeWithText("Reset this view", substring = false).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(LibraryPresentation(), presentation) }
    }

    @Test fun boundaryDragsKeepSheetStationaryAndOnlyDoneClosesIt() {
        var dismissals = 0
        compose.setContent { LunaTheme(AppSettings()) {
            LibraryListOptionsSheet("Tracks", true, "list", LibraryPresentation(), false,
                "Title, ascending", {}, {}, {}, {}, {}, { dismissals++ })
        } }
        compose.waitForIdle()
        val header = compose.onNodeWithTag("List options header")
        val content = compose.onNodeWithTag("List options content")
        val originalHeader = header.fetchSemanticsNode().boundsInRoot
        val rail = compose.onNodeWithContentDescription("Scrollbar")
        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(1f)) }
        compose.onNodeWithText("Open audio files").assertIsDisplayed()
        val bottomAction = compose.onNodeWithText("Open audio files").fetchSemanticsNode().boundsInRoot

        // Overshooting the lower boundary must leave both the sheet and its last row in place.
        content.performTouchInput {
            down(Offset(width * .4f, height * .75f))
            moveTo(Offset(width * .4f, height * .15f), 100)
        }
        compose.waitForIdle()
        assertEquals(originalHeader, header.fetchSemanticsNode().boundsInRoot)
        assertEquals(bottomAction, compose.onNodeWithText("Open audio files").fetchSemanticsNode().boundsInRoot)
        content.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(originalHeader, header.fetchSemanticsNode().boundsInRoot)

        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        val scrollRange = content.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        compose.waitUntil { scrollRange.value() == 0f }
        // The list keeps the fling at its top edge so the sheet stays open.
        repeat(3) {
            content.performTouchInput { swipeDown(durationMillis = 100) }
            compose.waitForIdle()
            assertEquals(originalHeader, header.fetchSemanticsNode().boundsInRoot)
            compose.runOnIdle { assertEquals(0, dismissals) }
        }
        compose.onNodeWithText("Done").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test @Config(qualifiers = "w780dp-h360dp-mdpi")
    fun largeTextLandscapeKeepsCloseAndEverySectionReachable() {
        var presentation by mutableStateOf(LibraryPresentation())
        var resets = 0
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
            LunaTheme(AppSettings()) {
                LibraryListOptionsSheet("Tracks in playlists", true, "list", presentation, false,
                    "Playlist order", {}, { presentation = it }, { resets++ }, {}, {}, {})
            }
        } }
        val content = compose.onNodeWithTag("List options content")
        compose.onNodeWithText("Done").assertIsDisplayed()
        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("List options", substring = false)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
        assertEquals("The dialog must preserve the outer text scale", 1.5f,
            titleLayouts.single().layoutInput.density.fontScale, .001f)
        val preview = compose.onNodeWithTag("List presentation preview").assertIsDisplayed()
        assertTrue(preview.fetchSemanticsNode().boundsInRoot.right <= content.fetchSemanticsNode().boundsInRoot.left)
        compose.onNodeWithText("Layout", substring = false).performScrollTo().assertIsDisplayed()
        preview.performScrollTo()
        for (section in listOf("Track details", "Order", "When a track is tapped", "Add music")) {
            content.performScrollToNode(hasText(section, substring = false))
            compose.onNodeWithText(section, substring = false).assertIsDisplayed()
            compose.onNodeWithText("Done").assertIsDisplayed()
            preview.assertIsDisplayed()
        }
        content.performScrollToNode(hasText("Add to queue", substring = false))
        compose.onNodeWithText("Add to queue", substring = false).performClick().assertIsSelected()
        content.performScrollToNode(hasText("Reset this view"))
        compose.onNodeWithText("Reset this view").performClick()
        compose.runOnIdle { assertEquals(1, resets) }
    }
}
