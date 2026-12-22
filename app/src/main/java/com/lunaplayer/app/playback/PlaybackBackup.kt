package com.lunaplayer.app.playback

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import androidx.media3.common.Player
import com.lunaplayer.app.data.BackupLinks
import com.lunaplayer.app.data.BackupSummary
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.formatDuration
import com.lunaplayer.app.data.isLocalAudio
import com.lunaplayer.app.data.isPlaybackOnly
import com.lunaplayer.app.data.readBackupObject
import com.lunaplayer.app.data.sameValue
import com.lunaplayer.app.data.writeBackupValue
import org.json.JSONObject

private const val MAX_QUEUE = 1_000_000
private const val MAX_OUTPUTS = 4_096
private const val MAX_POSITION = Long.MAX_VALUE / 1_000

/** Source positions distinguish duplicate tracks. The file contains only IDs, never playable URIs. */
internal class QueueBackup<T>(
    val source: List<T>, val order: IntArray?, val explicitNext: IntArray,
    val index: Int, val positionMs: Long, val shuffle: Boolean, val repeat: Int,
    val loopStart: Long?, val loopEnd: Long?,
) {
    fun matches(other: QueueBackup<T>): Boolean =
        source == other.source && order.contentEquals(other.order) && explicitNext.contentEquals(other.explicitNext) &&
            index == other.index && positionMs == other.positionMs && shuffle == other.shuffle && repeat == other.repeat &&
            loopStart == other.loopStart && loopEnd == other.loopEnd

    fun resolve(lookup: (T) -> Track?): QueueBackup<Track> {
        val tracks = ArrayList<Track>(source.size)
        val omitted = ArrayList<Int>()
        source.forEachIndexed { i, item ->
            val track = lookup(item)
            if (track == null || track.isPlaybackOnly || !track.isLocalAudio) omitted.add(i)
            else tracks.add(track)
        }
        val saved = PlaybackStorage.restoreQueue(tracks, order, explicitNext, omitted.ifEmpty { null }, index)
        // If the selected occurrence is missing, neither its time nor A–B loop belongs to its successor.
        return QueueBackup(tracks, saved.order, saved.explicitNext, saved.restoreIndex ?: index,
            if (saved.canResumePosition) positionMs else 0, shuffle, repeat,
            loopStart.takeIf { saved.canResumePosition }, loopEnd.takeIf { saved.canResumePosition })
    }
}

private fun QueueBackup<Track>.byId() = QueueBackup(
    source.map { it.id }, order, explicitNext, index, positionMs, shuffle, repeat, loopStart, loopEnd,
)

internal data class TransportBackup(
    val volume: Float, val speed: Float, val pitch: Float,
    val sleepEndTimeMs: Long?, val sleepFinishingTrack: Boolean,
)

