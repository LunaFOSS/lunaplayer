package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.playback.PlaybackOptions
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** Fast release gestures against the real activity and Android-decoded PCM fixtures. */
@RunWith(AndroidJUnit4::class)
class PlayerMotionRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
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

    @Test fun quickSwipesKeepDecodingAndDismissalDoesNotJumpWhenTheDockAppears() {
        val vm = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        compose.waitUntil(15_000) { vm.library.value.tracks.size == 2 }
        compose.runOnUiThread {
            vm.settings(vm.library.value.settings.copy(playerGestures = true))
            vm.player.setPlaybackOptions(PlaybackOptions(previousRestartsTrack = false))
            vm.player.setShuffle(false)
        }
        compose.onNodeWithText("First track").performClick()
        compose.waitUntil(15_000) { vm.player.state.value.let { it.isPlaying && it.positionMs > 300 } }
        val underruns = vm.player.state.value.audioUnderruns
        val recoveries = vm.player.state.value.engineRecoveries
        try {
            repeat(2) { pass ->
                if (pass == 0) assertContinuousNativeSwipeDeparture()
                else compose.onNodeWithTag("player-artwork").performTouchInput { swipeLeft(durationMillis = 80) }
                compose.waitUntil(15_000) {
                    vm.player.state.value.let { it.currentTrack?.id == "test:1" && it.isPlaying && it.positionMs > 250 }
                }
                compose.onNodeWithContentDescription("Open track: Second track").assertIsDisplayed()
                compose.onNodeWithTag("player-artwork").performTouchInput { swipeRight(durationMillis = 80) }
                compose.waitUntil(15_000) {
                    vm.player.state.value.let { it.currentTrack?.id == "test:0" && it.isPlaying && it.positionMs > 250 }
                }
                compose.onNodeWithContentDescription("Open track: First track").assertIsDisplayed()
            }
            compose.mainClock.autoAdvance = false
            val artwork = compose.onNodeWithTag("player-artwork")
            artwork.performTouchInput { down(center); moveBy(Offset(0f, 150f), delayMillis = 64) }
            compose.mainClock.advanceTimeByFrame()
            val released = artwork.fetchSemanticsNode().boundsInRoot
            artwork.performTouchInput { up() }
            var previousTop = released.top
            repeat(3) {
                compose.mainClock.advanceTimeByFrame()
                val fading = artwork.fetchSemanticsNode().boundsInRoot
                assertTrue("Outgoing cover continues downward as mini-player appears", fading.top >= previousTop - 1f)
                assertTrue("Only the small dismissal scale affects the cover, not a viewport reflow",
                    fading.height >= released.height * .97f && fading.height <= released.height + 1f)
                previousTop = fading.top
            }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Search library").assertIsDisplayed()
            val position = vm.player.state.value.positionMs
            compose.waitUntil(5_000) { vm.player.state.value.positionMs > position + 350 }
            assertEquals(underruns, vm.player.state.value.audioUnderruns)
            assertEquals(recoveries, vm.player.state.value.engineRecoveries)
            assertNull(vm.player.state.value.error)
            android.util.Log.i("LunaRuntimeAcceptance", "player motion: four 80ms swipes decoded distinct PCM fixtures; " +
                "dismissal continued downward without viewport reflow across dock appearance; native clock advanced; " +
                "underruns=${vm.player.state.value.audioUnderruns}, recoveries=${vm.player.state.value.engineRecoveries}")
        } finally {
            compose.mainClock.autoAdvance = true
            compose.runOnUiThread { vm.player.clearQueue() }
        }
    }

    private fun assertContinuousNativeSwipeDeparture() {
        compose.mainClock.autoAdvance = false
        try {
            val artwork = compose.onNodeWithTag("player-artwork")
            val source = compose.onNodeWithTag("player-cover:test:0", useUnmergedTree = true)
            artwork.performTouchInput { down(center); moveBy(Offset(-width * .36f, 0f), delayMillis = 80) }
            compose.mainClock.advanceTimeByFrame()
            val released = source.fetchSemanticsNode().boundsInRoot.right
            artwork.performTouchInput { up() }
            var previous = released
            var samples = 0
            repeat(12) {
                compose.mainClock.advanceTimeByFrame()
                val nodes = compose.onAllNodesWithTag("player-cover:test:0", useUnmergedTree = true).fetchSemanticsNodes()
                if (nodes.isNotEmpty()) {
                    val right = nodes.single().boundsInRoot.right
                    assertTrue("Released cover must keep moving left through native acknowledgement: $previous -> $right", right <= previous + 2f)
                    previous = right
                    samples++
                }
            }
            assertTrue("Departure continues immediately after release, rather than waiting at the finger position", previous < released - 8f)
            assertTrue("Sampled several actual rendered release frames", samples >= 4)
            android.util.Log.i("LunaRuntimeAcceptance", "player release continuity: native activity outgoing-cover frames=$samples, " +
                "releasedRight=$released, finalRight=$previous; monotonic departure across acknowledgement")
        } finally { compose.mainClock.autoAdvance = true }
    }

}
