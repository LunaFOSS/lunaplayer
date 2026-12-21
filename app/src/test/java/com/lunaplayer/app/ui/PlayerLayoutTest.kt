package com.lunaplayer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.app.SearchManager
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.PlayerAppearance
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.TrackDetails
import com.lunaplayer.app.data.Waveform
import com.lunaplayer.app.playback.PlaybackState
import com.lunaplayer.app.playback.PlaybackOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Covers the fixed player viewport and repeated flings at the metadata sheet's lower boundary. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val track = Track("layout", "file:///layout.wav", "A long title that must stay on one line",
        artist = "An artist with a long name", album = "An album with a long name", durationMs = 240_000)

    @Test
    fun smallPortraitPlayerKeepsArtAndTransportVisibleWithoutScrolling() {
        // 320 × 568 phone, allowing 128 dp for the system bars and app navigation.
        player(320.dp, 440.dp, 1.3f)
        assertPlayerFits()
        val art = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        assertTrue("Artwork stays visible beside the full-width metadata and 48 dp controls", art.width >= 150f)
        compose.onNodeWithContentDescription("Open queue").assertIsDisplayed()
    }

    @Test
    fun shortLandscapePlayerKeepsTransportVisibleAtLargerFontScale() {
        // Includes less content height than a 568 × 320 phone after its navigation bars.
        player(568.dp, 180.dp, 1.3f)
        assertPlayerFits()
        val art = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        val seek = compose.onNodeWithContentDescription("Track position").fetchSemanticsNode().boundsInRoot
        assertTrue("Landscape controls should be beside the artwork", seek.left > art.right)
        compose.onNodeWithContentDescription("Open queue").assertIsDisplayed()
    }

    @Test
    fun shortLandscapeKeepsTouchTargetsVisibleWithVeryLargeText() {
        player(568.dp, 180.dp, 2f)
        assertPlayerFits()
        compose.onNodeWithContentDescription("Open queue").assertIsDisplayed()
    }

    @Test
    fun smallPortraitKeepsCombinedMetadataAndActionsVisibleWithVeryLargeText() {
        player(320.dp, 440.dp, 2f)
        assertPlayerFits()
        val artist = compose.onNodeWithContentDescription("Open artist: ${track.artist}").fetchSemanticsNode().boundsInRoot
        val album = compose.onNodeWithContentDescription("Open album: ${track.album}").fetchSemanticsNode().boundsInRoot
        assertEquals("Combined metadata shares one baseline", artist.top, album.top, .5f)
        assertTrue("Artist and album remain separate touch targets", album.left >= artist.right)
        assertEquals("Metadata receives balanced space", artist.width, album.width, .5f)
    }

    @Test
    fun roomyPortraitEnlargesUsefulControlsAndKeepsFullWidthArtwork() {
        player(384.dp, 720.dp, 1f, waveform = Waveform(240_000_000, List(384) { (it % 32) / 31f }))
        assertPlayerFits()
        val art = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        assertTrue("A roomy player keeps the full-width cover", art.width >= 359f)
        assertTrue("Play uses the spare space", compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot.height >= 80f)
        assertTrue("Skip controls grow with Play", compose.onNodeWithContentDescription("Next track").fetchSemanticsNode().boundsInRoot.height >= 63f)
        assertTrue("Artist and album retain readable individual targets", compose.onNodeWithContentDescription("Open artist: ${track.artist}").fetchSemanticsNode().boundsInRoot.height >= 51f)
        assertTrue("Waveform grows instead of leaving an empty gap", compose.onNodeWithTag("waveform-seeker", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.height >= 55f)
    }

    @Test
    fun artworkSwipesNavigateWithoutStealingSeekBarGestures() {
        var previous = 0; var next = 0; var queue = 0; var library = 0
        player(320.dp, 440.dp, 1f, gesturesEnabled = { true },
            onPrevious = { previous++ }, onNext = { next++ }, onQueue = { queue++ }, onLibrary = { library++ })
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeRight() }
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeUp() }
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeDown() }
        compose.onNodeWithContentDescription("Track position").performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(1, previous); assertEquals(1, next); assertEquals(1, queue); assertEquals(1, library)
        }
    }

    @Test
    fun horizontalDragMovesArtworkAndMetadataButKeepsTransportStill() {
        compose.mainClock.autoAdvance = false
        var next = 0
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true }, onNext = { next++ })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val motion = compose.onNodeWithTag("player-artwork-motion", useUnmergedTree = true)
        val title = compose.onNodeWithContentDescription("Open track: ${track.title}")
        val initialArt = motion.fetchSemanticsNode().boundsInRoot
        val initialTitle = title.fetchSemanticsNode().boundsInRoot
        val initialTransport = compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(-40f, 0f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val pulling = motion.fetchSemanticsNode().boundsInRoot
        assertTrue("The cover follows a horizontal drag before release", pulling.right < initialArt.right - 12f)
        assertTrue("The title moves in the same direction", title.fetchSemanticsNode().boundsInRoot.right < initialTitle.right - 2f)
        assertEquals("Transport controls stay anchored", initialTransport,
            compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertEquals("Navigation waits for release", 0, next) }
        art.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(80)
        compose.waitForIdle()
        val settling = motion.fetchSemanticsNode().boundsInRoot.right
        assertTrue("A short swipe springs back smoothly", settling > pulling.right && settling < initialArt.right)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(initialArt.right, motion.fetchSemanticsNode().boundsInRoot.right, .5f)
        compose.runOnIdle { assertEquals("A short swipe must not skip a song", 0, next) }
    }

    @Test
    fun cancellingAHorizontalDragNeverSkipsAndCommittedDragNavigatesOnce() {
        compose.mainClock.autoAdvance = false
        var next = 0
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true }, onNext = { next++ })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val motion = compose.onNodeWithTag("player-artwork-motion", useUnmergedTree = true)
        val initial = motion.fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(-120f, 0f), delayMillis = 120) }
        compose.mainClock.advanceTimeByFrame()
        art.performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("Android cancellation must never skip", 0, next) }
        assertEquals(initial.right, motion.fetchSemanticsNode().boundsInRoot.right, .5f)
        art.performTouchInput { down(center); moveBy(Offset(-120f, 0f), delayMillis = 120) }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("Crossing the threshold still waits for release", 0, next) }
        art.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, next) }
        compose.mainClock.advanceTimeBy(2_200)
        compose.waitForIdle()
        assertEquals("An unchanged track, such as the queue end, returns to rest", initial.right,
            motion.fetchSemanticsNode().boundsInRoot.right, .5f)
    }

    @Test
    fun committedSwipeContinuesImmediatelyAcrossDelayedAcknowledgement() {
        var displayed by mutableStateOf(track)
        val second = track.copy(id = "delayed", title = "Acknowledged later")
        var requests = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(displayed, PlaybackState(currentTrack = displayed, queue = listOf(track, second)),
                    artwork = { _, size -> Box(size) }, menu = {}, onPlayPause = {}, onPrevious = {},
                    onNext = { requests++ }, onSeek = {}, onShuffle = {}, onQueue = {},
                    gesturesEnabled = true, modifier = Modifier.requiredSize(384.dp, 720.dp))
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val artwork = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        artwork.performTouchInput { down(center); moveBy(Offset(-120f, 0f), delayMillis = 80) }
        compose.mainClock.advanceTimeByFrame()
        val released = cover.fetchSemanticsNode().boundsInRoot.right
        artwork.performTouchInput { up() }
        var departingRight = released
        repeat(8) {
            compose.mainClock.advanceTimeByFrame()
            val right = cover.fetchSemanticsNode().boundsInRoot.right
            assertTrue("Departure never reverses while waiting for native playback", right <= departingRight + .5f)
            departingRight = right
        }
        assertTrue("The released cover continues moving instead of waiting for the native response", departingRight < released - 20f)
        compose.runOnIdle { assertEquals(1, requests); displayed = second }
        var lastRight = departingRight
        repeat(18) {
            compose.mainClock.advanceTimeByFrame()
            val right = cover.fetchSemanticsNode().boundsInRoot.right
            assertTrue("Acknowledged cover continues left without a return frame: $lastRight -> $right", right <= lastRight + .5f)
            lastRight = right
        }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player-cover:${second.id}", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun repeatedSwipesWhileAcknowledgementIsDelayedDoNotDuplicateCommands() {
        compose.mainClock.autoAdvance = false
        var next = 0
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true }, onNext = { next++ })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        repeat(2) {
            art.performTouchInput { down(center); moveBy(Offset(-120f, 0f), delayMillis = 64); up() }
            compose.mainClock.advanceTimeByFrame()
        }
        compose.runOnIdle { assertEquals("Each released gesture issues exactly one navigation command", 2, next) }
        val released = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.right
        compose.mainClock.advanceTimeBy(300)
        assertTrue("A new committed gesture continues its departure while native acknowledgement is delayed",
            compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.right <= released)
        art.performTouchInput { down(center); moveBy(Offset(40f, 0f), delayMillis = 64); cancel() }
        compose.mainClock.advanceTimeBy(2_400)
        compose.runOnIdle { assertEquals("Cancelling a subsequent gesture does not issue another command", 2, next) }
        assertEquals(art.fetchSemanticsNode().boundsInRoot,
            compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun motionOffKeepsSwipesFunctionalWithoutMovingArtwork() {
        compose.mainClock.autoAdvance = false
        var next = 0
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true }, onNext = { next++ },
            appearance = PlayerAppearance(motion = "off"))
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val initial = cover.fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(-120f, 0f), delayMillis = 64) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(initial, cover.fetchSemanticsNode().boundsInRoot)
        art.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(initial, cover.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertEquals(1, next) }
    }

    @Test
    fun lateTrackAcknowledgementNeverBringsTheDepartedCoverBack() {
        var displayed by mutableStateOf(track)
        val second = track.copy(id = "late", title = "Late acknowledgement")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(displayed, PlaybackState(currentTrack = displayed, queue = listOf(track, second)),
                    artwork = { _, size -> Box(size) }, menu = {}, onPlayPause = {}, onPrevious = {},
                    onNext = {}, onSeek = {}, onShuffle = {}, onQueue = {},
                    gesturesEnabled = true, modifier = Modifier.requiredSize(384.dp, 720.dp))
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeLeft(durationMillis = 100) }
        compose.mainClock.advanceTimeBy(850)
        compose.runOnIdle { displayed = second }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true).assertDoesNotExist()
        val incoming = compose.onNodeWithTag("player-cover:${second.id}", useUnmergedTree = true)
        val start = incoming.fetchSemanticsNode().boundsInRoot.left
        compose.mainClock.advanceTimeBy(100)
        assertTrue("A late cover enters toward rest", incoming.fetchSemanticsNode().boundsInRoot.left <= start)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot,
            incoming.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun quickActionsCanSitBelowTransportAndUsePackedAlignment() {
        player(384.dp, 720.dp, 1f, appearance = PlayerAppearance(actionsPlacement = "transport-bottom",
            actions = listOf("queue", "favorite", "menu"), actionsAlignment = "start", actionsOpacity = .6f))
        assertPlayerFits()
        val play = compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot
        val queue = compose.onNodeWithContentDescription("Open queue").fetchSemanticsNode().boundsInRoot
        val favorite = compose.onNodeWithContentDescription("Favorite").fetchSemanticsNode().boundsInRoot
        assertTrue("Action placement is after the transport", queue.top >= play.bottom)
        assertEquals("Packed actions keep 48dp targets beside each other", 48f, favorite.left - queue.left, .5f)
    }

    @Test
    fun artworkCornerActionsKeepTargetsInsideTheCover() {
        player(384.dp, 720.dp, 1f, appearance = PlayerAppearance(actionsPlacement = "corners"))
        val art = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        val queue = compose.onNodeWithContentDescription("Open queue").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val favorite = compose.onNodeWithContentDescription("Favorite").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val playlist = compose.onNodeWithContentDescription("Add to playlist").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val menu = compose.onNodeWithContentDescription("Player options").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(queue.left < favorite.left && playlist.left < menu.left)
        assertTrue(queue.top < playlist.top && favorite.top < menu.top)
        for (bounds in listOf(queue, favorite, playlist, menu)) {
            assertTrue(bounds.left >= art.left && bounds.right <= art.right && bounds.top >= art.top && bounds.bottom <= art.bottom)
            assertTrue(bounds.width >= 48f && bounds.height >= 48f)
        }
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).assertCountEquals(0)
    }

    @Test
    fun cornersLimitActionsToFourAndKeepOmittedOptionsBesideCenteredTitle() {
        player(384.dp, 720.dp, 1f, appearance = PlayerAppearance(actionsPlacement = "corners",
            actions = listOf("favorite", "playlist", "sound", "details", "artist", "album")))
        val artwork = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        val labels = listOf("Favorite", "Add to playlist", "Sound", "Track information")
        val corners = labels.map { label ->
            compose.onNodeWithContentDescription(label, substring = false).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        corners.forEach { bounds ->
            assertTrue("Every selected corner action stays directly on artwork", bounds.left >= artwork.left &&
                bounds.right <= artwork.right && bounds.top >= artwork.top && bounds.bottom <= artwork.bottom)
            assertTrue("Corner actions retain48dp targets", bounds.width >= 48f && bounds.height >= 48f)
        }
        assertTrue(corners[0].left < corners[1].left && corners[2].left < corners[3].left)
        assertTrue(corners[0].top < corners[2].top && corners[1].top < corners[3].top)
        compose.onNodeWithContentDescription("Open artist", substring = false).assertDoesNotExist()
        compose.onNodeWithContentDescription("Open album", substring = false).assertDoesNotExist()
        compose.onNodeWithContentDescription("More player actions", substring = false).assertDoesNotExist()
        val options = compose.onNodeWithContentDescription("Player options", substring = false)
            .assertIsDisplayed().assertHasClickAction().fetchSemanticsNode().boundsInRoot
        assertTrue("Fallback options uses the title row instead of a fifth artwork overlay", options.top >= artwork.bottom)
        val title = compose.onNodeWithContentDescription("Open track: ${track.title}").fetchSemanticsNode().boundsInRoot
        assertEquals("The title stays centered despite its trailing menu", artwork.center.x, title.center.x, .5f)
        assertTrue("Options shares the title row", options.top >= title.top && options.bottom <= title.bottom)
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).assertCountEquals(0)
    }

    @Test
    fun expandedQuickActionsUseRealCallbacksAndOverflowWithoutShrinking() {
        val events = mutableListOf<String>()
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(track, PlaybackState(currentTrack = track, queue = listOf(track)),
                    artwork = { _, size -> Box(size) }, menu = {}, onPlayPause = {}, onPrevious = {}, onNext = {},
                    onSeek = {}, onShuffle = {}, onQueue = {}, modifier = Modifier.requiredSize(360.dp, 640.dp),
                    onArtist = { events += "artist" }, onAlbum = { events += "album" }, onLibrary = { events += "library" },
                    onBookmark = { events += "bookmark" }, onSleep = { events += "sleep" }, onRules = { events += "rules" },
                    onStopAfter = { events += "stop-after" }, appearance = PlayerAppearance(actionsPlacement = "transport-top",
                        actions = listOf("artist", "album", "library", "bookmark", "sleep", "rules", "stop-after", "menu")))
            }
        }
        for (label in listOf("Open artist", "Open album", "Open library", "Bookmark position", "Sleep timer", "Playback rules")) {
            val button = compose.onNodeWithContentDescription(label, substring = false).assertIsDisplayed()
            assertTrue(button.fetchSemanticsNode().boundsInRoot.width >= 48f)
            button.performClick()
        }
        compose.onNodeWithContentDescription("More player actions").performClick()
        compose.onNodeWithText("Stop after this track").performClick()
        compose.runOnIdle { assertEquals(listOf("artist", "album", "library", "bookmark", "sleep", "rules", "stop-after"), events) }
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).assertCountEquals(0)
    }

    @Test
    fun largeQueueUsesCompactBadgeAndKeepsFullAccessiblePosition() {
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(track, PlaybackState(currentTrack = track, queue = List(12_500) { track }, index = 1_233),
                    artwork = { _, size -> Box(size) }, menu = {}, onPlayPause = {}, onPrevious = {}, onNext = {},
                    onSeek = {}, onShuffle = {}, onQueue = {}, modifier = Modifier.requiredSize(360.dp, 640.dp))
            }
        }
        compose.onNodeWithText("1.2k").assertIsDisplayed()
        compose.onNodeWithText("1234/12500").assertDoesNotExist()
        compose.onNodeWithContentDescription("Open queue").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Track 1234 of 12500"))
    }

    @Test
    fun queueEndAndPreviousRestartSettleWithoutSendingArtworkOffscreen() {
        var next = 0; var previous = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(track, PlaybackState(currentTrack = track,
                    queue = listOf(track.copy(id = "earlier"), track), index = 1, positionMs = 10_000),
                    artwork = { _, size -> Box(size) }, menu = {}, onPlayPause = {}, onPrevious = { previous++ },
                    onNext = { next++ }, onSeek = {}, onShuffle = {}, onQueue = {}, gesturesEnabled = true,
                    modifier = Modifier.requiredSize(384.dp, 720.dp))
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val initial = cover.fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(-120f, 0f), delayMillis = 100); up() }
        compose.mainClock.advanceTimeBy(800)
        assertEquals("Next at the queue boundary leaves the selected cover in place", initial, cover.fetchSemanticsNode().boundsInRoot)
        art.performTouchInput { down(center); moveBy(Offset(120f, 0f), delayMillis = 100); up() }
        compose.mainClock.advanceTimeBy(800)
        assertEquals("Restarting this track does not pretend that a different cover is coming", initial, cover.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertEquals(1, next); assertEquals(1, previous) }
    }

    @Test
    fun restartSwipeKeepsCoverAndMetadataStillAndOnlyCommitsOnRelease() {
        compose.mainClock.autoAdvance = false
        val requests = mutableListOf<Boolean>()
        var transportPrevious = 0
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true },
            playbackState = { previousState(10_000) }, onPreviousGesture = { requests += it },
            onPrevious = { transportPrevious++ })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val title = compose.onNodeWithContentDescription("Open track: ${track.title}")
        val initial = cover.fetchSemanticsNode().boundsInRoot
        val initialTitle = title.fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(120f, 0f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("player-restart-feedback").assertIsDisplayed()
        assertEquals("A restart has no sideways artwork movement", initial, cover.fetchSemanticsNode().boundsInRoot)
        assertEquals("Metadata is also stationary", initialTitle, title.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertEquals(emptyList<Boolean>(), requests) }
        art.performTouchInput { up() }
        repeat(24) {
            compose.mainClock.advanceTimeByFrame()
            assertEquals("Restart feedback never enters the track departure animation", initial, cover.fetchSemanticsNode().boundsInRoot)
            assertEquals(initialTitle, title.fetchSemanticsNode().boundsInRoot)
        }
        compose.onNodeWithTag("player-restart-feedback").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(true), requests); assertEquals(0, transportPrevious) }
        compose.onNodeWithContentDescription("Previous track").performClick()
        compose.runOnIdle { assertEquals("The button still uses the native Previous policy", 1, transportPrevious) }
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).assertCountEquals(0)
    }

    @Test
    fun disabledRestartStillDragsAndDepartsToPreviousAtALatePosition() {
        compose.mainClock.autoAdvance = false
        val requests = mutableListOf<Boolean>()
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true },
            playbackState = { previousState(60_000, PlaybackOptions(previousRestartsTrack = false)) },
            onPreviousGesture = { requests += it })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val title = compose.onNodeWithContentDescription("Open track: ${track.title}")
        val initial = cover.fetchSemanticsNode().boundsInRoot
        val titleLeft = title.fetchSemanticsNode().boundsInRoot.left
        art.performTouchInput { down(center); moveBy(Offset(120f, 0f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        val releasedLeft = cover.fetchSemanticsNode().boundsInRoot.left
        assertTrue(releasedLeft > initial.left + 40f)
        assertTrue(title.fetchSemanticsNode().boundsInRoot.left > titleLeft + 5f)
        compose.onNodeWithTag("player-restart-feedback").assertDoesNotExist()
        art.performTouchInput { up() }
        var lastLeft = releasedLeft
        repeat(8) {
            compose.mainClock.advanceTimeByFrame()
            val left = cover.fetchSemanticsNode().boundsInRoot.left
            assertTrue("Previous keeps departing during delayed native acknowledgement", left >= lastLeft - .5f)
            lastLeft = left
        }
        assertTrue(lastLeft > releasedLeft + 20f)
        compose.runOnIdle { assertEquals(listOf(false), requests) }
    }

    @Test
    fun crossingRestartThresholdDuringBackwardDragKeepsThePreviousTrackIntent() {
        assertLatchedPreviousIntent(initialPosition = 2_900, updatedPosition = 3_100, restart = false)
    }

    @Test
    fun seekingBelowRestartThresholdDuringBackwardDragKeepsTheRestartIntent() {
        assertLatchedPreviousIntent(initialPosition = 3_100, updatedPosition = 2_900, restart = true)
    }

    private fun assertLatchedPreviousIntent(initialPosition: Long, updatedPosition: Long, restart: Boolean) {
        compose.mainClock.autoAdvance = false
        var position by mutableStateOf(initialPosition)
        val requests = mutableListOf<Boolean>()
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true },
            playbackState = { previousState(position) }, onPreviousGesture = { requests += it })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val initial = cover.fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(40f, 0f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { position = updatedPosition }
        compose.mainClock.advanceTimeByFrame()
        art.performTouchInput { moveBy(Offset(80f, 0f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        if (restart) {
            assertEquals(initial, cover.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithTag("player-restart-feedback").assertIsDisplayed()
        } else {
            assertTrue(cover.fetchSemanticsNode().boundsInRoot.left > initial.left + 40f)
            compose.onNodeWithTag("player-restart-feedback").assertDoesNotExist()
        }
        art.performTouchInput { up() }
        compose.runOnIdle { assertEquals("Release honors the feedback already shown", listOf(restart), requests) }
    }

    @Test
    fun cancelledRestartAndQuickReversalDoNotSendAnUnintendedPreviousCommand() {
        compose.mainClock.autoAdvance = false
        val requests = mutableListOf<Boolean>()
        var next = 0
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true },
            playbackState = { previousState(10_000) }, onPreviousGesture = { requests += it }, onNext = { next++ })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val initial = cover.fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(120f, 0f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("player-restart-feedback").assertIsDisplayed()
        art.performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithTag("player-restart-feedback").assertDoesNotExist()
        assertEquals(initial, cover.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { assertTrue(requests.isEmpty()); assertEquals(0, next) }
        art.performTouchInput { down(center); moveBy(Offset(90f, 0f), delayMillis = 64) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("player-restart-feedback").assertIsDisplayed()
        art.performTouchInput { moveBy(Offset(-220f, 0f), delayMillis = 64) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("player-restart-feedback").assertDoesNotExist()
        assertTrue("Reversing to Next restores the normal forward drag", cover.fetchSemanticsNode().boundsInRoot.right < initial.right - 40f)
        art.performTouchInput { up() }
        compose.runOnIdle { assertTrue(requests.isEmpty()); assertEquals(1, next) }
    }

    @Test
    fun firstTrackStillShowsRestartFeedbackWhenThereIsNoPreviousTrack() {
        compose.mainClock.autoAdvance = false
        val requests = mutableListOf<Boolean>()
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true },
            playbackState = { previousState(1_000, PlaybackOptions(previousRestartsTrack = false))
                .copy(queue = listOf(track), index = 0) }, onPreviousGesture = { requests += it })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val initial = cover.fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(120f, 0f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(initial, cover.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("player-restart-feedback").assertIsDisplayed()
        art.performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf(true), requests) }
    }

    @Test
    fun duplicatePreviousQueueEntryStillNavigatesWhenRestartIsDisabledOrBelowThreshold() {
        compose.mainClock.autoAdvance = false
        var state by mutableStateOf(previousState(10_000, PlaybackOptions(previousRestartsTrack = false))
            .copy(queue = listOf(track, track), index = 1))
        val requests = mutableListOf<Boolean>()
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true },
            playbackState = { state }, onPreviousGesture = { requests += it })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val initial = cover.fetchSemanticsNode().boundsInRoot
        repeat(2) {
            art.performTouchInput { down(center); moveBy(Offset(120f, 0f), delayMillis = 100) }
            compose.mainClock.advanceTimeByFrame()
            assertEquals("Identical artwork stays stationary while selecting its earlier queue entry", initial, cover.fetchSemanticsNode().boundsInRoot)
            art.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(500)
            compose.runOnIdle { state = state.copy(positionMs = 1_000, options = PlaybackOptions()) }
            compose.mainClock.advanceTimeByFrame()
        }
        compose.runOnIdle {
            assertEquals("Repeated tracks are separate queue entries, so both swipes select the previous entry", listOf(false, false), requests)
        }
    }

    @Test
    fun motionOffRestartSuppressesFeedbackAndStillRestartsExactlyOnce() {
        compose.mainClock.autoAdvance = false
        val requests = mutableListOf<Boolean>()
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true }, appearance = PlayerAppearance(motion = "off"),
            playbackState = { previousState(10_000) }, onPreviousGesture = { requests += it })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        val initial = cover.fetchSemanticsNode().boundsInRoot
        art.performTouchInput { down(center); moveBy(Offset(120f, 0f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(initial, cover.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("player-restart-feedback").assertDoesNotExist()
        art.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(400)
        assertEquals(initial, cover.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("player-restart-feedback").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(true), requests) }
    }

    private fun previousState(position: Long, options: PlaybackOptions = PlaybackOptions()) = PlaybackState(
        currentTrack = track, queue = listOf(track.copy(id = "before"), track, track.copy(id = "after")),
        index = 1, durationMs = track.durationMs, positionMs = position, options = options)

    @Test
    fun cancellingANewTentativeDragDoesNotReverseAnEarlierUnacknowledgedSkip() {
        var displayed by mutableStateOf(track)
        val second = track.copy(id = "pending", title = "Pending next track")
        var commands = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(displayed, PlaybackState(currentTrack = displayed, queue = listOf(track, second)),
                    artwork = { _, size -> Box(size) }, menu = {}, onPlayPause = {}, onPrevious = {},
                    onNext = { commands++ }, onSeek = {}, onShuffle = {}, onQueue = {}, gesturesEnabled = true,
                    modifier = Modifier.requiredSize(384.dp, 720.dp))
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        val cover = compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true)
        art.performTouchInput { down(center); moveBy(Offset(-110f, 0f), delayMillis = 100); up() }
        compose.mainClock.advanceTimeBy(64)
        art.performTouchInput { down(center); moveBy(Offset(35f, 0f), delayMillis = 80) }
        compose.mainClock.advanceTimeByFrame()
        val cancelledAt = cover.fetchSemanticsNode().boundsInRoot.right
        art.performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(64)
        assertTrue("Cancellation resumes the earlier committed departure instead of returning the old cover",
            cover.fetchSemanticsNode().boundsInRoot.right <= cancelledAt + .5f)
        compose.runOnIdle { assertEquals(1, commands); displayed = second }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("player-cover:${second.id}", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("player-cover:${track.id}", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun committedDismissalDoesNotReflowWhenTheMiniPlayerReducesTheViewport() {
        var height by mutableStateOf(720.dp)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(track, PlaybackState(currentTrack = track, queue = listOf(track)),
                    artwork = { _, size -> Box(size) }, menu = {}, onPlayPause = {}, onPrevious = {},
                    onNext = {}, onSeek = {}, onShuffle = {}, onQueue = {}, onLibrary = { height = 650.dp },
                    gesturesEnabled = true, modifier = Modifier.requiredSize(384.dp, height))
            }
        }
        compose.mainClock.advanceTimeByFrame()
        val artwork = compose.onNodeWithTag("player-artwork")
        artwork.performTouchInput { down(center); moveBy(Offset(0f, 140f), delayMillis = 64) }
        compose.mainClock.advanceTimeByFrame()
        val released = artwork.fetchSemanticsNode().boundsInRoot
        val content = compose.onNodeWithTag("player-content")
        val releasedContent = content.fetchSemanticsNode().boundsInRoot
        val localTop = (released.top - releasedContent.top) / releasedContent.width
        val relativeWidth = released.width / releasedContent.width
        artwork.performTouchInput { up() }
        var lastTop = released.top
        repeat(12) {
            compose.mainClock.advanceTimeByFrame()
            val next = artwork.fetchSemanticsNode().boundsInRoot
            val bounds = content.fetchSemanticsNode().boundsInRoot
            assertTrue("Dock changes cannot move the outgoing artwork upward", next.top >= lastTop - .5f)
            assertEquals("Original composition keeps its artwork size while the whole player eases down", relativeWidth, next.width / bounds.width, .002f)
            assertEquals("Artwork does not reflow inside the outgoing player", localTop, (next.top - bounds.top) / bounds.width, .002f)
            lastTop = next.top
        }
    }

    @Test
    fun playerTransportCanPutSeekbarBelowButtonsAndShowRemainingTime() {
        player(360.dp, 640.dp, 1f, appearance = PlayerAppearance(
            transportModes = false, seekbarPlacement = "below", remainingTime = true))
        compose.onNodeWithContentDescription("Shuffle off").assertDoesNotExist()
        compose.onNodeWithContentDescription("Repeat off").assertDoesNotExist()
        val play = compose.onNodeWithContentDescription("Play").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val seek = compose.onNodeWithContentDescription("Track position").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Seekbar placement changes its order without scrolling", seek.top >= play.bottom)
        compose.onNodeWithText("−4:00").assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous track").assertIsDisplayed()
        compose.onNodeWithContentDescription("Next track").assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).assertCountEquals(0)
    }

    @Test
    fun downwardPullMovesThePlayerBeforeReleaseAndSpringsBackBelowThreshold() {
        compose.mainClock.autoAdvance = false
        var library = 0
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true }, onLibrary = { library++ })
        compose.mainClock.advanceTimeByFrame()
        val content = compose.onNodeWithTag("player-content")
        val initial = content.fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithContentDescription("Open track: ${track.title}")
        val initialTitle = title.fetchSemanticsNode().boundsInRoot
        val art = compose.onNodeWithTag("player-artwork")
        art.performTouchInput { down(center); moveBy(Offset(0f, 40f), delayMillis = 100) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val firstPull = content.fetchSemanticsNode().boundsInRoot
        assertTrue("The player must visibly follow the finger before release", firstPull.top > initial.top + 2f)
        art.performTouchInput { moveBy(Offset(0f, 10f), delayMillis = 50) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val pulling = content.fetchSemanticsNode().boundsInRoot
        assertTrue("Further finger movement updates the displacement immediately", pulling.top > firstPull.top + 1f)
        assertTrue("Metadata moves with the cover", title.fetchSemanticsNode().boundsInRoot.top > initialTitle.top + 1f)
        compose.runOnIdle { assertEquals("Navigation waits for release", 0, library) }
        art.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(80)
        compose.waitForIdle()
        val settling = content.fetchSemanticsNode().boundsInRoot.top
        assertTrue("A short pull returns smoothly, without snapping", settling > initial.top && settling < pulling.top)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(initial.top, content.fetchSemanticsNode().boundsInRoot.top, .5f)
        compose.runOnIdle { assertEquals("A short pull must not navigate", 0, library) }
    }

    @Test
    fun cancellingALongPullDoesNotNavigateButReleasingTheNextPullDoes() {
        compose.mainClock.autoAdvance = false
        var library = 0
        player(384.dp, 720.dp, 1f, gesturesEnabled = { true }, onLibrary = { library++ })
        compose.mainClock.advanceTimeByFrame()
        val art = compose.onNodeWithTag("player-artwork")
        art.performTouchInput { down(center); moveBy(Offset(0f, 120f), delayMillis = 120) }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals(0, library) }
        art.performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(0f, compose.onNodeWithTag("player-content").fetchSemanticsNode().boundsInRoot.top, .5f)
        compose.runOnIdle { assertEquals("Android cancellation must never navigate", 0, library) }
        art.performTouchInput { down(center); moveBy(Offset(0f, 120f), delayMillis = 120) }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { assertEquals("Crossing the threshold still waits for release", 0, library) }
        val committedTop = compose.onNodeWithTag("player-content").fetchSemanticsNode().boundsInRoot.top
        art.performTouchInput { up() }
        compose.runOnIdle { assertEquals(1, library) }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertTrue("Committed dismissal continues downward through its outgoing screen fade",
            compose.onNodeWithTag("player-content").fetchSemanticsNode().boundsInRoot.top > committedTop)
    }

    @Test
    fun artworkToolbarKeepsItsOwnClicksAndDoesNotStartADismissGesture() {
        var library = 0; var queue = 0
        player(320.dp, 440.dp, 1f, gesturesEnabled = { true }, onLibrary = { library++ }, onQueue = { queue++ })
        compose.onNodeWithContentDescription("Open queue").performTouchInput {
            down(center); moveBy(Offset(0f, 100f), delayMillis = 120); up()
        }
        compose.runOnIdle {
            assertEquals("A drag beginning on the toolbar must not dismiss Player", 0, library)
            assertEquals("Releasing outside the toolbar cancels its click", 0, queue)
        }
        compose.onNodeWithContentDescription("Open queue").performClick()
        compose.runOnIdle { assertEquals(1, queue) }
    }

    @Test
    fun gesturesCanBeDisabledAndWaveformKeepsAccessibleSeeking() {
        var enabled by mutableStateOf(true)
        var next = 0
        var seek = -1L
        player(320.dp, 440.dp, 1f, gesturesEnabled = { enabled }, onNext = { next++ },
            waveform = Waveform(240_000_000, List(384) { if (it < 192) .2f else .8f }), onSeek = { seek = it })
        compose.onNodeWithTag("waveform-seeker", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { enabled = false }
        compose.onNodeWithTag("player-artwork").performTouchInput { swipeLeft() }
        compose.onNodeWithContentDescription("Track position").performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(120_000f) }
        compose.runOnIdle { assertEquals(0, next); assertEquals(120_000L, seek) }
        assertPlayerFits()
    }

    @Test
    fun gradientColorsComeFromDifferentPartsOfTheCover() {
        val cover = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        repeat(8) { x -> repeat(8) { y -> cover.setPixel(x, y,
            if (y < 4) android.graphics.Color.RED else android.graphics.Color.BLUE) } }
        val colors = artworkPalette(cover)!!
        assertTrue(colors.any { it.red > .9f && it.blue < .1f })
        assertTrue(colors.any { it.blue > .9f && it.red < .1f })
        assertTrue("Mixing opposite cover colors must not create a muddy third color",
            colors.all { (it.red > .9f && it.blue < .1f) || (it.blue > .9f && it.red < .1f) })
        cover.recycle()
    }

    @Test
    fun vibrantCoverDetailWinsOverNeutralBorders() {
        val cover = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }
        for (x in 8..12) for (y in 8..12) cover.setPixel(x, y, android.graphics.Color.CYAN)
        val colors = artworkPalette(cover)!!
        assertTrue(colors.first().green > .9f && colors.first().blue > .9f && colors.first().red < .1f)
        cover.eraseColor(android.graphics.Color.TRANSPARENT)
        assertEquals(null, artworkPalette(cover))
        cover.recycle()
    }

    @Test
    fun artistAlbumAndRepeatHaveSeparateTouchTargets() {
        var artist = 0; var album = 0; var repeat = 0; var title = 0
        player(360.dp, 640.dp, 1.3f, onArtist = { artist++ }, onAlbum = { album++ }, onRepeat = { repeat++ }, onTitle = { title++ })
        compose.onNodeWithContentDescription("Open track: ${track.title}").performClick()
        compose.onNodeWithContentDescription("Open artist: ${track.artist}").performClick()
        compose.onNodeWithContentDescription("Open album: ${track.album}").performClick()
        compose.onNodeWithContentDescription("Repeat off").performClick()
        compose.runOnIdle { assertEquals(1, artist); assertEquals(1, album); assertEquals(1, repeat); assertEquals(1, title) }
        assertPlayerFits()
        val viewport = compose.onNodeWithTag("player-layout").fetchSemanticsNode().boundsInRoot
        val art = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        val titleBounds = compose.onNodeWithContentDescription("Open track: ${track.title}").fetchSemanticsNode().boundsInRoot
        val artistBounds = compose.onNodeWithContentDescription("Open artist: ${track.artist}").fetchSemanticsNode().boundsInRoot
        val albumBounds = compose.onNodeWithContentDescription("Open album: ${track.album}").fetchSemanticsNode().boundsInRoot
        assertTrue("Artwork replaces the empty top header", art.top - viewport.top <= 12f)
        assertTrue("Title follows the artwork without a large empty gap", titleBounds.top - art.bottom <= 8f)
        assertTrue("Artist follows the title on its own line", artistBounds.top >= titleBounds.bottom)
        assertEquals("Artist and album form a quieter grouped line", artistBounds.top, albumBounds.top, .5f)
        assertTrue("Metadata targets never overlap", artistBounds.right <= albumBounds.left)
        for (label in listOf("Open queue", "Player options")) {
            val control = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
            assertTrue("$label stays below the artwork", control.top >= art.bottom)
            assertTrue("$label keeps a 48 dp target", control.width >= 48 && control.height >= 48)
        }
    }

    @Test
    fun coverTonesStayBrightWhileKeepingReadableTextContrast() {
        val mutedCover = Color(0xFF39314F)
        val foreground = Color(0xFFF2F2F2)
        val dimReference = lerp(Color(0xFF141414), mutedCover, .42f)
        val brighter = artworkBackdropColor(mutedCover, true, foreground)
        assertTrue("Keep the artwork backdrop bright enough for muted covers", brighter.luminance() > dimReference.luminance() * 3)
        for (cover in listOf(mutedCover, Color.Red, Color.Blue, Color.Yellow, Color.White, Color.Black)) {
            for (dark in listOf(true, false)) {
                val text = if (dark) foreground else Color(0xFF202020)
                val background = artworkBackdropColor(cover, dark, text)
                val contrast = (maxOf(text.luminance(), background.luminance()) + .05f) /
                    (minOf(text.luminance(), background.luminance()) + .05f)
                assertTrue("Player text must remain readable on $cover in dark=$dark", contrast >= 5f)
            }
        }
    }

    @Test
    fun artistAndAlbumMarqueesMoveLongTextWithinTheirOwnTargets() {
        // Compose's auto-advancing test clock cancels infinite animations when they start.
        // Opt into manual frames before composition so marquee's real animation stays alive.
        compose.mainClock.autoAdvance = false
        val longMetadata = track.copy(artist = "An artist with a very long name that cannot fit across the whole player",
            album = "An album with a very long title that cannot fit across the whole player")
        player(360.dp, 640.dp, 1.3f, displayedTrack = longMetadata)
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val artist = compose.onNodeWithContentDescription("Open artist: ${longMetadata.artist}")
        val album = compose.onNodeWithContentDescription("Open album: ${longMetadata.album}")
        val beforeArtist = artist.captureToImage().asAndroidBitmap()
        val beforeAlbum = album.captureToImage().asAndroidBitmap()
        compose.mainClock.advanceTimeBy(4_000)
        compose.waitForIdle()
        val afterArtist = artist.captureToImage().asAndroidBitmap()
        val afterAlbum = album.captureToImage().asAndroidBitmap()
        for ((before, after) in listOf(beforeArtist to afterArtist, beforeAlbum to afterAlbum)) {
            var textPixelsChanged = 0
            for (x in 0 until before.width) for (y in 0 until before.height) {
                if (before.getPixel(x, y) != after.getPixel(x, y)) textPixelsChanged++
            }
            assertTrue("Long metadata must visibly scroll", textPixelsChanged > 20)
        }
    }

    @Test
    fun onlineSearchUsesAndroidChooserAndTheStandardSearchQueryContract() {
        val song = track.copy(artist = "Pastel*Palettes & friends", title = "SAKURAスキップ / live?")
        val query = "${song.artist} ${song.title}"
        val chooser = trackSearchChooser(song)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals(false, chooser.getBooleanExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, true))
        val search = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_WEB_SEARCH, search.action)
        assertEquals(query, search.getStringExtra(SearchManager.QUERY))
        assertEquals(null, search.component)
        assertEquals(null, search.`package`)
        val fallback = requireNotNull(trackSearchChooser(song, browserFallback = true)
            .getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_VIEW, fallback.action)
        assertEquals("https", fallback.data?.scheme)
        assertEquals(query, fallback.data?.getQueryParameter("q"))
        assertEquals(null, fallback.component)
        assertEquals(null, fallback.`package`)
    }

    @Test
    fun searchFallsBackToABrowserChooserWhenNoAppHandlesWebSearch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(null, context.packageManager.resolveActivity(
            Intent(Intent.ACTION_WEB_SEARCH), PackageManager.MATCH_DEFAULT_ONLY))
        var launched: Intent? = null
        val recordingContext = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { launched = intent }
        }
        launchTrackSearch(recordingContext, track)
        val chooser = requireNotNull(launched)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val request = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_VIEW, request.action)
        assertEquals("https", request.data?.scheme)
        assertEquals("${track.artist} ${track.title}", request.data?.getQueryParameter("q"))
        assertEquals(null, request.component)
        assertEquals(null, request.`package`)
    }

    @Test
    fun nextAndPreviousSlideCoversAndMetadataInOppositeDirections() {
        val second = track.copy(id = "second", title = "A different song", artist = "Another artist", album = "Another album")
        var displayed by mutableStateOf(track)
        compose.setContent {
            LunaTheme(AppSettings()) {
                // Deliberately keep the index fixed: button direction must also work with a
                // shuffled/windowed queue instead of depending on ascending queue indices.
                PlayerLayout(displayed, PlaybackState(currentTrack = displayed, queue = listOf(displayed)),
                    artwork = { item, size -> Box(size.background(if (item.id == track.id) Color.Blue else Color.Magenta)
                        .semantics { contentDescription = "Cover ${item.id}" }) },
                    menu = {}, onPlayPause = {}, onPrevious = { displayed = track },
                    onNext = { displayed = second }, onSeek = {}, onShuffle = {}, onQueue = {},
                    modifier = Modifier.requiredSize(360.dp, 640.dp))
            }
        }
        compose.mainClock.autoAdvance = false
        val original = compose.onNodeWithContentDescription("Cover layout", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val originalTitle = compose.onNodeWithContentDescription("Open track: ${track.title}").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("Next track").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(160)
        compose.waitForIdle()
        val outgoing = compose.onNodeWithContentDescription("Cover layout", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val incoming = compose.onNodeWithContentDescription("Cover second", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Next sends the previous cover visibly left", outgoing.right < original.right - 25f)
        assertTrue("The next cover enters from the right", incoming.left > original.left + 25f)
        assertTrue("The title follows the cover's direction",
            compose.onNodeWithContentDescription("Open track: ${second.title}").fetchSemanticsNode().boundsInRoot.left > originalTitle.left + 10f)
        compose.onNodeWithContentDescription("Open artist: ${second.artist}").assertExists()
        compose.onNodeWithContentDescription("Open album: ${second.album}").assertExists()
        compose.onNodeWithContentDescription("Open track: ${track.title}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Open artist: ${track.artist}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Open album: ${track.album}").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription("Cover layout", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Cover second", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Previous track").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(160)
        compose.waitForIdle()
        val returning = compose.onNodeWithContentDescription("Cover layout", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val leaving = compose.onNodeWithContentDescription("Cover second", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Previous brings the earlier cover in from the left", returning.right < original.right - 25f)
        assertTrue("The later cover exits toward the right", leaving.left > original.left + 25f)
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription("Cover second", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(original, compose.onNodeWithContentDescription("Cover layout", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun reversingDirectionDuringATrackTransitionSettlesOnTheCurrentSong() {
        var displayed by mutableStateOf(track)
        val second = track.copy(id = "second", title = "A different song")
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(displayed, PlaybackState(currentTrack = displayed, queue = listOf(track, second), index = if (displayed.id == second.id) 1 else 0),
                    artwork = { item, size -> Box(size.semantics { contentDescription = "Cover ${item.id}" }) },
                    menu = {}, onPlayPause = {}, onPrevious = { displayed = track }, onNext = { displayed = second },
                    onSeek = {}, onShuffle = {}, onQueue = {}, gesturesEnabled = true,
                    modifier = Modifier.requiredSize(360.dp, 640.dp))
            }
        }
        compose.mainClock.autoAdvance = false
        val art = compose.onNodeWithTag("player-artwork")
        art.performTouchInput { swipeLeft(durationMillis = 160) }
        compose.mainClock.advanceTimeBy(80)
        compose.waitForIdle()
        art.performTouchInput { swipeRight(durationMillis = 160) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(track.id, displayed.id) }
        compose.onNodeWithContentDescription("Cover second", useUnmergedTree = true).assertDoesNotExist()
        val settled = compose.onNodeWithContentDescription("Cover layout", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(art.fetchSemanticsNode().boundsInRoot, settled)
        compose.onNodeWithContentDescription("Open track: ${track.title}").assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).assertCountEquals(0)
    }

    @Test
    fun artworkTapHidesChosenActionsAndRestoresThemWhileKeepingAnEscapeMenu() {
        var favorites = 0
        var playlists = 0
        var next = 0
        compose.setContent {
            LunaTheme(AppSettings()) {
                PlayerLayout(track, PlaybackState(currentTrack = track, queue = listOf(track)),
                    artwork = { _, modifier -> Box(modifier.background(Color.Blue)) },
                    menu = { IconButton({}) { Icon(Icons.Rounded.MoreVert, "Player options") } },
                    onPlayPause = {}, onPrevious = {}, onNext = { next++ }, onSeek = {}, onShuffle = {}, onQueue = {},
                    onFavorite = { favorites++ }, onPlaylist = { playlists++ }, gesturesEnabled = true,
                    modifier = Modifier.requiredSize(360.dp, 640.dp))
            }
        }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Favorite").performClick()
        compose.onNodeWithContentDescription("Add to playlist").performClick()
        assertEquals(1, favorites); assertEquals(1, playlists)
        compose.onNodeWithContentDescription("Hide artwork controls").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        listOf("Favorite", "Add to playlist", "Open queue").forEach {
            compose.onNodeWithContentDescription(it).assertDoesNotExist()
        }
        compose.onNodeWithContentDescription("Player options").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show artwork controls").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Favorite").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide artwork controls").performTouchInput { swipeLeft() }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals("Swiping should change tracks, without hiding the controls", 1, next)
        compose.onNodeWithContentDescription("Favorite").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide artwork controls").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(3_300)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Favorite").assertIsDisplayed()
    }

    @Test
    fun artworkColorIsOptionalAndUsesTheSelectedCover() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "player-color-fixture.png")
        val cover = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        file.outputStream().use { cover.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val repository = LibraryRepository(context)
        var enabled by mutableStateOf(AppSettings().artworkBackground)
        var observed = Color.Transparent
        var neutral = Color.Transparent
        compose.setContent {
            LunaTheme(AppSettings()) {
                neutral = MaterialTheme.colorScheme.background
                ArtworkPlayerTheme(track.copy(artworkUri = file.toURI().toString()), repository, enabled) {
                    val background = MaterialTheme.colorScheme.background
                    SideEffect { observed = background }
                    Box(Modifier.size(100.dp).background(background))
                }
            }
        }
        compose.waitUntil(15_000) {
            compose.waitForIdle()
            observed.red > observed.green + .1f
        }
        compose.runOnIdle { enabled = false }
        compose.waitForIdle()
        assertEquals("Disabling artwork color restores the neutral theme", neutral, observed)
    }

    @Test
    fun metadataListSettlesAtBottomAfterRepeatedFlings() {
        val details = TrackDetails((1..60).map { "Field $it" to "Value $it" })
        var dismissals = 0
        compose.setContent {
            LunaTheme(AppSettings()) {
                TrackInformationSheet(track, details, null,
                    artwork = { Box(it.background(MaterialTheme.colorScheme.surfaceContainerHigh)) }, onDismiss = { dismissals++ })
            }
        }
        val list = compose.onNodeWithTag("track-details-list")
        val surface = compose.onNodeWithTag("track-information-surface")
        val close = compose.onNodeWithContentDescription("Close track information")
        // Listening history and Embedded tags follow the final metadata value. Reach the
        // actual list boundary before measuring an edge fling, not merely Field 60.
        compose.onNodeWithContentDescription("Scrollbar").performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue(it(1f))
        }
        compose.waitForIdle()
        compose.onNodeWithText("Value 60").assertIsDisplayed()
        val footer = compose.onNodeWithTag("info-section-embedded").assertIsDisplayed()
        val initialSurface = surface.fetchSemanticsNode().boundsInRoot
        val initialClose = close.fetchSemanticsNode().boundsInRoot
        fun assertFixedBounds(message: String, expected: Rect, actual: Rect) {
            // Dialog window bounds can round by one physical pixel as insets settle.
            assertEquals("$message (left)", expected.left, actual.left, 1f)
            assertEquals("$message (top)", expected.top, actual.top, 1f)
            assertEquals("$message (right)", expected.right, actual.right, 1f)
            assertEquals("$message (bottom)", expected.bottom, actual.bottom, 1f)
        }
        val initial = compose.onNodeWithText("Value 60").fetchSemanticsNode().boundsInRoot
        val initialFooter = footer.fetchSemanticsNode().boundsInRoot
        repeat(3) {
            list.performTouchInput { swipeUp() }
            compose.waitForIdle()
            assertFixedBounds("An edge fling must leave the information page fixed", initialSurface, surface.fetchSemanticsNode().boundsInRoot)
            assertFixedBounds("The close control must remain fixed", initialClose, close.fetchSemanticsNode().boundsInRoot)
            // Both row bounds and their distance from the bottom must remain within
            // one physical pixel; no actual overscroll or sheet translation is allowed.
            assertFixedBounds("Final metadata must stay fixed", initial, compose.onNodeWithText("Value 60").fetchSemanticsNode().boundsInRoot)
            assertFixedBounds("The final section must stay fixed", initialFooter, footer.fetchSemanticsNode().boundsInRoot)
            val settledBottom = surface.fetchSemanticsNode().boundsInRoot.bottom
            assertEquals("At the boundary, final metadata must not bounce", initialSurface.bottom - initial.top,
                settledBottom - compose.onNodeWithText("Value 60").fetchSemanticsNode().boundsInRoot.top, 1f)
            assertEquals("The final section must not bounce", initialSurface.bottom - initialFooter.top,
                settledBottom - footer.fetchSemanticsNode().boundsInRoot.top, 1f)
            compose.runOnIdle { assertEquals("Scrolling must not dismiss information", 0, dismissals) }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onNodeWithText("Value 60").assertIsDisplayed()
        assertEquals("Metadata must remain settled after an edge fling", initialSurface.bottom - initial.top,
            surface.fetchSemanticsNode().boundsInRoot.bottom - compose.onNodeWithText("Value 60").fetchSemanticsNode().boundsInRoot.top, 1f)
        assertFixedBounds("Final metadata must stay settled", initial, compose.onNodeWithText("Value 60").fetchSemanticsNode().boundsInRoot)
        assertFixedBounds("The final section must stay settled", initialFooter, footer.fetchSemanticsNode().boundsInRoot)
        assertFixedBounds("The information page must stay settled", initialSurface, surface.fetchSemanticsNode().boundsInRoot)
        close.assertIsDisplayed()
    }

    @Test
    fun separateMetadataAndOverlayActionsStayAvailableAsAUserChoice() {
        player(360.dp, 640.dp, 1.3f, appearance = PlayerAppearance(metadata = "separate",
            titleAlignment = "start", actionsPlacement = "overlay", controlsStyle = "soft-square", artworkCorners = 0))
        assertPlayerFits()
        val art = compose.onNodeWithTag("player-artwork").fetchSemanticsNode().boundsInRoot
        val artist = compose.onNodeWithContentDescription("Open artist: ${track.artist}").fetchSemanticsNode().boundsInRoot
        val album = compose.onNodeWithContentDescription("Open album: ${track.album}").fetchSemanticsNode().boundsInRoot
        assertTrue(album.top >= artist.bottom)
        val queue = compose.onNodeWithContentDescription("Open queue").fetchSemanticsNode().boundsInRoot
        assertTrue("Overlay placement puts actions inside the cover", queue.top >= art.top && queue.bottom <= art.bottom)
    }

    @Test
    fun selectedActionsKeepTheirOrderAndCallbacksWithMenuAlwaysReachable() {
        var sound = 0; var details = 0; var queue = 0
        player(360.dp, 640.dp, 1f,
            appearance = PlayerAppearance(actions = listOf("details", "sound", "queue")),
            onSound = { sound++ }, onDetails = { details++ }, onQueue = { queue++ })
        val detailsBounds = compose.onNodeWithContentDescription("Track information").fetchSemanticsNode().boundsInRoot
        val soundBounds = compose.onNodeWithContentDescription("Sound").fetchSemanticsNode().boundsInRoot
        val queueBounds = compose.onNodeWithContentDescription("Open queue").fetchSemanticsNode().boundsInRoot
        assertTrue(detailsBounds.right <= soundBounds.left && soundBounds.right <= queueBounds.left)
        compose.onNodeWithContentDescription("Track information").performClick()
        compose.onNodeWithContentDescription("Sound").performClick()
        compose.onNodeWithContentDescription("Open queue").performClick()
        compose.onNodeWithContentDescription("Player options").assertIsDisplayed()
        compose.onNodeWithContentDescription("Add to playlist").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, sound); assertEquals(1, details); assertEquals(1, queue) }
    }

    @Test
    fun artworkFocusedVariantHidesMetadataAndActionsWithoutLosingEscapeOrTransport() {
        player(568.dp, 180.dp, 2f, appearance = PlayerAppearance(metadata = "none",
            actionsPlacement = "hidden", artworkScale = .65f, artworkCorners = 40))
        compose.onNodeWithContentDescription("Open artist: ${track.artist}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Open album: ${track.album}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Favorite").assertDoesNotExist()
        val viewport = compose.onNodeWithTag("player-layout").fetchSemanticsNode().boundsInRoot
        listOf("Player options", "Play", "Previous track", "Next track", "Track position").forEach { label ->
            val bounds = compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$label stays inside the short viewport", bounds.top >= viewport.top && bounds.bottom <= viewport.bottom)
            if (label != "Track position") assertTrue("$label retains a 48 dp target", bounds.width >= 48 && bounds.height >= 48)
        }
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).assertCountEquals(0)
    }

    @Test
    fun configurableArtworkGesturesRunOnlyTheirAssignedActions() {
        var sound = 0; var library = 0; var play = 0; var customize = 0; var next = 0
        player(360.dp, 640.dp, 1f, gesturesEnabled = { true }, onSound = { sound++ },
            onLibrary = { library++ }, onPlayPause = { play++ }, onCustomize = { customize++ }, onNext = { next++ },
            appearance = PlayerAppearance(swipeUp = "sound", swipeDown = "none",
                artworkTap = "play", artworkLongPress = "customize", motion = "off"))
        val art = compose.onNodeWithTag("player-artwork")
        art.performTouchInput { click() }
        art.performTouchInput { longClick() }
        art.performTouchInput { swipeUp() }
        art.performTouchInput { swipeDown() }
        art.performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(1, play); assertEquals(1, customize); assertEquals(1, sound)
            assertEquals(0, library); assertEquals(1, next)
        }
        assertEquals("Motion off keeps the player anchored", 0f,
            compose.onNodeWithTag("player-content").fetchSemanticsNode().boundsInRoot.top, .5f)
    }

    @Test
    fun narrowOverlayPreservesEveryChosenActionThroughOverflow() {
        var sound = 0
        player(568.dp, 180.dp, 2f, appearance = PlayerAppearance(actionsPlacement = "overlay",
            artworkScale = .65f, actions = listOf("queue", "favorite", "playlist", "sound", "menu")),
            onSound = { sound++ })
        compose.onNodeWithContentDescription("More player actions").assertIsDisplayed().performClick()
        compose.onNodeWithText("Sound").performClick()
        compose.runOnIdle { assertEquals(1, sound) }
        compose.onNodeWithContentDescription("More player actions").performClick()
        compose.onNodeWithContentDescription("Player options").assertIsDisplayed()
    }

    private fun player(width: Dp, height: Dp, fontScale: Float,
        gesturesEnabled: () -> Boolean = { false }, onPrevious: () -> Unit = {}, onNext: () -> Unit = {},
        onQueue: () -> Unit = {}, onLibrary: () -> Unit = {}, waveform: Waveform? = null,
        onSeek: (Long) -> Unit = {}, onArtist: () -> Unit = {}, onAlbum: () -> Unit = {}, onRepeat: () -> Unit = {},
        onTitle: () -> Unit = {}, displayedTrack: Track = track,
        appearance: PlayerAppearance = PlayerAppearance(), onSound: () -> Unit = {}, onDetails: () -> Unit = {},
        onFavorite: () -> Unit = {}, onCustomize: () -> Unit = {}, onPlayPause: () -> Unit = {},
        playbackState: (() -> PlaybackState)? = null, onPreviousGesture: ((Boolean) -> Unit)? = null,
    ) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                LunaTheme(AppSettings()) {
                    Surface(Modifier.fillMaxSize()) {
                      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                        PlayerLayout(displayedTrack, playbackState?.invoke() ?: PlaybackState(currentTrack = displayedTrack,
                            queue = listOf(displayedTrack.copy(id = "before"), displayedTrack, displayedTrack.copy(id = "after")),
                            index = 1, durationMs = displayedTrack.durationMs),
                            artwork = { _, size -> Box(size.background(MaterialTheme.colorScheme.surfaceContainerHigh)) },
                            menu = { IconButton({}, Modifier.size(48.dp)) { Icon(Icons.Rounded.MoreVert, "Player options") } },
                            onPlayPause = onPlayPause, onPrevious = onPrevious, onNext = onNext, onSeek = onSeek,
                            onShuffle = {}, onQueue = onQueue, onLibrary = onLibrary,
                            gesturesEnabled = gesturesEnabled(), waveform = waveform,
                            onArtist = onArtist, onAlbum = onAlbum, onRepeat = onRepeat, onTitle = onTitle,
                            appearance = appearance, onSound = onSound, onDetails = onDetails,
                            onFavorite = onFavorite, onCustomize = onCustomize,
                            onPreviousGesture = onPreviousGesture,
                            modifier = Modifier.requiredSize(width, height))
                      }
                    }
                }
            }
        }
    }

    private fun assertPlayerFits() {
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).assertCountEquals(0)
        val viewport = compose.onNodeWithTag("player-layout").fetchSemanticsNode().boundsInRoot
        for (label in listOf("Player options", "Play", "Previous track", "Next track", "Track position", "Open queue",
            "Repeat off", "Open artist: ${track.artist}", "Open album: ${track.album}", "Open track: ${track.title}")) {
            val node = compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode()
            val bounds = node.boundsInRoot
            assertTrue("$label must fit horizontally: $bounds in $viewport", bounds.left >= viewport.left && bounds.right <= viewport.right)
            assertTrue("$label must fit vertically: $bounds in $viewport", bounds.top >= viewport.top && bounds.bottom <= viewport.bottom)
            if (label.startsWith("Open artist:") || label.startsWith("Open album:") || label.startsWith("Open track:")) {
                assertTrue("Metadata links need a 48 dp touch target", bounds.height >= 48f)
            }
        }
    }
}
