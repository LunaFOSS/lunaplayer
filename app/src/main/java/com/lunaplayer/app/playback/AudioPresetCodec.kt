package com.lunaplayer.app.playback

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Strict user-file parser; unlike preference recovery, malformed presets never become flat EQ. */
object AudioPresetCodec {
    class ParseException(message: String) : IllegalArgumentException(message)

    fun parse(text: String): AdvancedAudioSettings {
        if (text.length > 128_000) throw ParseException("Preset is too large (maximum 128,000 characters).")
        val content = text.removePrefix("\uFEFF").trim()
        if (content.isEmpty()) throw ParseException("The preset is empty.")
        return if (content.startsWith("{")) parseJson(content) else parseApo(content)
    }

    fun exportJson(settings: AdvancedAudioSettings, name: String? = null): String {
        val value = settings.sanitized()
        val data = JSONObject().apply { with(value) {
            put("enabled", enabled); put("preampDb", preampDb)
            put("graphicEnabled", graphicEnabled); put("graphicBandCount", graphicBandCount)
            put("graphicGainsDb", JSONArray(graphicGainsDb)); put("graphicFirstFrequencyHz", graphicFirstFrequencyHz)
            put("graphicLastFrequencyHz", graphicLastFrequencyHz); put("graphicQ", graphicQ)
            put("parametricEnabled", parametricEnabled)
            put("parametricBands", JSONArray().apply { parametricBands.forEach { band -> put(JSONObject().apply {
                put("id", band.id); put("type", band.type.name); put("frequencyHz", band.frequencyHz)
                put("gainDb", band.gainDb); put("q", band.q); put("channel", band.channel.name); put("enabled", band.enabled)
            }) } })
            put("toneEnabled", toneEnabled); put("bassDb", bassDb); put("bassFrequencyHz", bassFrequencyHz); put("bassQ", bassQ)
            put("trebleDb", trebleDb); put("trebleFrequencyHz", trebleFrequencyHz); put("trebleQ", trebleQ)
            put("balance", balance); put("stereoWidth", stereoWidth); put("mono", mono); put("swapChannels", swapChannels)
            put("limiterEnabled", limiterEnabled); put("limiterCeilingDb", limiterCeilingDb); put("limiterReleaseMs", limiterReleaseMs)
            put("ditherEnabled", ditherEnabled)
            put("replayGain", JSONObject().apply {
                put("mode", replayGain.mode.name); put("preampDb", replayGain.preampDb)
                put("noTagsPreampDb", replayGain.noTagsPreampDb); put("preventClipping", replayGain.preventClipping)
            })
        } }
        return JSONObject().apply {
            put("format", "LunaPlayerAudio"); put("version", 1)
            if (!name.isNullOrBlank()) put("name", name.take(200))
            put("settings", data)
        }.toString(2)
    }

    /** Equalizer APO carries the EQ stages; use JSON to retain the other sound controls. */
    fun exportEqualizerApo(settings: AdvancedAudioSettings): String = buildString {
        val value = settings.sanitized()
        appendLine("# Luna Player EQ export")
        appendLine("# EQ only. Save Luna Player JSON to retain ReplayGain, stereo, limiter and dither settings.")
        appendLine("Preamp: ${number(if (value.enabled) value.preampDb else 0f)} dB")
        var channel = DspChannel.Both
        var number = 0
        fun appendBand(band: ParametricBand) {
            if (number >= 32) throw ParseException("This EQ needs more than 32 exported filters. Use Luna Player JSON to preserve the combined graphic, parametric and tone stages.")
            if (band.channel != channel) {
                channel = band.channel
                appendLine("Channel: ${when (channel) { DspChannel.Both -> "ALL"; DspChannel.Left -> "L"; DspChannel.Right -> "R" }}")
            }
            val kind = when (band.type) { DspFilterType.Peak -> "PK"; DspFilterType.LowShelf -> "LSC"
                DspFilterType.HighShelf -> "HSC"; DspFilterType.LowPass -> "LPQ"; DspFilterType.HighPass -> "HPQ"; DspFilterType.Notch -> "NO" }
            append("Filter ${++number}: ${if (band.enabled && value.enabled) "ON" else "OFF"} $kind Fc ${number(band.frequencyHz)} Hz")
            if (band.type == DspFilterType.Peak || band.type == DspFilterType.LowShelf || band.type == DspFilterType.HighShelf)
                append(" Gain ${number(band.gainDb)} dB")
            appendLine(" Q ${number(band.q)}")
        }
        if (value.graphicEnabled) value.graphicFrequencies().forEachIndexed { index, frequency ->
            if (value.graphicGainsDb[index] != 0f) appendBand(ParametricBand("graphic$index", frequencyHz = frequency,
                gainDb = value.graphicGainsDb[index], q = value.graphicQ))
        }
        if (value.parametricEnabled) value.parametricBands.forEach(::appendBand)
        if (value.toneEnabled) {
            if (value.bassDb != 0f) appendBand(ParametricBand("bass", DspFilterType.LowShelf, value.bassFrequencyHz, value.bassDb, value.bassQ))
            if (value.trebleDb != 0f) appendBand(ParametricBand("treble", DspFilterType.HighShelf, value.trebleFrequencyHz, value.trebleDb, value.trebleQ))
        }
    }

