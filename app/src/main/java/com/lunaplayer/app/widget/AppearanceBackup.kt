package com.lunaplayer.app.widget

import android.content.Context
import android.util.JsonReader
import android.util.JsonWriter
import com.lunaplayer.app.data.AppearanceProfile
import com.lunaplayer.app.data.AppearanceProfileStore
import com.lunaplayer.app.data.AppearanceProfileCodec
import com.lunaplayer.app.data.BackupSummary
import com.lunaplayer.app.data.readBackupObject
import com.lunaplayer.app.data.sameValue
import com.lunaplayer.app.data.writeBackupValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The launcher owns widget IDs. Match layouts by provider and order, including any waiting to be placed. */
internal data class WidgetLayouts(val compact: List<WidgetAppearance>, val artwork: List<WidgetAppearance>) {
    fun forProvider(artworkProvider: Boolean) = if (artworkProvider) artwork else compact
}

internal class AppearanceBackup private constructor(
    private val profiles: List<AppearanceProfile>?,
    private val widgets: WidgetLayouts?,
) {
    val summaries = buildList {
        profiles?.let {
            add(BackupSummary("profiles", "Appearance profiles", "${it.size} saved"))
        }
        widgets?.let {
            add(BackupSummary("widgets", "Home screen widgets", "${it.compact.size} compact · ${it.artwork.size} artwork"))
        }
    }

    fun matches(other: AppearanceBackup, id: String): Boolean = when (id) {
        "profiles" -> {
            val current = other.profiles.orEmpty().associateBy { it.id }
            profiles.orEmpty().all { current[it.id] == it }
        }
        "widgets" -> widgets != null && other.widgets != null &&
            widgets.compact == other.widgets.compact.take(widgets.compact.size) &&
            widgets.artwork == other.widgets.artwork.take(widgets.artwork.size)
        else -> false
    }

    fun validateMerge(current: AppearanceBackup, selected: Set<String>) {
        if (profiles != null && "profiles" in selected) {
            AppearanceProfileStore.merged(checkNotNull(current.profiles), profiles)
        }
    }

    suspend fun restore(context: Context, selected: Set<String>) {
        if (profiles != null && "profiles" in selected) store(context).importProfiles(profiles)
        if (widgets != null && "widgets" in selected) {
            WidgetPreferences.importLayouts(context, widgets)
            PlaybackWidgets.refresh(context)
        }
    }

    fun write(out: JsonWriter, selected: Set<String>) {
        out.beginObject()
        if (profiles != null && "profiles" in selected) {
            out.name("profiles").writeBackupValue(AppearanceProfileStore.encodeProfiles(profiles))
        }
        if (widgets != null && "widgets" in selected) {
            out.name("widgets").beginObject()
            fun layouts(name: String, values: List<WidgetAppearance>) {
                out.name(name).beginArray()
                values.forEach { out.writeBackupValue(JSONObject(it.serialize())) }
                out.endArray()
            }
            layouts("compact", widgets.compact)
            layouts("artwork", widgets.artwork)
            out.endObject()
        }
        out.endObject()
    }

    companion object {
        private const val MAX_LAYOUTS = 1024
        private fun store(context: Context) = AppearanceProfileStore(File(context.filesDir, "appearance-profiles.json"))

        suspend fun capture(context: Context): AppearanceBackup =
            AppearanceBackup(store(context).load(), WidgetPreferences.layouts(context))

        fun read(input: JsonReader): AppearanceBackup {
            var profiles: List<AppearanceProfile>? = null
            var widgets: WidgetLayouts? = null
            input.beginObject()
            while (input.hasNext()) when (input.nextName()) {
                "profiles" -> {
                    require(profiles == null)
                    val rows = JSONArray()
                    input.beginArray()
                    while (input.hasNext()) {
                        require(rows.length() < AppearanceProfileStore.MAX_PROFILES) { "Too many saved appearance profiles." }
                        val row = readBackupObject(input, maxItems = 32, maxNodes = 1024)
                        require(row.toString().toByteArray().size <= AppearanceProfileCodec.MAX_BYTES + 128) {
                            "Appearance profile is too large."
                        }
                        rows.put(row)
                    }
                    input.endArray()
                    profiles = AppearanceProfileStore.validateBackup(rows)
                }
                "widgets" -> {
                    require(widgets == null)
                    var compact: List<WidgetAppearance>? = null
                    var artwork: List<WidgetAppearance>? = null
                    input.beginObject()
                    while (input.hasNext()) when (input.nextName()) {
                        "compact" -> { require(compact == null); compact = readLayouts(input, false) }
                        "artwork" -> { require(artwork == null); artwork = readLayouts(input, true) }
                        else -> throw IllegalArgumentException("Unknown widget type.")
                    }
                    input.endObject()
                    widgets = WidgetLayouts(requireNotNull(compact), requireNotNull(artwork))
                }
                else -> throw IllegalArgumentException("Unknown appearance backup section.")
            }
            input.endObject()
            return AppearanceBackup(profiles, widgets)
        }

        private fun readLayouts(input: JsonReader, artwork: Boolean) = buildList {
            input.beginArray()
            while (input.hasNext()) {
                require(size < MAX_LAYOUTS) { "Too many widget layouts." }
                val source = readBackupObject(input, maxItems = 8, maxNodes = 128)
                val value = WidgetAppearance.fromJson(source.toString(), artwork)
                // Preference decoding can repair a malformed field. A backup must round-trip exactly.
                require(sameValue(source, JSONObject(value.serialize()))) { "Invalid widget layout." }
                add(value)
            }
            input.endArray()
        }
    }
}
