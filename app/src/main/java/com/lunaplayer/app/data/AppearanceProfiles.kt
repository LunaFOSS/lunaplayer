package com.lunaplayer.app.data

import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.InputStream
import java.util.UUID

/** Portable presentation only. Audio, queue, catalog, paths, scans and list behavior never enter this file. */
enum class AppearanceProfileSection(val key: String, val label: String) {
    PLAYER("player", "Player"), BACKGROUND("background", "Background"), MINI_PLAYER("miniPlayer", "Mini player"),
    NAVIGATION("navigation", "Navigation"), LIBRARY("library", "Library presentation"), INTERFACE("interface", "Interface"),
}

data class AppearanceProfile(val id: String, val name: String, val sectionsJson: String) {
    val sections: Set<AppearanceProfileSection> get() = JSONObject(sectionsJson).let { json ->
        AppearanceProfileSection.entries.filterTo(linkedSetOf()) { json.has(it.key) }
    }
    fun renamed(value: String) = copy(name = AppearanceProfileCodec.validName(value))
}

object AppearanceProfileCodec {
    const val MAX_BYTES = 65_536
    private const val SCHEMA = "lunaplayer.appearance-profile"
    private val backgroundKeys = listOf("background", "backgroundDim", "backgroundBlur", "backgroundBrightness")
    private val miniKeys = listOf("miniPlayerArtwork", "miniPlayerProgress", "miniPlayerLayout", "miniPlayerMetadata",
        "miniPlayerControls", "miniPlayerControlsPlacement", "miniPlayerProgressPlacement", "miniPlayerBackground")
    private val navigationKeys = listOf("destinations", "style", "showLabels", "hideOnPlayer", "startDestination", "selectionIndicator")
    private val interfaceKeys = listOf("accent", "font", "textScale", "uiScale", "cornerRadius")
    private val visualListKeys = listOf("showArtwork", "showAlbum", "showFormat", "showTrackNumber",
        "titleSource", "metadataFields", "titlesOnly", "showDuration")