internal class PlaybackBackup private constructor(
    private val queue: QueueBackup<String>?,
    private val transport: TransportBackup?,
    private val bookmarks: List<PlaybackBookmark>?,
    private val presets: Map<String, AdvancedAudioSettings>?,
    private val outputs: Map<String, Pair<AdvancedAudioSettings, PlaybackOptions>>?,
) {
    val queueIds get() = queue?.source.orEmpty()
    val bookmarkTrackIds get() = bookmarks.orEmpty().map { it.trackId }

    fun available(links: BackupLinks): PlaybackBackup {
        if (bookmarks == null || links.missingIds.isEmpty()) return this
        return PlaybackBackup(queue, transport, bookmarks.filterNot { it.trackId in links.missingIds }, presets, outputs)
    }

    val summaries: List<BackupSummary> get() = buildList {
        queue?.let {
            val position = if (it.source.isEmpty()) "Keep current tracks"
                else "${count(it.source.size, "track")} · ${formatDuration(it.positionMs)}"
            val repeat = when (it.repeat) {
                Player.REPEAT_MODE_ONE -> "repeat one"
                Player.REPEAT_MODE_ALL -> "repeat all"
                else -> "repeat off"
            }
            val order = if (it.shuffle) "shuffle on" else "shuffle off"
            add(BackupSummary("queue", "Queue and playback position", "$position · $order · $repeat"))
        }
        transport?.let {
            val timer = when {
                it.sleepFinishingTrack -> "finish track"
                it.sleepEndTimeMs == null || it.sleepEndTimeMs <= System.currentTimeMillis() -> "timer off"
                else -> "timer active"
            }
            add(BackupSummary("transport", "Playback controls and sleep timer",
                "Volume ${(it.volume * 100).toInt()}% · speed ${it.speed}× · pitch ${it.pitch}× · $timer"))
        }
        bookmarks?.let { add(BackupSummary("bookmarks", "Bookmarks", count(it.size, "saved position"))) }
        presets?.let { add(BackupSummary("presets", "Audio presets", count(it.size, "saved preset"))) }
        outputs?.let { add(BackupSummary("outputs", "Output profiles", count(it.size, "device profile"))) }
    }

    private fun count(n: Int, label: String) = if (n == 1) "1 $label" else "$n ${label}s"

    fun matches(other: PlaybackBackup, id: String, links: BackupLinks? = null): Boolean = when (id) {
        "queue" -> when {
            queue == null -> true
            other.queue == null -> false
            queue.source.isEmpty() -> queue.shuffle == other.queue.shuffle && queue.repeat == other.queue.repeat
            links == null -> queue.matches(other.queue)
            else -> queue.resolve(links::track).let { it.source.isEmpty() || it.byId().matches(other.queue) }
        }
        "transport" -> {
            val now = System.currentTimeMillis()
            fun active(value: TransportBackup?) =
                value?.copy(sleepEndTimeMs = value.sleepEndTimeMs?.takeIf { it > now })
            active(transport) == active(other.transport)
        }
        "bookmarks" -> {
            val byId = other.bookmarks.orEmpty().associateBy { it.id }
            bookmarks.orEmpty().all { it.copy(trackId = links?.id(it.trackId) ?: it.trackId) == byId[it.id] }
        }
        "presets" -> presets.orEmpty().all { (key, value) -> value == other.presets?.get(key) }
        "outputs" -> outputs.orEmpty().all { (key, value) -> value == other.outputs?.get(key) }
        else -> false
    }

    fun validateMerge(current: PlaybackBackup, selected: Set<String>) {
        if ("bookmarks" in selected) require(
            (bookmarks.orEmpty() + current.bookmarks.orEmpty()).distinctBy { it.id }.size <= 2_000
        ) { "Import would exceed 2,000 bookmarks." }
        if ("presets" in selected) require(
            (presets.orEmpty().keys + current.presets.orEmpty().keys).size <= 128
        ) { "Import would exceed 128 audio presets." }
        if ("outputs" in selected) require(
            (outputs.orEmpty().keys + current.outputs.orEmpty().keys).size <= MAX_OUTPUTS
        ) { "Too many output profiles." }
    }

    fun write(out: JsonWriter, selected: Set<String>) {
        out.beginObject()
        queue?.takeIf { "queue" in selected }?.let {
            out.name("queue").beginObject().name("tracks").beginArray()
            for (id in it.source) out.value(id)
            out.endArray()
            it.order?.let { order -> out.name("order").positions(order) }
            out.name("next").positions(it.explicitNext)
            out.name("index").value(it.index.toLong()).name("positionMs").value(it.positionMs)
            out.name("shuffle").value(it.shuffle).name("repeat").value(it.repeat.toLong())
            it.loopStart?.let { start -> out.name("loopStart").value(start) }
            it.loopEnd?.let { end -> out.name("loopEnd").value(end) }
            out.endObject()
        }
        transport?.takeIf { "transport" in selected }?.let {
            out.name("transport").writeBackupValue(it.json())
        }
        bookmarks?.takeIf { "bookmarks" in selected }?.let { items ->
            out.name("bookmarks").beginArray()
            items.forEach { out.writeBackupValue(it.json()) }
            out.endArray()
        }
        presets?.takeIf { "presets" in selected }?.let { items ->
            out.name("presets").beginArray()
            items.forEach { (name, audio) -> out.writeBackupValue(presetJson(name, audio)) }
            out.endArray()
        }
        outputs?.takeIf { "outputs" in selected }?.let { items ->
            out.name("outputs").beginArray()
            items.forEach { (key, profile) -> out.writeBackupValue(presetJson(key, profile.first, profile.second)) }
            out.endArray()
        }
        out.endObject()
    }

    suspend fun restore(context: Context, player: PlayerConnection, selected: Set<String>, links: BackupLinks) {
        if (summaries.none { it.id in selected }) return
        val resolved = queue?.takeIf { "queue" in selected }?.resolve(links::track)
            ?.takeIf { queueIds.isEmpty() || it.source.isNotEmpty() }
        AudioPresetStore(context).merge(
            bookmarks?.takeIf { "bookmarks" in selected }?.map { it.copy(trackId = links.id(it.trackId)) },
            presets?.takeIf { "presets" in selected },
            outputs?.takeIf { "outputs" in selected },
        )
        // The acknowledged command also republishes bookmarks and names for the connected UI.
        player.restorePlayback(resolved, transport?.takeIf { "transport" in selected })
    }

    companion object {
        suspend fun capture(context: Context, player: PlayerConnection): PlaybackBackup {
            val (snapshot, transport) = player.capturePlayback()
            val queue = snapshot.resolve { it }
            val store = AudioPresetStore(context)
            require(queue.source.size <= MAX_QUEUE) { "Too many queued tracks for the backup." }
            return PlaybackBackup(
                queue.byId(),
                transport,
                store.allBookmarks().filterNot { it.trackId.startsWith("external:") },
                store.names().associateWith { requireNotNull(store.load(it)) },
                store.outputKeys().also { require(it.size <= MAX_OUTPUTS) }.associateWith { requireNotNull(store.profile(it)) },
            )
        }

        fun read(input: JsonReader): PlaybackBackup {
            var queue: QueueBackup<String>? = null
            var transport: TransportBackup? = null
            var bookmarks: List<PlaybackBookmark>? = null
            var presets: Map<String, AdvancedAudioSettings>? = null
            var outputs: Map<String, Pair<AdvancedAudioSettings, PlaybackOptions>>? = null
            input.fields { key ->
                when (key) {
                    "queue" -> queue = input.readQueue()
                    "transport" -> transport = readTransport(readBackupObject(input))
                    "bookmarks" -> {
                        val ids = hashSetOf<String>()
                        bookmarks = input.items(2_000) {
                            val json = readBackupObject(input)
                            val bookmark = PlaybackBookmark(json.getString("id"), json.getString("track"),
                                json.getString("title"), json.getLong("position"))
                            require(bookmark.id.length in 1..128 && ids.add(bookmark.id))
                            require(validTrackId(bookmark.trackId) && bookmark.title.length <= 120)
                            require(bookmark.positionMs in 0..MAX_POSITION && sameValue(json, bookmark.json()))
                            bookmark
                        }
                    }
                    "presets" -> {
                        val items = mutableMapOf<String, AdvancedAudioSettings>()
                        input.records(128) { json ->
                            val name = json.getString("name")
                            require(name.isNotBlank() && name.length <= 80 && name !in items)
                            val audio = readAudio(json)
                            require(sameValue(json, presetJson(name, audio)))
                            items[name] = audio
                        }
                        presets = items
                    }
                    "outputs" -> {
                        val items = mutableMapOf<String, Pair<AdvancedAudioSettings, PlaybackOptions>>()
                        input.records(MAX_OUTPUTS) { json ->
                            val key = json.getString("name")
                            require(key.length in 1..256 && ':' in key && key !in items)
                            val audio = readAudio(json)
                            val options = PlaybackOptions.deserialize(json.getJSONObject("options").toString())
                            require(sameValue(json, presetJson(key, audio, options)))
                            items[key] = audio to options
                        }
                        outputs = items
                    }
                    else -> throw IllegalArgumentException("Unrecognized playback backup section.")
                }
            }
            return PlaybackBackup(queue, transport, bookmarks, presets, outputs)
        }
    }
}

