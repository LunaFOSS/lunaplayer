package com.lunaplayer.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.provider.Settings
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.Playlist
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CollectionWorkflowRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var originalSettings: AppSettings
    private lateinit var fixtures: List<Track>
    private lateinit var existing: Playlist
    private lateinit var destination: Playlist
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            checkRequestedBuild()
            originalSettings = LibraryStore(context).settings
            resetTestLibrary()
            fixtures = AudioFixtures.tracks(context)
            LibraryStore(context).apply {
                saveImportedTracks(fixtures)
                settings = AppSettings()
                existing = createPlaylist("Already saved")
                addToPlaylist(existing.id, listOf(fixtures.first().id))
                destination = createPlaylist("Northern collection")
                addToPlaylist(destination.id, listOf(fixtures.last().id))
                repeat(7) { createPlaylist("Playlist ${it + 1}") }
            }
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
            LibraryStore(context).settings = originalSettings
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun playlistSearchKeepsTouchFocusAndRotationPreservesQueryAndSelectedTrack() {
        val automation = instrumentation.uiAutomation
        val originalOrientation = compose.activity.requestedOrientation
        val originalAccessibilityFlags = automation.serviceInfo.flags
        val originalHardwareIme = Settings.Secure.getString(context.contentResolver, "show_ime_with_hard_keyboard")
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
        try {
            // Exercise the actual IME resize even when the validation device has a hardware keyboard.
            Settings.Secure.putString(context.contentResolver, "show_ime_with_hard_keyboard", "1")
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            rotatePicker(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT, pickerOpen = false)
            compose.waitUntil(15_000) { model.library.value.ready && model.library.value.playlists.size == 9 }
            openPicker()
            compose.onNodeWithTag("Playlist choices").performScrollToNode(hasTestTag("Playlist search"))
            compose.onNodeWithTag("Playlist search").performTouchInput { click(center) }
            compose.waitUntil(5_000) {
                automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            }
            compose.onNodeWithTag("Playlist search").assertIsFocused().performTextInput("North")
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("Playlist choice ${destination.id}").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("Playlist search").assertIsFocused().performTextInput("ern")
            compose.onNodeWithTag("Playlist search").assertIsFocused().assertTextContains("Northern")
            compose.onNodeWithTag("Playlist choice ${existing.id}").assertDoesNotExist()

            rotatePicker(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
            compose.onNodeWithContentDescription("Close playlist picker").assertIsDisplayed().assertHasClickAction()
            compose.onNodeWithTag("Playlist choices").performScrollToNode(hasTestTag("Playlist search"))
            compose.onNodeWithTag("Playlist search").assertTextContains("Northern")
            compose.onNodeWithTag("Playlist choices").performScrollToNode(hasText("New playlist"))
            compose.onNodeWithText("New playlist").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("Playlist choices").performScrollToNode(hasTestTag("Playlist choice ${destination.id}"))
            compose.onNodeWithTag("Playlist choice ${destination.id}").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithContentDescription("Close playlist picker").assertIsDisplayed()

            rotatePicker(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
            compose.onNodeWithTag("Playlist choices").performScrollToNode(hasTestTag("Playlist search"))
            compose.onNodeWithTag("Playlist search").assertTextContains("Northern")
            compose.onNodeWithTag("Playlist choices").performScrollToNode(hasTestTag("Playlist choice ${destination.id}"))
            compose.onNodeWithTag("Playlist choice ${destination.id}").performClick()
            awaitIds(listOf(fixtures.last().id, fixtures.first().id))
            assertTrue("Choosing a playlist never starts playback", model.player.state.value.queueSource.isEmpty())
            android.util.Log.i("LunaRuntimeAcceptance", "playlist picker: real touch opens IME and retains editor focus through resize and filtering; landscape keeps Close, New playlist and matching choice reachable; return to portrait preserves query and adds original selected track without playback mutation")
        } finally {
            compose.runOnUiThread { compose.activity.requestedOrientation = originalOrientation }
            Settings.Secure.putString(context.contentResolver, "show_ime_with_hard_keyboard", originalHardwareIme)
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalAccessibilityFlags }
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun playlistPickerShowsMembershipAndRecoverableEditsPreserveOrderAndDrafts() {
        compose.waitUntil(15_000) { model.library.value.ready && model.library.value.playlists.size == 9 }
        openPicker()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("Playlist choice ${existing.id}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("Playlist choice ${existing.id}").assertIsNotEnabled()
        compose.onNodeWithText("1 track · Already in playlist").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("Northern")
        compose.activityRule.scenario.recreate()
        compose.onNode(hasSetTextAction()).assertTextContains("Northern")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("Playlist choice ${destination.id}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("Playlist choice ${destination.id}").performClick()
        awaitIds(listOf(fixtures.last().id, fixtures.first().id))
        compose.onNodeWithText("Added to Northern collection").assertIsDisplayed()
        compose.runOnUiThread { model.addToPlaylist(destination.id, fixtures.first()) }
        compose.waitUntil(5_000) { model.library.value.message == "Already in Northern collection" }
        assertEquals(2, LibraryStore(context).playlists.first { it.id == destination.id }.trackIds.size)

        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        compose.onNodeWithText(destination.name).performClick()
        compose.onNodeWithContentDescription("Options for First track").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action remove-playlist"))
        compose.onNodeWithTag("Track action remove-playlist").performClick()
        awaitIds(listOf(fixtures.last().id))
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Undo").assertIsDisplayed().performClick()
        awaitIds(listOf(fixtures.last().id, fixtures.first().id))

        // An old snackbar completion or stale Undo must not dismiss/replace a later edit.
        compose.runOnUiThread { model.removeFromPlaylist(destination.id, fixtures.last()) }
        awaitIds(listOf(fixtures.first().id))
        val oldNotice = model.library.value.messageId
        compose.runOnUiThread { model.removeFromPlaylist(destination.id, fixtures.first()) }
        awaitIds(emptyList())
        val latestNotice = model.library.value.messageId
        assertNotEquals(oldNotice, latestNotice)
        compose.runOnUiThread { model.dismissMessage(oldNotice); model.undoPlaylistChange(oldNotice) }
        compose.waitForIdle()
        assertEquals(latestNotice, model.library.value.messageId)
        assertTrue(model.library.value.messageCanUndo)
        compose.onNodeWithText("Undo").performClick()
        awaitIds(listOf(fixtures.first().id))

        compose.onNodeWithContentDescription("Delete playlist").performClick()
        compose.onNodeWithText("Delete", substring = false).performClick()
        compose.waitUntil(5_000) { model.library.value.playlists.none { it.id == destination.id } }
        compose.onNodeWithText("Undo").performClick()
        awaitIds(listOf(fixtures.first().id))
        assertEquals(listOf(existing.id, destination.id), LibraryStore(context).playlists.take(2).map { it.id })

        compose.onNode(hasText("Library") and hasClickAction()).performClick()
        openPicker()
        compose.onNodeWithText("New playlist").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("  Created from track  ")
        compose.activityRule.scenario.recreate()
        compose.onNode(hasSetTextAction()).assertTextContains("Created from track", substring = true)
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntil(5_000) { model.library.value.playlists.any { it.name == "Created from track" } }
        val created = LibraryStore(context).playlists.filter { it.name == "Created from track" }
        assertEquals(1, created.size)
        assertEquals(listOf(fixtures.first().id), created.single().trackIds)
        assertTrue("Collection edits never create a playback queue", model.player.state.value.queueSource.isEmpty())
        android.util.Log.i("LunaRuntimeAcceptance", "collections: picker search/membership and selected track survive recreation; duplicate add is truthful; removed track and deleted playlist restore position/order; stale notice/Undo cannot consume a newer edit; new-playlist draft and original track survive recreation/IME submit; no playback mutation")
    }

    private fun openPicker() {
        compose.onNodeWithContentDescription("Options for First track").performClick()
        compose.onNodeWithText("Add to playlist").performClick()
        compose.onNodeWithTag("Playlist picker").assertIsDisplayed()
    }
    private fun rotatePicker(orientation: Int, configuration: Int, pickerOpen: Boolean = true) {
        compose.runOnUiThread { compose.activity.requestedOrientation = orientation }
        compose.waitUntil(15_000) {
            compose.activity.resources.configuration.orientation == configuration &&
                (!pickerOpen || compose.onAllNodesWithTag("Playlist picker").fetchSemanticsNodes().isNotEmpty())
        }
        compose.waitForIdle()
    }
    private fun awaitIds(ids: List<String>) {
        compose.waitUntil(5_000) { model.library.value.playlists.firstOrNull { it.id == destination.id }?.trackIds == ids }
    }
}
