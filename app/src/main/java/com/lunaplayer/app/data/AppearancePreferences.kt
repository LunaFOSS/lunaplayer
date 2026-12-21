package com.lunaplayer.app.data

import org.json.JSONArray
import org.json.JSONObject

internal val appearanceAccentIds = listOf("system", "teal", "indigo", "violet", "rose", "amber", "graphite", "neutral", "blue", "mint")

/** Presentation preferences are independent of the catalog and audio engine. */
data class AppearancePreferences(
    val accent: String = "system",
    val font: String = "default",
    val textScale: Float = 1f,
    val cornerRadius: Int = 20,
    val background: String = "colors",
    val backgroundDim: Float = .55f,
    val backgroundBlur: Int = 24,
    val player: PlayerAppearance = PlayerAppearance(),
    val navigation: NavigationAppearance = NavigationAppearance(),
    val scrollLetters: Boolean = true,
    val scrollHaptics: Boolean = true,
    val backgroundBrightness: Float = 1f,
    /** Null follows portrait; an override owns the complete landscape player presentation. */
    val landscapePlayer: PlayerAppearance? = null,
    val uiScale: Float = 1f,
) {
    fun normalized() = copy(
        accent = accent.takeIf { it in appearanceAccentIds } ?: "system",
        uiScale = uiScale.finite(1f).coerceIn(.8f, 1.4f),
        font = font.choice("default", "condensed", "serif", "mono"),
        textScale = textScale.finite(1f).coerceIn(.85f, 1.25f),
        cornerRadius = cornerRadius.coerceIn(0, 32),
        background = background.choice("colors", "artwork", "blurred", "solid"),
        backgroundDim = backgroundDim.finite(.55f).coerceIn(0f, .9f),
        backgroundBlur = backgroundBlur.coerceIn(0, 48),
        backgroundBrightness = backgroundBrightness.finite(1f).coerceIn(.5f, 2f),
        player = player.normalized(), landscapePlayer = landscapePlayer?.normalized(), navigation = navigation.normalized(),
    )
}

fun AppearancePreferences.playerForOrientation(landscape: Boolean): PlayerAppearance =
    if (landscape) landscapePlayer ?: player else player

fun AppearancePreferences.withPlayerForOrientation(landscape: Boolean, value: PlayerAppearance): AppearancePreferences =
    if (landscape) copy(landscapePlayer = value.normalized()) else copy(player = value.normalized())

data class PlayerAppearance(
    val artworkScale: Float = 1f,
    val artworkCorners: Int = 20,
    val titleAlignment: String = "center",
    val metadata: String = "combined",
    val controlsStyle: String = "round",
    val actionsPlacement: String = "below",
    val actions: List<String> = listOf("queue", "favorite", "playlist", "menu"),
    val showTechnicalInfo: Boolean = false,
    val showQueuePosition: Boolean = true,
    val swipeUp: String = "queue",
    val swipeDown: String = "library",
    val artworkTap: String = "controls",
    val artworkLongPress: String = "customize",
    val motion: String = "expressive",
    val transportModes: Boolean = true,
    val seekbarPlacement: String = "above",
    val remainingTime: Boolean = false,
    val actionsAlignment: String = "spread",
    val actionsOpacity: Float = 1f,
) {
    val maxActions: Int get() = if (actionsPlacement == "corners") 4 else 8

    fun normalized() = copy(
        artworkScale = artworkScale.finite(1f).coerceIn(.65f, 1f),
        artworkCorners = artworkCorners.coerceIn(0, 40),
        titleAlignment = titleAlignment.choice("center", "start"),
        metadata = metadata.choice("combined", "separate", "artist", "none"),
        controlsStyle = controlsStyle.choice("round", "soft-square"),
        actionsPlacement = actionsPlacement.choice("below", "overlay", "overlay-top", "hidden", "artwork-bottom", "transport-top", "transport-bottom", "corners"),
        actionsAlignment = actionsAlignment.choice("spread", "center", "start", "end"),
        actionsOpacity = actionsOpacity.finite(1f).coerceIn(.2f, 1f),
        actions = actions.filter { it in playerActionIds }.distinct().take(maxActions),
        swipeUp = swipeUp.choice(*playerGestureIds.toTypedArray()),
        swipeDown = swipeDown.choice(*playerGestureIds.toTypedArray()),
        artworkTap = artworkTap.choice("controls", "play", "queue", "favorite", "none"),
        artworkLongPress = artworkLongPress.choice("customize", "details", "queue", "favorite", "none"),
        motion = motion.choice("expressive", "subtle", "off"),
        seekbarPlacement = seekbarPlacement.choice("above", "below"),
    )
}

val playerActionIds = listOf("queue", "favorite", "playlist", "sound", "details", "menu",
    "artist", "album", "library", "shuffle", "repeat", "bookmark", "stop-after", "sleep", "rules")
