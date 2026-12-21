package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.NavigationAppearance
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Catalog stress here means 560 synthetic records referencing two real PCM files, not 560 songs. */
@RunWith(AndroidJUnit4::class)
class CustomizationRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private val symbols = listOf('#') + ('A'..'Z') + '*'
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            val audio = AudioFixtures.tracks(context)
            val titles = List(10) { "! Punctuation ${number(it)}" } + List(10) { "7 Number ${number(it)}" } +
                ('A'..'Z').flatMap { letter -> List(20) { "$letter track ${number(it)}" } } +
                listOf("Éclair", "Ωμέγα", "東京", "🎵").flatMap { prefix -> List(5) { "$prefix special ${number(it)}" } }
            val records = titles.mapIndexed { index, title ->
                audio[index % audio.size].copy(id = "customization:$index", title = title,
                    artist = "UI validation", album = "Synthetic catalog", trackNumber = index + 1)
            }
            check(records.size == 560 && records.map { it.uri }.toSet().size == 2)
            LibraryStore(context).saveImportedTracks(records)
        }

        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun miniPlayerPreviewAndChoicesPersistThroughRecreation() {
        awaitLibrary()
        val vm = model
        val selected = vm.library.value.tracks.first { it.title == "A track 000" }
        compose.runOnUiThread { vm.player.play(listOf(selected)) }
        compose.waitUntil(15_000) { vm.player.state.value.let { it.isPlaying && it.currentTrack?.id == selected.id && it.positionMs > 250 } }
        compose.runOnUiThread { vm.player.togglePlayPause() }
        compose.waitUntil(5_000) { !vm.player.state.value.isPlaying }
        try {
            openAppearance()
            editorTab("Mini player")
            compose.onNodeWithContentDescription("Mini player preview").assertIsDisplayed()
            editorClick(hasText("Comfortable", substring = false))
            editorClick(hasContentDescription("Secondary text"))
            compose.onNodeWithText("Artist and album", substring = false).performClick()
            editorClick(hasText("Accent tint", substring = false))
            editorClick(hasText("Below text", substring = false))
            editorClick(hasContentDescription("Show Next track"))
            editorClick(hasContentDescription("Show Favorite"))
            editorClick(hasContentDescription("Show Previous track"))
            repeat(2) { editorClick(hasContentDescription("Move Previous track earlier")) }
            editorClick(hasText("Top edge", substring = false))

            val expected = NavigationAppearance(miniPlayerLayout = "comfortable", miniPlayerMetadata = "combined",
                miniPlayerBackground = "accent", miniPlayerControlsPlacement = "below",
                miniPlayerControls = listOf("previous", "play", "favorite"), miniPlayerProgressPlacement = "top")
            compose.waitUntil(10_000) { LibraryStore(context).settings.appearance.navigation == expected }
            assertEquals(expected, vm.library.value.settings.appearance.navigation)
            editorList().performScrollToNode(hasText("Button placement", substring = false))
            compose.activityRule.scenario.recreate()
            await(hasContentDescription("Mini player preview"))
            assertEquals(expected, model.library.value.settings.appearance.navigation)
            assertEquals(expected, LibraryStore(context).settings.appearance.navigation)
            editorList().performScrollToNode(hasText("Below text", substring = false))
            compose.onNodeWithText("Below text", substring = false).assertIsSelected()
            compose.onNodeWithContentDescription("Back", substring = false).performClick()
            nav("Library")
            await(hasContentDescription("Open player", substring = false))
            val title = compose.onNodeWithText(selected.title, substring = false, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val previous = compose.onNodeWithContentDescription("Previous track", substring = false).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val play = compose.onNodeWithContentDescription("Play", substring = false).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val favorite = compose.onNodeWithContentDescription("Favorite", substring = false).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Mini controls use the selected order", previous.left < play.left && play.left < favorite.left)
            assertTrue("Below-text buttons are below the actual mini-player title", previous.top >= title.bottom)
            compose.onNodeWithContentDescription("Next track", substring = false).assertDoesNotExist()
            compose.onNodeWithContentDescription("Favorite", substring = false).performClick()
            compose.waitUntil(5_000) { selected.id in model.library.value.favorites }
            compose.onNodeWithContentDescription("Remove favorite", substring = false).assertIsDisplayed()
            android.util.Log.i("LunaRuntimeAcceptance", "mini-player customization: size/metadata/tint/button placement and order/progress placement " +
                "saved exactly, survived recreation, actual dock matched preview and favorite worked; catalogRecords=560, distinctAudioFiles=2")
        } finally { compose.runOnUiThread { model.player.clearQueue() } }
    }

    @Test fun alphabetRailTapsAndDragsReachBucketsAndLettersCanBeDisabled() {
        awaitLibrary()
        assertTrue("Letters default on", model.library.value.settings.appearance.scrollLetters)
        assertTrue("Letter feedback defaults on", model.library.value.settings.appearance.scrollHaptics)
        val rail = compose.onNodeWithContentDescription("Alphabet scrollbar", substring = false)
        await(hasContentDescription("Alphabet scrollbar", substring = false))
        val actions = rail.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals("The rail offers only #, A–Z and *", symbols.map { "Jump to $it" }, actions)
        tapLetter('#')
        await(hasContentDescription("Options for ! Punctuation 000"))
        tapLetter('*')
        await(hasContentDescription("Options for Éclair special 000"))
        tapLetter('M')
        await(hasContentDescription("Options for M track 000"))
        compose.waitUntil(2_000) { compose.onAllNodesWithTag("Scrollbar letter popup").fetchSemanticsNodes().isEmpty() }
        // Moving content beside the narrow drawn rail must not grab the scrollbar or show its popup.
        rail.performTouchInput {
            down(Offset(4f, height * .75f))
            moveTo(Offset(4f, height * .35f), delayMillis = 200)
        }
        compose.onNodeWithTag("Scrollbar letter popup").assertDoesNotExist()
        rail.performTouchInput { up() }

        val inset = 8f * context.resources.displayMetrics.density
        rail.performTouchInput { down(letterPoint('B', width.toFloat(), height.toFloat(), inset)) }
        await(hasContentDescription("Options for B track 000"))
        rail.performTouchInput { moveTo(letterPoint('M', width.toFloat(), height.toFloat(), inset), delayMillis = 150) }
        await(hasContentDescription("Options for M track 000"))
        compose.onNodeWithText("M", substring = false).assertIsDisplayed()
        rail.performTouchInput { moveTo(letterPoint('Z', width.toFloat(), height.toFloat(), inset), delayMillis = 150) }
        await(hasContentDescription("Options for Z track 000"))
        rail.performTouchInput { up() }
        compose.waitUntil(2_000) { compose.onAllNodesWithTag("Scrollbar letter popup").fetchSemanticsNodes().isEmpty() }

        openAppearance()
        editorTab("Library")
        compose.onNodeWithText("Alphabet letters", substring = false).assertIsOn().performClick()
        compose.onNodeWithText("Letter vibration", substring = false).assertIsOn().performClick()
        compose.waitUntil(10_000) {
            LibraryStore(context).settings.appearance.let { !it.scrollLetters && !it.scrollHaptics }
        }
        compose.activityRule.scenario.recreate()
        await(hasText("Alphabet letters", substring = false))
        compose.onNodeWithText("Alphabet letters", substring = false).assertIsOff()
        compose.onNodeWithText("Letter vibration", substring = false).assertIsOff()
        compose.onNodeWithContentDescription("Back", substring = false).performClick()
        nav("Library")
        await(hasContentDescription("Scrollbar", substring = false))
        compose.onNodeWithContentDescription("Alphabet scrollbar", substring = false).assertDoesNotExist()
        dragThumb(0f)
        await(hasContentDescription("Options for ! Punctuation 000"))
        // Only a press on the thumb starts a drag.
        compose.onNodeWithContentDescription("Scrollbar", substring = false).performTouchInput {
            click(Offset(width / 2f, height - 1f))
        }
        compose.onNodeWithContentDescription("Options for ! Punctuation 000").assertIsDisplayed()
        dragThumb(1f)
        await(hasContentDescription("Options for 🎵 special 004"))
        compose.onNodeWithTag("Scrollbar letter popup").assertDoesNotExist()
        assertFalse(LibraryStore(context).settings.appearance.scrollLetters)
        android.util.Log.i("LunaRuntimeAcceptance", "alphabet scrolling: catalogRecords=560, distinctAudioFiles=2; default #/A-Z/* actions verified; " +
            "real taps reached punctuation/other/M and held drag B-M-Z showed M popup; letters and haptics disabled via editor and persisted after recreation; " +
            "proportional thumb reached both ends, empty-track touch did not jump, natural content drag showed no popup; physical vibration was not measured")
    }

    @Test fun emptySearchCloseRemovesFieldAndKeyboardWhileClearKeepsSearchOpen() {
        awaitLibrary()
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performClick().performTextInput("M track")
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.waitUntil(3_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) != true
        }
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.waitUntil(3_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) != true
        }
        android.util.Log.i("LunaRuntimeAcceptance", "library search: nonemptyX cleared text and kept search open; emptyX closed search and IME twice")
    }

    private fun dragThumb(fraction: Float) {
        val rail = compose.onNodeWithContentDescription("Scrollbar", substring = false)
        val railBounds = rail.fetchSemanticsNode().boundsInRoot
        val handleBounds = compose.onNodeWithTag("Scrollbar handle").fetchSemanticsNode().boundsInRoot
        val scale = context.resources.displayMetrics.density
        val start = handleBounds.center - railBounds.topLeft
        val thumbHeight = 56f * scale
        val end = Offset(start.x, 8f * scale + thumbHeight / 2 + (railBounds.height - 16f * scale - thumbHeight) * fraction)
        rail.performTouchInput { down(start); moveTo(end, delayMillis = 250); up() }
    }

    private fun number(value: Int) = value.toString().padStart(3, '0')
    private fun editorList() = compose.onNodeWithTag("Appearance settings")
    private fun nav(label: String) = compose.onNode(hasContentDescription(label, substring = false) and hasClickAction()).performClick()
    private fun editorTab(label: String) = compose.onNode(hasText(label, substring = false) and hasClickAction()).performScrollTo().performClick()
    private fun editorClick(matcher: SemanticsMatcher) {
        editorList().performScrollToNode(matcher)
        compose.onNode(matcher).performScrollTo().performClick()
    }
    private fun openAppearance() {
        nav("Settings")
        await(hasText("Appearance", substring = false))
        compose.onNodeWithText("Appearance", substring = false).performClick()
        await(hasContentDescription("Search appearance settings", substring = false))
    }
    private fun tapLetter(symbol: Char) {
        val inset = 8f * context.resources.displayMetrics.density
        compose.onNodeWithContentDescription("Alphabet scrollbar", substring = false).performTouchInput {
            click(letterPoint(symbol, width.toFloat(), height.toFloat(), inset))
        }
    }
    private fun letterPoint(symbol: Char, width: Float, height: Float, inset: Float) =
        Offset(width * .7f, inset + (height - inset * 2) * (symbols.indexOf(symbol) + .5f) / symbols.size)
    private fun awaitLibrary() {
        compose.waitUntil(15_000) { model.library.value.let { it.ready && it.tracks.size == 560 } }
        await(hasContentDescription("Options for ! Punctuation 000"))
    }
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(matcher).assertIsDisplayed()
    }
}
