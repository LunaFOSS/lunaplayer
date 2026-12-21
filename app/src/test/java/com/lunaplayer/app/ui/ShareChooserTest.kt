package com.lunaplayer.app.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShareChooserTest {
    @Test fun leavingDuringPreparationRequiresAnotherShareAction() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val chooser = Intent.createChooser(Intent(Intent.ACTION_SEND), "Share")
            controller.pause()
            assertFalse(activity.launchShareChooser(chooser, activity.lifecycle))
            controller.resume()
            assertNull(shadowOf(activity).nextStartedActivity)
            assertTrue(activity.launchShareChooser(chooser, activity.lifecycle))
            assertEquals(Intent.ACTION_CHOOSER, shadowOf(activity).nextStartedActivity?.action)
        }
    }
}