val playerGestureIds = listOf("queue", "library", "sound", "favorite", "play", "none")
val libraryCategoryIds = listOf("Tracks", "Albums", "Artists", "Folders", "Genres")
val miniPlayerControlIds = listOf("previous", "play", "next", "favorite")
val navigationDestinations = listOf("Library", "Playlists", "Player", "Sound", "Settings")

data class NavigationAppearance(
    val destinations: List<String> = navigationDestinations,
    val style: String = "floating",
    val showLabels: Boolean = true,
    val hideOnPlayer: Boolean = false,
    val startDestination: String = "Library",
    val miniPlayerArtwork: Boolean = true,
    val miniPlayerProgress: Boolean = true,
    val libraryCategories: List<String> = libraryCategoryIds,
    val selectionIndicator: String = "pill",
    val miniPlayerLayout: String = "compact",
    val miniPlayerMetadata: String = "artist",
    val miniPlayerControls: List<String> = listOf("play", "next"),
    val miniPlayerControlsPlacement: String = "end",
    val miniPlayerProgressPlacement: String = "bottom",
    val miniPlayerBackground: String = "surface",
) {
    fun normalized(): NavigationAppearance {
        val tabs = destinations.filter { it in navigationDestinations }.distinct().toMutableList()
        listOf("Library", "Player", "Settings").forEach { if (it !in tabs) tabs.add(it) }
        return copy(destinations = tabs, style = style.choice("floating", "bar"),
            startDestination = startDestination.takeIf { it in tabs } ?: "Library",
            libraryCategories = libraryCategories.filter { it in libraryCategoryIds }.distinct().let {
                if ("Tracks" in it) it else listOf("Tracks") + it
            },
            selectionIndicator = selectionIndicator.choice("pill", "dot", "none"),
            miniPlayerLayout = miniPlayerLayout.choice("compact", "comfortable"),
            miniPlayerMetadata = miniPlayerMetadata.choice("artist", "album", "combined", "none"),
            miniPlayerControls = miniPlayerControls.filter { it in miniPlayerControlIds }.distinct().let {
                if ("play" in it) it.take(4).let { first -> if ("play" in first) first else first.take(3) + "play" }
                else listOf("play") + it.take(3)
            },
            miniPlayerControlsPlacement = miniPlayerControlsPlacement.choice("end", "start", "below"),
            miniPlayerProgressPlacement = miniPlayerProgressPlacement.choice("bottom", "top"),
            miniPlayerBackground = miniPlayerBackground.choice("surface", "accent"))
    }
}

/** Presets change player/background choices only; navigation, fonts and accents are retained. */
fun AppearancePreferences.withPlayerPreset(id: String, landscape: Boolean = false): AppearancePreferences {
    val preset = when (id) {
    "artwork" -> copy(background = "artwork", backgroundDim = .5f,
        player = PlayerAppearance(actionsPlacement = "hidden", metadata = "artist", artworkCorners = 12))
    "compact" -> copy(background = "solid", player = PlayerAppearance(artworkScale = .72f,
        titleAlignment = "start", actionsPlacement = "below", actions = listOf("queue", "favorite", "menu")))
    "details" -> copy(background = "colors", player = PlayerAppearance(metadata = "separate",
        titleAlignment = "start", showTechnicalInfo = true, actions = listOf("queue", "favorite", "playlist", "sound", "menu")))
    else -> copy(background = "colors", backgroundDim = .55f, player = PlayerAppearance())
    }
    return if (landscape) preset.copy(player = player, landscapePlayer = preset.player) else preset
}

object AppearanceCodec {
    fun encode(value: AppearancePreferences): JSONObject = value.normalized().let { a -> JSONObject().apply {
        put("version", 4); put("accent", a.accent); put("font", a.font); put("textScale", a.textScale)
        put("uiScale", a.uiScale); put("cornerRadius", a.cornerRadius); put("background", a.background)
        put("scrollLetters", a.scrollLetters); put("scrollHaptics", a.scrollHaptics)
        put("backgroundBrightness", a.backgroundBrightness)
        put("backgroundDim", a.backgroundDim); put("backgroundBlur", a.backgroundBlur)
        put("player", encodePlayer(a.player))
        a.landscapePlayer?.let { put("landscapePlayer", encodePlayer(it)) }
        put("navigation", JSONObject().apply { a.navigation.let { n ->
            put("destinations", JSONArray(n.destinations)); put("style", n.style); put("showLabels", n.showLabels)
            put("hideOnPlayer", n.hideOnPlayer); put("startDestination", n.startDestination)
            put("miniPlayerArtwork", n.miniPlayerArtwork); put("miniPlayerProgress", n.miniPlayerProgress)
            put("libraryCategories", JSONArray(n.libraryCategories)); put("selectionIndicator", n.selectionIndicator)
            put("miniPlayerLayout", n.miniPlayerLayout); put("miniPlayerMetadata", n.miniPlayerMetadata)
            put("miniPlayerControls", JSONArray(n.miniPlayerControls)); put("miniPlayerControlsPlacement", n.miniPlayerControlsPlacement)
            put("miniPlayerProgressPlacement", n.miniPlayerProgressPlacement); put("miniPlayerBackground", n.miniPlayerBackground)
        } })
    } }

