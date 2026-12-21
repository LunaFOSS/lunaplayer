package com.lunaplayer.app.data

import android.util.JsonReader
import android.util.JsonToken
import com.lunaplayer.app.playback.AdvancedAudioSettings
import com.lunaplayer.app.playback.AudioPresetCodec
import com.lunaplayer.app.playback.PlaybackOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.StringReader

internal data class PlayerSettings(
    val app: AppSettings,
    val audio: AdvancedAudioSettings,
    val options: PlaybackOptions,
    val skipSilence: Boolean,
)

internal data class TransferRow(val id: String, val group: String, val title: String, val current: Any, val incoming: Any?) {
    val changed get() = incoming != null && !sameValue(current, incoming)
}

internal data class PlayerSettingsFile(val versionName: String, val values: Map<String, Any>)

internal object SettingsTransfer {
    private const val FORMAT = "lunaplayer.settings"
    private const val MAX_BYTES = 128 * 1024

    fun export(settings: PlayerSettings, selected: Set<String>, versionName: String): String {
        val values = rows(settings).filter { it.id in selected }.associate { it.id to it.current }
        require(values.isNotEmpty() && values.size == selected.size)
        return encode(PlayerSettingsFile(versionName, values))
    }

    fun audioPreset(text: String): PlayerSettingsFile {
        val audio = AudioPresetCodec.parse(text)
        val json = text.removePrefix("\uFEFF").trimStart().startsWith("{")
        val eq = setOf("audio.enabled", "audio.preampDb", "audio.graphicEnabled", "audio.parametricEnabled",
            "audio.parametricBands", "audio.toneEnabled")
        val settings = PlayerSettings(AppSettings(), audio, PlaybackOptions(), false)
        val sound = rows(settings).filter { it.id.startsWith("audio.") && (json || it.id in eq) }
        return PlayerSettingsFile("", sound.associate { it.id to it.current })
    }

    fun encode(file: PlayerSettingsFile): String {
        val text = JSONObject().put("format", FORMAT).put("version", 1).put("app", file.versionName)
            .put("values", JSONObject(file.values)).toString()
        require(text.toByteArray().size <= MAX_BYTES) { "Settings file exceeds 128 KiB." }
        return text
    }

    fun read(input: InputStream): PlayerSettingsFile {
        val bytes = readBounded(input, MAX_BYTES)
        require(bytes.size <= MAX_BYTES) { "Settings file exceeds 128 KiB." }
        val file = try {
            JsonReader(StringReader(bytes.decodeToString(throwOnInvalidSequence = true))).use { reader ->
                val root = readValue(reader, 0) as JSONObject
                require(reader.peek() == JsonToken.END_DOCUMENT)
                root
            }
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid settings file.", e)
        }
        require(file.opt("format") == FORMAT) { "Choose a Luna Player settings export." }
        require(file.opt("version") == 1) { "Unsupported settings version." }
        val version = file.opt("app") as? String ?: ""
        require(version.length <= 64 && version.none(Char::isISOControl)) { "Invalid app version." }
        val values = requireNotNull(file.optJSONObject("values")) { "Missing settings." }
        val entries = values.keys().asSequence().associateWith { values.get(it) }
        require(entries.isNotEmpty()) { "No settings in this file." }
        return PlayerSettingsFile(version, entries)
    }

    private fun readValue(reader: JsonReader, depth: Int): Any {
        require(depth <= 12)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(!has(key))
                    put(key, readValue(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray()
                while (reader.hasNext()) {
                    require(length() < 64)
                    put(readValue(reader, depth + 1))
                }
                reader.endArray()
            }
            JsonToken.NUMBER -> reader.nextString().let { it.toIntOrNull() ?: it.toDouble().also { n -> require(n.isFinite()) } }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.STRING -> reader.nextString().also { require(it.length <= 256) }
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("Incomplete JSON")
        }
    }

    fun rows(settings: PlayerSettings, file: PlayerSettingsFile? = null): List<TransferRow> {
        val rows = Registry(settings, file?.values.orEmpty()).rows
        if (file != null) {
            apply(settings, file, file.values.keys)
            return rows.filter { it.id in file.values }
        }
        return rows
    }

    fun apply(settings: PlayerSettings, file: PlayerSettingsFile, selected: Set<String>): PlayerSettings {
        require(file.values.keys.containsAll(selected)) { "Select settings from this file." }
        val changed = file.values.filterKeys { it in selected }
        val edit = Registry(settings, changed)
        require(edit.rows.map { it.id }.containsAll(selected)) { "This file contains unsupported settings." }
        val result = edit.result()
        // Preference recovery can clamp invalid values. A file import must reproduce each
        // chosen value exactly and leave every unselected setting alone.
        val after = Registry(result, emptyMap()).rows
        require(edit.rows.size == after.size)
        edit.rows.zip(after).forEach { (row, next) ->
            require(row.id == next.id && sameValue(row.incoming ?: row.current, next.current)) {
                "Invalid or incompatible setting in ${row.group} — ${row.title}."
            }
        }
        return result
    }