private fun TransportBackup.json() = JSONObject().put("volume", volume).put("speed", speed).put("pitch", pitch)
    .put("sleepEndTimeMs", sleepEndTimeMs).put("sleepFinishingTrack", sleepFinishingTrack)

private fun readTransport(json: JSONObject): TransportBackup {
    val result = TransportBackup(json.getDouble("volume").toFloat(), json.getDouble("speed").toFloat(),
        json.getDouble("pitch").toFloat(), if (json.has("sleepEndTimeMs")) json.getLong("sleepEndTimeMs") else null,
        json.getBoolean("sleepFinishingTrack"))
    require(result.volume in 0f..1f && result.speed in .25f..3f && result.pitch in .5f..2f)
    require(result.sleepEndTimeMs == null || !result.sleepFinishingTrack && result.sleepEndTimeMs in 1..MAX_POSITION)
    require(sameValue(json, result.json()))
    return result
}

private fun presetJson(name: String, audio: AdvancedAudioSettings, options: PlaybackOptions? = null) =
    JSONObject().put("name", name).put("audio", JSONObject(AudioPresetCodec.exportJson(audio)))
        .put("options", options?.let { JSONObject(it.serialize()) })

private fun readAudio(json: JSONObject) = AudioPresetCodec.parse(json.getJSONObject("audio").toString())

