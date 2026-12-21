package com.lunaplayer.app

import android.app.SearchManager
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.ui.launchTrackSearch
import com.lunaplayer.app.ui.trackSearchChooser
import com.lunaplayer.app.ui.youtubeSearchTarget
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises Android's chooser and delivery to a different APK without opening the network. */
@RunWith(AndroidJUnit4::class)
class SearchChooserRuntimeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    @Test fun androidChooserDeliversTheExactArtistAndTitleToTheSelectedApp() {
        val context = instrumentation.targetContext
        checkRequestedBuild()
        val track = Track("search:fixture", "content://private.example/never-shared.mp3",
            "SAKURAスキップ à + &?", artist = "Pastel*Palettes")
        val query = "Pastel*Palettes SAKURAスキップ à + &?"
        val chooser = trackSearchChooser(track)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val request = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_WEB_SEARCH, request.action)
        assertEquals(query, request.getStringExtra(SearchManager.QUERY))
        assertNull("A search must not expose the music URI", request.data)
        assertNull(request.clipData)
        assertFalse(request.hasExtra(Intent.EXTRA_STREAM))
        if (Build.VERSION.SDK_INT >= 29) {
            assertFalse("Even a sole handler should be offered in Android's chooser",
                chooser.getBooleanExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, true))
        }
        val handlers = context.packageManager.queryIntentActivities(request, PackageManager.MATCH_DEFAULT_ONLY)
        assertTrue("Package visibility must expose the fixture's registered WEB_SEARCH handler",
            handlers.any { it.activityInfo.packageName == instrumentation.context.packageName &&
                it.activityInfo.name == SearchCaptureActivity::class.java.name })

        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            try {
                activity.onActivity { launchTrackSearch(it, track) }
                val choice = awaitNode("Luna search capture")
                assertNotEquals("Choices must belong to Android's chooser, not Luna Player",
                    context.packageName, choice.packageName?.toString())
                assertNotEquals("The receiving app must not open before choosing it",
                    instrumentation.context.packageName, choice.packageName?.toString())
                click(choice)
                val received = awaitNode("Query: $query")
                assertEquals(instrumentation.context.packageName, received.packageName?.toString())
                awaitNode("Action: ${Intent.ACTION_WEB_SEARCH}")
                awaitNode("Data: none")
                awaitNode("Stream: none")
                awaitNode("Clip: none")
                click(awaitNode("Close test search"))
            } finally {
                // This activity is test-only. Close it after assertion failures without sending
                // any search to a real browser or touching the library/playback state.
                findNode("Close test search")?.let(::click)
            }
        }
    }

    @Test fun youtubeIsAnAndroidChooserOptionAndReceivesTheEncodedResultsUrl() {
        val context = instrumentation.targetContext
        val track = Track("youtube:fixture", "content://private.example/audio", "SAKURAスキップ + live?", artist = "Pastel*Palettes")
        // A platform-only receiver substitutes for the external browser/YouTube application.
        // Exercise the real Android chooser without making a network request or installing YouTube.
        val destination = youtubeSearchTarget(null, track).setComponent(
            ComponentName(instrumentation.context, OtherSearchCaptureActivity::class.java))
        val chooser = trackSearchChooser(track, youtubeTarget = destination)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            try {
                activity.onActivity { it.startActivity(chooser) }
                val choice = awaitNode("YouTube")
                assertNotEquals(context.packageName, choice.packageName?.toString())
                click(choice)
                val received = awaitNode("Data: ${destination.data}")
                assertEquals(instrumentation.context.packageName, received.packageName?.toString())
                awaitNode("Action: ${Intent.ACTION_VIEW}")
                awaitNode("Stream: none")
                awaitNode("Clip: none")
                click(awaitNode("Close test search"))
            } finally { findNode("Close test search")?.let(::click) }
        }
    }

    private fun awaitNode(text: String): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            findNode(text)?.let { return it }
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("No Android accessibility node '$text'; active package=${automation.rootInActiveWindow?.packageName}")
    }

    private fun findNode(text: String): AccessibilityNodeInfo? =
        automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.isVisibleToUser && (it.text?.toString() == text || it.contentDescription?.toString() == text) }

    private fun click(node: AccessibilityNodeInfo) {
        val label = node.text?.toString() ?: requireNotNull(node.contentDescription).toString()
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            // Resolver rebuilds its grid while labels arrive. A label from the outgoing
            // tree can already be detached, so resolve its current clickable row again.
            var target = findNode(label)
            while (target != null && !target.isClickable) target = target.parent
            if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Android did not accept selection of $label")
    }
}