    private class Registry(private val base: PlayerSettings, private val changes: Map<String, Any>) {
        val rows = mutableListOf<TransferRow>()
        private val app = base.app
        private val appearance = AppearanceCodec.encode(app.appearance)
        private val navigation = appearance.getJSONObject("navigation")
        private val options = JSONObject(base.options.serialize())
        private val audio = JSONObject(AudioPresetCodec.exportJson(base.audio))
        private val general = JSONObject()
            .put("theme", app.theme).put("keepScreenOn", app.keepScreenOn)
            .put("artworkBackground", app.artworkBackground).put("animateArtworkBackground", app.animateArtworkBackground)
            .put("waveformSeekbar", app.waveformSeekbar).put("playerGestures", app.playerGestures)
            .put("minimumDurationSeconds", app.minimumDurationSeconds).put("sort", app.sort)
            .put("descending", app.descending).put("skipSilence", base.skipSilence)
        private val views = JSONObject()
        private val presentation = LibraryPresentationCodec.encode(libraryViewKeys.associateWith(app::libraryPresentationFor))

        init {
            fields("Interface", "app", general, "theme", "keepScreenOn")
            fields("Interface", "appearance", appearance, "accent", "font", "uiScale", "textScale", "cornerRadius")
            fields("Background", "app", general, "artworkBackground", "animateArtworkBackground")
            fields("Background", "appearance", appearance, "background", "backgroundBrightness", "backgroundDim", "backgroundBlur")
            fields("Player", "app", general, "waveformSeekbar", "playerGestures")
            val player = appearance.getJSONObject("player")
            fields("Player", "player", player, "artworkScale", "artworkCorners", "titleAlignment", "metadata", "controlsStyle",
                "showTechnicalInfo", "showQueuePosition", "swipeUp", "swipeDown", "artworkTap", "artworkLongPress",
                "motion", "transportModes", "seekbarPlacement", "remainingTime", "actionsAlignment", "actionsOpacity")
            together("Player", "player.actions", "Quick actions and placement", player, "actions", "actionsPlacement")
            if (!appearance.has("landscapePlayer")) appearance.put("landscapePlayer", JSONObject.NULL)
            fields("Player", "appearance", appearance, "landscapePlayer")
            together("Navigation", "navigation.destinations", "Destinations and startup", navigation, "destinations", "startDestination")
            fields("Navigation", "navigation", navigation, "style", "showLabels", "hideOnPlayer", "selectionIndicator")
            fields("Mini player", "navigation", navigation, "miniPlayerArtwork", "miniPlayerProgress", "miniPlayerLayout",
                "miniPlayerMetadata", "miniPlayerControls", "miniPlayerControlsPlacement", "miniPlayerProgressPlacement", "miniPlayerBackground")
            fields("Library", "app", general, "minimumDurationSeconds", "sort", "descending")
            fields("Library", "appearance", appearance, "scrollLetters", "scrollHaptics")
            fields("Library", "navigation", navigation, "libraryCategories")
            for (key in libraryViewKeys) {
                views.put(key, app.libraryView(key))
                val label = key.replace(":tracks", " tracks")
                field("List layouts", "view.$key", label, views, key)
                field("List behavior and details", "presentation.$key", label, presentation, key)
            }
            fields("Playback", "playback", options, "autoCrossfade", "crossfadeMs", "manualCrossfadeMs", "fadeCurve",
                "pauseFadeMs", "seekFadeMs", "gapMs", "preloadSeconds", "seekJumpSeconds", "previousRestartMs",
                "previousRestartsTrack", "sleepFinishTrack", "sleepFadeMs", "skipOnError")
            fields("Playback", "app", general, "skipSilence")
            together("Playback", "playback.silence", "Silence detection", options, "silenceThresholdDb", "silenceMinMs", "silencePaddingMs")
            fields("Output and devices", "playback", options, "audioFocus", "duckBehavior", "duckVolume", "resumeAfterFocus",
                "resumeHeadset", "resumeBluetooth", "outputFloat", "outputSampleRate", "bufferMs", "preferSoftwareDecoder")
            val sound = audio.getJSONObject("settings")
            fields("Sound", "audio", sound, "enabled", "preampDb", "graphicEnabled", "parametricEnabled", "parametricBands",
                "toneEnabled", "bassDb", "bassFrequencyHz", "bassQ", "trebleDb", "trebleFrequencyHz", "trebleQ", "balance",
                "stereoWidth", "mono", "swapChannels", "limiterEnabled", "limiterCeilingDb", "limiterReleaseMs", "ditherEnabled", "replayGain")
            together("Sound", "audio.graphic", "Graphic equalizer", sound, "graphicBandCount", "graphicGainsDb",
                "graphicFirstFrequencyHz", "graphicLastFrequencyHz", "graphicQ")
        }

