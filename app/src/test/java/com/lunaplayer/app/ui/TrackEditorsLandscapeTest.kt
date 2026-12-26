package com.lunaplayer.app.ui

import android.graphics.Bitmap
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
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w600dp-h260dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class TrackEditorsLandscapeTest {
    @get:Rule val compose = createComposeRule()
    private val settings = AppSettings(appearance = AppearancePreferences(uiScale = 1.2f, textScale = 1.25f))

    @Test fun artworkPreviewLeavesRoomForChoosingAnImageAndGrantingAccess() {
        val image = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().apply { image.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        image.recycle()
        val cover = CoverImage(bytes, "image/png", 128, 128)
        val tags = AudioTagSnapshot("ID3v2.4", emptyList(), true, "fixture", 10)
        var granted = false
        compose.setContent {
            LunaTheme(settings) {
                ArtworkEditorDialog(cover, tags, false, "Write access required.", {}, {}, {}, { granted = true })
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Selected album art").fetchSemanticsNodes().isNotEmpty()
        }
        val choose = compose.onNodeWithText("Choose another image").performScrollTo().assertIsDisplayed()
        val art = compose.onNodeWithContentDescription("Selected album art").assertIsDisplayed()
        assertTrue(art.fetchSemanticsNode().boundsInRoot.right <= choose.fetchSemanticsNode().boundsInRoot.left)
        compose.onNodeWithText("Grant write access").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(granted)
        art.assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Close").assertIsDisplayed()
    }

    @Test fun longCustomTagNamesLeaveRoomForEditingRepeatedValues() {
        val field = AudioTagField("TXXX:" + "Long custom field ".repeat(16), listOf("One", "Two", "Three"))
        val tags = AudioTagSnapshot("ID3v2.4", listOf(field), true, "fixture", 10)
        var saved: List<AudioTagField>? = null
        compose.setContent {
            LunaTheme(settings) {
                TagFieldEditorDialog(tags, field, false, null, {}, { saved = it }, null)
            }
        }
        compose.onNodeWithTag("single-tag-values").performScrollToNode(hasTestTag("single-tag-value-2"))
        compose.onNodeWithTag("single-tag-value-2").assertIsDisplayed().performTextReplacement("Edited")
        compose.onNodeWithText("Save").assertIsDisplayed().performClick()
        assertEquals(listOf("One", "Two", "Edited"), saved?.single()?.values)
    }
}