    fun validName(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.length <= 80 && it.none(Char::isISOControl)) { "Use a name between 1 and 80 characters." }
    }

    fun capture(name: String, settings: AppSettings): AppearanceProfile {
        val a = AppearanceCodec.encode(settings.appearance)
        val n = a.getJSONObject("navigation")
        val sections = JSONObject().apply {
            put("player", JSONObject().put("appearance", a.getJSONObject("player"))
                .put("waveformSeekbar", settings.waveformSeekbar).put("playerGestures", settings.playerGestures)
                .put("landscapeIndependent", settings.appearance.landscapePlayer != null)
                .put("landscapeAppearance", a.optJSONObject("landscapePlayer") ?: a.getJSONObject("player")))
            put("background", select(a, backgroundKeys).put("artworkBackground", settings.artworkBackground)
                .put("animateArtworkBackground", settings.animateArtworkBackground))
            put("miniPlayer", select(n, miniKeys))
            put("navigation", select(n, navigationKeys))
            put("interface", select(a, interfaceKeys).put("theme", settings.theme))
            put("library", JSONObject().put("scrollLetters", settings.appearance.scrollLetters)
                .put("scrollHaptics", settings.appearance.scrollHaptics).put("categories", n.getJSONArray("libraryCategories"))
                .put("views", JSONObject().apply { libraryViewKeys.forEach { key -> put(key, settings.libraryView(key)) }
                }).put("presentation", JSONObject().apply { libraryViewKeys.forEach { key ->
                    val value = settings.libraryPresentationFor(key)
                    put(key, JSONObject().put("showArtwork", value.showArtwork)
                        .put("showFormat", value.showFormat).put("showAlbum", value.showAlbum ?: JSONObject.NULL)
                        .put("showTrackNumber", value.showTrackNumber ?: JSONObject.NULL)
                        .put("titleSource", value.titleSource.name).put("titlesOnly", value.titlesOnly)
                        .put("showDuration", value.showDuration ?: JSONObject.NULL)
                        .put("metadataFields", value.metadataFields?.let { JSONArray(it.map { field -> field.name }) } ?: JSONObject.NULL))
                } }))
        }
        return AppearanceProfile(UUID.randomUUID().toString(), validName(name), sections.toString())
    }

    fun encode(profile: AppearanceProfile, selected: Set<AppearanceProfileSection> = profile.sections): String {
        require(selected.isNotEmpty()) { "Choose at least one section." }
        val source = JSONObject(profile.sectionsJson)
        return JSONObject().put("schema", SCHEMA).put("version", 1).put("name", validName(profile.name))
            .put("sections", select(source, selected.map { it.key })).toString(2)
    }

    /** Partial profiles leave unspecified choices on the receiving device intact. */
    fun decode(text: String): AppearanceProfile {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Appearance file is too large (maximum 64 KB)." }
        requireBoundedNesting(text)
        try {
            val tokener = JSONTokener(text)
            val json = tokener.nextValue() as? JSONObject ?: error("Expected an appearance profile.")
            require(tokener.nextClean() == '\u0000') { "Unexpected content after the profile." }
            require(json.opt("schema") == SCHEMA) { "This is not a Luna Player appearance profile." }
            require(json.opt("version") == 1) { "This profile version is not supported. Update Luna Player and try again." }
            val name = validName(json.opt("name") as? String ?: error("The profile name is missing or invalid."))
            val sections = json.getJSONObject("sections")
            require(sections.length() in 1..AppearanceProfileSection.entries.size) { "The profile has no valid sections." }
            val known = AppearanceProfileSection.entries.map { it.key }.toSet()
            require(sections.keys().asSequence().all { it in known }) { "The profile contains an unknown section." }
            val shape = JSONObject(capture("Template", AppSettings()).sectionsJson)
            val clean = JSONObject()
            sections.keys().forEach { key ->
                val section = sections.getJSONObject(key)
                require(section.length() > 0) { "The $key section is empty." }
                val template = shape.getJSONObject(key)
                if (key == "library") {
                    validateLibrary(section)
                    val fixed = validateObject(section, template, setOf("views", "presentation"))
                    if (section.has("views")) fixed.put("views", section.getJSONObject("views"))
                    if (section.has("presentation")) fixed.put("presentation", section.getJSONObject("presentation"))
                    clean.put(key, fixed)
                } else clean.put(key, validateObject(section, template))
                require(clean.getJSONObject(key).length() > 0) { "The $key section has no recognized settings." }
            }
            return AppearanceProfile(UUID.randomUUID().toString(), name, clean.toString())
        } catch (e: IllegalArgumentException) { throw e }
        catch (e: Exception) { throw IllegalArgumentException("The appearance file is incomplete or malformed.", e) }
    }

    fun read(input: InputStream): AppearanceProfile {
        val bytes = readBounded(input, MAX_BYTES)
        require(bytes.size <= MAX_BYTES) { "Appearance file is too large (maximum 64 KB)." }
        return decode(bytes.toString(Charsets.UTF_8))
    }

    fun apply(profile: AppearanceProfile, settings: AppSettings, selected: Set<AppearanceProfileSection>): AppSettings {
        val sections = JSONObject(profile.sectionsJson)
        val a = AppearanceCodec.encode(settings.appearance)
        val nav = a.getJSONObject("navigation")
        var result = settings
        selected.filter { sections.has(it.key) }.forEach { section ->
            val value = sections.getJSONObject(section.key)
            when (section) {
                AppearanceProfileSection.PLAYER -> {
                    value.optJSONObject("appearance")?.let { merge(a.getJSONObject("player"), it) }
                    // An absent field preserves the override. Explicit false selects the shared layout.
                    if (value.has("landscapeIndependent")) {
                        if (value.getBoolean("landscapeIndependent")) {
                            val landscape = a.optJSONObject("landscapePlayer")
                                ?: JSONObject(a.getJSONObject("player").toString())
                            value.optJSONObject("landscapeAppearance")?.let { merge(landscape, it) }
                            a.put("landscapePlayer", landscape)
                        } else a.remove("landscapePlayer")
                    }
                    result = result.copy(waveformSeekbar = value.optBoolean("waveformSeekbar", result.waveformSeekbar),
                        playerGestures = value.optBoolean("playerGestures", result.playerGestures))
                }
                AppearanceProfileSection.BACKGROUND -> {
                    merge(a, select(value, backgroundKeys))
                    result = result.copy(artworkBackground = value.optBoolean("artworkBackground", result.artworkBackground),
                        animateArtworkBackground = value.optBoolean("animateArtworkBackground", result.animateArtworkBackground))
                }
                AppearanceProfileSection.MINI_PLAYER -> merge(nav, select(value, miniKeys))
                AppearanceProfileSection.NAVIGATION -> merge(nav, select(value, navigationKeys))
                AppearanceProfileSection.INTERFACE -> {
                    merge(a, select(value, interfaceKeys))
                    result = result.copy(theme = value.optString("theme", result.theme).takeIf { it in setOf("dark", "light", "system") } ?: result.theme)
                }
                AppearanceProfileSection.LIBRARY -> {
                    merge(a, select(value, listOf("scrollLetters", "scrollHaptics")))
                    value.optJSONArray("categories")?.let { nav.put("libraryCategories", it) }
                    val views = result.libraryViews.toMutableMap()
                    value.optJSONObject("views")?.let { json ->
                        json.keys().forEach { key -> views[key] = json.getString(key) }
                    }
                    val presentation = result.libraryPresentation.toMutableMap()
                    value.optJSONObject("presentation")?.let { json ->
                        json.keys().forEach { key ->
                            val old = presentation[key] ?: LibraryPresentation()
                            val incoming = json.getJSONObject(key)
                            presentation[key] = old.copy(
                                showArtwork = incoming.optBoolean("showArtwork", old.showArtwork),
                                showFormat = incoming.optBoolean("showFormat", old.showFormat),
                                showAlbum = if (incoming.has("showAlbum")) incoming.opt("showAlbum") as? Boolean else old.showAlbum,
                                showTrackNumber = if (incoming.has("showTrackNumber")) incoming.opt("showTrackNumber") as? Boolean else old.showTrackNumber,
                                titleSource = if (incoming.has("titleSource")) LibraryTitleSource.valueOf(incoming.getString("titleSource")) else old.titleSource,
                                titlesOnly = incoming.optBoolean("titlesOnly", old.titlesOnly),
                                showDuration = if (incoming.has("showDuration")) incoming.opt("showDuration") as? Boolean else old.showDuration,
                                metadataFields = if (!incoming.has("metadataFields")) old.metadataFields else
                                    incoming.optJSONArray("metadataFields")?.let { fields ->
                                        (0 until fields.length()).map { LibraryMetadataField.valueOf(fields.getString(it)) }.distinct()
                                    })
                        }
                    }
                    result = result.copy(libraryViews = views, libraryPresentation = presentation)
                }
            }
        }
        return result.copy(appearance = AppearanceCodec.decode(a))
    }

    private fun validateLibrary(value: JSONObject) {
        value.opt("views")?.let {
            require(it is JSONObject) { "Library layouts must be an object." }
            it.keys().forEach { key -> require(key in libraryViewKeys && it.opt(key) in libraryViewModes) { "Unknown library layout." } }
        }
        value.opt("presentation")?.let {
            require(it is JSONObject) { "Library presentation must be an object." }
            it.keys().forEach { key ->
                require(key in libraryViewKeys) { "Unknown library category." }
                val item = it.getJSONObject(key)
                item.keys().forEach { field ->
                    require(field in visualListKeys) { "Library profiles may only contain presentation settings." }
                    val fieldValue = item.get(field)
                    val valid = when (field) {
                        "titleSource" -> LibraryTitleSource.entries.any { source -> source.name == fieldValue }
                        "metadataFields" -> fieldValue == JSONObject.NULL || (fieldValue is JSONArray &&
                            fieldValue.length() <= LibraryMetadataField.entries.size && (0 until fieldValue.length()).all { index ->
                                LibraryMetadataField.entries.any { field -> field.name == fieldValue.opt(index) }
                            })
                        else -> fieldValue is Boolean || (field in listOf("showAlbum", "showTrackNumber", "showDuration") && fieldValue == JSONObject.NULL)
                    }
                    require(valid) {
                        "Invalid library presentation value."
                    }
                }
            }
        }
    }

    private fun validateObject(value: JSONObject, template: JSONObject, skip: Set<String> = emptySet()): JSONObject = JSONObject().apply {
        template.keys().forEach { key ->
            if (!value.has(key) || key in skip) return@forEach
            val actual = value.get(key)
            val expected = template.get(key)
            val valid = when (expected) {
                is JSONObject -> actual is JSONObject
                is JSONArray -> actual is JSONArray && actual.length() <= 32 && (0 until actual.length()).all { actual.opt(it) is String && actual.getString(it).length <= 80 }
                is Boolean -> actual is Boolean
                is Number -> actual is Number && actual.toDouble().isFinite()
                is String -> actual is String && actual.length <= 80
                else -> false
            }
            require(valid) { "Invalid value for $key." }
            put(key, if (expected is JSONObject) validateObject(actual as JSONObject, expected) else actual)
        }
    }
    private fun select(json: JSONObject, keys: List<String>) = JSONObject().apply { keys.forEach { if (json.has(it)) put(it, json.get(it)) } }
    private fun merge(target: JSONObject, source: JSONObject) { source.keys().forEach { target.put(it, source.get(it)) } }

    private fun requireBoundedNesting(text: String) {
        var depth = 0
        var quote: Char? = null
        var escaped = false
        text.forEach { char ->
            if (quote != null) {
                if (escaped) escaped = false
                else if (char == '\\') escaped = true
                else if (char == quote) quote = null
            } else when (char) {
                '"', '\'' -> quote = char
                // Android's JSONTokener accepts comments. Reject those non-JSON tokens here
                // so quotes or brackets inside a comment cannot hide recursive parser depth.
                '/', '#' -> throw IllegalArgumentException("Appearance files must use JSON without comments.")
                '{', '[' -> { depth++; require(depth <= 16) { "The appearance file is nested too deeply." } }
                '}', ']' -> { depth--; require(depth >= 0) { "The appearance file is malformed." } }
            }
        }
        require(quote == null && depth == 0) { "The appearance file is incomplete or malformed." }
    }
}

