package com.lunaplayer.app.widget

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.R
import com.lunaplayer.app.data.Track
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetArrangementTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val snapshot = PlaybackWidgets.Snapshot(Track("widget-arrangement", "content://test/song", "Song", artist = "Artist"), false, false, 0)

    @Test fun placementOrderAlignmentAndSpacingChangeActualViewsAndSurviveReapply() {
        val base = WidgetAppearance(showModes = false, controlsAlignment = WidgetTextAlignment.END,
            buttonSpacing = 12, controlsOrder = listOf(WidgetControl.NEXT, WidgetControl.PLAY, WidgetControl.PREVIOUS,
                WidgetControl.REPEAT, WidgetControl.SHUFFLE))
        val root = render(base.copy(controlsPlacement = WidgetControlsPlacement.ABOVE), 360, 260)
        for (placement in listOf(WidgetControlsPlacement.ABOVE, WidgetControlsPlacement.BELOW,
            WidgetControlsPlacement.BEFORE, WidgetControlsPlacement.AFTER)) {
            PlaybackWidgets.views(context, snapshot, null, true, 360, base.copy(controlsPlacement = placement), height = 260).reapply(context, root.getChildAt(0))
            layout(root, 360, 260)
            val text = bounds(root, R.id.widget_metadata)
            val controls = bounds(root, R.id.widget_controls)
            val next = bounds(root, R.id.widget_next)
            val play = bounds(root, R.id.widget_play)
            val previous = bounds(root, R.id.widget_previous)
            assertEquals("Order applies independently of composition", 12, play.left - next.right)
            assertEquals(12, previous.left - play.right)
            when (placement) {
                WidgetControlsPlacement.ABOVE -> assertTrue(controls.bottom <= text.top)
                WidgetControlsPlacement.BELOW -> assertTrue(text.bottom <= controls.top)
                WidgetControlsPlacement.BEFORE -> assertTrue(controls.right <= text.left)
                WidgetControlsPlacement.AFTER -> assertTrue(text.right <= controls.left)
                else -> error("Unexpected placement")
            }
            assertEquals("End alignment fits the final target against the row edge", controls.right, previous.right)
            assertEquals("No duplicate children after reapply", 5, root.findViewById<ViewGroup>(R.id.widget_controls).childCount)
            for (id in listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next)) assertTargetFits(root, id, 360, 260)
        }
    }

    @Test fun shortAndNarrowHostsAdaptWithoutLosingSavedChoices() {
        for (artwork in WidgetArtwork.entries) for (placement in WidgetControlsPlacement.entries) {
            val appearance = WidgetAppearance(artwork = artwork, controlsPlacement = placement, buttonSpacing = 16,
                horizontalPadding = 24, verticalPadding = 24, title = WidgetTextStyle(sizeSp = 32), metadata = WidgetTextStyle(sizeSp = 24))
            for ((width, height) in listOf(240 to 64, 240 to 140, 320 to 260)) {
                val root = render(appearance, width, height)
                for (id in listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next)) assertTargetFits(root, id, width, height)
                val title = root.findViewById<TextView>(R.id.widget_title)
                assertTrue("Title remains visible for $artwork $placement ${width}x$height", title.width > 0 && title.layout.height <= title.height)
                if (height < 140) {
                    val text = bounds(root, R.id.widget_metadata)
                    val controls = bounds(root, R.id.widget_controls)
                    assertTrue("Short layouts use a side row", text.right <= controls.left || controls.right <= text.left)
                }
                assertEquals(placement, appearance.controlsPlacement)
                assertEquals(16, appearance.buttonSpacing)
            }
        }
    }

    @Test fun controlsCanAlignAtEitherEdgeWithoutChangingTouchTargets() {
        val start = render(WidgetAppearance(showModes = false, controlsAlignment = WidgetTextAlignment.START), 360, 260)
        val end = render(WidgetAppearance(showModes = false, controlsAlignment = WidgetTextAlignment.END), 360, 260)
        assertTrue(bounds(start, R.id.widget_previous).left < bounds(end, R.id.widget_previous).left)
        assertEquals(bounds(start, R.id.widget_controls).left, bounds(start, R.id.widget_previous).left)
        assertEquals(bounds(end, R.id.widget_controls).right, bounds(end, R.id.widget_next).right)
    }

    @Test fun controlOrderRoundTripsAndRecoversFromDuplicatesAndUnknownControls() {
        val value = WidgetAppearance(controlsPlacement = WidgetControlsPlacement.BEFORE, controlsAlignment = WidgetTextAlignment.END,
            buttonSpacing = 13, controlsOrder = WidgetControl.entries.reversed())
        assertEquals(value, WidgetAppearance.fromJson(value.serialize()))
        val malformed = WidgetAppearance.fromJson("""{"controlsPlacement":"UNKNOWN","buttonSpacing":100,"controlsOrder":["NEXT","NEXT","future","PLAY"]}""")
        assertEquals(WidgetControlsPlacement.AUTO, malformed.controlsPlacement)
        assertEquals(16, malformed.buttonSpacing)
        assertEquals(listOf(WidgetControl.NEXT, WidgetControl.PLAY, WidgetControl.SHUFFLE, WidgetControl.PREVIOUS, WidgetControl.REPEAT), malformed.controlsOrder)
    }

    private fun render(appearance: WidgetAppearance, width: Int, height: Int): FrameLayout = FrameLayout(context).apply {
        setPadding(8, 8, 8, 8)
        addView(PlaybackWidgets.views(context, snapshot, null, height >= 140, width, appearance, height = height).apply(context, this),
            FrameLayout.LayoutParams(-1, -1))
        layout(this, width, height)
    }

    private fun layout(root: View, width: Int, height: Int) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
    }

    private fun bounds(root: ViewGroup, id: Int): Rect {
        val child = root.findViewById<View>(id)
        return Rect(0, 0, child.width, child.height).also { root.offsetDescendantRectToMyCoords(child, it) }
    }

    private fun assertTargetFits(root: ViewGroup, id: Int, width: Int, height: Int) {
        val child = root.findViewById<View>(id)
        val rect = bounds(root, id)
        assertEquals(View.VISIBLE, child.visibility)
        assertTrue("Target $id fits ${width}x$height: $rect", rect.left >= 8 && rect.right <= width - 8 && rect.top >= 8 && rect.bottom <= height - 8)
        assertTrue("Targets stay at least 48dp", child.width >= 48 && child.height >= 48)
    }
}
