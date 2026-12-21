package com.lunaplayer.app

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.trackShareChooser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** Android delivers real audio bytes to a separate test APK; no real recipient is chosen. */
@RunWith(AndroidJUnit4::class)
class TrackSharingRuntimeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    @Test fun importedAudioSharesOriginalFilenameAndExactBytesWithReadOnlyGrant() = runBlocking {
        checkRequestedBuild()
        val directory = File(context.filesDir, "imports/share-runtime").apply { mkdirs() }
        val file = File(directory, "anonymous-hash.flac")
        instrumentation.context.assets.open("tag-fixtures/tone.flac").use { input -> file.outputStream().use { output -> input.copyTo(output) } }
        try {
            val hash = file.inputStream().use { sha256(it) }
            val track = Track("share:private", Uri.fromFile(file).toString(), "Share fixture",
                fileName = "SAKURAスキップ.flac", mimeType = "audio/flac")
            val chooser = trackShareChooser(context, track)
            shareAndInspect(chooser) {
                awaitNode("Type: audio/flac")
                awaitNode("Filename: SAKURAスキップ.flac")
                awaitNode("Bytes: ${file.length()}")
                awaitNode("SHA-256: $hash")
                awaitNode("Different UID: true")
                awaitNode("Write denied: true")
            }
            assertEquals("Sharing must preserve the source", hash, file.inputStream().use { sha256(it) })
            assertEquals(listOf(file.name), directory.list()!!.toList())
        } finally { file.delete(); directory.delete() }
    }

    @Test fun documentProviderAudioSharesOriginalContentUriAndExactBytes() = runBlocking {
        checkRequestedBuild()
        val uri = Uri.parse("content://com.lunaplayer.app.test.playback/shared-provider.wav")
        val hash = context.contentResolver.openInputStream(uri)!!.use { sha256(it) }
        val chooser = trackShareChooser(context, Track("share:document", uri.toString(), "Provider fixture", fileName = "shared-provider.wav"))
        @Suppress("DEPRECATION") val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        @Suppress("DEPRECATION") val stream = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        assertEquals("Provider audio must not be duplicated", uri, stream)
        shareAndInspect(chooser) {
            awaitNode("Type: audio/wav")
            awaitNode("Filename: shared-provider.wav")
            awaitNode("SHA-256: $hash")
        }
    }

    private fun shareAndInspect(chooser: Intent, checks: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            try {
                activity.onActivity { it.startActivity(chooser) }
                val option = awaitNode("Luna music share capture")
                assertNotEquals("Selection must happen in Android's share sheet", context.packageName, option.packageName?.toString())
                click(option)
                awaitNode("Action: ${Intent.ACTION_SEND}")
                awaitNode("Scheme: content")
                awaitNode("Clip matches: true")
                checks()
            } finally {
                // Accessibility may retain a dismissed window briefly. Cleanup must not try
                // to click its old button a second time after the recipient has finished.
                if (automation.rootInActiveWindow?.packageName?.toString() == instrumentation.context.packageName)
                    automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
        }
    }

    private fun sha256(input: java.io.InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(32_768)
        while (true) { val count = input.read(bytes); if (count == -1) break; digest.update(bytes, 0, count) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun findNode(text: String): AccessibilityNodeInfo? = automation.rootInActiveWindow
        ?.findAccessibilityNodeInfosByText(text)?.firstOrNull { it.isVisibleToUser && it.text?.toString() == text }

    private fun awaitNode(text: String): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do { findNode(text)?.let { return it }; SystemClock.sleep(50) } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("No Android accessibility node '$text'; active package=${automation.rootInActiveWindow?.packageName}")
    }

    private fun click(node: AccessibilityNodeInfo) {
        val text = requireNotNull(node.text).toString()
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            var target = findNode(text)
            while (target != null && !target.isClickable) target = target.parent
            if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Android did not accept selection of $text")
    }
}