/** One bounded atomic catalog; failed writes retain the previous profiles. All IO stays off main. */
class AppearanceProfileStore(private val file: File) {
    companion object {
        const val MAX_PROFILES = 32
        private const val MAX_STORE_BYTES = 512 * 1024
        private val mutex = Mutex()

        internal fun encodeProfiles(profiles: List<AppearanceProfile>): JSONArray = JSONArray().apply {
            profiles.forEach {
                put(JSONObject().put("id", it.id).put("profile", JSONObject(AppearanceProfileCodec.encode(it))))
            }
        }

        private fun catalog(profiles: JSONArray): ByteArray {
            val bytes = JSONObject().put("version", 1).put("profiles", profiles).toString().toByteArray()
            require(bytes.size <= MAX_STORE_BYTES) { "Saved appearance profiles are too large." }
            return bytes
        }

        private fun decodeProfiles(profiles: JSONArray): List<AppearanceProfile> {
            require(profiles.length() <= MAX_PROFILES) { "Too many appearance profiles." }
            val ids = mutableSetOf<UUID>()
            val names = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
            return List(profiles.length()) { index ->
                val row = profiles.getJSONObject(index)
                val id = row.getString("id")
                val uuid = UUID.fromString(id)
                require(uuid.toString().equals(id, true) && ids.add(uuid)) { "Invalid or duplicate saved profile ID." }
                val profile = AppearanceProfileCodec.decode(row.getJSONObject("profile").toString())
                require(names.add(profile.name)) { "Duplicate appearance profile name." }
                profile.copy(id = id)
            }
        }

        internal fun validateBackup(rows: JSONArray): List<AppearanceProfile> {
            catalog(rows)
            val profiles = decodeProfiles(rows)
            require(sameValue(rows, encodeProfiles(profiles))) { "Invalid appearance profile settings." }
            return profiles
        }

        internal fun merged(current: List<AppearanceProfile>, incoming: List<AppearanceProfile>): List<AppearanceProfile> {
            val result = (current + incoming).associateBy { it.id }.values.toList()
            require(result.size <= MAX_PROFILES) { "You can save up to $MAX_PROFILES appearance profiles. Free some space first." }
            val names = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
            for (profile in result) require(names.add(profile.name)) {
                "A different profile is named “${profile.name}”. Rename the saved profile or skip appearance profiles."
            }
            catalog(encodeProfiles(result))
            return result
        }
    }

