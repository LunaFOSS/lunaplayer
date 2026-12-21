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
        preferences.edit().putString("route:$deviceKey", JSONObject().put("audio", settings.serialize())
            .put("options", options.serialize()).toString()).apply()
    }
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
    private fun allBookmarks(): List<PlaybackBookmark> = runCatching {
        val array = JSONArray(preferences.getString("bookmarks", "[]"))
        List(array.length().coerceAtMost(2_000)) { i -> array.getJSONObject(i).let {
            PlaybackBookmark(it.getString("id"), it.getString("track"), it.optString("title"), it.getLong("position").coerceAtLeast(0))
        } }
    }.getOrDefault(emptyList())
    private fun writeBookmarks(values: List<PlaybackBookmark>) {
        val array = JSONArray()
        values.forEach { array.put(JSONObject().put("id", it.id).put("track", it.trackId).put("title", it.title).put("position", it.positionMs)) }
        preferences.edit().putString("bookmarks", array.toString()).apply()
    }
}