    private fun parseJson(text: String): AdvancedAudioSettings = try {
        var depth = 0
        var quoted = false
        var escaped = false
        for (character in text) {
            if (quoted) {
                if (escaped) escaped = false else if (character == '\\') escaped = true else if (character == '"') quoted = false
            } else when (character) {
                '"' -> quoted = true
                '{', '[' -> { depth++; if (depth > 12) throw ParseException("JSON nesting is too deep for an audio preset.") }
                '}', ']' -> depth--
            }
        }
        val root = JSONObject(text)
        checkKeys(root, setOf("format", "version", "name", "settings"), "Preset")
        if (root.optString("format") != "LunaPlayerAudio") throw ParseException("JSON format must be LunaPlayerAudio.")
        if (root.opt("version") !is Number || root.getDouble("version") != 1.0) throw ParseException("Unsupported Luna Player audio preset version (expected 1).")
        val data = root.optJSONObject("settings") ?: throw ParseException("JSON preset needs a settings object.")
        checkKeys(data, SETTINGS_KEYS, "Settings")
        val default = AdvancedAudioSettings()
        val count = integer(data, "graphicBandCount", 10, 5, 32)
        val gains = if (!data.has("graphicGainsDb")) List(count) { 0f } else {
            val array = data.optJSONArray("graphicGainsDb") ?: throw ParseException("graphicGainsDb must be a number array.")
            if (array.length() != count) throw ParseException("graphicGainsDb must contain exactly $count gains.")
            List(count) { index -> numeric(array.opt(index), "graphicGainsDb[$index]", -24f, 24f) }
        }
        val bands = if (!data.has("parametricBands")) emptyList() else {
            val array = data.optJSONArray("parametricBands") ?: throw ParseException("parametricBands must be an array.")
            if (array.length() > 32) throw ParseException("At most 32 parametric bands are supported.")
            val ids = HashSet<String>()
            List(array.length()) { index ->
                val band = array.optJSONObject(index) ?: throw ParseException("Parametric band ${index + 1} must be an object.")
                checkKeys(band, setOf("id", "type", "frequencyHz", "gainDb", "q", "channel", "enabled"), "Band ${index + 1}")
                val id = string(band, "id", "import-$index")
                if (id.isBlank() || id.length > 80 || !ids.add(id)) throw ParseException("Band ${index + 1} needs a unique, nonempty id of at most 80 characters.")
                ParametricBand(id, enumeration(band, "type", DspFilterType.Peak, DspFilterType.entries),
                    number(band, "frequencyHz", 1000f, 5f, 40_000f), number(band, "gainDb", 0f, -24f, 24f),
                    number(band, "q", .70710677f, .1f, 18f), enumeration(band, "channel", DspChannel.Both, DspChannel.entries),
                    boolean(band, "enabled", true))
            }
        }
        val rg = if (!data.has("replayGain")) ReplayGainSettings() else {
            val item = data.optJSONObject("replayGain") ?: throw ParseException("replayGain must be an object.")
            checkKeys(item, setOf("mode", "preampDb", "noTagsPreampDb", "preventClipping"), "ReplayGain")
            ReplayGainSettings(enumeration(item, "mode", ReplayGainMode.Off, ReplayGainMode.entries),
                number(item, "preampDb", 0f, -24f, 24f), number(item, "noTagsPreampDb", 0f, -24f, 24f), boolean(item, "preventClipping", true))
        }
        AdvancedAudioSettings(enabled = boolean(data, "enabled", true), preampDb = number(data, "preampDb", 0f, -60f, 24f),
            graphicEnabled = boolean(data, "graphicEnabled", false), graphicBandCount = count, graphicGainsDb = gains,
            parametricEnabled = boolean(data, "parametricEnabled", false), parametricBands = bands,
            toneEnabled = boolean(data, "toneEnabled", false), bassDb = number(data, "bassDb", 0f, -18f, 18f),
            bassFrequencyHz = number(data, "bassFrequencyHz", 100f, 20f, 1000f), bassQ = number(data, "bassQ", default.bassQ, .1f, 4f),
            trebleDb = number(data, "trebleDb", 0f, -18f, 18f), trebleFrequencyHz = number(data, "trebleFrequencyHz", 10_000f, 1000f, 20_000f),
            trebleQ = number(data, "trebleQ", default.trebleQ, .1f, 4f), balance = number(data, "balance", 0f, -1f, 1f),
            stereoWidth = number(data, "stereoWidth", 1f, 0f, 2f), mono = boolean(data, "mono", false), swapChannels = boolean(data, "swapChannels", false),
            limiterEnabled = boolean(data, "limiterEnabled", true), limiterCeilingDb = number(data, "limiterCeilingDb", 0f, -12f, 0f),
            limiterReleaseMs = number(data, "limiterReleaseMs", 80f, 10f, 1000f), ditherEnabled = boolean(data, "ditherEnabled", false), replayGain = rg,
            graphicFirstFrequencyHz = number(data, "graphicFirstFrequencyHz", 31.5f, 5f, 200f),
            graphicLastFrequencyHz = number(data, "graphicLastFrequencyHz", 16_000f, 14_000f, 20_000f), graphicQ = number(data, "graphicQ", 1.414f, .1f, 18f))
    } catch (error: ParseException) { throw error }
      catch (error: Exception) { throw ParseException("Malformed Luna Player JSON: ${error.message ?: "invalid data"}") }

