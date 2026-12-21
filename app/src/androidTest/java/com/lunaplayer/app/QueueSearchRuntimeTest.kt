package com.lunaplayer.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** 240 logical queue occurrences reference two generated PCM files, including a repeated song. */
@RunWith(AndroidJUnit4::class)
class QueueSearchRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var tracks: List<Track>
    private val fixture = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            val audio = AudioFixtures.tracks(context)
            val repeated = audio.first().copy(id = "queue-search-repeated", title = "Repeated selection")
            tracks = List(240) { index -> if (index == 31 || index == 173) repeated else
                audio[index % audio.size].copy(id = "queue-search-$index", title = "${if (index >= 200) "South" else if (index >= 100) "North" else "Queue"} track ${index.toString().padStart(3, '0')}") }
            LibraryStore(context).apply { settings = AppSettings(); saveImportedTracks(audio) }
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(fixture).around(compose)

    @Test fun firstTapOpensKeyboardAndSearchKeepsIndependentPositionsThroughDetailsAndRecreation() = withVisibleKeyboard {
        openPausedQueue()
        try {
            list().performScrollToIndex(120)
            list().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 37f) }
            val browseTop = row(122).fetchSemanticsNode().boundsInRoot.top
            compose.onNodeWithContentDescription("Search queue").performTouchInput { click(center) }
            compose.waitUntil(5_000) { instrumentation.uiAutomation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }
            search().assertIsFocused()
            // Inject keys without any test helper requesting focus on the editor first.
            instrumentation.sendStringSync("North")
            search().assertTextContains("North")
            awaitCount(99, 240)
            compose.activityRule.scenario.recreate()
            awaitCount(99, 240)
            compose.waitUntil(5_000) { instrumentation.uiAutomation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }
            search().assertIsFocused()
            instrumentation.sendStringSync("x")
            compose.waitUntil(5_000) {
                search().fetchSemanticsNode().config[SemanticsProperties.EditableText].text.let {
                    it.length == 6 && it.replace("x", "") == "North"
                }
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DEL)
            search().assertTextContains("North")
            awaitCount(99, 240)
            search().performImeAction()
            awaitKeyboardHidden()
            list().performScrollToIndex(50)
            list().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 29f) }
            val searchTop = row(152).fetchSemanticsNode().boundsInRoot.top

            options(152, "details")
            await(hasContentDescription("Close track information"))
            compose.onNodeWithContentDescription("Close track information").performClick()
            awaitCount(99, 240)
            search().assertTextContains("North").assertIsNotFocused()
            awaitKeyboardHidden()
            row(152).assertIsDisplayed()
            assertEquals(searchTop, row(152).fetchSemanticsNode().boundsInRoot.top, 2f)
            compose.activityRule.scenario.recreate()
            awaitCount(99, 240)
            search().assertTextContains("North").assertIsNotFocused()
            awaitKeyboardHidden()
            row(152).assertIsDisplayed()
            assertEquals(searchTop, row(152).fetchSemanticsNode().boundsInRoot.top, 2f)
            assertEquals(tracks.map { it.id }, model.player.state.value.queue.map { it.id })
            assertEquals(3, model.player.state.value.index)
            assertFalse(model.player.state.value.isPlaying)

            compose.onNodeWithContentDescription("Clear queue search").performClick()
            search().assertTextContains("")
            compose.onNodeWithContentDescription("Close queue search").performClick()
            search().assertDoesNotExist()
            row(122).assertIsDisplayed()
            assertEquals(browseTop, row(122).fetchSemanticsNode().boundsInRoot.top, 2f)

            compose.onNodeWithContentDescription("Search queue").performClick()
            search().assertIsFocused().performTextInput("no matching queued song")
            await(hasText("No matches in this queue"))
            search().performImeAction()
            compose.onNodeWithText("Show all queued tracks").performClick()
            row(122).assertIsDisplayed()
            assertEquals(browseTop, row(122).fetchSemanticsNode().boundsInRoot.top, 2f)
            assertEquals(tracks.map { it.id }, model.player.state.value.queue.map { it.id })
            compose.onNodeWithContentDescription("Search queue").performClick()
            search().assertIsFocused().performImeAction()
            awaitKeyboardHidden()
            instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            compose.waitForIdle()
            search().assertDoesNotExist()
            compose.onNodeWithContentDescription("Close queue").assertIsDisplayed()
            row(122).assertIsDisplayed()
            assertNull(model.player.state.value.error)
            android.util.Log.i("LunaRuntimeAcceptance", "queue search: first physical Search tap opened IME and accepted injected key events; independent partial browse/results positions survived track information and recreation without reopening a dismissed keyboard; clear/empty recovery and system Back restored browse position; all 240 logical occurrences and paused native selection preserved")
        } finally { compose.runOnUiThread { model.player.clearQueue() } }
    }

    @Test fun filteredSelectionsAndActionsAddressOriginalOccurrencesAndClearExplicitlyRemovesEntireQueue() {
        openPausedQueue()
        try {
            compose.onNodeWithContentDescription("Search queue").performClick()
            search().assertIsFocused().performTextInput("repeated")
            awaitCount(2, 240)
            search().performImeAction()
            row(31).assertIsDisplayed()
            row(173).assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { model.player.state.value.let { it.index == 173 && it.isPlaying && it.positionMs > 250 } }
            assertEquals(tracks.map { it.id }, model.player.state.value.queue.map { it.id })
            pause()

            search().performTextReplacement("South")
            awaitCount(40, 240)
            search().performImeAction()
            list().performScrollToNode(hasTestTag("Queue track 222"))
            options(222, "remove-queue")
            compose.waitUntil(10_000) { model.player.state.value.queue.size == 239 }
            assertEquals(tracks.filterIndexed { index, _ -> index != 222 }.map { it.id }, model.player.state.value.queue.map { it.id })
            awaitCount(39, 239)
            compose.runOnUiThread { model.player.setShuffle(true) }
            compose.waitUntil(10_000) { model.player.state.value.shuffle }
            val shuffled = model.player.state.value.queue
            val targetIndex = shuffled.indexOfFirst { it.id == "queue-search-230" }
            assertTrue(targetIndex >= 0)
            awaitCount(39, 239)
            list().performScrollToNode(hasTestTag("Queue track $targetIndex") and hasText("South track 230"))
            row(targetIndex).assertTextContains("South track 230").performClick()
            compose.waitUntil(10_000) { model.player.state.value.let { it.currentTrack?.id == "queue-search-230" && it.index == targetIndex && it.isPlaying && it.positionMs > 250 } }
            // Cancel should preserve the selection even when this dialog takes a while on an emulator.
            pause()
            assertEquals(shuffled.map { it.id }, model.player.state.value.queue.map { it.id })
            assertEquals(239, model.player.state.value.queueSource.size)
            assertNull(model.player.state.value.error)

            compose.onNodeWithContentDescription("Show current track").performClick()
            search().assertDoesNotExist()
            row(targetIndex).assertIsDisplayed()
            compose.onNodeWithText("Clear queue", substring = false).performClick()
            compose.onNodeWithText("Clear the entire queue?").assertIsDisplayed()
            compose.onNodeWithText("All 239 queued tracks will be removed and playback will stop.").assertIsDisplayed()
            compose.onNodeWithText("Cancel", substring = false).performClick()
            assertEquals(239, model.player.state.value.queue.size)
            assertEquals("queue-search-230", model.player.state.value.currentTrack?.id)
            compose.onNodeWithText("Clear queue", substring = false).performClick()
            compose.runOnUiThread { model.player.togglePlayPause() }
            compose.waitUntil(5_000) { model.player.state.value.isPlaying }
            compose.onNode(hasText("Clear queue", substring = false) and hasAnyAncestor(
                isDialog() and hasAnyDescendant(hasText("Clear the entire queue?")))).performClick()
            compose.waitUntil(10_000) { model.player.state.value.let { it.queue.isEmpty() && !it.isPlaying } }
            compose.onNodeWithContentDescription("Close queue").assertDoesNotExist()
            android.util.Log.i("LunaRuntimeAcceptance", "queue search: duplicate occurrence 173 selected without replacing the 240-entry queue; filtered removal addressed original occurrence 222; shuffle re-filtered 39 matches in 239 tracks; result selection preserved full native shuffle/source order; Show current cleared filter; whole-queue Clear confirmation/cancel/commit were explicit and stopped playback")
        } finally { compose.runOnUiThread { model.player.clearQueue() } }
    }

    private fun openPausedQueue() {
        compose.waitUntil(15_000) { model.library.value.ready && model.player.state.value.connected }
        compose.runOnUiThread { model.player.play(tracks, 3) }
        compose.waitUntil(15_000) { model.player.state.value.let { it.index == 3 && it.isPlaying && it.positionMs > 250 } }
        pause()
        compose.onNodeWithContentDescription("Player", substring = false).performClick()
        compose.onNodeWithContentDescription("Open queue").performClick()
        await(hasTestTag("play-queue-list"))
    }
    private fun pause() {
        compose.runOnUiThread { model.player.togglePlayPause() }
        compose.waitUntil(5_000) { !model.player.state.value.isPlaying && !model.player.state.value.playWhenReady }
    }
    private fun options(index: Int, action: String) {
        val track = model.player.state.value.queue[index]
        compose.onNodeWithContentDescription("Queue options for ${track.title}").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action $action"))
        compose.onNodeWithTag("Track action $action").performClick()
    }
    private fun search() = compose.onNodeWithTag("Queue search")
    private fun list() = compose.onNodeWithTag("play-queue-list")
    private fun row(index: Int) = compose.onNodeWithTag("Queue track $index")
    private fun awaitCount(count: Int, total: Int) = await(hasText("$count ${if (count == 1) "match" else "matches"} in $total tracks"))
    private fun awaitKeyboardHidden() {
        compose.waitUntil(5_000) { instrumentation.uiAutomation.windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }
    }
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }
    private fun withVisibleKeyboard(block: () -> Unit) {
        val automation = instrumentation.uiAutomation
        val original = Settings.Secure.getString(context.contentResolver, "show_ime_with_hard_keyboard")
        val flags = automation.serviceInfo.flags
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
        try {
            Settings.Secure.putString(context.contentResolver, "show_ime_with_hard_keyboard", "1")
        } finally {
            // Playback must bind and send commands using the app's own identity.
            automation.dropShellPermissionIdentity()
        }
        try {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
            block()
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
            automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
            try {
                Settings.Secure.putString(context.contentResolver, "show_ime_with_hard_keyboard", original)
            } finally {
                automation.dropShellPermissionIdentity()
            }
        }
    }
}