    private fun encodePlayer(p: PlayerAppearance) = JSONObject().apply {
            put("artworkScale", p.artworkScale); put("artworkCorners", p.artworkCorners)
            put("titleAlignment", p.titleAlignment); put("metadata", p.metadata); put("controlsStyle", p.controlsStyle)
            put("actionsPlacement", p.actionsPlacement); put("actions", JSONArray(p.actions))
            put("showTechnicalInfo", p.showTechnicalInfo); put("showQueuePosition", p.showQueuePosition)
            put("swipeUp", p.swipeUp); put("swipeDown", p.swipeDown); put("artworkTap", p.artworkTap)
            put("artworkLongPress", p.artworkLongPress); put("motion", p.motion)
            put("actionsAlignment", p.actionsAlignment); put("actionsOpacity", p.actionsOpacity)
            put("transportModes", p.transportModes); put("seekbarPlacement", p.seekbarPlacement); put("remainingTime", p.remainingTime)
    }

    private fun decodePlayer(p: JSONObject) = PlayerAppearance(
                p.optDouble("artworkScale", 1.0).toFloat(), p.optInt("artworkCorners", 20),
                p.optString("titleAlignment", "center"), p.optString("metadata", "combined"),
                p.optString("controlsStyle", "round"), p.optString("actionsPlacement", "below"),
                p.optJSONArray("actions")?.stringList() ?: PlayerAppearance().actions,
                p.optBoolean("showTechnicalInfo", false), p.optBoolean("showQueuePosition", true),
                p.optString("swipeUp", "queue"), p.optString("swipeDown", "library"),
                p.optString("artworkTap", "controls"), p.optString("artworkLongPress", "customize"),
                p.optString("motion", "expressive"),
                p.optBoolean("transportModes", true), p.optString("seekbarPlacement", "above"), p.optBoolean("remainingTime", false),
                p.optString("actionsAlignment", "spread"), p.optDouble("actionsOpacity", 1.0).toFloat(),
    ).normalized()

    fun decode(value: JSONObject?): AppearancePreferences {
        if (value == null) return AppearancePreferences()
        val d = AppearancePreferences()
        val p = value.optJSONObject("player") ?: JSONObject()
        val n = value.optJSONObject("navigation") ?: JSONObject()
        return AppearancePreferences(
            value.optString("accent", d.accent), value.optString("font", d.font),
            value.optDouble("textScale", 1.0).toFloat(), value.optInt("cornerRadius", d.cornerRadius),
            value.optString("background", d.background), value.optDouble("backgroundDim", .55).toFloat(),
            value.optInt("backgroundBlur", d.backgroundBlur),
            decodePlayer(p),
            NavigationAppearance(
                n.optJSONArray("destinations")?.stringList() ?: navigationDestinations,
                n.optString("style", "floating"), n.optBoolean("showLabels", true),
                n.optBoolean("hideOnPlayer", false), n.optString("startDestination", "Library"),
                n.optBoolean("miniPlayerArtwork", true), n.optBoolean("miniPlayerProgress", true),
                n.optJSONArray("libraryCategories")?.stringList() ?: libraryCategoryIds,
                n.optString("selectionIndicator", "pill"), n.optString("miniPlayerLayout", "compact"),
                n.optString("miniPlayerMetadata", "artist"), n.optJSONArray("miniPlayerControls")?.stringList() ?: listOf("play", "next"),
                n.optString("miniPlayerControlsPlacement", "end"), n.optString("miniPlayerProgressPlacement", "bottom"),
                n.optString("miniPlayerBackground", "surface"),
            ),
            scrollLetters = value.optBoolean("scrollLetters", true),
            scrollHaptics = value.optBoolean("scrollHaptics", true),
            backgroundBrightness = value.optDouble("backgroundBrightness", 1.0).toFloat(),
            landscapePlayer = value.optJSONObject("landscapePlayer")?.let(::decodePlayer),
            uiScale = value.optDouble("uiScale", 1.0).toFloat(),
        ).normalized()
    }
}

private fun JSONArray.stringList() = (0 until length()).map { optString(it) }
private fun String.choice(vararg values: String) = takeIf { it in values } ?: values.first()
private fun Float.finite(fallback: Float) = takeIf { it.isFinite() } ?: fallback
