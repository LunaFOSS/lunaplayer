package com.lunaplayer.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.Layout
import android.text.TextPaint
import android.text.style.AlignmentSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import androidx.media3.common.Player
import com.lunaplayer.app.MainActivity
import com.lunaplayer.app.R
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.isLocalAudio
import com.lunaplayer.app.debug.DebugLog
import com.lunaplayer.app.playback.toJson
import com.lunaplayer.app.playback.trackFromJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Event-driven widgets: no polling, audio work, artwork decoding or persistence on the player looper. */
object PlaybackWidgets {
    internal data class Snapshot(val track: Track?, val playing: Boolean, val shuffle: Boolean, val repeat: Int)
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private data class CoverRequest(val key: String, val track: Track)
    private val covers = Channel<CoverRequest>(Channel.CONFLATED)
    @Volatile private var latest: Snapshot? = null
    private var started = false
    private val completions = ArrayList<() -> Unit>()
    private var artworkKey: String? = null
    private var artwork: Bitmap? = null

    fun publish(context: Context, track: Track?, playing: Boolean, shuffle: Boolean, repeat: Int) {
        val snapshot = Snapshot(track, playing, shuffle, repeat)
        synchronized(lock) {
            if (latest == snapshot) return
            latest = snapshot
        }
        refresh(context)
    }

    fun refresh(context: Context, finished: (() -> Unit)? = null) {
        val app = context.applicationContext
        synchronized(lock) {
            if (finished != null) completions.add(finished)
            if (!started) {
                started = true
                scope.launch {
                    for (ignored in changes) {
                        val callbacks = synchronized(lock) { completions.toList().also { completions.clear() } }
                        try { update(app) }
                        catch (failure: Exception) { DebugLog.event("Widgets", "Could not refresh playback widgets", failure) }
                        finally { callbacks.forEach { callback ->
                            runCatching(callback).onFailure { DebugLog.event("Widgets", "Could not finish widget update", it) }
                        } }
                    }
                }
                // A document provider can block artwork IO. Keep one cover read in flight,
                // without holding widget button/metadata updates or broadcast completion.
                scope.launch {
                    val repository = LibraryRepository(app)
                    repository.observeMemoryPressure(WidgetGraphics::clear).use {
                        for (request in covers) {
                            val relevant = synchronized(lock) { request.key == artworkKey }
                            if (!relevant) continue
                            val decoded = runCatching { repository.artwork(request.track)?.let(::decodeCover) }
                                .onFailure { DebugLog.event("Widgets", "Could not load widget artwork", it) }.getOrNull()
                            val accepted = synchronized(lock) {
                                if (request.key != artworkKey) false
                                else { artwork = decoded; true }
                            }
                            if (accepted) changes.trySend(Unit)
                        }
                    }
                }
            }
        }
        changes.trySend(Unit)
    }

    fun requestPin(context: Context, artwork: Boolean) {
        val manager = AppWidgetManager.getInstance(context)
        val provider = ComponentName(context, if (artwork) ArtworkPlayerWidget::class.java else CompactPlayerWidget::class.java)
        if (!manager.isRequestPinAppWidgetSupported || !manager.requestPinAppWidget(provider, null, null)) {
            Toast.makeText(context, "Add Luna Player from your home screen’s widget picker.", Toast.LENGTH_LONG).show()
        }
    }

