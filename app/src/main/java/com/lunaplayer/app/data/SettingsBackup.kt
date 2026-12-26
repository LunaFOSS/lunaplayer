package com.lunaplayer.app.data

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.lunaplayer.app.playback.PlaybackBackup
import com.lunaplayer.app.playback.PlayerConnection
import com.lunaplayer.app.widget.AppearanceBackup
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream

/** A snapshot holds immutable settings and list references. Large sections stream to the picker
 * on a worker, without constructing a second in-memory copy of the catalog or the JSON file. */
internal class BackupSnapshot(
    val settings: PlayerSettings,
    val collections: CollectionBackup,
    val playback: PlaybackBackup,
    val appearance: AppearanceBackup,
    val library: List<Track>,
) {
    val rows = (collections.summaries + playback.summaries + appearance.summaries).map { summary ->
        TransferRow(summary.id, group(summary.id), summary.title, summary, null)
    } + SettingsTransfer.rows(settings)

    fun write(output: OutputStream, selected: Set<String>, version: String) {
        require(selected.isNotEmpty() && rows.map { it.id }.containsAll(selected))
        val values = rows.filter { it.id in selected && it.current !is BackupSummary }
        val ids = collections.trackIds(selected).toMutableSet()
        if ("queue" in selected) ids.addAll(playback.queueIds)
        if ("bookmarks" in selected) ids.addAll(playback.bookmarkTrackIds)
        val uris = collections.trackUris(selected).toSet()
        JsonWriter(BoundedBackupOutput(output).bufferedWriter()).use { out ->
            out.beginObject().name("format").value(SettingsTransfer.FORMAT)
                .name("version").value(2L).name("app").value(version)
            if (values.isNotEmpty()) {
                out.name("values").beginObject()
                for (row in values) out.name(row.id).writeBackupValue(row.current)
                out.endObject()
            }
            if (collections.summaries.any { it.id in selected }) collections.write(out.name("collections"), selected)
            if (playback.summaries.any { it.id in selected }) playback.write(out.name("playback"), selected)
            if (appearance.summaries.any { it.id in selected }) appearance.write(out.name("layouts"), selected)
            if (ids.isNotEmpty() || uris.isNotEmpty()) {
                out.name("tracks").beginArray()
                var count = 0
                for (track in library) {
                    if (track.isPlaybackOnly || !track.isLocalAudio) continue
                    val includeUri = track.uri in uris
                    if (includeUri || track.id in ids) {
                        require(++count <= TrackReference.MAX_REFERENCES) { "Too many song references." }
                        TrackReference.write(out, track, includeUri)
                    }
                }
                out.endArray()
            }
            out.endObject()
        }
    }

    companion object {
        suspend fun capture(context: Context, store: LibraryStore, player: PlayerConnection,
                            settings: PlayerSettings, library: List<Track>): BackupSnapshot {
            val playback = PlaybackBackup.capture(context, player)
            return BackupSnapshot(settings, CollectionBackup.capture(context, store), playback,
                AppearanceBackup.capture(context), library)
        }
    }
}

private fun group(id: String) = when (id) {
    "favorites", "playlists", "history", "bookmarks" -> "Library and listening"
    "rules", "positions", "queue", "transport" -> "Playback and queue"
    else -> "Saved setups and widgets"
}

