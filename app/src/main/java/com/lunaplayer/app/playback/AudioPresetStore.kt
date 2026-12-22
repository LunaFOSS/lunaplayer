package com.lunaplayer.app.playback

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Small user-owned sound configurations and bookmarks, separate from the large library. */
internal class AudioPresetStore(context: Context) {
    private val preferences = context.getSharedPreferences("luna_audio_presets", Context.MODE_PRIVATE)
    fun names(): List<String> = preferences.all.keys.filter { it.startsWith("preset:") }
        .map { it.removePrefix("preset:") }.sortedWith(String.CASE_INSENSITIVE_ORDER)
    fun save(name: String, settings: AdvancedAudioSettings) {
        val clean = name.trim().take(80)
        require(clean.isNotEmpty()) { "Enter a preset name" }
        val existing = names()
        require(clean in existing || existing.size < 128) { "There are already 128 presets" }
        preferences.edit().putString("preset:$clean", settings.serialize()).apply()
    }
    fun load(name: String): AdvancedAudioSettings? = preferences.getString("preset:$name", null)?.let(AdvancedAudioSettings::deserialize)
    fun delete(name: String) {
        preferences.edit().remove("preset:$name").apply()
    }
    fun bind(deviceKey: String, settings: AdvancedAudioSettings, options: PlaybackOptions) {
        preferences.edit().putString("route:$deviceKey", encodeOutput(settings, options)).apply()
    }
    private fun encodeOutput(settings: AdvancedAudioSettings, options: PlaybackOptions): String =
        JSONObject().put("audio", settings.serialize()).put("options", options.serialize()).toString()
    fun unbind(deviceKey: String) { preferences.edit().remove("route:$deviceKey").apply() }
    fun profile(deviceKey: String): Pair<AdvancedAudioSettings, PlaybackOptions>? = runCatching {
        val json = preferences.getString("route:$deviceKey", null) ?: return null
        val value = JSONObject(json)
        AdvancedAudioSettings.deserialize(value.getString("audio")) to PlaybackOptions.deserialize(value.getString("options"))
    }.getOrNull()
    fun hasProfile(deviceKey: String) = preferences.contains("route:$deviceKey")

    fun bookmarks(trackId: String): List<PlaybackBookmark> = allBookmarks().filter { it.trackId == trackId }.sortedBy { it.positionMs }
    fun bookmark(id: String): PlaybackBookmark? = allBookmarks().firstOrNull { it.id == id }
    fun addBookmark(trackId: String, title: String, position: Long) {
        val records = allBookmarks().toMutableList()
        require(records.size < 2_000) { "There are already 2,000 bookmarks" }
        records.add(PlaybackBookmark(UUID.randomUUID().toString(), trackId, title.trim().take(120), position.coerceAtLeast(0)))
        writeBookmarks(records)
    }
    fun deleteBookmark(id: String) = writeBookmarks(allBookmarks().filterNot { it.id == id })
    internal fun allBookmarks(): List<PlaybackBookmark> = runCatching {
        val array = JSONArray(preferences.getString("bookmarks", "[]"))
        List(array.length().coerceAtMost(2_000)) { i -> array.getJSONObject(i).let {
            PlaybackBookmark(it.getString("id"), it.getString("track"), it.optString("title"), it.getLong("position").coerceAtLeast(0))
        } }
    }.getOrDefault(emptyList())
    private fun writeBookmarks(values: List<PlaybackBookmark>) {
        preferences.edit().putString("bookmarks", encodeBookmarks(values)).apply()
    }
    private fun encodeBookmarks(values: Collection<PlaybackBookmark>): String = JSONArray().apply {
        values.forEach { put(it.json()) }
    }.toString()

    internal fun outputKeys() = preferences.all.keys.filter { it.startsWith("route:") }
        .map { it.removePrefix("route:") }.sorted()

    /** Match bookmark identity even after the same file is imported twice. */
    internal fun merge(bookmarks: List<PlaybackBookmark>?, presets: Map<String, AdvancedAudioSettings>?,
        outputs: Map<String, Pair<AdvancedAudioSettings, PlaybackOptions>>?) {
        if (bookmarks == null && presets == null && outputs == null) return
        val changes = preferences.edit()
        if (bookmarks != null) {
            val combined = (allBookmarks() + bookmarks).associateBy { it.id }
            require(combined.size <= 2_000) { "Import would exceed 2,000 bookmarks." }
            changes.putString("bookmarks", encodeBookmarks(combined.values))
        }
        if (presets != null) {
            require((names().toSet() + presets.keys).size <= 128) { "Import would exceed 128 audio presets." }
            presets.forEach { (name, audio) -> changes.putString("preset:$name", audio.serialize()) }
        }
        outputs?.forEach { (name, profile) ->
            changes.putString("route:$name", encodeOutput(profile.first, profile.second))
        }
        check(changes.commit()) { "Unable to save imported sound settings." }
    }
}

internal fun PlaybackBookmark.json() = JSONObject().put("id", id).put("track", trackId)
    .put("title", title).put("position", positionMs)