    private fun update(context: Context) {
        val preferences = context.getSharedPreferences("luna_widgets", Context.MODE_PRIVATE)
        val snapshot = snapshot(context)
        // Persist only the selected item, never the full queue. A cold process displays paused.
        val encoded = JSONObject().put("track", snapshot.track?.toJson())
            .put("shuffle", snapshot.shuffle).put("repeat", snapshot.repeat).toString()
        if (preferences.getString("last", null) != encoded) preferences.edit().putString("last", encoded).apply()
        val manager = AppWidgetManager.getInstance(context)
        val compact = manager.getAppWidgetIds(ComponentName(context, CompactPlayerWidget::class.java))
        val large = manager.getAppWidgetIds(ComponentName(context, ArtworkPlayerWidget::class.java))
        if (compact.isEmpty() && large.isEmpty()) return
        val track = snapshot.track
        val key = track?.let { "${it.uri}:${it.size}:${it.artworkRevision}" }
        val bitmap = synchronized(lock) {
            if (key != artworkKey) {
                artworkKey = key
                artwork = null
                if (track != null && key != null) covers.trySend(CoverRequest(key, track))
            }
            artwork
        }
        // Service state can change while preferences or widget IDs are being read.
        if (latest != null && latest != snapshot) return
        for (id in compact + large) {
            val options = manager.getAppWidgetOptions(id)
            val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, if (id in large) 240 else 64)
            val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320)
            val appearance = WidgetPreferences.read(context, id, id in large)
            manager.updateAppWidget(id, views(context, snapshot, bitmap, height >= 140, width,
                appearance, id, height))
        }
    }

    /** Called on IO/Default, including editor previews. Graphics caches are bounded and never recycled while a host may reference them. */
    internal fun views(context: Context, snapshot: Snapshot, bitmap: Bitmap?, expanded: Boolean, width: Int,
        appearance: WidgetAppearance = WidgetAppearance.defaultFor(expanded),
        widgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID, height: Int = if (expanded) 260 else 64): RemoteViews {
        val cover = expanded && appearance.artwork == WidgetArtwork.BACKGROUND
        val stacked = !cover && height >= 140
        val result = RemoteViews(context.packageName, when {
            cover -> R.layout.widget_artwork
            stacked -> R.layout.widget_stacked
            else -> R.layout.widget_compact
        })
        val foreground = if (appearance.light) Color.rgb(26, 27, 29) else Color.rgb(244, 244, 245)
        val secondary = if (appearance.light) Color.rgb(60, 61, 64) else Color.rgb(218, 218, 221)
        val background = appearance.resolvedBackgroundColor()
        val icon = appearance.resolvedIconColor()
        val button = appearance.resolvedButtonColor()
        val density = context.resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        // Options describe the host bounds. Keep space for its standard 8dp insets at each edge.
        val availableWidth = (width - 16).coerceAtLeast(48)
        val availableHeight = (height - 16).coerceAtLeast(48)
        val requestedPlacement = when (appearance.controlsPlacement) {
            WidgetControlsPlacement.AUTO -> if (height >= 140) WidgetControlsPlacement.BELOW else WidgetControlsPlacement.AFTER
            else -> appearance.controlsPlacement
        }
        // Short hosts cannot fit metadata plus a 48dp row. Keep the saved placement
        // and adapt this render; growing the widget restores the chosen composition.
        val placement = if (height < 140 && requestedPlacement in setOf(WidgetControlsPlacement.ABOVE, WidgetControlsPlacement.BELOW))
            WidgetControlsPlacement.AFTER else requestedPlacement
        val verticalControls = placement == WidgetControlsPlacement.ABOVE || placement == WidgetControlsPlacement.BELOW
        val mainButtons = 1 + (if (appearance.showPrevious) 1 else 0) + (if (appearance.showNext) 1 else 0)
        val hPadding = appearance.horizontalPadding.coerceIn(0, minOf(24, ((availableWidth - mainButtons * 48 - if (verticalControls) 0 else 56) / 2).coerceAtLeast(0)))
        val vPadding = appearance.verticalPadding.coerceIn(0, minOf(24, ((availableHeight - 48 - if (verticalControls) 36 else 0) / 2).coerceAtLeast(0)))
        val thumb = !cover && appearance.artwork == WidgetArtwork.THUMBNAIL && width >= 300 &&
            availableWidth - hPadding * 2 >= mainButtons * 48 + (if (stacked) 88 else 48) + 56
        val controlsWidth = availableWidth - hPadding * 2 - (if (thumb) if (stacked) 88 else 48 else 0) - (if (verticalControls) 0 else 56)
        val modes = appearance.showModes && (mainButtons != 3 || width >= 288) && controlsWidth >= (mainButtons + 2) * 48
        val controls = appearance.orderedControls()
        val visibleOrder = controls.filter { control -> when (control) {
            WidgetControl.PREVIOUS -> appearance.showPrevious
            WidgetControl.NEXT -> appearance.showNext
            WidgetControl.SHUFFLE, WidgetControl.REPEAT -> modes
            WidgetControl.PLAY -> true
        } }
        val spacing = if (visibleOrder.size < 2) 0 else appearance.buttonSpacing.coerceIn(0,
            minOf(16, ((controlsWidth - visibleOrder.size * 48) / (visibleOrder.size - 1)).coerceAtLeast(0)))
        val composition = RemoteViews(context.packageName, when (placement) {
            WidgetControlsPlacement.ABOVE -> R.layout.widget_controls_above
            WidgetControlsPlacement.BEFORE -> R.layout.widget_controls_before
            WidgetControlsPlacement.AFTER -> R.layout.widget_controls_after
            else -> R.layout.widget_controls_below
        })
        controls.forEach { control ->
            val child = RemoteViews(context.packageName, control.layout)
            val visible = control in visibleOrder
            val visibility = if (visible) View.VISIBLE else View.GONE
            child.setViewVisibility(control.slot, visibility)
            child.setViewVisibility(control.buttonId, visibility)
            child.setViewPadding(control.slot, 0, 0, if (visible && control != visibleOrder.last()) px(spacing) else 0, 0)
            composition.addView(R.id.widget_controls, child)
        }
        composition.setInt(R.id.widget_controls, "setGravity", Gravity.CENTER_VERTICAL or when (appearance.controlsAlignment) {
            WidgetTextAlignment.START -> Gravity.START
            WidgetTextAlignment.CENTER -> Gravity.CENTER_HORIZONTAL
            WidgetTextAlignment.END -> Gravity.END
        })
        val container = if (cover) R.id.widget_content else R.id.widget_column
        result.removeAllViews(container)
        result.addView(container, composition)
        val position = when (appearance.contentPosition) {
            WidgetContentPosition.TOP -> Gravity.TOP
            WidgetContentPosition.CENTER -> Gravity.CENTER_VERTICAL
            WidgetContentPosition.BOTTOM -> Gravity.BOTTOM
        }
        result.setInt(R.id.widget_root, "setBackgroundResource", WidgetGraphics.corner(appearance.cornerRadius))
        result.setInt(R.id.widget_background, "setBackgroundColor", WidgetGraphics.opacity(background, appearance.opacity))
        result.setViewPadding(R.id.widget_content, px(hPadding), px(vPadding), px(hPadding), px(vPadding))
        if (cover) result.setInt(R.id.widget_content, "setGravity", position or Gravity.CENTER_HORIZONTAL)
        if (!cover) result.setInt(R.id.widget_column, "setGravity", (if (height >= 140) position else Gravity.CENTER_VERTICAL) or Gravity.CENTER_HORIZONTAL)
        val titleSize = appearance.title.sizeSp.coerceIn(12, 32).toFloat()
        val metaSize = appearance.metadata.sizeSp.coerceIn(10, 24).toFloat()
        fun textPaint(style: WidgetTextStyle) = TextPaint().apply {
            typeface = Typeface.create(style.font.family, when {
                style.bold && style.italic -> Typeface.BOLD_ITALIC
                style.bold -> Typeface.BOLD
                style.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            })
        }
        val titlePaint = textPaint(appearance.title)
        val metaPaint = textPaint(appearance.metadata)
        fun textHeight(scale: Float): Float {
            fun line(paint: TextPaint, size: Float): Float {
                paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size * scale, context.resources.displayMetrics)
                val metrics = paint.fontMetricsInt
                return (metrics.descent - metrics.ascent) / density
            }
            return (if (appearance.title.visible) line(titlePaint, titleSize) else 0f) +
                (if (appearance.metadata.visible) line(metaPaint, metaSize) + 2f else 0f) + 4f
        }
        val textRoom = (availableHeight - vPadding * 2 - if (verticalControls) 48 else 0).coerceAtLeast(24)
        var textScale = 1f
        if (textHeight(1f) > textRoom - 1) {
            var low = .05f; var high = 1f
            repeat(12) {
                val middle = (low + high) / 2f
                if (textHeight(middle) <= textRoom - 1) low = middle else high = middle
            }
            textScale = low
        }
        val effectiveTextHeight = if (appearance.title.visible || appearance.metadata.visible) textHeight(textScale) else 0f
        val track = snapshot.track
        fun text(view: Int, value: String, style: WidgetTextStyle, size: Float, color: Int) {
            val styled = SpannableString(value)
            val flags = (if (style.bold) Typeface.BOLD else 0) or (if (style.italic) Typeface.ITALIC else 0)
            if (value.isNotEmpty()) {
                styled.setSpan(TypefaceSpan(style.font.family), 0, value.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                styled.setSpan(StyleSpan(flags), 0, value.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                styled.setSpan(AlignmentSpan.Standard(when (style.alignment) {
                    WidgetTextAlignment.START -> Layout.Alignment.ALIGN_NORMAL
                    WidgetTextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
                    WidgetTextAlignment.END -> Layout.Alignment.ALIGN_OPPOSITE
                }), 0, value.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            result.setTextViewText(view, styled)
            result.setTextViewTextSize(view, TypedValue.COMPLEX_UNIT_SP, size * textScale)
            result.setTextColor(view, style.color ?: color)
            result.setViewVisibility(view, if (style.visible) View.VISIBLE else View.GONE)

        }
        text(R.id.widget_title, track?.title ?: "No track selected", appearance.title, titleSize, foreground)
        text(R.id.widget_artist, track?.let {
            listOf(it.artist, if (appearance.showAlbum) it.album else "").filter(String::isNotBlank).joinToString(" · ")
        } ?: "Tap to open player", appearance.metadata, metaSize, secondary)
        val detailsVisible = appearance.title.visible || appearance.metadata.visible
        result.setViewVisibility(R.id.widget_metadata, if (detailsVisible) View.VISIBLE else View.GONE)
        result.setViewVisibility(R.id.widget_metadata_panel, if (appearance.showMetadataPanel) View.VISIBLE else View.GONE)
        result.setInt(R.id.widget_metadata_panel, "setBackgroundColor", WidgetGraphics.opacity(appearance.metadataPanelColor ?: background, appearance.metadataPanelOpacity))
        val contentHeight = if (verticalControls) effectiveTextHeight + 48 else maxOf(effectiveTextHeight, 48f)
        val gearRoom = if (appearance.contentPosition == WidgetContentPosition.CENTER) (availableHeight - contentHeight) / 2
            else availableHeight - vPadding - contentHeight
        val gear = cover && appearance.showSettings && height >= 180 && gearRoom >= 48
        result.setViewPadding(R.id.widget_details, px(8), px(2), px(8), px(2))
        result.setViewVisibility(R.id.widget_dim, View.GONE)
        val backgroundArtwork = appearance.artwork == WidgetArtwork.BACKGROUND
        val artTint = Color.argb(appearance.artworkDim.coerceIn(0, 100) * 255 / 100, 0, 0, 0)
        val artAlpha = appearance.artworkOpacity.coerceIn(0, 100) * 255 / 100
        val artWidth = if (cover || backgroundArtwork) availableWidth else if (stacked) 88 else 48
        val artHeight = if (cover || backgroundArtwork || stacked) availableHeight - (if (stacked) vPadding * 2 else 0) else 48
        val renderedCover = if (bitmap == null || (!cover && !backgroundArtwork && !thumb)) null else WidgetGraphics.cover(bitmap, artWidth, artHeight,
            appearance.artworkCorners, appearance.artworkShadow, appearance.fillArtwork, density)
        if (cover) {
            val image = if (appearance.fillArtwork) R.id.widget_artwork else R.id.widget_artwork_fit
            val hidden = if (appearance.fillArtwork) R.id.widget_artwork_fit else R.id.widget_artwork
            result.setImageViewBitmap(image, renderedCover)
            result.setImageViewBitmap(hidden, null)
            result.setViewVisibility(image, View.VISIBLE)
            result.setViewVisibility(hidden, View.GONE)
            result.setInt(image, "setImageAlpha", artAlpha)
            result.setInt(image, "setColorFilter", artTint)
            result.setViewVisibility(R.id.widget_placeholder, if (bitmap == null) View.VISIBLE else View.GONE)
            result.setInt(R.id.widget_placeholder_icon, "setColorFilter", icon)
            result.setViewVisibility(R.id.widget_configure, if (gear) View.VISIBLE else View.GONE)
            result.setInt(R.id.widget_settings_slot, "setGravity", Gravity.END or
                if (appearance.contentPosition == WidgetContentPosition.TOP) Gravity.BOTTOM else Gravity.TOP)
            result.setImageViewBitmap(R.id.widget_configure, WidgetGraphics.button(context, R.drawable.widget_settings, icon,
                button, WidgetButtonStyle.FLAT, 20, density))
            result.setOnClickPendingIntent(R.id.widget_configure, configure(context, widgetId))
            result.setOnClickPendingIntent(R.id.widget_artwork_fit, openPlayer(context))
            result.setViewVisibility(R.id.widget_backdrop, View.GONE)
            result.setImageViewBitmap(R.id.widget_backdrop, null)
        } else {
            result.setViewVisibility(R.id.widget_artwork, if (thumb) View.VISIBLE else View.GONE)
            if (bitmap == null) {
                result.setImageViewResource(R.id.widget_artwork, R.drawable.widget_artwork)
                result.setInt(R.id.widget_artwork, "setColorFilter", icon)
            } else {
                result.setImageViewBitmap(R.id.widget_artwork, if (thumb) renderedCover else null)
                result.setInt(R.id.widget_artwork, "setColorFilter", artTint)
            }
            result.setInt(R.id.widget_artwork, "setImageAlpha", artAlpha)
            val backdrop = backgroundArtwork && bitmap != null
            result.setViewVisibility(R.id.widget_backdrop, if (backdrop) View.VISIBLE else View.GONE)
            result.setImageViewBitmap(R.id.widget_backdrop, if (backdrop) renderedCover else null)
            result.setInt(R.id.widget_backdrop, "setColorFilter", artTint)
            result.setInt(R.id.widget_backdrop, "setImageAlpha", artAlpha)
        }
        result.setViewVisibility(R.id.widget_scrim, if (backgroundArtwork) View.VISIBLE else View.GONE)
        result.setImageViewBitmap(R.id.widget_scrim, if (backgroundArtwork) WidgetGraphics.scrim(background, appearance.contentPosition,
            ((contentHeight + vPadding * 2) / availableHeight).coerceIn(0f, 1f)) else null)
        result.setInt(R.id.widget_scrim, "setImageAlpha", appearance.scrimOpacity.coerceIn(0, 100) * 255 / 100)
        result.setOnClickPendingIntent(R.id.widget_root, openPlayer(context))
        result.setOnClickPendingIntent(R.id.widget_artwork, openPlayer(context))
        result.setOnClickPendingIntent(R.id.widget_details, openPlayer(context))
        val buttons = listOf(
            Triple(R.id.widget_previous, R.drawable.widget_previous, WidgetControlsReceiver.PREVIOUS),
            Triple(R.id.widget_play, if (snapshot.playing) R.drawable.widget_pause else R.drawable.widget_play, WidgetControlsReceiver.PLAY_PAUSE),
            Triple(R.id.widget_next, R.drawable.widget_next, WidgetControlsReceiver.NEXT),
            Triple(R.id.widget_shuffle, R.drawable.widget_shuffle, WidgetControlsReceiver.SHUFFLE),
            Triple(R.id.widget_repeat, if (snapshot.repeat == Player.REPEAT_MODE_ONE) R.drawable.widget_repeat_one else R.drawable.widget_repeat, WidgetControlsReceiver.REPEAT))
        buttons.forEach { (view, drawable, action) ->
            result.setImageViewBitmap(view, WidgetGraphics.button(context, drawable, icon, button, appearance.buttonStyle,
                appearance.iconSize.coerceIn(16, 36), density))
            result.setInt(view, "setColorFilter", Color.TRANSPARENT)
            result.setOnClickPendingIntent(view, WidgetControlsReceiver.pendingIntent(context, action))
        }
        result.setViewVisibility(R.id.widget_previous, if (appearance.showPrevious) View.VISIBLE else View.GONE)
        result.setViewVisibility(R.id.widget_next, if (appearance.showNext) View.VISIBLE else View.GONE)
        result.setViewVisibility(R.id.widget_shuffle, if (modes) View.VISIBLE else View.GONE)
        result.setViewVisibility(R.id.widget_repeat, if (modes) View.VISIBLE else View.GONE)
        result.setContentDescription(R.id.widget_play, if (snapshot.playing) "Pause" else "Play")
        result.setInt(R.id.widget_shuffle, "setImageAlpha", if (snapshot.shuffle) 255 else 100)
        result.setContentDescription(R.id.widget_shuffle, if (snapshot.shuffle) "Shuffle on" else "Shuffle off")
        result.setInt(R.id.widget_repeat, "setImageAlpha", if (snapshot.repeat == Player.REPEAT_MODE_OFF) 100 else 255)
        result.setContentDescription(R.id.widget_repeat, when (snapshot.repeat) {
            Player.REPEAT_MODE_ONE -> "Repeat one"
            Player.REPEAT_MODE_ALL -> "Repeat all"
            else -> "Repeat off"
        })
        return result
    }

    internal fun snapshot(context: Context): Snapshot = latest ?: runCatching {
        val preferences = context.getSharedPreferences("luna_widgets", Context.MODE_PRIVATE)
        val json = JSONObject(preferences.getString("last", "{}") ?: "{}")
        Snapshot(json.optJSONObject("track")?.let(::trackFromJson)?.takeIf(Track::isLocalAudio), false,
            json.optBoolean("shuffle"), json.optInt("repeat", Player.REPEAT_MODE_OFF))
    }.getOrDefault(Snapshot(null, false, false, Player.REPEAT_MODE_OFF))

    internal suspend fun previewCover(context: Context, track: Track?): Bitmap? {
        if (track == null) return null
        val cached = synchronized(lock) { if (artworkKey == "${track.uri}:${track.size}:${track.artworkRevision}") artwork else null }
        return cached ?: runCatching { LibraryRepository(context).artwork(track)?.let(::decodeCover) }.getOrNull()
    }

    internal fun configure(context: Context, id: Int): PendingIntent = PendingIntent.getActivity(context, id,
        Intent(context, WidgetConfigurationActivity::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    internal fun placed(context: Context, ids: IntArray, artwork: Boolean, finished: () -> Unit) {
        scope.launch {
            try { WidgetPreferences.placed(context, ids, artwork) }
            catch (failure: Exception) { DebugLog.event("Widgets", "Could not apply restored widget layout", failure) }
            refresh(context, finished)
        }
    }

    internal fun changeInstances(context: Context, oldIds: IntArray, newIds: IntArray?, finished: () -> Unit) {
        scope.launch {
            try {
                if (newIds == null) WidgetPreferences.delete(context, oldIds)
                else {
                    WidgetPreferences.restore(context, oldIds, newIds)
                    val manager = AppWidgetManager.getInstance(context)
                    newIds.forEach { id -> manager.updateAppWidgetOptions(id, Bundle().apply {
                        putBoolean(AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED, true)
                    }) }
                }
                refresh(context, finished)
            } catch (failure: Exception) {
                DebugLog.event("Widgets", "Could not update widget settings", failure)
                finished()
            }
        }
    }

    internal fun openPlayer(context: Context): PendingIntent = PendingIntent.getActivity(context, 90,
        Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun decodeCover(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 768) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

open class PlayerWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_DELETED || intent.action == AppWidgetManager.ACTION_APPWIDGET_RESTORED) {
            val pending = goAsync()
            val restored = intent.action == AppWidgetManager.ACTION_APPWIDGET_RESTORED
            val oldIds = if (restored) intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_OLD_IDS) ?: intArrayOf()
                else intArrayOf(intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID))
            PlaybackWidgets.changeInstances(context, oldIds,
                if (restored) intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: intArrayOf() else null) { pending.finish() }
            return
        }
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE) {
            val pending = goAsync()
            val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: intArrayOf()
            PlaybackWidgets.placed(context, ids, this is ArtworkPlayerWidget) { pending.finish() }
            return
        }
        if (intent.action in setOf(AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED, AppWidgetManager.ACTION_APPWIDGET_ENABLED)) {
            val pending = goAsync()
            PlaybackWidgets.refresh(context) { pending.finish() }
        } else super.onReceive(context, intent)
    }
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        PlaybackWidgets.placed(context, ids, this is ArtworkPlayerWidget) {}
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = PlaybackWidgets.refresh(context)
    override fun onEnabled(context: Context) = PlaybackWidgets.refresh(context)
}

