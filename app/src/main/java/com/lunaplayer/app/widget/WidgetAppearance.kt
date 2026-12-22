package com.lunaplayer.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.IdRes
import androidx.annotation.LayoutRes
import com.lunaplayer.app.R
import org.json.JSONArray
import org.json.JSONObject

internal enum class WidgetArtwork(val label: String) {
    BACKGROUND("Artwork background"), THUMBNAIL("Cover thumbnail"), NONE("No artwork")
}
internal enum class WidgetFont(val label: String, val family: String) {
    SANS("Sans", "sans-serif"), CONDENSED("Condensed", "sans-serif-condensed"), SERIF("Serif", "serif"), MONO("Mono", "monospace")
}
internal enum class WidgetTextAlignment(val label: String) { START("Start"), CENTER("Center"), END("End") }
internal enum class WidgetButtonStyle(val label: String) { FLAT("Flat"), CIRCLE("Circle"), ROUNDED("Rounded") }
internal enum class WidgetControlsPlacement(val label: String) {
    AUTO("Automatic"), ABOVE("Above text"), BELOW("Below text"), BEFORE("Before text"), AFTER("After text")
}
internal enum class WidgetControl(
    val label: String,
    @param:LayoutRes val layout: Int,
    @param:IdRes val slot: Int,
    @param:IdRes val buttonId: Int,
) {
    SHUFFLE("Shuffle", R.layout.widget_button_shuffle, R.id.widget_shuffle_slot, R.id.widget_shuffle),
    PREVIOUS("Previous", R.layout.widget_button_previous, R.id.widget_previous_slot, R.id.widget_previous),
    PLAY("Play / pause", R.layout.widget_button_play, R.id.widget_play_slot, R.id.widget_play),
    NEXT("Next", R.layout.widget_button_next, R.id.widget_next_slot, R.id.widget_next),
    REPEAT("Repeat", R.layout.widget_button_repeat, R.id.widget_repeat_slot, R.id.widget_repeat)
}

private fun List<WidgetControl>.completeOrder() = (this + WidgetControl.entries).distinct()

internal enum class WidgetContentPosition(val label: String) { TOP("Top"), CENTER("Center"), BOTTOM("Bottom") }

internal data class WidgetTextStyle(
    val visible: Boolean = true,
    val sizeSp: Int = 12,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val font: WidgetFont = WidgetFont.SANS,
    val alignment: WidgetTextAlignment = WidgetTextAlignment.START,
    val color: Int? = null,
)