        private fun fields(group: String, prefix: String, source: JSONObject, vararg keys: String) {
            for (key in keys) field(group, "$prefix.$key", settingName(key), source, key)
        }

        private fun field(group: String, id: String, title: String, source: JSONObject, key: String) {
            val incoming = changes[id]
            rows += TransferRow(id, group, title, source.get(key), incoming)
            if (incoming != null) source.put(key, incoming)
        }

        private fun together(group: String, id: String, title: String, source: JSONObject, vararg keys: String) {
            val value = JSONObject().apply { for (key in keys) put(key, source.get(key)) }
            val incoming = changes[id]
            rows += TransferRow(id, group, title, value, incoming)
            if (incoming != null) {
                require(incoming is JSONObject && keys.all { incoming.has(it) }) { "Invalid $title." }
                for (key in keys) source.put(key, incoming.get(key))
            }
        }

        fun result(): PlayerSettings {
            val theme = general.getString("theme")
            require(theme in setOf("system", "light", "dark")) { "Invalid theme." }
            val minimum = general.getInt("minimumDurationSeconds")
            require(minimum in 0..120) { "Invalid minimum track length." }
            val sort = general.getString("sort")
            require(libraryTrackSortOptions.any { it.first == sort }) { "Invalid sort order." }
            val updatedViews = app.libraryViews.toMutableMap()
            val updatedLists = app.libraryPresentation.toMutableMap()
            val decoded = LibraryPresentationCodec.decode(presentation)
            for (key in libraryViewKeys) {
                if ("view.$key" in changes) updatedViews[key] = views.getString(key)
                if ("presentation.$key" in changes) updatedLists[key] = decoded.getValue(key)
            }
            val settings = app.copy(theme = theme, keepScreenOn = general.getBoolean("keepScreenOn"),
                artworkBackground = general.getBoolean("artworkBackground"),
                animateArtworkBackground = general.getBoolean("animateArtworkBackground"),
                waveformSeekbar = general.getBoolean("waveformSeekbar"), playerGestures = general.getBoolean("playerGestures"),
                minimumDurationSeconds = minimum, sort = sort, descending = general.getBoolean("descending"),
                libraryViews = updatedViews, libraryPresentation = updatedLists, appearance = AppearanceCodec.decode(appearance))
            return PlayerSettings(settings, AudioPresetCodec.parse(audio.toString()), PlaybackOptions.deserialize(options.toString()),
                general.getBoolean("skipSilence"))
        }
    }
}

private val wordBoundary = Regex("([a-z])([A-Z])")

internal fun settingName(key: String): String = when (key) {
    "uiScale" -> "Interface size"
    "textScale" -> "Text size"
    "minimumDurationSeconds" -> "Minimum track length (seconds)"
    "keepScreenOn" -> "Keep screen awake"
    "cornerRadius" -> "Interface corners"
    "waveformSeekbar" -> "Waveform seek bar"
    "previousRestartMs" -> "Restart threshold (ms)"
    "duckVolume" -> "Volume while ducking"
    "outputSampleRate" -> "Output sample rate (Hz)"
    "enabled" -> "Audio processing"
    "landscapePlayer" -> "Landscape layout"
    "replayGain" -> "ReplayGain"
    else -> key.removePrefix("miniPlayer").replace(wordBoundary, "$1 $2")
        .lowercase().replace(" db", " dB").replace(" hz", " Hz").replace(" q", " Q")
        .replaceFirstChar { it.uppercase() }
}

private fun sameValue(left: Any, right: Any): Boolean = when {
    left is Number && right is Number -> left.toDouble() == right.toDouble() ||
        (left is Float || right is Float) && left.toFloat() == right.toFloat()
    left is JSONArray && right is JSONArray -> left.length() == right.length() &&
        (0 until left.length()).all { sameValue(left.get(it), right.get(it)) }
    left is JSONObject && right is JSONObject -> left.length() == right.length() &&
        left.keys().asSequence().all { right.has(it) && sameValue(left.get(it), right.get(it)) }
    else -> left == right
}
