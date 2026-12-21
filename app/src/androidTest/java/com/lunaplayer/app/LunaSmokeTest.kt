package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import java.io.File
import androidx.compose.ui.test.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.playback.PlaybackService
import com.lunaplayer.app.playback.PlaybackOptions
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** End-to-end checks against the real activity, test-only PCM files and playback service. */
@RunWith(AndroidJUnit4::class)
class LunaSmokeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            // This outer rule runs before ActivityScenario creates the ViewModel.
            resetTestLibrary()
            LibraryStore(context).saveImportedTracks(AudioFixtures.tracks(context))
        }

        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }

    @get:Rule
    val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @After
    fun stopPlaybackAfterEachTest() {
        // Cleanup may run after a failed UI assertion, so it cannot rely on the current screen.
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[LunaViewModel::class.java].player.clearQueue()
        }
        compose.waitForIdle()
    }

    @Test
    fun horizontalTrackSwipesKeepNativePlaybackAdvancing() {
        awaitLibrary()
        val model = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        compose.runOnUiThread {
            model.settings(model.library.value.settings.copy(playerGestures = true))
            model.player.setPlaybackOptions(PlaybackOptions(previousRestartsTrack = false))
            model.player.setShuffle(false)
        }
        compose.onNodeWithText("First track").performClick()
        compose.waitUntil(15_000) {
            val state = model.player.state.value
            state.currentTrack?.id == "test:0" && state.isPlaying && state.positionMs > 200
        }
        val recoveries = model.player.state.value.engineRecoveries
        val underruns = model.player.state.value.audioUnderruns
        val artwork = compose.onNodeWithTag("player-artwork")
        val motion = compose.onNodeWithTag("player-artwork-motion", useUnmergedTree = true)
        val initial = motion.fetchSemanticsNode().boundsInRoot
        artwork.performTouchInput { down(center); moveBy(Offset(-initial.width * .12f, 0f), delayMillis = 150) }
        compose.waitForIdle()
        assertTrue("Artwork visibly follows a held horizontal drag",
            motion.fetchSemanticsNode().boundsInRoot.right < initial.right - 8f)
        artwork.performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals("Cancelled drag returns to the selected cover", initial.right,
            motion.fetchSemanticsNode().boundsInRoot.right, 1f)
        assertEquals("test:0", model.player.state.value.currentTrack?.id)
        repeat(2) {
            compose.onNodeWithTag("player-artwork").performTouchInput { swipeLeft(durationMillis = 350) }
            compose.waitUntil(15_000) {
                val state = model.player.state.value
                state.currentTrack?.id == "test:1" && state.isPlaying && state.positionMs > 200
            }
            compose.onNodeWithContentDescription("Open track: Second track").assertIsDisplayed()
            val nextPosition = model.player.state.value.positionMs
            compose.waitUntil(5_000) { model.player.state.value.positionMs > nextPosition + 300 }
            compose.onNodeWithTag("player-artwork").performTouchInput { swipeRight(durationMillis = 350) }
            compose.waitUntil(15_000) {
                val state = model.player.state.value
                state.currentTrack?.id == "test:0" && state.isPlaying && state.positionMs > 200
            }
            compose.onNodeWithContentDescription("Open track: First track").assertIsDisplayed()
            val previousPosition = model.player.state.value.positionMs
            compose.waitUntil(5_000) { model.player.state.value.positionMs > previousPosition + 300 }
            assertEquals(null, model.player.state.value.error)
        }
        assertEquals("Swiping must not trigger hidden engine recovery", recoveries, model.player.state.value.engineRecoveries)
        assertEquals("Swiping must not underrun the native audio output", underruns, model.player.state.value.audioUnderruns)
    }

    @Test
    fun artworkCornersFadeOnPhysicalTapAndReturnWithoutBlockingSwipes() {
        awaitLibrary()
        compose.onNodeWithText("First track").performClick()
        waitFor(hasContentDescription("Pause"))
        compose.onNodeWithContentDescription("Pause").performClick()
        val model = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        val corners = listOf("Open queue", "Player options", "Favorite", "Add to playlist")
        corners.forEach { compose.onNodeWithContentDescription(it).assertIsDisplayed() }
        val art = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        val favorite = compose.onNodeWithContentDescription("Favorite").fetchSemanticsNode().boundsInRoot
        val playlist = compose.onNodeWithContentDescription("Add to playlist").fetchSemanticsNode().boundsInRoot
        assertTrue("Favorite sits in the action row below the artwork", favorite.top >= art.bottom)
        assertTrue("Playlist action shares the same row", kotlin.math.abs(playlist.top - favorite.top) < 2f)
        compose.onNodeWithTag("player-artwork").performTouchInput { click(center) }
        compose.waitUntil(2_500) { compose.onAllNodesWithContentDescription("Favorite").fetchSemanticsNodes().isEmpty() }
        corners.forEach { compose.onNodeWithContentDescription(it).assertDoesNotExist() }
        compose.onNodeWithTag("player-artwork").performTouchInput { click(center) }
        waitFor(hasContentDescription("Favorite"))
        corners.forEach { compose.onNodeWithContentDescription(it).assertIsDisplayed() }
        compose.onNodeWithTag("player-artwork").performTouchInput { click(center) }
        compose.waitUntil(2_500) { compose.onAllNodesWithContentDescription("Favorite").fetchSemanticsNodes().isEmpty() }
        compose.waitUntil(6_000) { compose.onAllNodesWithContentDescription("Favorite").fetchSemanticsNodes().isNotEmpty() }
        val initial = model.player.state.value.currentTrack?.id
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeLeft() }
        compose.waitUntil(15_000) { model.player.state.value.currentTrack?.id != initial }
        compose.onNodeWithContentDescription("Favorite").assertIsDisplayed()
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeRight() }
        compose.waitUntil(15_000) { model.player.state.value.currentTrack?.id == initial }
        compose.onNodeWithContentDescription("Player options").assertIsDisplayed()
    }

    @Test
    fun selectedAudioCanPlayPauseFavoriteAndInspectSourceProperties() {
        awaitLibrary()
        compose.onNodeWithText("First track").performClick()

        waitFor(hasContentDescription("Pause"))
        compose.onNodeWithContentDescription("Pause").performClick()
        waitFor(hasContentDescription("Play"))
        compose.onNodeWithContentDescription("Play").assertIsDisplayed()
        compose.onNodeWithText("First track").assertExists()

        compose.onNodeWithContentDescription("Favorite").performClick()
        compose.waitUntil(15_000) { "test:0" in LibraryStore(context).favorites }
        assertTrue("Favorite should be persisted", "test:0" in LibraryStore(context).favorites)

        compose.onNodeWithContentDescription("Player options").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action details"))
        compose.onNodeWithTag("Track action details").performClick()
        compose.onNodeWithText("Track information").assertIsDisplayed()
        val surface = compose.onNodeWithTag("track-information-surface").fetchSemanticsNode().boundsInWindow
        val activityHeight = compose.activity.window.decorView.height.toFloat()
        assertTrue("Info surface must cover the full application window: $surface vs $activityHeight", surface.bottom >= activityHeight - 2f)
        val sourceDetails = runBlocking {
            LibraryRepository(context).details(LibraryStore(context).importedTracks.first())
        }
        assertTrue("Source details: ${sourceDetails.values}", "Sample rate" to "8000 Hz" in sourceDetails.values)
        waitFor(hasContentDescription("Copy track information") and isEnabled())
        val details = compose.onNodeWithTag("track-details-list")
        for (section in listOf("Audio properties", "File & location")) {
            details.performScrollToNode(hasText(section) and hasClickAction())
            compose.onNode(hasText(section) and hasClickAction()).performClick()
        }
        for (value in listOf("8000 Hz", "1 · Mono", "16 bit PCM", "audio-fixture-0.wav")) {
            // A filename is also a substring of the URI shown farther down the sheet.
            val matcher = hasText(value)
            details.performScrollToNode(matcher)
            compose.onNode(matcher).assertIsDisplayed()
        }
        val uri = LibraryStore(context).importedTracks.first().uri
        details.performScrollToNode(hasText(uri))
        repeat(3) { details.performTouchInput { swipeUp(durationMillis = 150) } }
        compose.waitForIdle()
        val bottom = compose.onNodeWithText(uri).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        android.os.SystemClock.sleep(400)
        compose.waitForIdle()
        assertEquals("Details should settle after reaching the bottom", bottom,
            compose.onNodeWithText(uri).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun playlistCreatedFromTrackMenuKeepsAddedTracksAndSupportsRemoval() {
        awaitLibrary()
        compose.onNodeWithContentDescription("Options for First track").performClick()
        compose.onNodeWithText("Add to playlist").performClick()
        compose.onNodeWithText("New playlist").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Night shift")
        compose.onNodeWithText("Save").performClick()

        compose.onNodeWithContentDescription("Options for Second track").performClick()
        compose.onNodeWithText("Add to playlist").performClick()
        compose.onNodeWithText("Night shift").performClick()

        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Night shift").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Night shift").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("First track").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("First track").assertIsDisplayed()
        compose.onNodeWithText("Second track").assertIsDisplayed()
        compose.onNodeWithText("2 tracks · 1:00").assertExists()

        compose.onNodeWithContentDescription("Options for Second track").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action remove-playlist"))
        compose.onNodeWithTag("Track action remove-playlist").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Second track").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("First track").assertIsDisplayed()
        val savedPlaylist = LibraryStore(context).playlists.single()
        assertEquals("Night shift", savedPlaylist.name)
        assertEquals(listOf("test:0"), savedPlaylist.trackIds)
    }

    @Test
    fun appearanceChoicesSurviveActivityRecreation() {
        awaitLibrary()
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithText("List").performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNode(hasText("Settings") and hasClickAction()).performClick()
        compose.onNodeWithText("Appearance").performClick()
        compose.onNodeWithText("Interface", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Light").performClick().assertIsSelected()
        compose.onNodeWithText("Background", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Theme color").performClick()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("Theme color").assertIsSelected()
        compose.onNodeWithText("Interface", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Light").assertIsSelected()
        val saved = LibraryStore(context).settings
        assertEquals("light", saved.theme)
        assertEquals("list", saved.libraryViews["Tracks"])
        assertEquals("solid", saved.appearance.background)
        assertFalse(saved.artworkBackground)
    }

    @Test
    fun searchBackAndLibraryViewsPreserveNavigation() {
        awaitLibrary()
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("First")
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Options for Second track").fetchSemanticsNodes().isEmpty() }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Options for Second track").fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        for (mode in listOf("Grid", "Detailed list", "List", "Compact list")) {
            compose.onNodeWithContentDescription("List options").performClick()
            compose.onNodeWithText(mode).performClick()
            compose.onNodeWithText("Done").performClick()
            compose.onNodeWithContentDescription("Options for First track").assertIsDisplayed()
        }
        compose.onNode(hasText("Settings") and hasClickAction()).performClick()
        compose.onNodeWithText("Library & scanning", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("Scan folders and exclusions").performScrollTo().performClick()
        compose.onNodeWithTag("scan-rules-list").performScrollToNode(hasText("Excluded filename regex"))
        compose.onNode(hasSetTextAction() and hasText("Excluded filename regex")).performTextInput("[")
        compose.onNodeWithText("Save & scan").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close scan rules").performClick()
    }

    @Test
    fun playerLinksAndSwipeKeepBackHistory() {
        awaitLibrary()
        compose.onNode(hasText("Settings", substring = false) and hasClickAction()).performClick()
        waitFor(hasText("Library & scanning", substring = false))
        compose.onNode(hasText("Library", substring = false) and hasClickAction()).performClick()
        waitFor(hasContentDescription("Search library"))
        compose.onNodeWithText("First track").performClick()
        waitFor(hasContentDescription("Pause"))
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.onNodeWithContentDescription("Open artist: Test artist").performClick()
        compose.onNodeWithContentDescription("Back to player").assertIsDisplayed()
        compose.onNodeWithContentDescription("Options for Second track").assertIsDisplayed()
        // Search consumes Back first, then the contextual library visit returns to Player.
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("First")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithTag("player-layout").assertDoesNotExist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("player-layout").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open album: Test album").performClick()
        compose.onNodeWithContentDescription("Back to player").performClick()
        compose.onNodeWithTag("player-layout").assertIsDisplayed()
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeDown() }
        compose.onNodeWithContentDescription("Search library").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor(hasText("Library & scanning", substring = false))
        compose.onNodeWithTag("player-layout").assertDoesNotExist()
    }

    @Test
    fun darkPlayerEntryKeepsLightStatusIconsThroughoutColdAndWarmArtworkLoads() {
        awaitLibrary()
        val vm = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        for (mode in listOf("solid", "artwork", "blurred")) {
            compose.runOnUiThread {
                vm.settings(vm.library.value.settings.copy(theme = "dark", artworkBackground = true,
                    animateArtworkBackground = false, appearance = vm.library.value.settings.appearance.copy(background = mode)))
            }
            compose.waitForIdle()
            val samples = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
            var monitor = true
            val callback = object : android.view.Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (!monitor) return
                    samples += WindowCompat.getInsetsController(compose.activity.window,
                        compose.activity.window.decorView).isAppearanceLightStatusBars
                    android.view.Choreographer.getInstance().postFrameCallback(this)
                }
            }
            compose.runOnUiThread { android.view.Choreographer.getInstance().postFrameCallback(callback) }
            try {
                repeat(2) {
                    compose.onNode(hasText("First track", substring = false) and
                        hasAnyDescendant(hasContentDescription("Options for First track", substring = false))).performClick()
                    waitFor(hasTestTag("player-layout"))
                    android.os.SystemClock.sleep(750)
                    compose.onNode(hasContentDescription("Library", substring = false) and hasClickAction()).performClick()
                    waitFor(hasContentDescription("Search library"))
                    android.os.SystemClock.sleep(250)
                }
                assertTrue("Frames were sampled for $mode", samples.size > 10)
                assertFalse("Dark $mode entry/exit must never render black status icons (${samples.count { it }}/${samples.size})",
                    samples.any { it })
                android.util.Log.i("LunaRuntimeAcceptance", "status-bar $mode: ${samples.size} frames across cold/warm player entry and exit, no dark-icon frames")
            } finally {
                compose.runOnUiThread {
                    monitor = false
                    android.view.Choreographer.getInstance().removeFrameCallback(callback)
                }
            }
        }
    }

    @Test
    fun statusBarSharesArtworkAndRestoresNeutralTheme() {
        awaitLibrary()
        val vm = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        compose.runOnUiThread { vm.settings(vm.library.value.settings.copy(theme = "dark", animateArtworkBackground = false)) }
        compose.onNodeWithText("First track").performClick()
        waitFor(hasContentDescription("Pause"))
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.waitUntil(15_000) {
            var darkIcons = false
            compose.runOnUiThread { darkIcons = WindowCompat.getInsetsController(compose.activity.window,
                compose.activity.window.decorView).isAppearanceLightStatusBars }
            darkIcons
        }
        // Sample actual system-bar pixels, not a Compose-only capture that excludes the window.
        android.os.SystemClock.sleep(550)
        val artworkPixel = statusBarPixel()
        val channels = listOf(android.graphics.Color.red(artworkPixel), android.graphics.Color.green(artworkPixel),
            android.graphics.Color.blue(artworkPixel))
        assertTrue("Status bar must contain the cover color: $channels", channels.max() - channels.min() > 20)

        compose.onNodeWithTag("player-artwork").performTouchInput { swipeDown() }
        waitFor(hasContentDescription("Search library"))
        compose.runOnUiThread {
            assertFalse(WindowCompat.getInsetsController(compose.activity.window,
                compose.activity.window.decorView).isAppearanceLightStatusBars)
        }
        assertNeutralStatusBar(20)
        compose.onNodeWithContentDescription("Open player", substring = false).performClick()
        waitFor(hasTestTag("player-layout"))
        compose.runOnUiThread { vm.settings(vm.library.value.settings.copy(artworkBackground = false)) }
        assertNeutralStatusBar(20)
        compose.runOnUiThread { vm.settings(vm.library.value.settings.copy(theme = "light")) }
        assertNeutralStatusBar(250)
        compose.runOnUiThread {
            assertTrue(WindowCompat.getInsetsController(compose.activity.window,
                compose.activity.window.decorView).isAppearanceLightStatusBars)
        }
    }

    private fun statusBarPixel(): Int {
        var top = 0
        compose.runOnUiThread {
            top = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
        }
        assertTrue("Test device must expose its status bar", top > 0)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        return try { bitmap.getPixel(bitmap.width / 2, top / 2) } finally { bitmap.recycle() }
    }

    private fun assertNeutralStatusBar(expected: Int) {
        compose.waitForIdle()
        android.os.SystemClock.sleep(550)
        val pixel = statusBarPixel()
        for (channel in listOf(android.graphics.Color.red(pixel), android.graphics.Color.green(pixel), android.graphics.Color.blue(pixel))) {
            assertEquals("Neutral status bar", expected.toFloat(), channel.toFloat(), 2f)
        }
    }

    @Test
    fun titleOpensAllTracksAndListeningListsStaySeparateFromEditablePlaylists() {
        awaitLibrary()
        compose.onNodeWithText("Second track").performClick()
        waitFor(hasContentDescription("Pause"))
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.onNodeWithContentDescription("Open track: Second track").performClick()
        compose.onNodeWithContentDescription("Options for Second track").assertIsDisplayed()
        compose.onNode(hasText("Tracks") and hasClickAction()).assertIsSelected()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("player-layout").assertIsDisplayed()
        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        waitFor(hasText("Never played"))
        for (name in listOf("Most played", "Recently played", "Never played")) compose.onNodeWithText(name).assertIsDisplayed()
        compose.onNodeWithText("Never played").performClick()
        compose.onNodeWithContentDescription("Options for Second track").assertIsDisplayed()
        compose.onNodeWithContentDescription("Rename playlist").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete playlist").assertDoesNotExist()
        compose.onNodeWithContentDescription("Options for Second track").performClick()
        compose.onNodeWithText("Remove from playlist").assertDoesNotExist()
    }

    private fun awaitLibrary() {
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithContentDescription("Options for First track").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, LibraryStore(context).importedTracks.size)
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.waitForIdle()
            compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