internal data class WidgetAppearance(
    val artwork: WidgetArtwork = WidgetArtwork.BACKGROUND,
    val light: Boolean = false,
    val opacity: Int = 90,
    val showAlbum: Boolean = true,
    val showModes: Boolean = true,
    val fillArtwork: Boolean = true,
    val backgroundColor: Int? = null,
    val cornerRadius: Int = 20,
    val horizontalPadding: Int = 6,
    val verticalPadding: Int = 4,
    val title: WidgetTextStyle = WidgetTextStyle(sizeSp = 18, bold = true),
    val metadata: WidgetTextStyle = WidgetTextStyle(),
    val iconColor: Int? = null,
    val buttonColor: Int? = null,
    val buttonStyle: WidgetButtonStyle = WidgetButtonStyle.FLAT,
    val iconSize: Int = 24,
    val showPrevious: Boolean = true,
    val showNext: Boolean = true,
    val artworkOpacity: Int = 100,
    val artworkDim: Int = 0,
    val artworkCorners: Int = 0,
    val artworkShadow: Boolean = false,
    val scrimOpacity: Int = 90,
    val showMetadataPanel: Boolean = false,
    val metadataPanelColor: Int? = null,
    val metadataPanelOpacity: Int = 75,
    val contentPosition: WidgetContentPosition = WidgetContentPosition.BOTTOM,
    val showSettings: Boolean = true,
    val controlsPlacement: WidgetControlsPlacement = WidgetControlsPlacement.AUTO,
    val controlsAlignment: WidgetTextAlignment = WidgetTextAlignment.CENTER,
    val buttonSpacing: Int = 0,
    val controlsOrder: List<WidgetControl> = WidgetControl.entries.toList(),
) {
    fun resolvedBackgroundColor() = backgroundColor ?: if (light) 0xFFF4F4F5.toInt() else 0xFF191A1C.toInt()
    fun resolvedTitleColor() = title.color ?: if (light) 0xFF1A1B1D.toInt() else 0xFFF4F4F5.toInt()
    fun resolvedMetadataColor() = metadata.color ?: if (light) 0xFF3C3D40.toInt() else 0xFFDADADD.toInt()
    fun resolvedIconColor() = iconColor ?: if (light) 0xFF1A1B1D.toInt() else 0xFFF4F4F5.toInt()
    fun resolvedButtonColor() = buttonColor ?: if (light) 0xFFD8D8DE.toInt() else 0xFF474650.toInt()
    fun resolvedMetadataPanelColor() = metadataPanelColor ?: resolvedBackgroundColor()

    fun orderedControls(): List<WidgetControl> = controlsOrder.completeOrder()

    fun serialize(): String = JSONObject().put("artwork", artwork.name).put("light", light)
        .put("opacity", opacity).put("showAlbum", showAlbum).put("showModes", showModes).put("fillArtwork", fillArtwork)
        .put("backgroundColor", backgroundColor).put("cornerRadius", cornerRadius)
        .put("horizontalPadding", horizontalPadding).put("verticalPadding", verticalPadding)
        .put("title", title.json()).put("metadata", metadata.json())
        .put("iconColor", iconColor).put("buttonColor", buttonColor).put("buttonStyle", buttonStyle.name).put("iconSize", iconSize)
        .put("showPrevious", showPrevious).put("showNext", showNext).put("artworkOpacity", artworkOpacity)
        .put("artworkDim", artworkDim).put("artworkCorners", artworkCorners).put("artworkShadow", artworkShadow)
        .put("scrimOpacity", scrimOpacity).put("showMetadataPanel", showMetadataPanel)
        .put("metadataPanelColor", metadataPanelColor).put("metadataPanelOpacity", metadataPanelOpacity)
        .put("contentPosition", contentPosition.name).put("showSettings", showSettings)
        .put("controlsPlacement", controlsPlacement.name).put("controlsAlignment", controlsAlignment.name)
        .put("buttonSpacing", buttonSpacing).put("controlsOrder", JSONArray(orderedControls().map { it.name })).toString()

    companion object {
        fun defaultFor(artworkProvider: Boolean) = if (artworkProvider) WidgetAppearance() else WidgetAppearance(
            artwork = WidgetArtwork.THUMBNAIL, title = WidgetTextStyle(sizeSp = 14, bold = true), horizontalPadding = 4)

        fun fromJson(encoded: String, artworkProvider: Boolean = true): WidgetAppearance {
            val defaults = defaultFor(artworkProvider)
            return runCatching {
                val j = JSONObject(encoded)
                defaults.copy(
                    artwork = enumValue(j, "artwork", defaults.artwork),
                    light = j.optBoolean("light", defaults.light),
                    opacity = j.range("opacity", defaults.opacity, 0, 100),
                    showAlbum = j.optBoolean("showAlbum", defaults.showAlbum),
                    showModes = j.optBoolean("showModes", defaults.showModes),
                    fillArtwork = j.optBoolean("fillArtwork", defaults.fillArtwork),
                    backgroundColor = j.optionalColor("backgroundColor"),
                    cornerRadius = j.range("cornerRadius", defaults.cornerRadius, 0, 40),
                    horizontalPadding = j.range("horizontalPadding", defaults.horizontalPadding, 0, 24),
                    verticalPadding = j.range("verticalPadding", defaults.verticalPadding, 0, 24),
                    title = j.optJSONObject("title")?.textStyle(defaults.title, 12, 32) ?: defaults.title,
                    metadata = j.optJSONObject("metadata")?.textStyle(defaults.metadata, 10, 24) ?: defaults.metadata,
                    iconColor = j.optionalColor("iconColor"),
                    buttonColor = j.optionalColor("buttonColor"),
                    buttonStyle = enumValue(j, "buttonStyle", defaults.buttonStyle),
                    iconSize = j.range("iconSize", defaults.iconSize, 16, 36),
                    showPrevious = j.optBoolean("showPrevious", defaults.showPrevious),
                    showNext = j.optBoolean("showNext", defaults.showNext),
                    artworkOpacity = j.range("artworkOpacity", defaults.artworkOpacity, 0, 100),
                    artworkDim = j.range("artworkDim", defaults.artworkDim, 0, 100),
                    artworkCorners = j.range("artworkCorners", defaults.artworkCorners, 0, 40),
                    artworkShadow = j.optBoolean("artworkShadow", defaults.artworkShadow),
                    scrimOpacity = j.range("scrimOpacity", defaults.scrimOpacity, 0, 100),
                    showMetadataPanel = j.optBoolean("showMetadataPanel", defaults.showMetadataPanel),
                    metadataPanelColor = j.optionalColor("metadataPanelColor"),
                    metadataPanelOpacity = j.range("metadataPanelOpacity", defaults.metadataPanelOpacity, 0, 100),
                    contentPosition = enumValue(j, "contentPosition", defaults.contentPosition),
                    showSettings = j.optBoolean("showSettings", defaults.showSettings),
                    controlsPlacement = enumValue(j, "controlsPlacement", defaults.controlsPlacement),
                    controlsAlignment = enumValue(j, "controlsAlignment", defaults.controlsAlignment),
                    buttonSpacing = j.range("buttonSpacing", defaults.buttonSpacing, 0, 16),
                    controlsOrder = j.optJSONArray("controlsOrder")?.let { order ->
                        List(minOf(order.length(), 32)) { index -> WidgetControl.entries.firstOrNull { it.name == order.optString(index) } }
                            .filterNotNull().completeOrder()
                    } ?: defaults.controlsOrder,
                )
            }.getOrDefault(defaults)
        }
    }
}

