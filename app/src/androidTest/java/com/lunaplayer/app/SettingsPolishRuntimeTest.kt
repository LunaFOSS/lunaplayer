package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import kotlin.math.abs

/** Settings gestures in the real release activity; the library contains two generated PCM files. */
@RunWith(AndroidJUnit4::class)
class SettingsPolishRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            LibraryStore(context).saveImportedTracks(AudioFixtures.tracks(context))
        }

        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun listOptionsBoundaryGesturesNeitherStretchNorDismissTheSheet() {
        compose.waitUntil(15_000) { model.library.value.let { it.ready && it.tracks.size == 2 } }
        compose.onNodeWithContentDescription("List options", substring = false).performClick()
        val header = compose.onNodeWithTag("List options header")
        val content = compose.onNodeWithTag("List options content")
        val rail = compose.onNode(hasContentDescription("Scrollbar", substring = false) and hasAnyAncestor(isDialog()))
        compose.waitForIdle()
        val headerBounds = header.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        val density = context.resources.displayMetrics.density
        val contentBounds = content.fetchSemanticsNode().boundsInWindow
        val decor = compose.activity.window.decorView
        val navigationInset = ViewCompat.getRootWindowInsets(decor)
            ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        assertTrue("The sheet leaves context visible above its rounded top", headerBounds.top > decor.height * .05f)
        assertEquals("The sheet is anchored above system navigation, with no exposed app dock below it",
            (decor.height - navigationInset).toFloat(), contentBounds.bottom, 2f * density)
        var changedPixels = 0.0

        for (bottom in listOf(true, false)) {
            rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(if (bottom) 1f else 0f)) }
            compose.waitUntil(5_000) {
                val range = content.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                if (bottom) abs(range.value() - range.maxValue()) < 1f else range.value() < 1f
            }
            val endpoint = compose.onNodeWithText(if (bottom) "Open audio files" else "Layout", substring = false)
            val endpointBounds = endpoint.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            val bounds = content.fetchSemanticsNode().boundsInWindow
            // Exclude the scrollbar and clipping edges. They have separate active colors;
            // the content itself must not stretch even while an edge drag remains held.
            val interior = Rect(bounds.left + 24f * density, bounds.top + 8f * density,
                bounds.right - 24f * density, bounds.bottom - 8f * density)
            val edge = if (bottom) "bottom" else "top"
            val baseline = compose.screenshotAfterTransition()
            try {
                repeat(3) { attempt ->
                    content.performTouchInput {
                        // Start in the left content padding so no button ripple affects the pixels.
                        val x = 12f * density
                        down(Offset(x, height * if (bottom) .8f else .2f))
                        moveTo(Offset(x, height * if (bottom) .2f else .8f), delayMillis = 120)
                    }
                    compose.waitForIdle()
                    assertEquals("The header stays fixed during a held $edge drag", headerBounds,
                        header.fetchSemanticsNode().boundsInWindow)
                    assertEquals("The boundary row stays fixed during a held $edge drag", endpointBounds,
                        endpoint.fetchSemanticsNode().boundsInWindow)
                    if (attempt == 0) {
                        val held = compose.screenshotAfterTransition()
                        try {
                            val changed = changedFraction(baseline, held, interior)
                            changedPixels = maxOf(changedPixels, changed)
                            assertTrue("$edge content pixels must not stretch during overscroll: changed=$changed", changed < .005)
                        } finally { held.recycle() }
                    }
                    content.performTouchInput { up() }
                    compose.waitForIdle()
                    assertEquals("Releasing an edge drag does not move the sheet", headerBounds,
                        header.assertIsDisplayed().fetchSemanticsNode().boundsInWindow)
                    assertEquals(endpointBounds, endpoint.assertIsDisplayed().fetchSemanticsNode().boundsInWindow)

                    content.performTouchInput {
                        if (bottom) swipeUp(durationMillis = 80) else swipeDown(durationMillis = 80)
                    }
                    compose.waitForIdle()
                    assertEquals("Fast edge flings do not dismiss or move the sheet", headerBounds,
                        header.assertIsDisplayed().fetchSemanticsNode().boundsInWindow)
                    endpoint.assertIsDisplayed()
                    compose.onNodeWithText("Done", substring = false).assertIsDisplayed()
                }
            } finally { baseline.recycle() }
        }
        compose.onNodeWithText("Done", substring = false).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("List options header").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("List options", substring = false).assertIsDisplayed()
        assertNull("Settings gesture validation must not start playback", model.player.state.value.currentTrack)
        android.util.Log.i("LunaRuntimeAcceptance", "list options: six held edge drags and six fast boundary flings; " +
            "fixed header/rows, no content stretch (max changed pixel fraction=$changedPixels), no accidental dismissal; " +
            "Done closed explicitly; two generated PCM files, no playback started")
    }

    private fun changedFraction(before: Bitmap, after: Bitmap, rect: Rect): Double {
        assertEquals(before.width, after.width)
        assertEquals(before.height, after.height)
        var changed = 0
        var sampled = 0
        for (y in rect.top.toInt().coerceAtLeast(0) until rect.bottom.toInt().coerceAtMost(before.height) step 3) {
            for (x in rect.left.toInt().coerceAtLeast(0) until rect.right.toInt().coerceAtMost(before.width) step 3) {
                val a = before.getPixel(x, y)
                val b = after.getPixel(x, y)
                if (abs(Color.red(a) - Color.red(b)) > 24 || abs(Color.green(a) - Color.green(b)) > 24 ||
                    abs(Color.blue(a) - Color.blue(b)) > 24) changed++
                sampled++
            }
        }
        assertTrue("A substantial content region was sampled", sampled > 1000)
        return changed.toDouble() / sampled
    }
}
