package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.LibraryPresentation
import com.lunaplayer.app.data.LibraryTapAction
import com.lunaplayer.app.data.LibraryMetadataField
import com.lunaplayer.app.data.LibraryTitleSource
import com.lunaplayer.app.data.libraryPresentationFor
import com.lunaplayer.app.data.withPlayerPreset
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Real activity, persisted settings and Android decoding; no external music or services. */
@RunWith(AndroidJUnit4::class)
class AppearanceRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            LibraryStore(context).saveImportedTracks(AudioFixtures.tracks(context))
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun editorPresetsAndNavigationPersistAndLeaveAPlayerEscape() {
        awaitLibrary()
        compose.onNodeWithText("First track").performClick()
        await(hasContentDescription("Pause"))
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.onNodeWithContentDescription("Player options").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action customize"))
        compose.onNodeWithTag("Track action customize").performClick()
        await(hasText("Presets"))
        compose.onNodeWithText("Presets").performClick()
        compose.onNodeWithContentDescription("Details preset").performClick()
        compose.onNodeWithText("Interface", substring = false).performScrollTo().performClick()
        compose.onNodeWithContentDescription("System accent").performScrollTo().performClick()
        compose.waitUntil(5_000) { LibraryStore(context).settings.appearance.accent == "system" }
        compose.onNodeWithContentDescription("System accent").assertIsSelected()
        compose.onNodeWithContentDescription("Mint accent").performClick()
        compose.onNodeWithText("Navigation", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Show labels", substring = false).performClick()
        compose.onNodeWithText("Hide on player", substring = false).performClick()
        list().performScrollToNode(hasContentDescription("Show Playlists"))
        compose.onNodeWithContentDescription("Show Playlists").performClick()
        compose.onNodeWithContentDescription("Move Player earlier").performClick()
        list().performScrollToNode(hasContentDescription("Open app to"))
        compose.onNodeWithContentDescription("Open app to").performClick()
        compose.onAllNodesWithText("Settings", substring = false).filter(hasClickAction()).onLast().performClick()
        compose.waitUntil(10_000) {
            LibraryStore(context).settings.appearance.let { a ->
                a.accent == "mint" && a.player.metadata == "separate" && !a.navigation.showLabels && a.navigation.hideOnPlayer &&
                    a.navigation.destinations.first() == "Player" && "Playlists" !in a.navigation.destinations && a.navigation.startDestination == "Settings"
            }
        }
        val expected = LibraryStore(context).settings.appearance
        compose.activityRule.scenario.recreate()
        await(hasText("Presets"))
        compose.onNodeWithText("Navigation", substring = false).performScrollTo().performClick()
        list().performScrollToNode(hasText("Hide on player"))
        compose.onNodeWithText("Hide on player").assertIsOn()
        compose.onNodeWithText("Show labels").assertIsOff()
        assertEquals(expected, model.library.value.settings.appearance)

        // Returning to the player with its dock hidden must retain an escape to customization.
        compose.onNodeWithContentDescription("Back", substring = false).performClick()
        await(hasTestTag("player-layout"))
        compose.onNode(hasContentDescription("Settings") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Player options").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action customize"))
        compose.onNodeWithTag("Track action customize").performClick()
        await(hasText("Presets"))
        assertEquals(expected, LibraryStore(context).settings.appearance)
        compose.runOnUiThread { model.player.clearQueue() }
        compose.activityRule.scenario.close()

        // A new activity (not a configuration recreation) honors the persisted launch destination.
        ActivityScenario.launch(MainActivity::class.java).use { fresh ->
            await(hasText("Appearance"))
            compose.onNode(hasContentDescription("Settings") and hasClickAction()).assertIsSelected()
            compose.onNode(hasContentDescription("Playlists") and hasClickAction()).assertDoesNotExist()
            val player = compose.onNode(hasContentDescription("Player") and hasClickAction()).fetchSemanticsNode().boundsInRoot
            val library = compose.onNode(hasContentDescription("Library") and hasClickAction()).fetchSemanticsNode().boundsInRoot
            assertTrue("Reordered destinations render in saved order", player.left < library.left)
            fresh.onActivity { ViewModelProvider(it)[LunaViewModel::class.java].player.clearQueue() }
        }
    }

    @Test fun styleChangesKeepNativePlaybackAdvancing() {
        awaitLibrary()
        val vm = model
        compose.onNodeWithText("First track").performClick()
        compose.waitUntil(15_000) { vm.player.state.value.isPlaying && vm.player.state.value.positionMs > 400 }
        compose.runOnUiThread { vm.player.cycleRepeat() }
        compose.waitUntil(5_000) { vm.player.state.value.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ALL }
        compose.runOnUiThread { vm.player.cycleRepeat() }
        compose.waitUntil(5_000) { vm.player.state.value.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE }
        val underruns = vm.player.state.value.audioUnderruns
        val recoveries = vm.player.state.value.engineRecoveries
        try {
            for (id in listOf("balanced", "artwork", "details")) {
                compose.runOnUiThread {
                    val current = vm.library.value.settings
                    val appearance = current.appearance.withPlayerPreset(id)
                    vm.settings(current.copy(appearance = appearance, artworkBackground = appearance.background != "solid", animateArtworkBackground = false))
                }
                assertNativeClockAdvances(vm)
            }
            compose.runOnUiThread {
                val current = vm.library.value.settings
                vm.settings(current.copy(appearance = current.appearance.copy(background = "blurred", backgroundDim = .35f,
                    backgroundBlur = 32, accent = "violet", player = current.appearance.player.copy(artworkScale = .82f)),
                    artworkBackground = true, theme = "light"))
            }
            assertNativeClockAdvances(vm)
            compose.runOnUiThread {
                assertFalse("Artwork uses a dark player palette even with a light app theme, so system navigation icons must be light",
                    WindowCompat.getInsetsController(compose.activity.window, compose.activity.window.decorView).isAppearanceLightNavigationBars)
            }
            compose.onNodeWithContentDescription("Player options").performClick()
            compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action customize"))
            compose.onNodeWithTag("Track action customize").performClick()
            await(hasText("Presets"))
            compose.onNodeWithText("Background", substring = false).performScrollTo().performClick()
            assertNativeClockAdvances(vm)
            compose.onNodeWithContentDescription("Back", substring = false).performClick()
            await(hasTestTag("player-layout"))
            compose.onNode(hasContentDescription("Library") and hasClickAction()).performClick()
            await(hasContentDescription("Search library"))
            assertNativeClockAdvances(vm)
            assertEquals("Style changes must not recover the audio engine", recoveries, vm.player.state.value.engineRecoveries)
            assertEquals("Style changes must not underrun Android output", underruns, vm.player.state.value.audioUnderruns)
            assertNull(vm.player.state.value.error)
            android.util.Log.i("LunaRuntimeAcceptance", "appearance styles: generated PCM fixtures; native clock advanced across presets, blurred artwork and editor; " +
                "underruns=${vm.player.state.value.audioUnderruns}, recoveries=${vm.player.state.value.engineRecoveries}, " +
                "baselineUnderruns=$underruns, baselineRecoveries=$recoveries, lightThemeArtworkNavigationIcons=light")
        } finally { compose.runOnUiThread { vm.player.clearQueue() } }
    }

    @Test fun libraryTapPolicyAppendsToNativeQueueAndViewOptionsStayIndependent() {
        awaitLibrary()
        val vm = model
        val first = vm.library.value.tracks.first { it.id == "test:0" }
        compose.runOnUiThread { vm.player.play(listOf(first)) }
        compose.waitUntil(15_000) { vm.player.state.value.let { it.isPlaying && it.currentTrack?.id == first.id && it.queue.size == 1 && it.positionMs > 300 } }
        try {
            compose.onNodeWithContentDescription("List options").performClick()
            compose.onNodeWithText("Custom fields").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithContentDescription("Remove Album field").performScrollTo().performClick()
            compose.onNodeWithText("Show audio format").performScrollTo().assertIsOn().performClick()
            compose.onNodeWithTag("Add metadata DISC_TRACK").performScrollTo().performClick()
            compose.onNodeWithText("Title", substring = false).performScrollTo().performClick()
            compose.onNodeWithText("Descending", substring = false).performScrollTo().performClick()
            compose.onNodeWithText("Add to queue", substring = false).performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithText("Done", substring = false).performClick()
            compose.onNodeWithText("Second track", substring = false).performClick()
            compose.waitUntil(10_000) { vm.player.state.value.queue.map { it.id } == listOf("test:0", "test:1") }
            assertEquals("Enqueue leaves the current song selected", "test:0", vm.player.state.value.currentTrack?.id)
            assertTrue("Enqueue leaves playback running", vm.player.state.value.isPlaying)
            compose.onNodeWithContentDescription("Search library").assertIsDisplayed()
            compose.onNodeWithTag("player-layout").assertDoesNotExist()
            assertNativeClockAdvances(vm)
            val enqueued = vm.player.state.value
            android.util.Log.i("LunaRuntimeAcceptance", "library enqueue: generated PCM fixtures; queue=${enqueued.queue.map { it.id }}, " +
                "current=${enqueued.currentTrack?.id}, playing=${enqueued.isPlaying}, nativePositionMs=${enqueued.positionMs}, " +
                "underruns=${enqueued.audioUnderruns}, recoveries=${enqueued.engineRecoveries}, stayedInLibrary=true")
            val firstRow = compose.onNodeWithContentDescription("Options for First track").fetchSemanticsNode().boundsInRoot
            val secondRow = compose.onNodeWithContentDescription("Options for Second track").fetchSemanticsNode().boundsInRoot
            assertTrue("Descending title order changes the rendered rows", secondRow.top < firstRow.top)
            val expectedTracks = LibraryPresentation(showFormat = false,
                metadataFields = listOf(LibraryMetadataField.ARTIST, LibraryMetadataField.YEAR, LibraryMetadataField.DISC_TRACK),
                sort = "title", descending = true, tapAction = LibraryTapAction.ENQUEUE)
            compose.waitUntil(10_000) { LibraryStore(context).settings.libraryPresentationFor("Tracks") == expectedTracks }

            compose.onNode(hasText("Albums", substring = false) and hasClickAction()).performClick()
            compose.onNodeWithContentDescription("List options").performClick()
            compose.onNodeWithText("Grid", substring = false).assertIsSelected()
            compose.onNodeWithText("Default order", substring = false).performScrollTo().assertIsSelected()
            compose.onNodeWithText("Show artwork").performScrollTo().assertIsOn()
            compose.onNodeWithText("Show album", substring = false).assertDoesNotExist()
            assertEquals("Tracks choices do not leak into Albums", LibraryPresentation(), vm.library.value.settings.libraryPresentationFor("Albums"))
            compose.onNodeWithText("Name", substring = false).performScrollTo().performClick()
            compose.onNodeWithText("Descending", substring = false).performScrollTo().performClick()
            compose.onNodeWithText("Done", substring = false).performClick()
            compose.waitUntil(10_000) { LibraryStore(context).settings.libraryPresentationFor("Albums").let { it.sort == "title" && it.descending == true } }
            compose.activityRule.scenario.recreate()
            await(hasContentDescription("List options"))
            compose.onNodeWithContentDescription("List options").performClick()
            compose.onNodeWithText("Name", substring = false).performScrollTo().assertIsSelected()
            compose.onNodeWithText("Descending", substring = false).performScrollTo().assertIsSelected()
            compose.onNodeWithText("Done", substring = false).performClick()
            compose.onNode(hasText("Tracks", substring = false) and hasClickAction()).performClick()
            compose.onNodeWithContentDescription("List options").performClick()
            compose.onNodeWithText("Custom fields").performScrollTo().assertIsSelected()
            compose.onNodeWithContentDescription("Remove Album field").assertDoesNotExist()
            compose.onNodeWithText("Show audio format").performScrollTo().assertIsOff()
            compose.onNodeWithContentDescription("Remove Disc / track number field").performScrollTo().assertExists()
            compose.onNodeWithText("Title", substring = false).performScrollTo().assertIsSelected()
            compose.onNodeWithText("Descending", substring = false).performScrollTo().assertIsSelected()
            compose.onNodeWithText("Add to queue", substring = false).performScrollTo().assertIsSelected()
            assertEquals(expectedTracks, LibraryStore(context).settings.libraryPresentationFor("Tracks"))
            compose.onNodeWithText("Done", substring = false).performClick()
            android.util.Log.i("LunaRuntimeAcceptance", "library view persistence: Tracks metadata/title descending/enqueue and independent Albums name descending survived activity recreation")
        } finally { compose.runOnUiThread { vm.player.clearQueue() } }
    }

    @Test fun filenameAndOrderedMetadataPreviewPersistAndResetOnlyTheirList() {
        awaitLibrary()
        val vm = model
        val first = vm.library.value.tracks.first { it.id == "test:0" }
        val albumChoices = LibraryPresentation(showArtwork = false, sort = "count")
        compose.runOnUiThread {
            vm.settings(vm.library.value.settings.copy(libraryPresentation = mapOf("Albums" to albumChoices)))
        }
        compose.waitUntil(10_000) { vm.library.value.settings.libraryPresentationFor("Albums") == albumChoices }
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithTag("List title FILE_NAME").performScrollTo().performClick()
        compose.onNodeWithText("Custom fields", substring = false).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Remove Album field").performScrollTo().performClick()
        compose.onNodeWithTag("Add metadata FOLDER").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Move Folder earlier").performScrollTo().performClick()
        compose.onNodeWithTag("List presentation preview").performScrollTo()
        compose.onNodeWithText("03 - Northern lights.flac", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Mira Sol · After hours · 2025", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Show duration", substring = false).performScrollTo().performClick().assertIsOff()
        compose.onNodeWithTag("List sort filename").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Titles only", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Done", substring = false).performClick()
        compose.onNodeWithText(first.fileName, substring = false).assertIsDisplayed()
        compose.onNodeWithText(first.artist, substring = true).assertDoesNotExist()
        val expected = LibraryPresentation(titleSource = LibraryTitleSource.FILE_NAME,
            metadataFields = listOf(LibraryMetadataField.ARTIST, LibraryMetadataField.FOLDER, LibraryMetadataField.YEAR),
            titlesOnly = true, showDuration = false, sort = "filename", descending = false)
        compose.waitUntil(10_000) { LibraryStore(context).settings.libraryPresentationFor("Tracks") == expected }
        compose.activityRule.scenario.recreate()
        await(hasContentDescription("List options"))
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithTag("List title FILE_NAME").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Titles only", substring = false).performScrollTo().assertIsSelected()
        compose.onNodeWithText("Custom fields", substring = false).performClick()
        compose.onNodeWithText("2. Folder", substring = false).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Show duration", substring = false).performScrollTo().assertIsOff()
        compose.onNodeWithText("Reset this view", substring = false).performScrollTo().performClick()
        compose.waitUntil(10_000) { LibraryStore(context).settings.libraryPresentationFor("Tracks") == LibraryPresentation() }
        assertEquals("Reset leaves the Albums category intact", albumChoices, LibraryStore(context).settings.libraryPresentationFor("Albums"))
        compose.onNodeWithText("Done", substring = false).performClick()
        compose.onNodeWithText(first.title, substring = false).assertIsDisplayed()
    }

    private fun assertNativeClockAdvances(vm: LunaViewModel) {
        val before = vm.player.state.value
        val duration = before.durationMs.coerceAtLeast(1)
        compose.waitUntil(5_000) {
            val state = vm.player.state.value
            val delta = (state.positionMs - before.positionMs + duration) % duration
            state.isPlaying && state.currentTrack?.id == before.currentTrack?.id && delta in 250..(duration / 2)
        }
        assertNull(vm.player.state.value.error)
    }

    private fun list() = compose.onNodeWithTag("Appearance settings")
    private fun awaitLibrary() = await(hasContentDescription("Options for First track"))
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }
}
