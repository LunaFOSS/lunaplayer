package com.lunaplayer.app.widget

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class WidgetConfigurationTest {
    @Test fun saveRetainsCompletionAcrossEditorRecreation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val controller = Robolectric.buildActivity(WidgetConfigurationActivity::class.java).setup()
        val appearance = WidgetAppearance(artwork = WidgetArtwork.NONE, light = true, opacity = 45)
        try {
            val originalActivity = controller.get()
            val before = ViewModelProvider(originalActivity)[WidgetConfigurationModel::class.java]
            before.save(context, 9071, appearance)
            assertTrue(before.saving)
            // A paused main queue prevents the IO completion from being delivered until after rotation.
            controller.configurationChange(Configuration(originalActivity.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
            })
            assertNotSame("Rotation creates a new activity", originalActivity, controller.get())
            val after = ViewModelProvider(controller.get())[WidgetConfigurationModel::class.java]
            assertSame("The new activity owns the same pending save session", before, after)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (after.completedId == null && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(9071, after.completedId)
            assertFalse(after.saving)
            assertNull(after.error)
            assertEquals(appearance, WidgetPreferences.read(context, 9071, true))
            // Without a bound widget ID this is the chooser, so it must not return a spurious result.
            assertEquals(Activity.RESULT_CANCELED, shadowOf(controller.get()).resultCode)
        } finally {
            controller.pause().stop().destroy()
            WidgetPreferences.delete(context, intArrayOf(9071))
        }
    }
}