    private fun parseApo(text: String): AdvancedAudioSettings {
        var preamp = 0f
        var hasPreamp = false
        var channel = DspChannel.Both
        val bands = mutableListOf<ParametricBand>()
        val ids = HashSet<String>()
        text.lineSequence().forEachIndexed { index, original ->
            val line = original.substringBefore('#').trim()
            if (line.isEmpty()) return@forEachIndexed
            fun error(message: String): Nothing = throw ParseException("Line ${index + 1}: $message")
            if (line.length > 2048) error("A directive is too long (maximum 2048 characters).")
            when {
                line.substringBefore(':').trim().equals("Preamp", true) -> {
                    val match = PREAMP.matchEntire(line) ?: error("Expected Preamp: -3.0 dB.")
                    if (hasPreamp) error("Only one global Preamp directive is supported.")
                    if (channel != DspChannel.Both) error("Channel-specific preamp is unsupported; use a global Preamp before Channel directives.")
                    preamp = parseNumber(match.groupValues[1], "Preamp", -60f, 24f, index + 1)
                    hasPreamp = true
                }
                line.substringBefore(':').trim().equals("Channel", true) -> channel = when (line.substringAfter(':').trim().uppercase(Locale.ROOT)) {
                    "ALL", "L R", "R L", "1 2" -> DspChannel.Both; "L", "1" -> DspChannel.Left; "R", "2" -> DspChannel.Right
                    else -> error("Supported Channel values are ALL, L and R.")
                }
                line.startsWith("Filter", true) -> {
                    val match = FILTER.matchEntire(line) ?: error("Expected Filter 1: ON PK Fc 1000 Hz Gain -3 dB Q 1.4 (PK/LSC/HSC/LPQ/HPQ/NO).")
                    if (bands.size >= 32) error("At most 32 parametric filters are supported.")
                    val id = match.groupValues[1]
                    if (!ids.add(id)) error("Filter number $id is repeated.")
                    val type = when (match.groupValues[3].uppercase(Locale.ROOT)) {
                        "PK" -> DspFilterType.Peak; "LS", "LSC" -> DspFilterType.LowShelf; "HS", "HSC" -> DspFilterType.HighShelf
                        "LP", "LPQ" -> DspFilterType.LowPass; "HP", "HPQ" -> DspFilterType.HighPass; "NO" -> DspFilterType.Notch
                        else -> error("Unsupported filter type ${match.groupValues[3]}.")
                    }
                    val gainText = match.groupValues[5]
                    val needsGain = type == DspFilterType.Peak || type == DspFilterType.LowShelf || type == DspFilterType.HighShelf
                    if (needsGain && gainText.isBlank()) error("${match.groupValues[3]} requires Gain in dB.")
                    if (!needsGain && gainText.isNotBlank() && gainText.toDoubleOrNull() != 0.0) error("${match.groupValues[3]} does not support Gain; omit it.")
                    val frequency = parseNumber(match.groupValues[4], "Fc", 5f, 40_000f, index + 1)
                    val gain = if (gainText.isBlank()) 0f else parseNumber(gainText, "Gain", -24f, 24f, index + 1)
                    val q = if (match.groupValues[6].isBlank()) .70710677f else parseNumber(match.groupValues[6], "Q", .1f, 18f, index + 1)
                    if (match.groupValues[6].isBlank() && type != DspFilterType.LowShelf && type != DspFilterType.HighShelf &&
                        type != DspFilterType.LowPass && type != DspFilterType.HighPass) error("${match.groupValues[3]} requires Q.")
                    bands += ParametricBand("apo-$id", type, frequency, gain, q, channel, match.groupValues[2].equals("ON", true))
                }
                line.startsWith("GraphicEQ:", true) -> error("GraphicEQ curves cannot be imported as parametric filters. Export the AutoEQ parametric (Filter) preset instead.")
                else -> error("Unsupported directive ${line.substringBefore(':')}. Supported directives: Preamp, Filter and Channel.")
            }
        }
        if (!hasPreamp && bands.isEmpty()) throw ParseException("No Preamp or Filter directives were found.")
        return AdvancedAudioSettings(preampDb = preamp, parametricEnabled = bands.isNotEmpty(), parametricBands = bands)
    }