internal enum class WidgetPreset(val label: String) {
    ARTWORK("Artwork"), MINIMAL("Minimal"), GLASS("Glass"), COMPACT("Compact"), BOLD("Bold");

    fun appearance(artworkProvider: Boolean): WidgetAppearance {
        val base = WidgetAppearance.defaultFor(artworkProvider)
        return when (this) {
            ARTWORK -> base.copy(artwork = WidgetArtwork.BACKGROUND, opacity = 100, scrimOpacity = 80)
            MINIMAL -> base.copy(artwork = WidgetArtwork.NONE, opacity = 0, showModes = false, showSettings = false,
                title = base.title.copy(alignment = WidgetTextAlignment.CENTER), metadata = base.metadata.copy(alignment = WidgetTextAlignment.CENTER))
            GLASS -> base.copy(artwork = WidgetArtwork.BACKGROUND, artworkDim = 15, opacity = 30, scrimOpacity = 0,
                showMetadataPanel = true, metadataPanelOpacity = 50, cornerRadius = 28,
                buttonStyle = WidgetButtonStyle.CIRCLE, buttonColor = 0x705B587A, contentPosition = WidgetContentPosition.CENTER,
                title = base.title.copy(alignment = WidgetTextAlignment.CENTER), metadata = base.metadata.copy(alignment = WidgetTextAlignment.CENTER))
            COMPACT -> base.copy(artwork = WidgetArtwork.THUMBNAIL, showModes = false, horizontalPadding = 4,
                verticalPadding = 2, title = base.title.copy(sizeSp = 14), metadata = base.metadata.copy(sizeSp = 11))
            BOLD -> base.copy(artwork = WidgetArtwork.BACKGROUND, artworkDim = 25, scrimOpacity = 80,
                buttonStyle = WidgetButtonStyle.CIRCLE, buttonColor = 0xFF77729C.toInt(), iconSize = 32,
                title = base.title.copy(sizeSp = if (artworkProvider) 26 else 18, bold = true, alignment = WidgetTextAlignment.CENTER),
                metadata = base.metadata.copy(sizeSp = 14, alignment = WidgetTextAlignment.CENTER))
        }
    }
}

private fun WidgetTextStyle.json() = JSONObject().put("visible", visible).put("sizeSp", sizeSp).put("bold", bold)
    .put("italic", italic).put("font", font.name).put("alignment", alignment.name).put("color", color)
private fun JSONObject.optionalColor(key: String): Int? = if (has(key) && !isNull(key)) optLong(key).toInt() else null
private fun JSONObject.range(key: String, default: Int, min: Int, max: Int) = optInt(key, default).coerceIn(min, max)
private inline fun <reified T : Enum<T>> enumValue(json: JSONObject, key: String, default: T): T =
    enumValues<T>().firstOrNull { it.name == json.optString(key) } ?: default
private fun JSONObject.textStyle(default: WidgetTextStyle, minimum: Int, maximum: Int) = WidgetTextStyle(
    visible = optBoolean("visible", default.visible), sizeSp = range("sizeSp", default.sizeSp, minimum, maximum),
    bold = optBoolean("bold", default.bold), italic = optBoolean("italic", default.italic), font = enumValue(this, "font", default.font),
    alignment = enumValue(this, "alignment", default.alignment), color = optionalColor("color"))

/** Widget IDs are local to this launcher. Keep unmatched layouts until an instance is placed. */
internal object WidgetPreferences {
    private fun preferences(context: Context) = context.getSharedPreferences("luna_widget_appearance", Context.MODE_PRIVATE)
    private fun waitingKey(artwork: Boolean) = if (artwork) "waiting-artwork" else "waiting-compact"

