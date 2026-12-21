package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.roundToInt

/** Release UI checks use two generated PCM files; the editor waveform is deliberately generic. */
@RunWith(AndroidJUnit4::class)
class CustomizationPolishRuntimeTest {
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

    @Test fun waveformPreviewWorksBeforeAnyTrackIsPlayedAndFollowsTheToggle() {
        awaitLibrary()
        assertNull(model.player.state.value.currentTrack)
        openAppearance()
        editorClick(hasText("Waveform seek bar", substring = false))
        compose.waitUntil(5_000) { LibraryStore(context).settings.waveformSeekbar }
        compose.onNodeWithText("Full screen preview", substring = false).performClick()
        val previewWaveform = hasTestTag("waveform-seeker") and hasAnyAncestor(isDialog())
        compose.waitUntil(5_000) { compose.onAllNodes(previewWaveform, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(previewWaveform, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Song title", substring = false).assertIsDisplayed()
        assertNull("A generic visual preview does not start playback", model.player.state.value.currentTrack)
        compose.onNodeWithText("Done", substring = false).performClick()
        editorClick(hasText("Waveform seek bar", substring = false))
        compose.waitUntil(5_000) { !LibraryStore(context).settings.waveformSeekbar }
        compose.onNodeWithText("Full screen preview", substring = false).performClick()
        compose.onNode(previewWaveform, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Track position", substring = false).assertIsDisplayed()
        android.util.Log.i("LunaRuntimeAcceptance", "generic waveform preview: visible before playback with toggle on; plain seekbar with toggle off; no track/decoder started")
    }

    @Test fun blurredArtworkBrightnessChangesPixelsIndependentlyOfDimmingAndBlur() {
        startPaused()
        updateSettings { settings -> settings.copy(animateArtworkBackground = false, artworkBackground = true,
            appearance = settings.appearance.copy(background = "blurred", backgroundDim = .2f,
                backgroundBlur = 32, backgroundBrightness = .5f,
                player = settings.appearance.player.copy(artworkScale = .65f, motion = "off"))) }
        android.os.SystemClock.sleep(700)
        val player = compose.onNodeWithTag("player-layout").fetchSemanticsNode().boundsInRoot
        val cover = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        val gutter = Rect(player.left + 3, player.top + player.height * .15f,
            player.left + 9, player.top + player.height * .35f)
        val coverCenter = Rect(cover.center.x - 8, cover.center.y - 8, cover.center.x + 8, cover.center.y + 8)
        val low = compose.screenshotAfterTransition()
        val lowBrightness = meanBrightness(low, gutter)
        val lowCover = meanBrightness(low, coverCenter)
        low.recycle()
        assertTrue("The fixture's decoded artwork must be present", lowCover > 60)

        compose.onNodeWithContentDescription("Player options").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action customize"))
        compose.onNodeWithTag("Track action customize").performClick()
        editorTab("Background")
        slider("Background brightness", 1.8f)
        compose.waitUntil(5_000) { abs(LibraryStore(context).settings.appearance.backgroundBrightness - 1.8f) < .001f }
        val edited = LibraryStore(context).settings.appearance
        assertEquals(.2f, edited.backgroundDim, .0001f)
        assertEquals(32, edited.backgroundBlur)
        assertEquals("blurred", edited.background)
        compose.onNodeWithContentDescription("Back", substring = false).performClick()
        await(hasTestTag("player-layout"))
        val high = compose.screenshotAfterTransition()
        val highBrightness = meanBrightness(high, gutter)
        val highCover = meanBrightness(high, coverCenter)
        high.recycle()
        assertTrue("Brightness must visibly lift the background ($lowBrightness → $highBrightness)", highBrightness > lowBrightness + 5)
        assertEquals("Foreground cover is not recolored by background brightness", lowCover, highCover, 1.0)
        compose.activityRule.scenario.recreate()
        await(hasTestTag("player-layout"))
        assertEquals(edited, model.library.value.settings.appearance)
        android.util.Log.i("LunaRuntimeAcceptance", "blurred background brightness .5→1.8: rendered gutter brightness $lowBrightness→$highBrightness; " +
            "foreground cover unchanged; dim=.2 and blur=32 preserved; preferences survived recreation")
    }

    @Test fun allFourMiniPlayerButtonsPersistAndRemainUsableAt320Dp() {
        startPaused()
        openAppearance()
        editorTab("Mini player")
        editorClick(hasContentDescription("Show Previous track", substring = false))
        editorClick(hasContentDescription("Show Favorite", substring = false))
        repeat(2) { editorClick(hasContentDescription("Move Previous track earlier", substring = false)) }
        editorClick(hasText("Before artwork", substring = false))
        val order = listOf("previous", "play", "next", "favorite")
        compose.waitUntil(5_000) { LibraryStore(context).settings.appearance.navigation.miniPlayerControls == order }
        compose.onNodeWithContentDescription("Mini player preview").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        await(hasContentDescription("Mini player preview"))
        assertEquals(order, model.library.value.settings.appearance.navigation.miniPlayerControls)
        compose.onNodeWithContentDescription("Back", substring = false).performClick()
        nav("Library")
        await(hasContentDescription("Open player", substring = false))

        val originalWidth = compose.activity.window.attributes.width
        val originalHeight = compose.activity.window.attributes.height
        val pixels = (320 * context.resources.displayMetrics.density).roundToInt()
        try {
            compose.runOnUiThread { compose.activity.window.setLayout(pixels, originalHeight) }
            compose.waitUntil(5_000) { compose.activity.window.decorView.width == pixels }
            val mini = compose.onNodeWithContentDescription("Open player", substring = false).fetchSemanticsNode().boundsInRoot
            val title = compose.onNode(hasText("First track", substring = false) and hasAnyAncestor(hasContentDescription("Open player", substring = false)),
                useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val labels = listOf("Previous track", "Play", "Next track", "Favorite")
            val bounds = labels.map { compose.onNodeWithContentDescription(it, substring = false).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
            val density = context.resources.displayMetrics.density
            bounds.forEach { button ->
                assertTrue("Four controls move below text in320dp", button.top >= title.bottom)
                assertTrue("Controls retain48dp touch targets", button.width >= 47.9f * density && button.height >= 47.9f * density)
                assertTrue("Controls fit inside dock", button.left >= mini.left && button.right <= mini.right)
            }
            bounds.zipWithNext().forEach { (a, b) -> assertTrue("Saved button order stays intact", a.right <= b.left) }
            val titleLayouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNode(hasText("First track", substring = false) and hasAnyAncestor(hasContentDescription("Open player", substring = false)),
                useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
            // Compose reconstructs semantics paragraphs at the full available width while
            // retaining a glyph-wrapped size, so didOverflowWidth is not a clipping check here.
            assertTrue("Title fits without ellipsis: bounds=$title, layouts=${titleLayouts.map { "size=${it.size}, lines=${it.lineCount}, ellipsis=${it.isLineEllipsized(0)}" }}",
                titleLayouts.isNotEmpty() && titleLayouts.all { it.lineCount == 1 && !it.isLineEllipsized(0) &&
                    it.getLineRight(0) - it.getLineLeft(0) <= title.width + 1f })
            compose.onNodeWithContentDescription("Favorite", substring = false).performTouchInput { click(center) }
            compose.waitUntil(5_000) { model.player.state.value.currentTrack?.id in model.library.value.favorites }
            compose.onNodeWithContentDescription("Remove favorite", substring = false).assertIsDisplayed()
            compose.onNodeWithContentDescription("Open player", substring = false).assertIsDisplayed()
        } finally { compose.runOnUiThread { compose.activity.window.setLayout(originalWidth, originalHeight) } }
        android.util.Log.i("LunaRuntimeAcceptance", "four mini controls: selected/reordered in editor, persisted through recreation; " +
            "actual Android window constrained320dp retained48dp controls below readable title; favorite tap worked without opening player")
    }

    @Test fun quickActionPlacementAlignmentAndOpacityAffectTheRenderedPlayer() {
        startPaused()
        updateSettings { settings -> settings.copy(artworkBackground = false, animateArtworkBackground = false,
            appearance = settings.appearance.copy(background = "solid",
                player = settings.appearance.player.copy(actionsPlacement = "transport-bottom", actionsAlignment = "start",
                    actionsOpacity = 1f, actions = listOf("queue", "favorite", "playlist", "menu"), motion = "off"))) }
        val queue = compose.onNodeWithContentDescription("Open queue", substring = false).fetchSemanticsNode().boundsInRoot
        val play = compose.onNodeWithContentDescription("Play", substring = false).fetchSemanticsNode().boundsInRoot
        val favorite = compose.onNodeWithContentDescription("Favorite", substring = false).fetchSemanticsNode().boundsInRoot
        assertTrue("Below playback controls is an actual separate row", queue.top >= play.bottom)
        val density = context.resources.displayMetrics.density
        assertEquals("Left alignment keeps actions adjacent", 48 * density, favorite.left - queue.left, 1f)
        val opaque = compose.screenshotAfterTransition()
        val opaqueContrast = meanContrast(opaque, queue)
        opaque.recycle()

        compose.onNodeWithContentDescription("Player options").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action customize"))
        compose.onNodeWithTag("Track action customize").performClick()
        slider("Quick action opacity", .3f)
        compose.waitUntil(5_000) { abs(LibraryStore(context).settings.appearance.player.actionsOpacity - .3f) < .001f }
        compose.onNodeWithContentDescription("Back", substring = false).performClick()
        await(hasTestTag("player-layout"))
        val translucent = compose.screenshotAfterTransition()
        val translucentContrast = meanContrast(translucent, queue)
        translucent.recycle()
        assertTrue("Opacity changes rendered icon contrast ($opaqueContrast→$translucentContrast)",
            opaqueContrast > 1 && translucentContrast < opaqueContrast * .65)
        compose.onNodeWithContentDescription("Favorite", substring = false).performTouchInput { click(center) }
        compose.waitUntil(5_000) { model.player.state.value.currentTrack?.id in model.library.value.favorites }
        updateSettings { settings -> settings.copy(appearance = settings.appearance.copy(player = settings.appearance.player.copy(actionsPlacement = "corners"))) }
        val cover = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        listOf("Open queue", "Remove favorite", "Add to playlist", "Player options").forEach { label ->
            val button = compose.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$label moves inside the artwork corners", button.center.x in cover.left..cover.right && button.center.y in cover.top..cover.bottom)
        }
        android.util.Log.i("LunaRuntimeAcceptance", "quick actions: transport-bottom/left arrangement verified; opacity1→.3 lowered rendered contrast " +
            "$opaqueContrast→$translucentContrast while favorite stayed tappable; four actions rendered inside artwork corners")
    }

    private fun awaitLibrary() {
        compose.waitUntil(15_000) { model.library.value.let { it.ready && it.tracks.size == 2 } }
        await(hasContentDescription("Options for First track"))
    }
    private fun startPaused() {
        awaitLibrary()
        compose.onNode(hasText("First track", substring = false) and !hasContentDescription("Open player", substring = false)).performClick()
        compose.waitUntil(15_000) { model.player.state.value.let { it.isPlaying && it.positionMs > 200 } }
        compose.onNodeWithContentDescription("Pause", substring = false).performClick()
        compose.waitUntil(5_000) { !model.player.state.value.isPlaying }
        await(hasTestTag("player-layout"))
    }
    private fun updateSettings(edit: (AppSettings) -> AppSettings) {
        val desired = edit(model.library.value.settings)
        compose.runOnUiThread { model.settings(desired) }
        compose.waitUntil(5_000) { LibraryStore(context).settings == desired }
        compose.waitForIdle()
    }
    private fun nav(label: String) = compose.onNode(hasContentDescription(label, substring = false) and hasClickAction()).performClick()
    private fun openAppearance() {
        nav("Settings")
        await(hasText("Appearance", substring = false))
        compose.onNodeWithText("Appearance", substring = false).performClick()
        await(hasContentDescription("Search appearance settings", substring = false))
    }
    private fun editorTab(label: String) = compose.onNode(hasText(label, substring = false) and hasClickAction()).performScrollTo().performClick()
    private fun editorClick(matcher: SemanticsMatcher) {
        compose.onNodeWithTag("Appearance settings").performScrollToNode(matcher)
        compose.onNode(matcher).performScrollTo().performClick()
    }
    private fun slider(label: String, value: Float) {
        compose.onNodeWithTag("Appearance settings").performScrollToNode(hasContentDescription(label, substring = false))
        compose.onNodeWithContentDescription(label, substring = false).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(value)) }
    }
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(matcher).assertIsDisplayed()
    }
    private fun meanBrightness(bitmap: Bitmap, rect: Rect): Double {
        var total = 0.0
        var count = 0
        for (y in rect.top.toInt().coerceAtLeast(0) until rect.bottom.toInt().coerceAtMost(bitmap.height) step 2)
            for (x in rect.left.toInt().coerceAtLeast(0) until rect.right.toInt().coerceAtMost(bitmap.width) step 2) {
                val color = bitmap.getPixel(x, y)
                total += .2126 * Color.red(color) + .7152 * Color.green(color) + .0722 * Color.blue(color)
                count++
            }
        check(count > 0)
        return total / count
    }
    private fun meanContrast(bitmap: Bitmap, rect: Rect): Double {
        val background = bitmap.getPixel((rect.left + 2).toInt(), (rect.top + 2).toInt())
        var total = 0.0
        var count = 0
        for (y in rect.top.toInt() until rect.bottom.toInt() step 2)
            for (x in rect.left.toInt() until rect.right.toInt() step 2) {
                val color = bitmap.getPixel(x, y)
                total += (abs(Color.red(color) - Color.red(background)) + abs(Color.green(color) - Color.green(background)) +
                    abs(Color.blue(color) - Color.blue(background))) / 3.0
                count++
            }
        return total / count.coerceAtLeast(1)
    }
}
