package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.AppearancePreferences
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource

internal fun checkRequestedBuild() {
    if (InstrumentationRegistry.getArguments().getString("requireRelease") == "true") {
        val info = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo
        assertEquals("Expected an optimized release APK", 0, info.flags and ApplicationInfo.FLAG_DEBUGGABLE)
    }
}

/** Navigation tests need a visible dock and player actions even when another test hid them. */
internal class DefaultAppearanceRule : ExternalResource() {
    private lateinit var store: LibraryStore
    private lateinit var saved: AppSettings

    override fun before() {
        checkRequestedBuild()
        store = LibraryStore(InstrumentationRegistry.getInstrumentation().targetContext)
        saved = store.settings
        store.settings = saved.copy(appearance = AppearancePreferences())
    }

    override fun after() {
        store.settings = saved
    }
}

/** Destructive fixture setup. Run only on an isolated emulator before starting the activity. */
internal fun resetTestLibrary() {
    checkRequestedBuild()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    context.stopService(Intent(context, PlaybackService::class.java))
    instrumentation.waitForIdleSync()
    context.filesDir.listFiles()?.filter {
        it.name.startsWith("library-") || it.name.startsWith("playback-queue")
    }?.forEach { it.delete() }
    for (name in listOf("luna_library_v1", "luna_playback")) {
        check(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
    }
}

internal fun ComposeTestRule.screenshotAfterTransition(): Bitmap {
    waitForIdle()
    // Android window transitions continue after Compose reports idle.
    SystemClock.sleep(250)
    return checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
}