private fun JsonWriter.positions(values: IntArray) {
    beginArray()
    values.forEach { value(it.toLong()) }
    endArray()
}

private inline fun JsonReader.fields(action: (String) -> Unit) {
    beginObject()
    val seen = hashSetOf<String>()
    while (hasNext()) {
        val key = nextName()
        require(seen.add(key)) { "Duplicate playback field." }
        action(key)
    }
    endObject()
}

private inline fun JsonReader.records(limit: Int, action: (JSONObject) -> Unit) {
    var count = 0
    beginArray()
    while (hasNext()) {
        require(++count <= limit)
        action(readBackupObject(this))
    }
    endArray()
}

private inline fun <T> JsonReader.items(limit: Int, read: () -> T): List<T> {
    beginArray()
    val values = mutableListOf<T>()
    while (hasNext()) {
        require(values.size < limit)
        values.add(read())
    }
    endArray()
    return values
}

private fun validTrackId(id: String) = id.isNotBlank() && id.length <= 512 && !id.startsWith("external:")

private fun JsonReader.number(): Long {
    require(peek() == JsonToken.NUMBER)
    return nextString().toLong().also { require(it in 0..MAX_POSITION) }
}

private fun JsonReader.readPositions() = items(MAX_QUEUE) {
    number().also { require(it < MAX_QUEUE) }.toInt()
}.toIntArray()

private fun JsonReader.readQueue(): QueueBackup<String> {
    var source: List<String>? = null
    var next: IntArray? = null
    var order: IntArray? = null
    var index: Int? = null
    var position: Long? = null
    var shuffle: Boolean? = null
    var repeat: Int? = null
    var loopStart: Long? = null
    var loopEnd: Long? = null
    fields { key ->
        when (key) {
            "tracks" -> source = items(MAX_QUEUE) {
                require(peek() == JsonToken.STRING)
                nextString().also { require(validTrackId(it)) }
            }
            "order" -> order = readPositions()
            "next" -> next = readPositions()
            "index" -> index = number().also { require(it < MAX_QUEUE) }.toInt()
            "positionMs" -> position = number()
            "shuffle" -> shuffle = nextBoolean()
            "repeat" -> repeat = number().also { require(it <= Player.REPEAT_MODE_ALL) }.toInt()
            "loopStart" -> loopStart = number()
            "loopEnd" -> loopEnd = number()
            else -> throw IllegalArgumentException("Unrecognized queue field.")
        }
    }
    val ids = requireNotNull(source)
    val shuffled = requireNotNull(shuffle)
    val current = requireNotNull(index)
    val pending = requireNotNull(next)
    val visible = order
    require(visible == null || shuffled)
    require(current in 0 until (visible?.size ?: ids.size).coerceAtLeast(1))
    require(loopStart == null || ids.isNotEmpty() && visible?.isEmpty() != true)
    loopEnd?.let { require(it > requireNotNull(loopStart) + 250) }
    val seen = BooleanArray(ids.size)
    fun validate(indices: IntArray) {
        require(indices.size <= ids.size)
        for (i in indices) {
            require(i in ids.indices && !seen[i])
            seen[i] = true
        }
    }
    if (visible != null) {
        validate(visible)
        seen.fill(false)
    }
    validate(pending)
    return QueueBackup(ids, visible, pending, current, requireNotNull(position), shuffled, requireNotNull(repeat),
        loopStart, loopEnd)
}
