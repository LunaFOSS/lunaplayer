package com.lunaplayer.app.playback

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.isLocalAudio
import com.lunaplayer.app.data.isPlaybackOnly
import com.lunaplayer.app.debug.DebugLog
import org.json.JSONObject
import java.io.File
import java.io.StringReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Queue persistence streams records; a 150,000-track queue never creates one giant JSON string. */
internal object PlaybackStorage {
    data class SavedQueue(
        val tracks: List<Track> = emptyList(),
        val order: IntArray? = null,
        val explicitNext: IntArray = intArrayOf(),
        val restoreIndex: Int? = null,
        val canResumePosition: Boolean = true,
    )
    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "LunaQueueStorage") }
    private val writeVersion = AtomicLong()

    fun read(context: Context, preferences: SharedPreferences, savedIndex: Int? = null, result: (SavedQueue) -> Unit) {
        executor.execute {
            val saved = runCatching {
                val file = AtomicFile(File(context.filesDir, "playback-queue.json"))
                val exists = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()
                val input = if (exists) file.openRead().bufferedReader()
                    else StringReader(preferences.getString("queue", "[]") ?: "[]")
                JsonReader(input).use { reader ->
                    val tracks = ArrayList<Track>()
                    var order: IntArray? = null
                    var explicitNext = intArrayOf()
                    var omittedSources: MutableList<Int>? = null
                    if (reader.peek() == JsonToken.BEGIN_ARRAY) omittedSources = readTracks(reader, tracks, omittedSources)
                    else {
                        reader.beginObject()
                        while (reader.hasNext()) when (reader.nextName()) {
                            "tracks" -> omittedSources = readTracks(reader, tracks, omittedSources)
                            "explicitNext" -> {
                                val positions = ArrayList<Int>()
                                reader.beginArray()
                                while (reader.hasNext()) positions.add(reader.nextInt())
                                reader.endArray()
                                explicitNext = positions.toIntArray()
                            }
                            "order" -> {
                                val positions = ArrayList<Int>()
                                reader.beginArray()
                                while (reader.hasNext()) positions.add(reader.nextInt())
                                reader.endArray()
                                order = positions.toIntArray()
                            }
                            else -> reader.skipValue()
                        }
                        reader.endObject()
                    }
                    restoreQueue(tracks, order, explicitNext, omittedSources, savedIndex)
                }
            }.onFailure { DebugLog.event("Queue", "Could not restore the saved playback queue", it) }
                .getOrDefault(SavedQueue())
            result(saved)
        }
    }

    private fun readTracks(reader: JsonReader, tracks: MutableList<Track>, omitted: MutableList<Int>?): MutableList<Int>? {
        var omittedSources = omitted
        fun omitSource() {
            val positions = omittedSources ?: ArrayList<Int>().also { omittedSources = it }
            positions.add(tracks.size + positions.size)
        }
        reader.beginArray()
        while (reader.hasNext()) {
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull()
                omitSource()
                continue
            }
            if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); omitSource(); continue }
            val json = JSONObject()
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                when (reader.peek()) {
                    JsonToken.STRING -> json.put(name, reader.nextString())
                    JsonToken.NUMBER -> json.put(name, reader.nextLong())
                    JsonToken.BOOLEAN -> json.put(name, reader.nextBoolean())
                    JsonToken.NULL -> { reader.nextNull(); json.put(name, JSONObject.NULL) }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            val track = runCatching { trackFromJson(json) }.getOrNull()
            if (track == null || json.optBoolean("isDemo") || track.id.startsWith("demo:") ||
                track.isPlaybackOnly || !track.isLocalAudio) {
                omitSource()
            } else tracks.add(track)
        }
        reader.endArray()
        return omittedSources
    }

    internal fun restoreQueue(
        tracks: List<Track>, order: IntArray?, explicitNext: IntArray, omittedSources: List<Int>?, savedIndex: Int?,
    ): SavedQueue {
        val sourceCount = tracks.size + (omittedSources?.size ?: 0)
        val validatedOrder = order?.takeIf { candidate ->
            if (candidate.size > sourceCount) false else {
                val seen = BooleanArray(sourceCount)
                candidate.all { value ->
                    if (value !in seen.indices || seen[value]) false else { seen[value] = true; true }
                }
            }
        }
        if (omittedSources == null) {
            return SavedQueue(tracks, validatedOrder, explicitNext.filter { it in tracks.indices }.distinct().toIntArray())
        }

        // Temporary grants leave empty source slots. Remap shuffle, Play next and selection together.
        var omittedIndex = 0
        val remap = IntArray(sourceCount) { source ->
            if (omittedSources.getOrNull(omittedIndex) == source) {
                omittedIndex++
                -1
            } else source - omittedIndex
        }
        fun relocate(positions: IntArray): Sequence<Int> = positions.asSequence().mapNotNull {
            remap.getOrNull(it)?.takeIf { mapped -> mapped >= 0 }
        }
        val restoredOrder = validatedOrder?.let { relocate(it).toList().toIntArray().takeIf(IntArray::isNotEmpty) }
        val restoredNext = relocate(explicitNext).distinct().toList().toIntArray()

        val visibleCount = validatedOrder?.size ?: sourceCount
        val oldIndex = (savedIndex ?: 0).coerceIn(0, (visibleCount - 1).coerceAtLeast(0))
        fun sourceAt(visible: Int): Int? = remap[validatedOrder?.get(visible) ?: visible].takeIf { it >= 0 }

        val sameSource = if (oldIndex < visibleCount) sourceAt(oldIndex) else null
        val selectedSource = sameSource
            ?: (oldIndex + 1 until visibleCount).firstNotNullOfOrNull(::sourceAt)
            ?: (oldIndex - 1 downTo 0).firstNotNullOfOrNull(::sourceAt)
            ?: 0
        val restoredIndex = (restoredOrder?.indexOf(selectedSource) ?: selectedSource).coerceAtLeast(0)
        val canResumePosition = sameSource != null && savedIndex == oldIndex && (order == null || validatedOrder != null)
        return SavedQueue(tracks, restoredOrder, restoredNext, restoredIndex, canResumePosition)
    }

    fun write(context: Context, preferences: SharedPreferences, tracks: List<Track>, order: IntArray? = null, explicitNext: IntArray = intArrayOf()) {
        val version = writeVersion.incrementAndGet()
        executor.execute {
            if (version != writeVersion.get()) return@execute
            val file = AtomicFile(File(context.filesDir, "playback-queue.json"))
            runCatching {
                val output = file.startWrite()
                try {
                    val writer = JsonWriter(output.bufferedWriter())
                    writer.beginObject().name("tracks").beginArray()
                    for (track in tracks) {
                        if (track.isPlaybackOnly || !track.isLocalAudio) {
                            writer.nullValue()
                            continue
                        }
                        val json = track.toJson()
                        writer.beginObject()
                        for (key in json.keys()) {
                            writer.name(key)
                            when (val value = json.get(key)) {
                                JSONObject.NULL -> writer.nullValue()
                                is Number -> writer.value(value)
                                is Boolean -> writer.value(value)
                                else -> writer.value(value.toString())
                            }
                        }
                        writer.endObject()
                    }
                    writer.endArray()
                    if (order != null) {
                        writer.name("order").beginArray()
                        order.forEach { writer.value(it.toLong()) }
                        writer.endArray()
                    }
                    if (explicitNext.isNotEmpty()) {
                        writer.name("explicitNext").beginArray()
                        explicitNext.forEach { writer.value(it.toLong()) }
                        writer.endArray()
                    }
                    writer.endObject().flush()
                    file.finishWrite(output)
                    preferences.edit().remove("queue").apply()
                } catch (error: Exception) { file.failWrite(output); throw error }
            }.onFailure { DebugLog.event("Queue", "Could not save the playback queue", it) }
        }
    }
    internal fun awaitIdle() { executor.submit {}.get() }
}