class CompactPlayerWidget : PlayerWidgetProvider()
class ArtworkPlayerWidget : PlayerWidgetProvider()

/** Decorations remain bitmaps; text and every transport target remain real accessible views. */
private object WidgetGraphics {
    private val cache = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    fun clear() = cache.evictAll()
    private fun cached(key: String, create: () -> Bitmap): Bitmap = synchronized(this) {
        cache.get(key) ?: create().also { cache.put(key, it) }
    }
    private val corners = intArrayOf(R.drawable.widget_corner_0, R.drawable.widget_corner_1, R.drawable.widget_corner_2, R.drawable.widget_corner_3, R.drawable.widget_corner_4, R.drawable.widget_corner_5, R.drawable.widget_corner_6, R.drawable.widget_corner_7, R.drawable.widget_corner_8, R.drawable.widget_corner_9, R.drawable.widget_corner_10, R.drawable.widget_corner_11, R.drawable.widget_corner_12, R.drawable.widget_corner_13, R.drawable.widget_corner_14, R.drawable.widget_corner_15, R.drawable.widget_corner_16, R.drawable.widget_corner_17, R.drawable.widget_corner_18, R.drawable.widget_corner_19, R.drawable.widget_corner_20, R.drawable.widget_corner_21, R.drawable.widget_corner_22, R.drawable.widget_corner_23, R.drawable.widget_corner_24, R.drawable.widget_corner_25, R.drawable.widget_corner_26, R.drawable.widget_corner_27, R.drawable.widget_corner_28, R.drawable.widget_corner_29, R.drawable.widget_corner_30, R.drawable.widget_corner_31, R.drawable.widget_corner_32, R.drawable.widget_corner_33, R.drawable.widget_corner_34, R.drawable.widget_corner_35, R.drawable.widget_corner_36, R.drawable.widget_corner_37, R.drawable.widget_corner_38, R.drawable.widget_corner_39, R.drawable.widget_corner_40)
    fun corner(radius: Int) = corners[radius.coerceIn(0, 40)]
    fun opacity(color: Int, percent: Int) = Color.argb(Color.alpha(color) * percent.coerceIn(0, 100) / 100,
        Color.red(color), Color.green(color), Color.blue(color))

