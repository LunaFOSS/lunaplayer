package com.lunaplayer.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.debug.DebugLog
import com.lunaplayer.app.ui.createLogShareIntent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LocalLoggingRuntimeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]

    @Test fun optInCapturesNativePlaybackAndNavigationAndCanBeCopiedSharedStoppedAndCleared() {
        checkRequestedBuild()
        compose.waitUntil(15_000) { model.library.value.settingsLoaded }
        val log = DebugLog.get(context)
        runBlocking { log.setRecording(false); log.clear() }
        try {
            openLogging()
            compose.onNodeWithTag("Record local log").assertIsOff().performClick()
            compose.waitUntil(5_000) { log.recording.value }
            assertTrue(File(context.filesDir, "diagnostics/recording").isFile)
            compose.activityRule.scenario.recreate()
            compose.onNodeWithTag("Record local log").assertIsOn()
            val tracks = AudioFixtures.tracks(context)
            compose.runOnUiThread { model.player.play(tracks, 0) }
            compose.waitUntil(15_000) { model.player.state.value.isPlaying && model.player.state.value.positionMs >= 500 }
            compose.runOnUiThread { model.player.togglePlayPause() }
            compose.waitUntil(10_000) { !model.player.state.value.isPlaying }
            compose.onNodeWithContentDescription("Back to settings", substring = false).performClick()
            compose.onNode(hasContentDescription("Sound", substring = false) and hasClickAction()).performClick()
            openLogging()
            val text = runBlocking { log.snapshot() }
            assertTrue(text.contains("Navigation"))
            assertTrue(text.contains("Playback"))
            assertTrue(text.contains("playing=true"))
            assertTrue(text.contains("playing=false"))
            assertTrue(text.contains("Theme="))
            assertFalse(text.contains(tracks.first().uri))
            assertFalse(text.contains(tracks.first().title))
            compose.waitUntil(5_000) { compose.onAllNodes(hasText("Copy", substring = false) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Copy", substring = false).performClick()
            compose.waitUntil(5_000) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.primaryClip?.getItemAt(0)?.text?.contains("Playback") == true
            }
            val intent = runBlocking { createLogShareIntent(context, log) }
            assertEquals(Intent.ACTION_SEND, intent.action)
            assertEquals("text/plain", intent.type)
            assertNotEquals(0, intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            @Suppress("DEPRECATION") val uri = requireNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertEquals("content", uri.scheme)
            assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
            val exported = requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() }
            assertTrue(exported.contains("playing=true"))
            assertFalse(exported.contains(tracks.first().uri))
            DebugLog.event("Test", "Event after first export")
            val second = runBlocking { createLogShareIntent(context, log) }
            @Suppress("DEPRECATION") val secondUri = requireNotNull(second.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertNotEquals(uri, secondUri)
            assertEquals("A second share must not overwrite the first receiver's file", exported,
                requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() })
            repeat(5) { runBlocking { createLogShareIntent(context, log) } }
            assertEquals(4, File(context.cacheDir, "diagnostic-exports").listFiles()!!.size)
            compose.onNodeWithTag("Record local log").performClick()
            compose.waitUntil(5_000) { !log.recording.value }
            val stopped = runBlocking { log.snapshot() }
            DebugLog.event("Test", "must not be recorded")
            compose.activityRule.scenario.recreate()
            compose.onNodeWithTag("Record local log").assertIsOff()
            assertEquals(stopped, runBlocking { log.snapshot() })
            compose.onNodeWithText("Clear", substring = false).performClick()
            compose.onNode(hasText("Clear", substring = false) and hasAnyAncestor(isDialog())).performClick()
            // Clearing entries and removing exported files are sequential IO steps.
            compose.waitUntil(5_000) { runBlocking { log.snapshot().isEmpty() } &&
                !File(context.cacheDir, "diagnostic-exports").exists() }
            assertFalse(File(context.cacheDir, "diagnostic-exports").exists())
            compose.onNodeWithTag("Record local log").assertIsOff()
            android.util.Log.i("LunaRuntimeAcceptance", "local logging: opt-in persisted over recreation; real PCM playback and fixed navigation labels recorded; clipboard and granted provider export readable; no track URI/title; stopping prevented new entries; clear removed logs and share cache")
        } finally {
            runBlocking { log.setRecording(false); log.clear() }
            if (model.player.state.value.isPlaying) compose.runOnUiThread { model.player.togglePlayPause() }
        }
    }

    private fun openLogging() {
        compose.onNode(hasContentDescription("Settings", substring = false) and hasClickAction()).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("local logging")
        compose.onNodeWithText("Local logging", substring = false).performClick()
        compose.onNodeWithTag("Record local log").assertIsDisplayed()
    }
}
