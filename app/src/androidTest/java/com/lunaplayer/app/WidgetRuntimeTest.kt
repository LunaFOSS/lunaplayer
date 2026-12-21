package com.lunaplayer.app

import android.app.ActivityManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.ImageView
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackOptions
import com.lunaplayer.app.playback.PlaybackService
import com.lunaplayer.app.playback.PlayerConnection
import com.lunaplayer.app.widget.ArtworkPlayerWidget
import com.lunaplayer.app.widget.CompactPlayerWidget
import com.lunaplayer.app.widget.PlaybackWidgets
import com.lunaplayer.app.widget.WidgetConfigurationActivity
import com.lunaplayer.app.widget.WidgetAppearance
import com.lunaplayer.app.widget.WidgetArtwork
import com.lunaplayer.app.widget.WidgetButtonStyle
import com.lunaplayer.app.widget.WidgetControl
import com.lunaplayer.app.widget.WidgetControlsPlacement
import com.lunaplayer.app.widget.WidgetContentPosition
import com.lunaplayer.app.widget.WidgetFont
import com.lunaplayer.app.widget.WidgetPreferences
import com.lunaplayer.app.widget.WidgetTextAlignment
import com.lunaplayer.app.widget.WidgetTextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** A real AppWidgetHost consumes provider updates and dispatches each actual RemoteViews click. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class WidgetRuntimeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation
    private val manager get() = AppWidgetManager.getInstance(context)

    @Test fun hostedWidgetsControlNativePlaybackResizeOpenPlayerAndResumeAColdService() {
        checkRequestedBuild()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val host = main { AppWidgetHost(context, 904091) }
        var connection: PlayerConnection? = null
        var reopened: MainActivity? = null
        var primaryFailure: Throwable? = null
        try {
            val providers = manager.installedProviders.associateBy { it.provider }
            val compactInfo = requireNotNull(providers[ComponentName(context, CompactPlayerWidget::class.java)]) {
                "Compact widget must be discoverable by Android's widget picker"
            }
            val artworkInfo = requireNotNull(providers[ComponentName(context, ArtworkPlayerWidget::class.java)]) {
                "Artwork widget must be discoverable by Android's widget picker"
            }
            assertEquals(0, compactInfo.updatePeriodMillis)
            assertEquals(0, artworkInfo.updatePeriodMillis)
            assertEquals(ComponentName(context, WidgetConfigurationActivity::class.java), artworkInfo.configure)
            assertEquals(ComponentName(context, WidgetConfigurationActivity::class.java), compactInfo.configure)
            assertEquals(AppWidgetProviderInfo.RESIZE_HORIZONTAL or AppWidgetProviderInfo.RESIZE_VERTICAL, artworkInfo.resizeMode)
            main { host.deleteHost(); host.startListening() }
            val compact = bind(host, compactInfo, 280, 64)
            val artwork = bind(host, artworkInfo, 320, 260)
            connection = main { PlayerConnection(context) }
            var player = requireNotNull(connection)
            await("widget test controller") { player.state.value.connected }
            main {
                player.clearLoop(); player.cancelSleepTimer(); player.bindOutputPreset(null)
                player.resetSound(); player.setPlaybackOptions(PlaybackOptions(previousRestartsTrack = false)); player.setShuffle(false)
            }
            val fixtureArtwork = AudioFixtures.tracks(context).first().artworkUri
            val tracks = List(3) { index -> Track("widget-native:$index",
                "content://com.lunaplayer.app.test.playback/widget$index.wav", "Widget fixture $index",
                artist = "Instrumentation", album = "Widget album", durationMs = 24_000,
                mimeType = "audio/wav", fileName = "widget$index.wav", artworkUri = fixtureArtwork) }
            main { player.play(tracks, 1) }
            await("native playback and widget metadata") {
                player.state.value.isPlaying && player.state.value.positionMs >= 250 &&
                    title(compact) == tracks[1].title && title(artwork) == tracks[1].title && description(artwork, R.id.widget_play) == "Pause"
            }
            // Native playback proves asynchronous queue restoration has finished before resetting repeat.
            repeat(2) {
                if (player.state.value.repeatMode != Player.REPEAT_MODE_OFF) {
                    val previous = player.state.value.repeatMode
                    main { player.cycleRepeat() }
                    await("repeat baseline") { player.state.value.repeatMode != previous }
                }
            }
            assertEquals("Instrumentation · Widget album", main { artwork.findViewById<TextView>(R.id.widget_artist).text.toString() })
            assertEquals(View.GONE, main { compact.findViewById<View>(R.id.widget_artwork).visibility })
            layout(compact, 280, 64)
            assertCompactContentFits(compact)
            await("full widget background cover decoded") {
                main { artwork.findViewById<ImageView>(R.id.widget_artwork).drawable is BitmapDrawable }
            }
            layout(artwork, 320, 260)
            main {
                val cover = artwork.findViewById<ImageView>(R.id.widget_artwork)
                assertEquals(artwork.width - artwork.paddingLeft - artwork.paddingRight, cover.width)
                assertEquals(artwork.height - artwork.paddingTop - artwork.paddingBottom, cover.height)
                assertEquals(ImageView.ScaleType.CENTER_CROP, cover.scaleType)
            }
            scenario.close()

            click(compact, R.id.widget_play)
            await("widget pause without activity") { !player.state.value.isPlaying && description(artwork, R.id.widget_play) == "Play" }
            val pausedAt = player.state.value.positionMs
            click(artwork, R.id.widget_play)
            await("widget resume advances native clock") { player.state.value.isPlaying && player.state.value.positionMs > pausedAt + 200 }
            click(compact, R.id.widget_next)
            await("widget next") { player.state.value.currentTrack?.id == tracks[2].id && title(artwork) == tracks[2].title }
            click(artwork, R.id.widget_previous)
            await("widget previous") { player.state.value.currentTrack?.id == tracks[1].id && title(compact) == tracks[1].title }
            click(artwork, R.id.widget_shuffle)
            await("widget shuffle on") { player.state.value.shuffle && description(artwork, R.id.widget_shuffle) == "Shuffle on" }
            click(artwork, R.id.widget_shuffle)
            await("widget shuffle off") { !player.state.value.shuffle && description(artwork, R.id.widget_shuffle) == "Shuffle off" }
            for ((mode, label) in listOf(Player.REPEAT_MODE_ALL to "Repeat all", Player.REPEAT_MODE_ONE to "Repeat one", Player.REPEAT_MODE_OFF to "Repeat off")) {
                click(artwork, R.id.widget_repeat)
                await("widget $label") { player.state.value.repeatMode == mode && description(artwork, R.id.widget_repeat) == label }
            }
            // Dispatch on one main-thread turn, before either broadcast can connect or
            // acknowledge the other. Both repeat taps must count, then both shuffle taps.
            main {
                artwork.findViewById<View>(R.id.widget_repeat).performClick()
                artwork.findViewById<View>(R.id.widget_repeat).performClick()
            }
            await("rapid repeat taps each count") {
                player.state.value.repeatMode == Player.REPEAT_MODE_ONE && description(artwork, R.id.widget_repeat) == "Repeat one"
            }
            click(artwork, R.id.widget_repeat)
            await("repeat off after rapid taps") { player.state.value.repeatMode == Player.REPEAT_MODE_OFF && description(artwork, R.id.widget_repeat) == "Repeat off" }
            // A repeat change sent after two shuffle taps provides an observable command
            // boundary; the even shuffle burst must leave its original state intact.
            main {
                repeat(2) { artwork.findViewById<View>(R.id.widget_shuffle).performClick() }
                artwork.findViewById<View>(R.id.widget_repeat).performClick()
            }
            await("rapid shuffle command boundary") { player.state.value.repeatMode == Player.REPEAT_MODE_ALL }
            await("both rapid shuffle taps count") { !player.state.value.shuffle && description(artwork, R.id.widget_shuffle) == "Shuffle off" }
            click(artwork, R.id.widget_shuffle)
            await("shuffle starts enabled") { player.state.value.shuffle && description(artwork, R.id.widget_shuffle) == "Shuffle on" }
            main {
                repeat(2) { artwork.findViewById<View>(R.id.widget_shuffle).performClick() }
                artwork.findViewById<View>(R.id.widget_repeat).performClick()
            }
            await("second rapid shuffle command boundary") { player.state.value.repeatMode == Player.REPEAT_MODE_ONE }
            await("even shuffle burst preserves enabled state") { player.state.value.shuffle && description(artwork, R.id.widget_shuffle) == "Shuffle on" }
            main {
                repeat(3) { artwork.findViewById<View>(R.id.widget_shuffle).performClick() }
                artwork.findViewById<View>(R.id.widget_repeat).performClick()
            }
            await("odd rapid shuffle taps each count") {
                !player.state.value.shuffle && description(artwork, R.id.widget_shuffle) == "Shuffle off" &&
                    player.state.value.repeatMode == Player.REPEAT_MODE_OFF
            }
            main {
                repeat(3) { artwork.findViewById<View>(R.id.widget_shuffle).performClick() }
                artwork.findViewById<View>(R.id.widget_repeat).performClick()
            }
            await("odd shuffle burst from disabled state") {
                player.state.value.shuffle && description(artwork, R.id.widget_shuffle) == "Shuffle on" &&
                    player.state.value.repeatMode == Player.REPEAT_MODE_ALL
            }
            click(artwork, R.id.widget_repeat)
            await("repeat one before restore") { player.state.value.repeatMode == Player.REPEAT_MODE_ONE }
            click(artwork, R.id.widget_shuffle); click(artwork, R.id.widget_repeat)
            await("restore widget modes") { !player.state.value.shuffle && player.state.value.repeatMode == Player.REPEAT_MODE_OFF }
            assertNull(player.state.value.error)
            assertEquals(0, player.state.value.audioUnderruns)
            assertEquals(0, player.state.value.engineRecoveries)

            // Reproduce restore-complete/current-item lag without timing guesses: a source
            // lease leaves the saved logical track present and the native timeline empty.
            // Widgets must send the command to the service rather than dropping it based
            // on controller metadata. Repeat must not reopen the guarded source.
            val observerFuture = main { MediaController.Builder(context,
                SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync() }
            try {
                val observer = observerFuture.get(10, TimeUnit.SECONDS)
                val lease = runBlocking { player.prepareForTagEdit(tracks[1]) }
                try {
                    await("restored logical track without controller current item") {
                        main { observer.currentMediaItem == null && observer.sessionExtras.getBoolean("restoreComplete") } &&
                            player.state.value.currentTrack?.id == tracks[1].id && !player.state.value.isPlaying
                    }
                    click(artwork, R.id.widget_repeat)
                    await("widget action reaches service with null controller metadata") {
                        player.state.value.repeatMode == Player.REPEAT_MODE_ALL
                    }
                    assertNull(main { observer.currentMediaItem })
                    assertFalse(player.state.value.isPlaying)
                    main { repeat(2) { artwork.findViewById<View>(R.id.widget_repeat).performClick() } }
                    await("widget mode restored while source remains guarded") { player.state.value.repeatMode == Player.REPEAT_MODE_OFF }
                } finally { runBlocking { player.completeTagEdit(lease, null) } }
                await("widget source lease released") { main { observer.currentMediaItem != null } }
            } finally { main { MediaController.releaseFuture(observerFuture) } }
            click(compact, R.id.widget_play)
            await("widget resumes after source lease") { player.state.value.isPlaying }

            // Narrow widgets retain their full cover and hide only optional mode controls.
            for (width in listOf(240, 256, 287)) {
                main { manager.updateAppWidgetOptions(artwork.appWidgetId, options(width, 260)) }
                await("${width}dp artwork hides mode buttons") { main { artwork.findViewById<View>(R.id.widget_repeat)?.visibility == View.GONE } }
                layout(artwork, width, 260)
                main { assertEquals(View.VISIBLE, artwork.findViewById<View>(R.id.widget_artwork).visibility) }
                assertControlsFit(artwork, listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next))
            }
            main { manager.updateAppWidgetOptions(artwork.appWidgetId, options(288, 260)) }
            await("expanded controls at minimum width") { main { artwork.findViewById<View>(R.id.widget_repeat)?.visibility == View.VISIBLE } }
            layout(artwork, 288, 260)
            assertControlsFit(artwork, listOf(R.id.widget_shuffle, R.id.widget_previous, R.id.widget_play, R.id.widget_next, R.id.widget_repeat))
            main { manager.updateAppWidgetOptions(artwork.appWidgetId, options(320, 140)) }
            layout(artwork, 320, 140)
            assertControlsFit(artwork, listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next))
            main { manager.updateAppWidgetOptions(artwork.appWidgetId, options(320, 100)) }
            await("short artwork remains compact") { title(artwork) == tracks[1].title && main { artwork.findViewById<View>(R.id.widget_repeat)?.visibility != View.VISIBLE } }
            layout(artwork, 320, 100)
            assertCompactContentFits(artwork)
            main { manager.updateAppWidgetOptions(artwork.appWidgetId, options(320, 260)) }
            await("expanded artwork controls return") { description(artwork, R.id.widget_repeat) == "Repeat off" }
            layout(artwork, 320, 260)

            // Save actual configuration UI changes and verify only this widget changes.
            val configuration = Intent(context, WidgetConfigurationActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, artwork.appWidgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<WidgetConfigurationActivity>(configuration).use { editor ->
                await("widget configuration sections") { findNode("Background") != null && findNode("Save") != null }
                clickSetting("Light")
                clickSetting("Edit Background opacity")
                setAccessibleText("Background opacity exact value", "73")
                clickLabel("Apply")
                clickLabel("Text")
                clickSetting("Title color")
                setAccessibleText("Color hex", "#invalid")
                await("invalid color disables Apply") {
                    var node = findNode("Apply color")
                    var disabled = false
                    while (node != null) {
                        if (!node.isEnabled) { disabled = true; break }
                        node = node.parent
                    }
                    disabled
                }
                setAccessibleText("Color hex", "#E6CC6600")
                editor.recreate()
                await("color draft survives editor recreation") { editableNode("Color hex")?.text?.toString() == "#E6CC6600" }
                clickLabel("Apply color")
                clickLabel("Buttons")
                clickLabel("Artwork")
                clickSetting("No artwork")
                clickLabel("Save")
                await("saved widget layout updates") { main {
                        artwork.findViewById<View>(R.id.widget_artwork).visibility == View.GONE &&
                        artwork.findViewById<TextView>(R.id.widget_title).currentTextColor == 0xE6CC6600.toInt()
                } }
            }
            val savedAppearance = runBlocking(Dispatchers.IO) { WidgetPreferences.read(context, artwork.appWidgetId, true) }
            assertEquals(73, savedAppearance.opacity)
            assertEquals(0xE6CC6600.toInt(), savedAppearance.title.color)
            layout(artwork, 320, 260)
            assertCompactContentFits(artwork)
            main { assertEquals(android.graphics.Color.rgb(244, 244, 245), compact.findViewById<TextView>(R.id.widget_title).currentTextColor) }
            // Reopen after save: selecting another layout and cancelling must keep the saved appearance.
            ActivityScenario.launch<WidgetConfigurationActivity>(configuration).use { editor ->
                clickLabel("Artwork")
                await("reopened widget editor") { findNode("Artwork background") != null }
                clickLabel("Artwork background")
                editor.onActivity { it.finish() }
            }
            main {
                assertEquals(View.GONE, artwork.findViewById<View>(R.id.widget_artwork).visibility)
                assertEquals(0xE6CC6600.toInt(), artwork.findViewById<TextView>(R.id.widget_title).currentTextColor)
            }

            // Restore artwork for the remaining playback/launch/cold-service checks.
            ActivityScenario.launch<WidgetConfigurationActivity>(configuration).use {
                clickLabel("Artwork")
                await("widget editor restore") { findNode("Artwork background") != null }
                clickLabel("Artwork background")
                clickLabel("Background")
                clickSetting("Dark")
                clickLabel("Save")
                await("artwork settings restored") { description(artwork, R.id.widget_repeat) == "Repeat off" }
            }
            layout(artwork, 320, 260)

            val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
            automation.adoptShellPermissionIdentity("android.permission.START_ACTIVITIES_FROM_BACKGROUND")
            try {
                click(artwork, R.id.widget_details)
                reopened = instrumentation.waitForMonitorWithTimeout(monitor, 10_000) as? MainActivity
                assertNotNull("Widget metadata opens MainActivity", reopened)
            } finally { automation.dropShellPermissionIdentity(); instrumentation.removeMonitor(monitor) }
            assertEquals(MainActivity.ACTION_OPEN_PLAYER, main { reopened!!.intent.action })
            await("widget opens Player destination") { findNode("Player options") != null }
            val closingActivity = requireNotNull(reopened)
            main { closingActivity.finish() }
            // finish() starts the closing animation; the ViewModel/controller remains bound
            // until onDestroy. Wait for that binding to go before stopping the service.
            await("widget-opened activity destroyed") { main { closingActivity.isDestroyed } }
            reopened = null

            // Release all activity/controller bindings, stop the service, then use only the
            // retained widget to recreate it and restore its saved queue and native position.
            if (player.state.value.isPlaying) click(compact, R.id.widget_play)
            await("pause before service shutdown") { !player.state.value.isPlaying && description(compact, R.id.widget_play) == "Play" }
            main { player.seekTo(6_000) }
            await("save native seek position") { player.state.value.positionMs in 5_900..6_200 }
            main { player.release() }; connection = null
            context.stopService(Intent(context, PlaybackService::class.java))
            await("playback service destroyed") { !serviceRunning() }
            click(compact, R.id.widget_play)
            await("widget recreates service and publishes playing") { serviceRunning() && description(compact, R.id.widget_play) == "Pause" }
            connection = main { PlayerConnection(context) }
            player = requireNotNull(connection)
            await("cold widget resume restores queue and position") {
                player.state.value.connected && player.state.value.isPlaying &&
                    player.state.value.currentTrack?.id == tracks[1].id && player.state.value.queue.size == 3 && player.state.value.positionMs >= 6_000
            }
            val resumedAt = player.state.value.positionMs
            await("cold widget resume advances decoded audio") { player.state.value.positionMs > resumedAt + 200 }
            Log.i("LunaWidgetAcceptance", "2 Android-discovered hosted widgets; native play/pause/next/previous/shuffle/repeat; responsive narrow/short/expanded layouts; Player launch; cold-service queue and 6000ms position restore; underruns=${player.state.value.audioUnderruns}; recoveries=${player.state.value.engineRecoveries}")
        } catch (failure: Throwable) {
            primaryFailure = failure
            Log.e("LunaWidgetAcceptance", "Widget acceptance failed; state=${connection?.state?.value}", failure)
            throw failure
        } finally {
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) { runCatching(action).onFailure { failure ->
                if (cleanupFailure == null) cleanupFailure = failure else cleanupFailure!!.addSuppressed(failure)
            } }
            cleanup {
                val player = connection ?: main { PlayerConnection(context) }.also { connection = it }
                await("widget cleanup controller") { player.state.value.connected }
                main { player.clearLoop(); player.cancelSleepTimer(); player.resetSound(); player.setPlaybackOptions(PlaybackOptions()); player.clearQueue(); player.setShuffle(false) }
                await("widget queue cleanup") { player.state.value.queue.isEmpty() && player.state.value.options == PlaybackOptions() }
            }
            cleanup { main { connection?.release(); reopened?.finish(); host.stopListening(); host.deleteHost() } }
            cleanup { scenario.close() }
            cleanup { context.stopService(Intent(context, PlaybackService::class.java)) }
            cleanupFailure?.let { failure -> if (primaryFailure != null) primaryFailure!!.addSuppressed(failure) else throw failure }
        }
    }

    @Test fun richStylesReapplyOnARealHostWithoutLeakingIntoAnotherWidget() {
        val host = main { AppWidgetHost(context, 904093) }
        try {
            val provider = manager.installedProviders.first { it.provider == ComponentName(context, ArtworkPlayerWidget::class.java) }
            main { host.deleteHost(); host.startListening() }
            val first = bind(host, provider, 320, 260)
            val second = bind(host, provider, 320, 260)
            val track = AudioFixtures.tracks(context).first()
            PlaybackWidgets.publish(context, track, false, false, Player.REPEAT_MODE_OFF)
            await("both appearance fixtures render") { title(first) == track.title && title(second) == track.title }
            val customized = WidgetAppearance(
                backgroundColor = android.graphics.Color.rgb(20, 40, 60), cornerRadius = 32,
                horizontalPadding = 18, verticalPadding = 12,
                title = WidgetTextStyle(sizeSp = 24, bold = true, italic = true, font = WidgetFont.SERIF,
                    alignment = WidgetTextAlignment.CENTER, color = android.graphics.Color.CYAN),
                metadata = WidgetTextStyle(sizeSp = 11, font = WidgetFont.MONO, color = android.graphics.Color.YELLOW),
                buttonStyle = WidgetButtonStyle.CIRCLE, buttonColor = android.graphics.Color.rgb(90, 70, 130),
                iconColor = android.graphics.Color.WHITE, iconSize = 32, showModes = false,
                artworkOpacity = 70, artworkDim = 25, artworkCorners = 16, artworkShadow = true,
                showMetadataPanel = true, metadataPanelOpacity = 65, contentPosition = WidgetContentPosition.CENTER,
                showSettings = false, controlsPlacement = WidgetControlsPlacement.ABOVE,
                controlsAlignment = WidgetTextAlignment.END, buttonSpacing = 12,
                controlsOrder = listOf(WidgetControl.NEXT, WidgetControl.PLAY, WidgetControl.PREVIOUS, WidgetControl.SHUFFLE, WidgetControl.REPEAT),
            )
            assertTrue(runBlocking(Dispatchers.IO) { WidgetPreferences.save(context, first.appWidgetId, customized) })
            PlaybackWidgets.refresh(context)
            await("advanced text style reaches hosted widget") {
                main { first.findViewById<TextView>(R.id.widget_title).currentTextColor == android.graphics.Color.CYAN }
            }
            layout(first, 320, 260)
            main {
                val title = first.findViewById<TextView>(R.id.widget_title)
                assertEquals(24f * context.resources.displayMetrics.scaledDensity, title.textSize, .6f)
                val styled = title.text as Spanned
                assertTrue(styled.getSpans(0, styled.length, StyleSpan::class.java).any { it.style == android.graphics.Typeface.BOLD_ITALIC })
                assertTrue(styled.getSpans(0, styled.length, TypefaceSpan::class.java).any { it.family == "serif" })
                assertEquals(View.GONE, first.findViewById<View>(R.id.widget_configure).visibility)
                assertEquals(View.GONE, first.findViewById<View>(R.id.widget_repeat).visibility)
                assertEquals(android.graphics.Color.rgb(244, 244, 245), second.findViewById<TextView>(R.id.widget_title).currentTextColor)
                fun bounds(id: Int): Rect {
                    val view = first.findViewById<View>(id)
                    return Rect(0, 0, view.width, view.height).also { first.offsetDescendantRectToMyCoords(view, it) }
                }
                assertTrue("Buttons render above metadata", bounds(R.id.widget_controls).bottom <= bounds(R.id.widget_metadata).top)
                assertTrue("Saved button order reaches real host", bounds(R.id.widget_next).right < bounds(R.id.widget_play).left && bounds(R.id.widget_play).right < bounds(R.id.widget_previous).left)
                assertEquals(bounds(R.id.widget_controls).right, bounds(R.id.widget_previous).right)
            }
            assertControlsFit(first, listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next))

            // Reapply a different style into the same host: spans, images and visibility must reset.
            val reset = WidgetAppearance(artwork = WidgetArtwork.NONE, light = true, showModes = false)
            assertTrue(runBlocking(Dispatchers.IO) { WidgetPreferences.save(context, first.appWidgetId, reset) })
            PlaybackWidgets.refresh(context)
            await("style reset reaches hosted widget") {
                main { first.findViewById<TextView>(R.id.widget_title).currentTextColor == android.graphics.Color.rgb(26, 27, 29) }
            }
            main {
                val styled = first.findViewById<TextView>(R.id.widget_title).text as Spanned
                assertFalse(styled.getSpans(0, styled.length, StyleSpan::class.java).any { it.style and android.graphics.Typeface.ITALIC != 0 })
                assertEquals(View.GONE, first.findViewById<View>(R.id.widget_artwork).visibility)
            }
            main { manager.updateAppWidgetOptions(first.appWidgetId, options(240, 140)) }
            layout(first, 240, 140)
            assertControlsFit(first, listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next))
            assertCompactContentFits(first)
            assertEquals(reset, runBlocking(Dispatchers.IO) { WidgetPreferences.read(context, first.appWidgetId, true) })
        } finally {
            PlaybackWidgets.publish(context, null, false, false, Player.REPEAT_MODE_OFF)
            main { host.stopListening(); host.deleteHost() }
        }
    }

    @Test fun slowArtworkDoesNotDelayWidgetMetadataOrPlaybackFeedback() {
        val host = main { AppWidgetHost(context, 904092) }
        val slow = Track("widget-slow", "content://com.lunaplayer.app.test.playback/widget-slow-artwork.wav",
            "Slow cover fixture", artist = "Instrumentation")
        val next = slow.copy(id = "widget-after-slow", uri = "content://com.lunaplayer.app.test.playback/widget-fast-artwork.wav", title = "Next cover fixture")
        try {
            val provider = manager.installedProviders.first { it.provider == ComponentName(context, ArtworkPlayerWidget::class.java) }
            main { host.deleteHost(); host.startListening() }
            val view = bind(host, provider, 320, 260)
            PlaybackWidgets.publish(context, slow, false, false, Player.REPEAT_MODE_OFF)
            await("slow artwork read in progress") { slowArtworkOpen() }
            val start = SystemClock.elapsedRealtime()
            await("metadata while artwork provider is blocked", timeoutMs = 1_000) { title(view) == slow.title }
            PlaybackWidgets.publish(context, slow, true, false, Player.REPEAT_MODE_OFF)
            await("playback feedback while artwork provider is blocked", timeoutMs = 1_000) { description(view, R.id.widget_play) == "Pause" }
            PlaybackWidgets.publish(context, next, false, false, Player.REPEAT_MODE_OFF)
            await("new track while previous cover is blocked", timeoutMs = 1_000) { title(view) == next.title && description(view, R.id.widget_play) == "Play" }
            val elapsed = SystemClock.elapsedRealtime() - start
            assertTrue("Cover IO must still be blocked during feedback checks", slowArtworkOpen())
            await("slow artwork read completes") { !slowArtworkOpen() }
            assertEquals(next.title, title(view))
            Log.i("LunaWidgetAcceptance", "Widget metadata, play-state and next-track refresh completed in ${elapsed}ms during an actual 2500ms blocked artwork-provider read")
        } finally {
            PlaybackWidgets.publish(context, null, false, false, Player.REPEAT_MODE_OFF)
            main { host.stopListening(); host.deleteHost() }
        }
    }

    private fun slowArtworkOpen(): Boolean = context.contentResolver.call(
        Uri.parse("content://com.lunaplayer.app.test.playback"), "widgetArtworkOpen", null, null)?.getBoolean("open") == true

    private fun bind(host: AppWidgetHost, provider: AppWidgetProviderInfo, width: Int, height: Int): AppWidgetHostView {
        val id = main { host.allocateAppWidgetId() }
        automation.adoptShellPermissionIdentity("android.permission.BIND_APPWIDGET")
        try { assertTrue("Binding ${provider.provider.className}", manager.bindAppWidgetIdIfAllowed(id, provider.provider, options(width, height))) }
        finally { automation.dropShellPermissionIdentity() }
        return main { host.createView(context, id, provider) }.also { layout(it, width, height) }
    }
    private fun options(width: Int, height: Int) = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
    }
    private fun click(view: AppWidgetHostView, id: Int) = main {
        assertTrue("Widget click $id", requireNotNull(view.findViewById<View>(id)).performClick())
    }
    private fun assertControlsFit(view: AppWidgetHostView, ids: List<Int>) = main {
        val minimum = (48 * context.resources.displayMetrics.density).toInt()
        for (id in ids) {
            val button = requireNotNull(view.findViewById<View>(id))
            assertEquals(View.VISIBLE, button.visibility)
            assertTrue("Widget controls retain 48dp targets", button.width >= minimum && button.height >= minimum)
            val bounds = Rect(0, 0, button.width, button.height)
            view.offsetDescendantRectToMyCoords(button, bounds)
            assertTrue("Transport fits inside host insets: $bounds within ${view.width}x${view.height}",
                bounds.left >= view.paddingLeft && bounds.right <= view.width - view.paddingRight &&
                    bounds.top >= view.paddingTop && bounds.bottom <= view.height - view.paddingBottom)
        }
    }
    private fun assertCompactContentFits(view: AppWidgetHostView) {
        assertControlsFit(view, listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next))
        main {
            val details = requireNotNull(view.findViewById<View>(R.id.widget_details))
            val detailsBounds = Rect(0, 0, details.width, details.height)
            view.offsetDescendantRectToMyCoords(details, detailsBounds)
            for (id in listOf(R.id.widget_title, R.id.widget_artist)) {
                val text = requireNotNull(view.findViewById<TextView>(id))
                assertTrue("Both metadata rows have horizontal space", text.width > 0)
                assertTrue("Metadata row retains its full line height",
                    requireNotNull(text.layout).height + text.compoundPaddingTop + text.compoundPaddingBottom <= text.height)
                val bounds = Rect(0, 0, text.width, text.height)
                view.offsetDescendantRectToMyCoords(text, bounds)
                assertTrue("Metadata row is not clipped by its container: $bounds within $detailsBounds", detailsBounds.contains(bounds))
                assertTrue("Metadata row fits within host insets: $bounds within ${view.width}x${view.height}",
                    bounds.top >= view.paddingTop && bounds.bottom <= view.height - view.paddingBottom)
            }
        }
    }
    private fun title(view: AppWidgetHostView): String? = main { view.findViewById<TextView>(R.id.widget_title)?.text?.toString() }
    private fun description(view: AppWidgetHostView, id: Int): String? = main { view.findViewById<View>(id)?.contentDescription?.toString() }
    private fun layout(view: View, width: Int, height: Int) = main {
        val density = context.resources.displayMetrics.density
        val w = (width * density).toInt(); val h = (height * density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
    }

    @Suppress("DEPRECATION")
    private fun serviceRunning() = context.getSystemService(ActivityManager::class.java).getRunningServices(100)
        .any { it.service == ComponentName(context, PlaybackService::class.java) }
    private fun findNode(text: String): AccessibilityNodeInfo? {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        automation.rootInActiveWindow?.let(pending::addLast)
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (!node.refresh()) continue
            if (node.isVisibleToUser && (node.text?.toString() == text || node.contentDescription?.toString() == text)) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
        }
        return null
    }
    private fun clickLabel(text: String) {
        var target: AccessibilityNodeInfo? = null
        await("enabled clickable control for label '$text'") {
            // Compose can expose a text child separately from its clickable Row or chip.
            // Follow the accessibility parent chain rather than assuming the label owns the action.
            var node = findNode(text)
            while (node != null) {
                if (!node.refresh()) break
                if (node.isVisibleToUser && node.isEnabled && node.isClickable) {
                    target = node
                    break
                }
                node = node.parent
            }
            target != null
        }
        val clickable = requireNotNull(target)
        assertTrue("Accessibility click for '$text' on ${clickable.className} must be dispatched",
            clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }
    private fun clickSetting(text: String) {
        repeat(12) {
            if (findNode(text) != null) { clickLabel(text); return }
            val pending = ArrayDeque<AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let(pending::addLast)
            var scrolled = false
            while (pending.isNotEmpty()) {
                val node = pending.removeFirst()
                if (!node.refresh()) continue
                if (node.isVisibleToUser && node.isScrollable &&
                    node.actionList.any { action -> action.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id }) {
                    scrolled = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id)
                    if (scrolled) break
                }
                for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
            }
            assertTrue("Settings panel can reveal '$text'", scrolled)
            instrumentation.waitForIdleSync()
            SystemClock.sleep(100)
        }
        fail("Setting '$text' was not reachable in the editor")
    }
    private fun setAccessibleText(label: String, value: String) {
        await("editable '$label'") { findNode(label) != null }
        val target = editableNode(label)
        assertNotNull("'$label' exposes an editable field", target)
        assertTrue("Set '$label' to '$value'", requireNotNull(target).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }))
        instrumentation.waitForIdleSync()
        await("'$label' contains entered text") { editableNode(label)?.text?.toString() == value }
    }
    private fun editableNode(label: String): AccessibilityNodeInfo? {
        var target = findNode(label)
        while (target != null && !target.isEditable) target = target.parent
        return target
    }
    private fun <T> main(action: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(action) }
        return requireNotNull(value).getOrThrow()
    }
    private fun await(label: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) { if (condition()) return; SystemClock.sleep(50) }
        fail("Timed out waiting for $label")
    }
}
