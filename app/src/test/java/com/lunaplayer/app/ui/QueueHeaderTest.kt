package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.AppearancePreferences
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h360dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class QueueHeaderTest {
    @get:Rule val compose = createComposeRule()
    private val search = QueueSearchState()
    private val actions = mutableListOf<String>()

    private fun render(width: Int, settings: AppSettings = AppSettings()) {
        compose.setContent { LunaTheme(settings) {
            Box(Modifier.width(width.dp)) {
                val summary = if (search.query.isEmpty()) "120 tracks · 7:12:04" else "1 match in 120 tracks"
                QueueHeader(isLandscapeWindow(), summary, false, true, search,
                    onCloseSearch = search::reset, onSearchFinished = {},
                    onShowCurrent = { actions += "current" }, onShuffle = { actions += "shuffle" },
                    onClear = { actions += "clear" }, onDismiss = { actions += "close" })
            }
        } }
    }

    @Test fun wideQueueKeepsActionsAndSearchOnTheHeaderRow() {
        render(760)
        val close = compose.onNodeWithContentDescription("Close queue")
        val row = close.fetchSemanticsNode().boundsInRoot
        for (label in listOf("Queue", "Shuffle off", "Clear queue")) {
            val control = compose.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(control.center.y in row.top..row.bottom)
        }
        compose.onNodeWithContentDescription("Search queue").performClick()
        val field = compose.onNodeWithTag("Queue search")
        val width = field.assertIsFocused().fetchSemanticsNode().boundsInRoot.width
        field.performTextInput("Bird")
        compose.onNodeWithText("Clear queue").assertDoesNotExist()
        val input = field.fetchSemanticsNode().boundsInRoot
        assertEquals(width, input.width, 1f)
        val count = compose.onNodeWithTag("Queue result count").assertTextContains("1 match in 120 tracks")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(count.center.y in input.top..input.bottom)
        assertTrue(input.right <= count.left)
        close.assertIsDisplayed()
        compose.onNodeWithContentDescription("Show current track").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear queue search").performClick()
        field.assertIsFocused().assertTextContains("")
        compose.onNodeWithContentDescription("Close queue search").performClick()
        field.assertDoesNotExist()
        compose.onNodeWithText("Clear queue").assertIsDisplayed()
    }

    @Test fun largerTextKeepsEveryQueueActionReachableOnNarrowLandscapeScreens() {
        render(480, AppSettings(appearance = AppearancePreferences(textScale = 1.3f)))
        for (label in listOf("Shuffle off", "Clear queue", "Show current track", "Close queue")) {
            compose.onNodeWithContentDescription(label).assertIsDisplayed().performClick()
        }
        assertEquals(listOf("shuffle", "clear", "current", "close"), actions)
        compose.onNodeWithContentDescription("Search queue").performClick()
        compose.onNodeWithTag("Queue search").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithContentDescription("Close queue search").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close queue").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    fun portraitRetainsLabelledActionsAndFullWidthSearch() {
        render(400)
        val button = compose.onNodeWithText("Clear queue").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText("Queue").fetchSemanticsNode().boundsInRoot
        assertTrue(button.top >= title.bottom)
        compose.onNodeWithContentDescription("Search queue").performClick()
        val field = compose.onNodeWithTag("Queue search").assertIsFocused().fetchSemanticsNode().boundsInRoot
        assertTrue(field.top >= title.bottom)
        compose.onNodeWithContentDescription("Search queue").performClick()
        compose.onNodeWithTag("Queue search").assertDoesNotExist()
    }
}
