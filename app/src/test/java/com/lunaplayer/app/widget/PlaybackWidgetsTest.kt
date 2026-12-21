package com.lunaplayer.app.widget

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.Spanned
import android.text.Layout
import android.text.style.AlignmentSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.MainActivity
import com.lunaplayer.app.R
import com.lunaplayer.app.data.Track
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.lang.reflect.Proxy

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class PlaybackWidgetsTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val track = Track("widget-test", "content://test/song", "A title longer than the widget width",
        artist = "Artist", album = "Album")

    @Test
    @Config(sdk = [26, 35])
    fun launcherAndWidgetPickerUseTheAppNameAndAdaptiveIcon() {
        val manager = context.packageManager
        fun widgetLabel(type: Class<*>) = manager.getReceiverInfo(ComponentName(context, type), 0).loadLabel(manager).toString()
        assertEquals("Luna Player", context.applicationInfo.loadLabel(manager).toString())
        assertEquals("Luna Player · Compact", widgetLabel(CompactPlayerWidget::class.java))
        assertEquals("Luna Player · Artwork", widgetLabel(ArtworkPlayerWidget::class.java))
        val icon = context.getDrawable(context.applicationInfo.icon) as AdaptiveIconDrawable
        assertNotNull(icon.background)
        assertNotNull(icon.foreground)
        if (Build.VERSION.SDK_INT >= 33) assertNotNull(icon.monochrome)
    }

    @Test fun compactAndNarrowLayoutsKeepAllTransportControlsAndMetadata() {
        for (width in listOf(240, 280, 360)) {
            val view = inflate(PlaybackWidgets.Snapshot(track, true, false, Player.REPEAT_MODE_OFF), false, width, 64)
            assertEquals(track.title, view.findViewById<TextView>(R.id.widget_title).text.toString())
            assertEquals("Artist · Album", view.findViewById<TextView>(R.id.widget_artist).text.toString())
            assertEquals(if (width < 300) View.GONE else View.VISIBLE, view.findViewById<View>(R.id.widget_artwork).visibility)
            assertEquals("Pause", view.findViewById<View>(R.id.widget_play).contentDescription)
            assertEquals(View.GONE, view.findViewById<View>(R.id.widget_repeat).visibility)
            for (id in listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next)) {
                val button = view.findViewById<View>(id)
                assertTrue(button.hasOnClickListeners())
                assertTrue(button.width >= 48 && button.height >= 48)
                assertTrue("Transport must fit at ${width}dp", button.right <= view.width)
            }
            assertTrue(view.findViewById<View>(R.id.widget_title).width > 0)
            assertTrue(view.findViewById<View>(R.id.widget_details).hasOnClickListeners())
        }
    }

    @Test fun expandedArtworkAndModeIndicatorsRenderAllStates() {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        for ((repeat, label) in listOf(Player.REPEAT_MODE_OFF to "Repeat off", Player.REPEAT_MODE_ALL to "Repeat all",
            Player.REPEAT_MODE_ONE to "Repeat one")) {
            val view = inflate(PlaybackWidgets.Snapshot(track, false, repeat != Player.REPEAT_MODE_OFF, repeat), true, 320, 260, bitmap)
            assertEquals("Play", view.findViewById<View>(R.id.widget_play).contentDescription)
            assertEquals(label, view.findViewById<View>(R.id.widget_repeat).contentDescription)
            assertEquals(if (repeat == Player.REPEAT_MODE_OFF) 100 else 255, view.findViewById<ImageView>(R.id.widget_repeat).imageAlpha)
            assertEquals(if (repeat == Player.REPEAT_MODE_OFF) "Shuffle off" else "Shuffle on",
                view.findViewById<View>(R.id.widget_shuffle).contentDescription)
            val cover = view.findViewById<ImageView>(R.id.widget_artwork)
            assertEquals("Artwork fills the entire card width", view.width, cover.width)
            assertEquals("Artwork fills the entire card height", view.height, cover.height)
            assertEquals(ImageView.ScaleType.CENTER_CROP, cover.scaleType)
            assertEquals(Color.MAGENTA, (cover.drawable as BitmapDrawable).bitmap.getPixel(0, 0))
            assertTrue(view.findViewById<View>(R.id.widget_shuffle).hasOnClickListeners())
            assertTrue(view.findViewById<View>(R.id.widget_repeat).hasOnClickListeners())
        }
    }

    @Test fun tallNarrowBackgroundKeepsArtworkAndTransportInsteadOfAnEmptyCompactStrip() {
        val snapshot = PlaybackWidgets.Snapshot(track, false, false, Player.REPEAT_MODE_OFF)
        for (width in listOf(240, 256, 287, 288, 320)) {
            val view = inflate(snapshot, true, width, 260) as ViewGroup
            assertEquals(260, view.findViewById<View>(R.id.widget_artwork).height)
            assertEquals(if (width >= 288) View.VISIBLE else View.GONE, view.findViewById<View>(R.id.widget_repeat).visibility)
            for (id in listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next)) {
                val button = view.findViewById<View>(id)
                val rect = Rect(0, 0, button.width, button.height)
                view.offsetDescendantRectToMyCoords(button, rect)
                assertTrue(button.width >= 48 && button.height >= 48)
                assertTrue("Transport fits at $width dp: $rect", rect.left >= 0 && rect.right <= width && rect.bottom <= 260)
            }
        }
    }

    @Test fun appearanceChoicesChangeRealViewsAndCompactCanUseAnArtworkBackground() {
        val snapshot = PlaybackWidgets.Snapshot(track, false, true, Player.REPEAT_MODE_ALL)
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        val appearance = WidgetAppearance(light = true, opacity = 35, showAlbum = false, showModes = false)
        val full = inflate(snapshot, true, 320, 260, bitmap, appearance)
        assertEquals("Artist", full.findViewById<TextView>(R.id.widget_artist).text.toString())
        assertEquals(Color.rgb(26, 27, 29), full.findViewById<TextView>(R.id.widget_title).currentTextColor)
        assertEquals("Scrim opacity is independent of the panel background", 229, full.findViewById<ImageView>(R.id.widget_scrim).imageAlpha)
        assertEquals("The cover itself stays opaque", 255, full.findViewById<ImageView>(R.id.widget_artwork).imageAlpha)
        assertEquals(View.GONE, full.findViewById<View>(R.id.widget_repeat).visibility)
        val fit = inflate(snapshot, true, 320, 260, bitmap, appearance.copy(fillArtwork = false))
        assertEquals(View.GONE, fit.findViewById<View>(R.id.widget_artwork).visibility)
        assertEquals(View.VISIBLE, fit.findViewById<View>(R.id.widget_artwork_fit).visibility)
        assertEquals(ImageView.ScaleType.FIT_CENTER, fit.findViewById<ImageView>(R.id.widget_artwork_fit).scaleType)
        val compact = inflate(snapshot, false, 320, 64, bitmap, appearance)
        assertEquals(View.GONE, compact.findViewById<View>(R.id.widget_artwork).visibility)
        assertEquals(View.VISIBLE, compact.findViewById<View>(R.id.widget_backdrop).visibility)
        assertEquals(320, compact.findViewById<View>(R.id.widget_backdrop).width)
        assertEquals(64, compact.findViewById<View>(R.id.widget_backdrop).height)
        for (mode in listOf(WidgetArtwork.THUMBNAIL, WidgetArtwork.NONE)) {
            val card = inflate(snapshot, true, 320, 260, bitmap, appearance.copy(artwork = mode))
            assertEquals(if (mode == WidgetArtwork.THUMBNAIL) View.VISIBLE else View.GONE,
                card.findViewById<View>(R.id.widget_artwork).visibility)
            assertEquals("Tall panel uses its full allocated height", 260, card.findViewById<View>(R.id.widget_content).height)
        }
    }

    @Test fun appearancePersistsPerWidgetAndSurvivesRestoreWithoutAffectingOthers() {
        val first = WidgetAppearance(artwork = WidgetArtwork.NONE, light = true, opacity = 30, showAlbum = false)
        val second = WidgetAppearance(artwork = WidgetArtwork.BACKGROUND, opacity = 75, showModes = false)
        try {
            assertTrue(WidgetPreferences.save(context, 71, first))
            assertTrue(WidgetPreferences.save(context, 72, second))
            assertEquals(first, WidgetPreferences.read(context, 71, true))
            assertEquals(second, WidgetPreferences.read(context, 72, false))
            WidgetPreferences.restore(context, intArrayOf(71), intArrayOf(73))
            assertEquals(first, WidgetPreferences.read(context, 73, true))
            assertEquals(WidgetAppearance(), WidgetPreferences.read(context, 71, true))
            WidgetPreferences.delete(context, intArrayOf(73))
            assertEquals(WidgetAppearance(), WidgetPreferences.read(context, 73, true))
            assertEquals(second, WidgetPreferences.read(context, 72, false))
            val one = shadowOf(PlaybackWidgets.configure(context, 71)).savedIntent
            val two = shadowOf(PlaybackWidgets.configure(context, 72)).savedIntent
            assertEquals(71, one.getIntExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
            assertEquals(72, two.getIntExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, -1))
        } finally { WidgetPreferences.delete(context, intArrayOf(71, 72, 73)) }
    }

    @Test @Config(sdk = [26, 35]) fun advancedStylesUseRealAccessibleViewsAndResetWhenReapplied() {
        val snapshot = PlaybackWidgets.Snapshot(track, false, false, Player.REPEAT_MODE_OFF)
        val cover = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val rich = WidgetAppearance(backgroundColor = Color.BLUE, cornerRadius = 31, horizontalPadding = 18, verticalPadding = 12,
            title = WidgetTextStyle(sizeSp = 24, bold = true, italic = true, font = WidgetFont.SERIF, alignment = WidgetTextAlignment.CENTER, color = Color.CYAN),
            metadata = WidgetTextStyle(sizeSp = 11, font = WidgetFont.MONO, color = Color.YELLOW),
            buttonStyle = WidgetButtonStyle.CIRCLE, buttonColor = Color.MAGENTA, iconColor = Color.WHITE, iconSize = 32,
            artworkOpacity = 70, artworkDim = 25, artworkCorners = 16, artworkShadow = true,
            showMetadataPanel = true, metadataPanelColor = Color.RED, metadataPanelOpacity = 65,
            contentPosition = WidgetContentPosition.CENTER, showSettings = false, showModes = false)
        val view = inflate(snapshot, true, 320, 260, cover, rich)
        val title = view.findViewById<TextView>(R.id.widget_title)
        assertEquals(24f, title.textSize, .01f)
        assertEquals(Color.CYAN, title.currentTextColor)
        val spans = title.text as Spanned
        assertEquals(Layout.Alignment.ALIGN_CENTER, spans.getSpans(0, spans.length, AlignmentSpan::class.java).single().alignment)
        assertEquals("serif", spans.getSpans(0, spans.length, TypefaceSpan::class.java).single().family)
        assertEquals(Typeface.BOLD_ITALIC, spans.getSpans(0, spans.length, StyleSpan::class.java).single().style)
        assertEquals(178, view.findViewById<ImageView>(R.id.widget_artwork).imageAlpha)
        assertEquals(165, Color.alpha((view.findViewById<View>(R.id.widget_metadata_panel).background as ColorDrawable).color))
        assertEquals(View.GONE, view.findViewById<View>(R.id.widget_configure).visibility)
        val art = (view.findViewById<ImageView>(R.id.widget_artwork).drawable as BitmapDrawable).bitmap
        PlaybackWidgets.views(context, snapshot.copy(playing = true), cover, true, 320, rich).reapply(context, view)
        assertSame("Play/pause reuses rounded artwork", art, (view.findViewById<ImageView>(R.id.widget_artwork).drawable as BitmapDrawable).bitmap)
        assertEquals("Pause", view.findViewById<View>(R.id.widget_play).contentDescription)
        PlaybackWidgets.views(context, snapshot, cover, true, 320, WidgetAppearance()).reapply(context, view)
        val plain = view.findViewById<TextView>(R.id.widget_title).text as Spanned
        assertEquals(Typeface.BOLD, plain.getSpans(0, plain.length, StyleSpan::class.java).single().style)
        assertEquals("sans-serif", plain.getSpans(0, plain.length, TypefaceSpan::class.java).single().family)
        assertEquals(View.GONE, view.findViewById<View>(R.id.widget_metadata_panel).visibility)
        assertEquals(255, view.findViewById<ImageView>(R.id.widget_artwork).imageAlpha)
        assertEquals(View.VISIBLE, view.findViewById<View>(R.id.widget_configure).visibility)
    }

    @Test @Config(sdk = [26, 35]) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun maximumStylesShrinkToSmallHostsWithoutClippingTargetsOrText() {
        val snapshot = PlaybackWidgets.Snapshot(track, false, false, Player.REPEAT_MODE_OFF)
        val maximum = WidgetAppearance(artwork = WidgetArtwork.NONE, horizontalPadding = 24, verticalPadding = 24,
            title = WidgetTextStyle(sizeSp = 32, bold = true, italic = true), metadata = WidgetTextStyle(sizeSp = 24), iconSize = 36)
        for ((width, height) in listOf(240 to 64, 280 to 64, 240 to 140, 320 to 260)) {
            // Emulate the default 8dp AppWidgetHostView padding on all sides.
            val host = FrameLayout(context).apply { setPadding(8, 8, 8, 8) }
            val content = PlaybackWidgets.views(context, snapshot, null, height >= 140, width, maximum, height = height).apply(context, host)
            host.addView(content, FrameLayout.LayoutParams(-1, -1))
            host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, width, height)
            for (id in listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next, R.id.widget_title, R.id.widget_artist)) {
                val child = content.findViewById<View>(id)
                val bounds = Rect(0, 0, child.width, child.height)
                host.offsetDescendantRectToMyCoords(child, bounds)
                assertTrue("$id fits ${width}x$height: $bounds", bounds.left >= 8 && bounds.right <= width - 8 && bounds.top >= 8 && bounds.bottom <= height - 8)
                if (child is TextView) assertTrue("Metadata $id at ${width}x$height: layout ${child.layout.height}, view ${child.height}, font ${child.textSize}", child.layout.height <= child.height)
                else assertTrue("Transport target remains at least 48dp", child.width >= 48 && child.height >= 48)
            }
        }
        assertEquals("Requested text size remains unchanged", 32, maximum.title.sizeSp)
        assertEquals(24, maximum.verticalPadding)
    }

    @Test fun stylesRoundTripIndependentlyAndMalformedSizesAreClamped() {
        val value = WidgetPreset.BOLD.appearance(true).copy(title = WidgetTextStyle(sizeSp = 27, bold = true, italic = true,
            font = WidgetFont.CONDENSED, alignment = WidgetTextAlignment.END, color = 0x7F12ABEF),
            metadata = WidgetTextStyle(visible = false), opacity = 12, scrimOpacity = 72, cornerRadius = 31,
            showPrevious = false, showNext = false, artworkCorners = 23, artworkShadow = true, showSettings = false)
        assertEquals(value, WidgetAppearance.fromJson(value.serialize()))
        val invalid = WidgetAppearance.fromJson("""{"cornerRadius":90,"iconSize":5,"title":{"sizeSp":100,"font":"missing"}}""")
        assertEquals(40, invalid.cornerRadius)
        assertEquals(16, invalid.iconSize)
        assertEquals(32, invalid.title.sizeSp)
        assertEquals(WidgetFont.SANS, invalid.title.font)
    }

    @Test @Config(sdk = [26, 35]) fun topControlsAndSettingsNeverOverlapWhenMetadataIsHidden() {
        val snapshot = PlaybackWidgets.Snapshot(track, false, false, Player.REPEAT_MODE_OFF)
        for (style in listOf(
            WidgetAppearance(contentPosition = WidgetContentPosition.TOP, title = WidgetTextStyle(visible = false), metadata = WidgetTextStyle(visible = false)),
            WidgetAppearance(contentPosition = WidgetContentPosition.TOP, title = WidgetTextStyle(sizeSp = 12), metadata = WidgetTextStyle(visible = false)))) {
            val root = inflate(snapshot, true, 320, 260, appearance = style) as ViewGroup
            val gear = root.findViewById<View>(R.id.widget_configure)
            assertEquals(View.VISIBLE, gear.visibility)
            val gearBounds = Rect(0, 0, gear.width, gear.height).also { root.offsetDescendantRectToMyCoords(gear, it) }
            for (id in listOf(R.id.widget_previous, R.id.widget_play, R.id.widget_next, R.id.widget_repeat)) {
                val button = root.findViewById<View>(id)
                val bounds = Rect(0, 0, button.width, button.height).also { root.offsetDescendantRectToMyCoords(button, it) }
                assertFalse("Settings $gearBounds must not overlap transport $bounds", Rect.intersects(gearBounds, bounds))
            }
        }
    }

    @Test fun coverCacheSeparatesDifferentPhysicalCornerScalesAtTheSameBitmapLimit() {
        val snapshot = PlaybackWidgets.Snapshot(track, false, false, Player.REPEAT_MODE_OFF)
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val appearance = WidgetAppearance(artworkCorners = 20)
        val medium = inflate(snapshot, true, 700, 700, bitmap, appearance).findViewById<ImageView>(R.id.widget_artwork)
        val large = inflate(snapshot, true, 900, 900, bitmap, appearance).findViewById<ImageView>(R.id.widget_artwork)
        val mediumBitmap = (medium.drawable as BitmapDrawable).bitmap
        val largeBitmap = (large.drawable as BitmapDrawable).bitmap
        assertEquals(512, mediumBitmap.width)
        assertEquals(512, largeBitmap.width)
        assertNotSame("Different widget sizes need different corner/shadow geometry despite the same output dimensions", mediumBitmap, largeBitmap)
    }

    @Test fun emptyWidgetHasUsablePlayerLinkAndControlIntentsStayDistinctExplicitAndImmutable() {
        val view = inflate(PlaybackWidgets.Snapshot(null, false, false, Player.REPEAT_MODE_OFF), false, 320, 64)
        assertEquals("No track selected", view.findViewById<TextView>(R.id.widget_title).text.toString())
        assertEquals("Tap to open player", view.findViewById<TextView>(R.id.widget_artist).text.toString())
        assertTrue(view.findViewById<View>(R.id.widget_root).hasOnClickListeners())
        val actions = listOf(WidgetControlsReceiver.PLAY_PAUSE, WidgetControlsReceiver.PREVIOUS,
            WidgetControlsReceiver.NEXT, WidgetControlsReceiver.REPEAT, WidgetControlsReceiver.SHUFFLE)
        val intents = actions.map { WidgetControlsReceiver.pendingIntent(context, it) }
        assertEquals(actions.size, intents.toSet().size)
        intents.forEachIndexed { index, intent ->
            val shadow = shadowOf(intent)
            assertTrue(shadow.isBroadcast)
            assertEquals(PendingIntent.FLAG_IMMUTABLE, shadow.flags and PendingIntent.FLAG_IMMUTABLE)
            assertEquals(ComponentName(context, WidgetControlsReceiver::class.java), shadow.savedIntent.component)
            assertEquals(actions[index], shadow.savedIntent.action)
        }
        val open = shadowOf(PlaybackWidgets.openPlayer(context))
        assertTrue(open.isActivity)
        assertEquals(MainActivity.ACTION_OPEN_PLAYER, open.savedIntent.action)
        assertEquals(ComponentName(context, MainActivity::class.java), open.savedIntent.component)
    }

    @Test fun controlsRespectIdleEndedAndPlayingStatesAndCycleModes() {
        var playing = false
        var playback = Player.STATE_IDLE
        var repeat = Player.REPEAT_MODE_OFF
        var shuffle = false
        val calls = mutableListOf<String>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getPlayWhenReady" -> playing
                "getPlaybackState" -> playback
                "getRepeatMode" -> repeat
                "setRepeatMode" -> { repeat = args!![0] as Int; null }
                "getShuffleModeEnabled" -> shuffle
                "setShuffleModeEnabled" -> { shuffle = args!![0] as Boolean; null }
                "prepare", "play", "pause", "seekToDefaultPosition", "seekToPrevious", "seekToNext" -> { calls.add(method.name); null }
                else -> error("Unexpected player call ${method.name}")
            }
        } as Player
        WidgetControlsReceiver.perform(player, WidgetControlsReceiver.PLAY_PAUSE)
        assertEquals(listOf("prepare", "play"), calls)
        calls.clear(); playback = Player.STATE_ENDED
        WidgetControlsReceiver.perform(player, WidgetControlsReceiver.PLAY_PAUSE)
        assertEquals(listOf("seekToDefaultPosition", "play"), calls)
        calls.clear(); playing = true
        WidgetControlsReceiver.perform(player, WidgetControlsReceiver.PLAY_PAUSE)
        WidgetControlsReceiver.perform(player, WidgetControlsReceiver.NEXT)
        WidgetControlsReceiver.perform(player, WidgetControlsReceiver.PREVIOUS)
        assertEquals(listOf("pause", "seekToNext", "seekToPrevious"), calls)
        for (expected in listOf(Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_OFF)) {
            WidgetControlsReceiver.perform(player, WidgetControlsReceiver.REPEAT)
            assertEquals(expected, repeat)
        }
        WidgetControlsReceiver.perform(player, WidgetControlsReceiver.SHUFFLE); assertTrue(shuffle)
        WidgetControlsReceiver.perform(player, WidgetControlsReceiver.SHUFFLE); assertFalse(shuffle)
    }

    private fun inflate(snapshot: PlaybackWidgets.Snapshot, expanded: Boolean, width: Int, height: Int,
        bitmap: Bitmap? = null,
        appearance: WidgetAppearance = WidgetAppearance(artwork = if (expanded) WidgetArtwork.BACKGROUND else WidgetArtwork.THUMBNAIL)
    ): View = PlaybackWidgets.views(context, snapshot, bitmap, expanded, width, appearance, height = height)
        .apply(context, FrameLayout(context)).also {
            it.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            it.layout(0, 0, width, height)
        }
}