    suspend fun load(): List<AppearanceProfile> = withContext(Dispatchers.IO) { mutex.withLock { read() } }
    suspend fun save(profile: AppearanceProfile): List<AppearanceProfile> = mutate { profiles ->
        require(profiles.none { it.id != profile.id && it.name.equals(profile.name, ignoreCase = true) }) { "A profile already uses that name." }
        require(profiles.any { it.id == profile.id } || profiles.size < MAX_PROFILES) { "You can save up to 32 appearance profiles." }
        profiles.filterNot { it.id == profile.id } + profile.renamed(profile.name)
    }
    suspend fun delete(id: String): List<AppearanceProfile> = mutate { it.filterNot { profile -> profile.id == id } }
    internal suspend fun importProfiles(profiles: List<AppearanceProfile>) = mutate { merged(it, profiles) }

    private suspend fun mutate(update: (List<AppearanceProfile>) -> List<AppearanceProfile>): List<AppearanceProfile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val result = update(read())
            val json = catalog(encodeProfiles(result))
            file.parentFile?.mkdirs()
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try { output.write(json); atomic.finishWrite(output) } catch (e: Exception) { atomic.failWrite(output); throw e }
            result
        }
    }

    private fun read(): List<AppearanceProfile> {
        val atomic = AtomicFile(file)
        if (!atomic.baseFile.exists() && !File(file.path + ".bak").exists()) return emptyList()
        return atomic.openRead().use {
            val bytes = readBounded(it, MAX_STORE_BYTES)
            require(bytes.size <= MAX_STORE_BYTES) { "Saved appearance profiles are too large." }
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            require(json.optInt("version") == 1) { "Saved profile version is not supported." }
            decodeProfiles(json.getJSONArray("profiles"))
        }
    }
}

internal fun readBounded(input: InputStream, maximum: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (output.size() <= maximum) {
        val count = input.read(buffer, 0, minOf(buffer.size, maximum + 1 - output.size()))
        if (count < 0) break
        if (count == 0) { val byte = input.read(); if (byte < 0) break; output.write(byte) }
        else output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