    fun cover(source: Bitmap, widthDp: Int, heightDp: Int, cornersDp: Int, shadow: Boolean, fill: Boolean, density: Float): Bitmap {
        if (cornersDp <= 0 && !shadow && fill) return source
        val scale = minOf(density, 2f, 512f / maxOf(widthDp, heightDp).coerceAtLeast(1))
        val width = (widthDp * scale).toInt().coerceAtLeast(1)
        val height = (heightDp * scale).toInt().coerceAtLeast(1)
        val key = "cover:${source.generationId}:$width:$height:$scale:$cornersDp:$shadow:$fill"
        return cached(key) {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { target ->
                val canvas = Canvas(target)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                val inset = if (shadow) 5f * scale else 0f
                val available = RectF(inset, inset, width - inset, height - inset)
                val bounds = RectF(available)
                if (!fill) {
                    val fit = minOf(available.width() / source.width, available.height() / source.height)
                    val fittedWidth = source.width * fit; val fittedHeight = source.height * fit
                    bounds.set((width - fittedWidth) / 2f, (height - fittedHeight) / 2f,
                        (width + fittedWidth) / 2f, (height + fittedHeight) / 2f)
                }
                val radius = minOf(cornersDp.coerceIn(0, 40) * scale, minOf(bounds.width(), bounds.height()) / 2f)
                if (shadow) {
                    paint.color = Color.BLACK
                    paint.setShadowLayer(4f * scale, 0f, 2f * scale, 0x90000000.toInt())
                    canvas.drawRoundRect(bounds, radius, radius, paint)
                    paint.clearShadowLayer()
                }
                val path = Path().apply { addRoundRect(bounds, radius, radius, Path.Direction.CW) }
                canvas.save(); canvas.clipPath(path)
                val zoom = if (fill) maxOf(bounds.width() / source.width, bounds.height() / source.height)
                    else minOf(bounds.width() / source.width, bounds.height() / source.height)
                val drawnWidth = source.width * zoom; val drawnHeight = source.height * zoom
                val destination = RectF(bounds.centerX() - drawnWidth / 2f, bounds.centerY() - drawnHeight / 2f,
                    bounds.centerX() + drawnWidth / 2f, bounds.centerY() + drawnHeight / 2f)
                canvas.drawBitmap(source, null, destination, paint)
                canvas.restore()
            }
        }
    }