    private fun waiting(context: Context, artwork: Boolean): List<WidgetAppearance> {
        val stored = preferences(context).getString(waitingKey(artwork), null) ?: return emptyList()
        val rows = JSONArray(stored)
        return List(rows.length()) { WidgetAppearance.fromJson(rows.getJSONObject(it).toString(), artwork) }
    }

    fun waitingCounts(context: Context): Pair<Int, Int> {
        val prefs = preferences(context)
        fun count(artwork: Boolean) = prefs.getString(waitingKey(artwork), null)?.let { JSONArray(it).length() } ?: 0
        return count(false) to count(true)
    }

    private fun SharedPreferences.Editor.setWaiting(artwork: Boolean, values: List<WidgetAppearance>) {
        if (values.isEmpty()) remove(waitingKey(artwork))
        else putString(waitingKey(artwork), JSONArray(values.map { JSONObject(it.serialize()) }).toString())
    }

    fun read(context: Context, id: Int, artworkProvider: Boolean): WidgetAppearance =
        preferences(context).getString(id.toString(), null)?.let { WidgetAppearance.fromJson(it, artworkProvider) }
            ?: WidgetAppearance.defaultFor(artworkProvider)

    /** Opening a configuration activity can be cancelled before the launcher actually adds the widget. */
    @Synchronized fun draft(context: Context, id: Int, artwork: Boolean): WidgetAppearance {
        if (!preferences(context).contains(id.toString())) waiting(context, artwork).firstOrNull()?.let { return it }
        return read(context, id, artwork)
    }

    fun save(context: Context, id: Int, value: WidgetAppearance): Boolean = save(context, id, value, null)

    @Synchronized fun save(context: Context, id: Int, value: WidgetAppearance, artwork: Boolean?): Boolean {
        val prefs = preferences(context)
        val editor = prefs.edit().putString(id.toString(), value.serialize())
        if (artwork != null && !prefs.contains(id.toString()) && prefs.contains(waitingKey(artwork))) {
            editor.setWaiting(artwork, waiting(context, artwork).drop(1))
        }
        return editor.commit()
    }

    private fun instances(context: Context, artwork: Boolean): List<Int> {
        val type = if (artwork) ArtworkPlayerWidget::class.java else CompactPlayerWidget::class.java
        return AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, type)).sorted()
    }

    @Synchronized fun layouts(context: Context): WidgetLayouts {
        fun layoutsFor(artwork: Boolean) = instances(context, artwork).map { read(context, it, artwork) } + waiting(context, artwork)
        return WidgetLayouts(layoutsFor(false), layoutsFor(true))
    }

    @Synchronized fun importLayouts(context: Context, layouts: WidgetLayouts) {
        val editor = preferences(context).edit()
        for (artwork in listOf(false, true)) {
            val ids = instances(context, artwork)
            val incoming = layouts.forProvider(artwork)
            ids.zip(incoming).forEach { (id, layout) -> editor.putString(id.toString(), layout.serialize()) }
            val extra = incoming.drop(ids.size)
            editor.setWaiting(artwork, extra + waiting(context, artwork).drop(extra.size))
        }
        check(editor.commit()) { "Could not save widget layouts." }
    }

    /** Launchers can add widgets without opening the configuration activity. */
    @Synchronized fun placed(context: Context, ids: IntArray, artwork: Boolean) {
        val prefs = preferences(context)
        if (!prefs.contains(waitingKey(artwork))) return
        val layouts = waiting(context, artwork)
        val targets = instances(context, artwork).filter { it in ids && !prefs.contains(it.toString()) }.take(layouts.size)
        if (targets.isEmpty()) return
        val editor = prefs.edit()
        targets.zip(layouts).forEach { (id, appearance) -> editor.putString(id.toString(), appearance.serialize()) }
        editor.setWaiting(artwork, layouts.drop(targets.size))
        check(editor.commit()) { "Could not apply restored widget layout." }
    }

    @Synchronized fun delete(context: Context, ids: IntArray) {
        preferences(context).edit().also { editor -> ids.forEach { editor.remove(it.toString()) } }.commit()
    }

    @Synchronized fun restore(context: Context, oldIds: IntArray, newIds: IntArray) {
        val preferences = preferences(context)
        val records = oldIds.zip(newIds).map { (old, new) -> new to preferences.getString(old.toString(), null) }
        preferences.edit().also { editor ->
            oldIds.forEach { editor.remove(it.toString()) }
            records.forEach { (id, value) -> if (value != null) editor.putString(id.toString(), value) }
        }.commit()
    }
}