    private fun parseNumber(text: String, name: String, low: Float, high: Float, line: Int): Float {
        val value = text.toFloatOrNull()
        if (value == null || !value.isFinite() || value !in low..high) throw ParseException("Line $line: $name must be between $low and $high.")
        return value
    }
    private fun checkKeys(value: JSONObject, allowed: Set<String>, label: String) {
        value.keys().forEach { if (it !in allowed) throw ParseException("$label has an unsupported field: $it.") }
    }
    private fun numeric(value: Any?, name: String, low: Float, high: Float): Float {
        val number = (value as? Number)?.toFloat()
        if (number == null || !number.isFinite() || number !in low..high) throw ParseException("$name must be a finite number between $low and $high.")
        return number
    }
    private fun number(value: JSONObject, key: String, default: Float, low: Float, high: Float): Float =
        if (value.has(key)) numeric(value.opt(key), key, low, high) else default
    private fun integer(value: JSONObject, key: String, default: Int, low: Int, high: Int): Int {
        if (!value.has(key)) return default
        val number = (value.opt(key) as? Number)?.toDouble()
            ?: throw ParseException("$key must be a whole number.")
        if (!number.isFinite() || number < low || number > high || number != number.toInt().toDouble())
            throw ParseException("$key must be a whole number between $low and $high.")
        return number.toInt()
    }
    private fun boolean(value: JSONObject, key: String, default: Boolean): Boolean =
        if (!value.has(key)) default else value.opt(key) as? Boolean ?: throw ParseException("$key must be true or false.")
    private fun string(value: JSONObject, key: String, default: String): String =
        if (!value.has(key)) default else value.opt(key) as? String ?: throw ParseException("$key must be a string.")
    private fun <T : Enum<T>> enumeration(value: JSONObject, key: String, default: T, choices: List<T>): T {
        val text = string(value, key, default.name)
        return choices.firstOrNull { it.name == text } ?: throw ParseException("$key must be one of ${choices.joinToString { it.name }}.")
    }
    private fun number(value: Float): String = value.toString()
    private const val DECIMAL = "([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?)"
    private val PREAMP = Regex("Preamp\\s*:\\s*$DECIMAL\\s*dB", RegexOption.IGNORE_CASE)
    private val FILTER = Regex("Filter\\s+(\\d{1,5})\\s*:\\s*(ON|OFF)\\s+(\\w+)\\s+Fc\\s+$DECIMAL\\s*Hz(?:\\s+Gain\\s+$DECIMAL\\s*dB)?(?:\\s+Q\\s+$DECIMAL)?", RegexOption.IGNORE_CASE)
    private val SETTINGS_KEYS = setOf("enabled", "preampDb", "graphicEnabled", "graphicBandCount", "graphicGainsDb",
        "graphicFirstFrequencyHz", "graphicLastFrequencyHz", "graphicQ", "parametricEnabled", "parametricBands", "toneEnabled",
        "bassDb", "bassFrequencyHz", "bassQ", "trebleDb", "trebleFrequencyHz", "trebleQ", "balance", "stereoWidth", "mono",
        "swapChannels", "limiterEnabled", "limiterCeilingDb", "limiterReleaseMs", "ditherEnabled", "replayGain")
}