    fun button(context: Context, drawable: Int, iconColor: Int, background: Int, style: WidgetButtonStyle, iconDp: Int, density: Float): Bitmap {
        val size = (48f * density.coerceAtMost(2f)).toInt().coerceAtLeast(48)
        return cached("button:$drawable:$iconColor:$background:$style:$iconDp:$size") {
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = Canvas(bitmap)
                val scale = size / 48f
                if (style != WidgetButtonStyle.FLAT) {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = background }
                    val radius = if (style == WidgetButtonStyle.CIRCLE) 21f * scale else 10f * scale
                    canvas.drawRoundRect(RectF(3f * scale, 3f * scale, size - 3f * scale, size - 3f * scale), radius, radius, paint)
                }
                context.getDrawable(drawable)?.mutate()?.let { icon ->
                    icon.setTint(iconColor)
                    val inset = ((48 - iconDp) * scale / 2f).toInt()
                    icon.setBounds(inset, inset, size - inset, size - inset)
                    icon.draw(canvas)
                }
            }
        }
    }

    fun scrim(color: Int, position: WidgetContentPosition, contentFraction: Float): Bitmap {
        val fraction = (contentFraction * 100).toInt().coerceIn(1, 100)
        return cached("scrim:$color:$position:$fraction") {
            Bitmap.createBitmap(1, 256, Bitmap.Config.ARGB_8888).also { bitmap ->
                val span = (fraction / 100f + .12f).coerceAtMost(1f)
                for (y in 0 until 256) {
                    val p = y / 255f
                    val strength = when (position) {
                        WidgetContentPosition.BOTTOM -> ((p - (1 - span)) / span).coerceIn(0f, 1f)
                        WidgetContentPosition.TOP -> ((span - p) / span).coerceIn(0f, 1f)
                        WidgetContentPosition.CENTER -> (1f - kotlin.math.abs(p - .5f) / (span / 2f)).coerceIn(0f, 1f)
                    }
                    bitmap.setPixel(0, y, opacity(color, (strength * 90).toInt()))
                }
            }
        }
    }
}