internal class BackupDocument private constructor(
    val settings: PlayerSettingsFile,
    private val collections: CollectionBackup?,
    private val playback: PlaybackBackup?,
    private val appearance: AppearanceBackup?,
    private val references: List<TrackReference>,
) {
    private fun links(current: BackupSnapshot, selected: Set<String>): BackupLinks {
        val ids = sequence {
            collections?.let { yieldAll(it.trackIds(selected)) }
            if ("queue" in selected) yieldAll(playback?.queueIds.orEmpty())
            if ("bookmarks" in selected) yieldAll(playback?.bookmarkTrackIds.orEmpty())
        }
        return TrackReference.link(references, current.library, ids, collections?.trackUris(selected) ?: emptySequence(),
            collections?.folders(selected).orEmpty())
    }

    fun review(current: BackupSnapshot): BackupReview {
        val sections = current.rows.mapTo(hashSetOf()) { it.id }
        val links = links(current, sections)
        val disputed = mutableListOf<BackupConflictKey>()
        val linked = collections?.linked(links, sections) { conflict ->
            disputed += conflict
            BackupResolution.Skip
        }
        val conflicts = collections?.describeConflicts(disputed, current, references).orEmpty()
        val affected = disputed.mapTo(hashSetOf()) { it.section }
        val rows = buildList {
            fun addSection(items: List<BackupSummary>, matches: (String) -> Boolean) {
                for (item in items) {
                    val original = current.rows.first { it.id == item.id }
                    add(original.copy(incoming = item, changed = !matches(item.id)))
                }
            }
            if (linked != null) {
                // Report file counts for disputed sections. The provisional view excludes
                // their unresolved records, which must still appear under Changes only.
                val summaries = linked.summaries.map { item ->
                    if (item.id in affected) collections.summaries.first { it.id == item.id } else item
                }
                addSection(summaries) { id -> id !in affected && linked.matches(current.collections, id) }
            }
            playback?.available(links)?.let { addSection(it.summaries) { id -> it.matches(current.playback, id, links) } }
            appearance?.let { addSection(it.summaries) { id -> it.matches(current.appearance, id) } }
            addAll(SettingsTransfer.rows(current.settings, settings))
        }
        require(rows.isNotEmpty()) { "No settings in this file." }
        val missingQueue = playback?.queueIds?.count { links.track(it) == null } ?: 0
        val skippedLists = (collections?.playlistCount ?: 0) - (linked?.playlistCount ?: 0)
        return BackupReview(rows, settings.versionName, links.missing, missingQueue,
            playback?.queueIds.orEmpty().size > missingQueue, skippedLists, conflicts)
    }

    /** Resolve against the current library again at confirmation. Validate every selected
     * section before the first write, including merged store limits and ID collisions. */
    suspend fun apply(context: Context, store: LibraryStore, player: PlayerConnection,
                      current: BackupSnapshot, selected: Set<String>,
                      resolutions: BackupResolutions = emptyMap()): PlayerSettings {
        val links = links(current, selected)
        val remaining = resolutions.filterTo(hashMapOf()) { it.key.section in selected }
        val linked = collections?.linked(links, selected) { key ->
            remaining.remove(key) ?: throw BackupMatchesChanged()
        }
        // A skipped collision may have disappeared while the review was open.
        // Never turn that choice into an implicit write for its remaining record.
        if (remaining.isNotEmpty()) throw BackupMatchesChanged()
        val available = playback?.available(links)
        val result = SettingsTransfer.apply(current.settings, settings, settings.values.keys.intersect(selected))
        appearance?.validateMerge(current.appearance, selected)
        available?.validateMerge(current.playback, selected)
        // Replacing a queue checkpoints the outgoing track before we restore podcast positions.
        available?.restore(context, player, selected, links)
        linked?.restore(context, store, selected)
        appearance?.restore(context, selected)
        return result
    }

    companion object {
        fun read(input: InputStream): BackupDocument {
            try {
                val decoder = Charsets.UTF_8.newDecoder()
                JsonReader(java.io.InputStreamReader(BoundedBackupInput(input), decoder).buffered()).use { reader ->
                    var version = 0
                    var app = ""
                    var values = emptyMap<String, Any>()
                    var collections: CollectionBackup? = null
                    var playback: PlaybackBackup? = null
                    var appearance: AppearanceBackup? = null
                    var refs = emptyList<TrackReference>()
                    val keys = hashSetOf<String>()
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        require(keys.add(key)) { "Duplicate settings section." }
                        when (key) {
                            "format" -> require(reader.nextString() == SettingsTransfer.FORMAT) { "Choose a Luna Player settings export." }
                            "version" -> {
                                require(reader.peek() == JsonToken.NUMBER)
                                version = reader.nextInt()
                            }
                            "app" -> {
                                require(reader.peek() == JsonToken.STRING)
                                app = reader.nextString()
                                require(app.length <= 64 && app.none(Char::isISOControl))
                            }
                            "values" -> {
                                val obj = readBackupObject(reader, maxItems = 16_384, maxNodes = 80_000)
                                values = obj.keys().asSequence().associateWith { obj.get(it) }
                            }
                            "collections" -> collections = CollectionBackup.read(reader)
                            "playback" -> playback = PlaybackBackup.read(reader)
                            "layouts" -> appearance = AppearanceBackup.read(reader)
                            "tracks" -> refs = TrackReference.read(reader)
                            else -> throw IllegalArgumentException("Unknown settings section.")
                        }
                    }
                    reader.endObject()
                    require(reader.peek() == JsonToken.END_DOCUMENT && "format" in keys)
                    require(version in 1..2) { "Unsupported settings version." }
                    if (version == 1) require(keys.all { it in setOf("app", "format", "version", "values") })
                    require(values.isNotEmpty() || collections != null || playback != null || appearance != null)
                    return BackupDocument(PlayerSettingsFile(app, values), collections, playback, appearance, refs)
                }
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid or incomplete settings file.", e)
            }
        }
    }
}

internal data class BackupReview(
    val rows: List<TransferRow>,
    val version: String? = null,
    val missing: Int = 0,
    val missingQueue: Int = 0,
    val replacesQueue: Boolean = false,
    val skippedPlaylists: Int = 0,
    val conflicts: List<BackupConflict> = emptyList(),
)

private const val MAX_BACKUP_BYTES = 128 * 1024 * 1024

private class BoundedBackupOutput(private val output: OutputStream) : OutputStream() {
    private var remaining = MAX_BACKUP_BYTES
    private fun count(bytes: Int) {
        require(bytes <= remaining) { "Settings file exceeds 128 MiB. Export fewer sections at a time." }
        remaining -= bytes
    }
    override fun write(value: Int) { count(1); output.write(value) }
    override fun write(buffer: ByteArray, off: Int, len: Int) { count(len); output.write(buffer, off, len) }
    override fun flush() = output.flush()
    override fun close() = output.close()
}

private class BoundedBackupInput(input: InputStream) : FilterInputStream(input) {
    private var remaining = MAX_BACKUP_BYTES
    private fun count(n: Int) {
        if (n > 0) remaining -= n
        require(remaining >= 0) { "Settings file exceeds 128 MiB." }
    }
    override fun read(): Int = super.read().also { if (it != -1) count(1) }
    override fun read(buffer: ByteArray, off: Int, len: Int): Int =
        super.read(buffer, off, len).also(::count)
}
