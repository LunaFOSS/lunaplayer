package com.lunaplayer.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real pointer hit testing on standard pages; library rails have their own acceptance test. */
@RunWith(AndroidJUnit4::class)
class StandardScrollbarRuntimeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun soundAndAppearanceShareNarrowGrabbableHandlesWithoutActivatingTheGutter() {
        checkRequestedBuild()
        val model = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        compose.waitUntil(15_000) { model.library.value.settingsLoaded && model.player.state.value.connected }
        val original = model.library.value.settings
        try {
            compose.runOnUiThread { model.settings(AppSettings()) }
            compose.waitUntil(5_000) { LibraryStore(context).settings == AppSettings() }
            nav("Sound")
            exerciseHandle("sound")
            nav("Settings")
            compose.onNodeWithText("Appearance", substring = false).performScrollTo().performClick()
            compose.onNodeWithTag("Appearance settings").assertIsDisplayed()
            exerciseHandle("appearance")
            android.util.Log.i("LunaRuntimeAcceptance", "standard scrollbars: Sound and Appearance both use 24dp overlay and 12x62dp handle hitbox; " +
                "physical drags starting in the 3dp allowance reached bottom; taps in the gutter and empty rail did not scroll; fixed handle size at both ends")
        } finally {
            compose.runOnUiThread { model.settings(original) }
            compose.waitUntil(5_000) { LibraryStore(context).settings == original }
        }
    }

    private fun exerciseHandle(page: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Scrollbar", substring = false).fetchSemanticsNodes().size == 1 }
        val rail = compose.onNodeWithContentDescription("Scrollbar", substring = false)
        val density = context.resources.displayMetrics.density
        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        compose.waitForIdle()
        val bounds = rail.fetchSemanticsNode().boundsInRoot
        val handle = compose.onNodeWithTag("Scrollbar handle").fetchSemanticsNode().boundsInRoot
        assertEquals("$page uses the common overlay width", 24f * density, bounds.width, 1f)
        assertEquals("$page retains a narrow 12dp hitbox", 12f * density, handle.width, 1f)
        assertEquals("$page uses the fixed 56dp thumb plus 3dp end allowance", 62f * density, handle.height, 1f)
        val start = handle.center - bounds.topLeft
        val initial = progress()
        rail.performTouchInput {
            // This is in the reserved margin, outside the handle. It must stay an ordinary tap.
            click(Offset(width - 20f * density, start.y))
            // Even directly under the handle, the empty part of the rail must not seek.
            click(Offset(start.x, height * .8f))
        }
        compose.waitForIdle()
        assertEquals("$page margin and empty rail taps leave content still", initial, progress(), .0001f)

        // The point is 2.5dp left of the visible thumb, exercising the small added allowance.
        val grab = Offset(handle.left - bounds.left + .5f * density, start.y)
        val bottom = Offset(grab.x, bounds.height - (8f + 28f) * density)
        rail.performTouchInput { down(grab); moveTo(bottom, delayMillis = 450); up() }
        compose.waitUntil(5_000) { progress() >= .99f }
        val moved = compose.onNodeWithTag("Scrollbar handle").fetchSemanticsNode().boundsInRoot
        assertEquals("$page handle does not resize while scrolling", handle.width, moved.width, 1f)
        assertEquals("$page handle height does not resize while scrolling", handle.height, moved.height, 1f)
        rail.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
        compose.waitUntil(5_000) { progress() <= .01f }
    }

    private fun progress() = compose.onNodeWithContentDescription("Scrollbar", substring = false)
        .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun nav(label: String) = compose.onNode(hasContentDescription(label, substring = false) and hasClickAction()).performClick()
}
