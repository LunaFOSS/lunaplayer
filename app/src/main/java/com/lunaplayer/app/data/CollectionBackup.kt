package com.lunaplayer.app.data

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A missing section stays out of review. Each selected section merges independently. */
internal class CollectionBackup private constructor(
    private val favorites: Set<String>?,
    private val playlists: List<Playlist>?,
    private val history: Map<String, TrackListeningStats>?,
    private val rules: Map<String, PlaybackRule>?,
    private val positions: Map<String, ResumePosition>?,
) {
    val playlistCount get() = playlists.orEmpty().size
    val summaries = buildList {
        favorites?.let { add(BackupSummary("favorites", "Favorites", count(it.size, "track"))) }
        playlists?.let {
            val tracks = it.sumOf { list -> list.trackIds.size }
            add(BackupSummary("playlists", "Playlists", "${count(it.size, "playlist")} · ${count(tracks, "track")}"))
        }
        history?.let { add(BackupSummary("history", "Listening history", count(it.size, "track"))) }
        rules?.let {
            val folders = it.values.count { rule -> rule.scope == PlaybackRuleScope.Folder }
            add(BackupSummary("rules", "Playback rules", "${count(it.size - folders, "track")} · ${count(folders, "folder")}"))
        }
        positions?.let { add(BackupSummary("positions", "Resume positions", count(it.size, "track"))) }
    }

    fun trackIds(selected: Set<String>): Sequence<String> = sequence {
        if ("favorites" in selected) yieldAll(favorites.orEmpty())
        if ("playlists" in selected) for (list in playlists.orEmpty()) yieldAll(list.trackIds)
        if ("history" in selected) yieldAll(history.orEmpty().keys)
    }

    fun trackUris(selected: Set<String>): Sequence<String> = sequence {
        if ("rules" in selected) {
            for (rule in rules.orEmpty().values) if (rule.scope == PlaybackRuleScope.Track) yield(rule.key)
        }
        if ("positions" in selected) yieldAll(positions.orEmpty().keys)
    }

    fun folders(selected: Set<String>) = buildSet {
        if ("rules" in selected) rules?.values?.forEach { if (it.scope == PlaybackRuleScope.Folder) add(it.key) }
        if ("positions" in selected) positions?.values?.forEach { add(it.folder) }
    }

    /** Additional local records survive a merge and do not count as changes. */
    fun matches(other: CollectionBackup, id: String): Boolean = when (id) {
        "favorites" -> other.favorites.orEmpty().containsAll(favorites.orEmpty())
        "playlists" -> {
            val byId = other.playlists.orEmpty().associateBy(Playlist::id)
            playlists.orEmpty().all { it == byId[it.id] }
        }
        "history" -> history.orEmpty().all { (key, stats) ->
            val current = other.history?.get(key) ?: return@all false
            stats.playCount <= current.playCount && stats.listenedMs <= current.listenedMs &&
                stats.lastPlayedAt <= current.lastPlayedAt
        }
        "rules" -> rules.orEmpty().all { (key, rule) ->
            val local = other.rules?.get(key)
            rule.mergedOver(local) == local
        }
        "positions" -> positions.orEmpty().all { (uri, item) -> other.positions?.get(uri) == item }
        else -> false
    }

    /** Preview can defer individual matches. Restore requires a decision for every
     * collision in the requested sections before touching any store. */
    fun linked(
        links: BackupLinks,
        selected: Set<String> = summaries.mapTo(hashSetOf()) { it.id },
        resolve: (BackupConflictKey) -> BackupResolution = { throw BackupMatchesChanged() },
    ): CollectionBackup {
        if (links.identity) return this
        val mappedHistory = history?.takeIf { "history" in selected }?.linkRecords("history", resolve,
            destination = { id, _ -> if (id in links.missingIds) null else links.id(id) },
            merge = { records ->
                // Use the same idempotent merge as ListeningHistory, even on repeat imports.
                TrackListeningStats(records.maxOf { it.playCount }, records.maxOf { it.listenedMs },
                    records.maxOf { it.lastPlayedAt })
            })
        val mappedRules = rules?.takeIf { "rules" in selected }?.linkRecords("rules", resolve,
            destination = { _, rule ->
                when (rule.scope) {
                    PlaybackRuleScope.Track -> if (rule.key in links.missingUris) null else ruleId(rule.scope, links.uri(rule.key))
                    PlaybackRuleScope.Folder -> ruleId(rule.scope, links.folder(rule.key))
                }
            },
            source = { it.substringAfter(':') },
            transform = { target, rule ->
                val key = target.substringAfter(':')
                val label = if (rule.scope == PlaybackRuleScope.Folder && key != rule.key &&
                    normalizePlaybackFolder(rule.label) == rule.key) key else rule.label
                rule.copy(key = key, label = label)
            })
        val mappedPositions = positions?.takeIf { "positions" in selected }?.linkRecords("positions", resolve,
            destination = { uri, _ -> if (uri in links.missingUris) null else links.uri(uri) },
            transform = { uri, item -> item.copy(uri = uri, folder = normalizePlaybackFolder(links.folder(item.folder))) })
        return CollectionBackup(
            favorites?.takeIf { "favorites" in selected }?.asSequence()
                ?.filterNot { it in links.missingIds }?.mapTo(linkedSetOf(), links::id),
            // Never overwrite an existing playlist with a partial track list.
            playlists?.takeIf { "playlists" in selected }?.filterNot { list -> list.trackIds.any { it in links.missingIds } }
                ?.map { it.copy(trackIds = it.trackIds.map(links::id).distinct()) },
            mappedHistory, mappedRules, mappedPositions,
        )
    }

    internal fun conflictValue(section: String, key: String, dates: java.text.DateFormat): String? = when (section) {
        "history" -> history?.get(key)?.describe(dates)
        "rules" -> rules?.get(key)?.describe()
        "positions" -> positions?.get(key)?.describe()
        else -> error("Unexpected collection")
    }

    suspend fun restore(context: Context, store: LibraryStore, selected: Set<String>, links: BackupLinks = BackupLinks()) =
        withContext(Dispatchers.IO) {
            val data = linked(links, selected)
            val favorites = if ("favorites" in selected) data.favorites.orEmpty() else emptySet()
            val playlists = if ("playlists" in selected) data.playlists.orEmpty() else emptyList()
            val rules = if ("rules" in selected) data.rules.orEmpty() else emptyMap()
            val positions = if ("positions" in selected) data.positions.orEmpty() else emptyMap()
            store.mergeCollections(favorites, playlists)
            if ("history" in selected && data.history != null) ListeningHistory.get(context).merge(data.history)
            if (rules.isNotEmpty() || positions.isNotEmpty()) PlaybackRulesStore.get(context).merge(rules, positions)
        }

    // Fixed-width records let large histories stream without building a JSON object per track.
    fun write(out: JsonWriter, selected: Set<String>) {
        if ("favorites" in selected) checkCount(favorites.orEmpty().size)
        if ("history" in selected) checkCount(history.orEmpty().size)
        if ("rules" in selected) checkCount(rules.orEmpty().size)
        if ("positions" in selected) checkCount(positions.orEmpty().size)
        if ("playlists" in selected && playlists != null) {
            checkCount(playlists.size, MAX_PLAYLISTS)
            checkCount(playlists.sumOf { it.trackIds.size })
        }
        out.beginObject()
        if ("favorites" in selected && favorites != null) out.name("favorites").writeIds(favorites)
        if ("playlists" in selected && playlists != null) {
            out.name("playlists").beginArray()
            for (list in playlists) {
                out.beginArray().value(list.id).value(list.name)
                out.writeIds(list.trackIds)
                out.endArray()
            }
            out.endArray()
        }
        if ("history" in selected && history != null) {
            out.name("history").beginArray()
            for ((id, stats) in history) {
                out.beginArray().value(id).value(stats.playCount).value(stats.listenedMs).value(stats.lastPlayedAt).endArray()
            }
            out.endArray()
        }
        if ("rules" in selected && rules != null) {
            out.name("rules").beginArray()
            for (rule in rules.values) {
                out.beginArray().value(rule.scope.name).value(rule.key).value(rule.label)
                if (rule.podcast == null) out.nullValue() else out.value(rule.podcast)
                if (rule.excludeShuffle == null) out.nullValue() else out.value(rule.excludeShuffle)
                out.endArray()
            }
            out.endArray()
        }
        if ("positions" in selected && positions != null) {
            out.name("positions").beginArray()
            for (item in positions.values) {
                out.beginArray().value(item.uri).value(item.title).value(item.folder)
                    .value(item.positionMs).value(item.durationMs).endArray()
            }
            out.endArray()
        }
        out.endObject()
    }

    companion object {
        suspend fun capture(context: Context, store: LibraryStore): CollectionBackup = withContext(Dispatchers.IO) {
            val playback = PlaybackRulesStore.get(context)
            playback.awaitWrites()
            val state = playback.state.value
            check(state.ready && state.error == null) { "Could not read playback rules." }
            CollectionBackup(store.favorites, store.playlists, ListeningHistory.get(context).snapshot(), state.rules, state.positions)
        }

        fun read(input: JsonReader): CollectionBackup {
            var favorites: Set<String>? = null
            var playlists: List<Playlist>? = null
            var history: Map<String, TrackListeningStats>? = null
            var rules: Map<String, PlaybackRule>? = null
            var positions: Map<String, ResumePosition>? = null
            val seen = hashSetOf<String>()
            input.beginObject()
            while (input.hasNext()) {
                val name = input.nextName()
                require(seen.add(name)) { "Duplicate collection." }
                when (name) {
                    "favorites" -> favorites = input.trackIds()
                    "playlists" -> playlists = input.playlists()
                    "history" -> history = input.records {
                        trackId() to TrackListeningStats(countValue(), countValue(), countValue())
                    }
                    "rules" -> rules = input.records {
                        val scope = PlaybackRuleScope.valueOf(text(16))
                        val key = if (scope == PlaybackRuleScope.Track) trackUri() else normalizePlaybackFolder(text())
                        require(key.isNotBlank())
                        val rule = PlaybackRule(scope, key, text(), overrideFlag(), overrideFlag())
                        require(rule.podcast != null || rule.excludeShuffle != null)
                        ruleId(scope, key) to rule
                    }
                    "positions" -> positions = input.records {
                        val uri = trackUri()
                        uri to ResumePosition(uri, text(), normalizePlaybackFolder(text()),
                            countValue(MAX_TIME_MS), countValue(MAX_TIME_MS))
                    }
                    else -> throw IllegalArgumentException("Unknown collection.")
                }
            }
            input.endObject()
            return CollectionBackup(favorites, playlists, history, rules, positions)
        }
    }
}

private const val MAX_ENTRIES = 2_000_000
private const val MAX_PLAYLISTS = 100_000
// Media3 converts seek positions from milliseconds to microseconds.
private const val MAX_TIME_MS = Long.MAX_VALUE / 1_000

private fun checkCount(size: Int, limit: Int = MAX_ENTRIES) {
    require(size in 0..limit) { "Too many collection entries." }
}

private fun count(size: Int, item: String) = if (size == 1) "1 $item" else "$size ${item}s"

private fun JsonWriter.writeIds(ids: Collection<String>) {
    beginArray()
    for (id in ids) value(id)
    endArray()
}

private inline fun JsonReader.items(limit: Int = MAX_ENTRIES, read: () -> Unit) {
    beginArray()
    var count = 0
    while (hasNext()) {
        checkCount(++count, limit)
        read()
    }
    endArray()
}

private inline fun <T : Any> JsonReader.records(read: JsonReader.() -> Pair<String, T>): Map<String, T> = buildMap {
    items {
        beginArray()
        val (key, item) = read()
        require(put(key, item) == null) { "Duplicate collection entry." }
        endArray()
    }
}

private fun JsonReader.playlists(): List<Playlist> = buildList {
    val ids = hashSetOf<String>()
    var remaining = MAX_ENTRIES
    items(limit = MAX_PLAYLISTS) {
        beginArray()
        val id = text(256)
        require(id.isNotBlank() && !isListeningList(id) && ids.add(id))
        val name = text(120)
        require(name.isNotBlank() && name == name.trim())
        val tracks = trackIds(remaining)
        remaining -= tracks.size
        add(Playlist(id, name, tracks.toList()))
        endArray()
    }
}

private fun JsonReader.trackIds(limit: Int = MAX_ENTRIES): Set<String> = linkedSetOf<String>().apply {
    items(limit) { require(add(trackId())) { "Duplicate track in collection." } }
}

private fun JsonReader.trackId() = text(4096).also {
    require(it.isNotBlank() && !it.startsWith("external:") && it.none(Char::isISOControl))
}

private fun JsonReader.trackUri() = text().also {
    require(it.startsWith("content://") || it.startsWith("file:/"))
}

private fun JsonReader.text(limit: Int = 65_536): String {
    require(peek() == JsonToken.STRING)
    return nextString().also { require(it.length <= limit) { "Collection text is too long." } }
}

private fun JsonReader.countValue(maximum: Long = Long.MAX_VALUE): Long {
    require(peek() == JsonToken.NUMBER)
    val value = nextString().toLongOrNull()
    require(value != null && value in 0..maximum) { "Invalid collection counter." }
    return value
}

private fun JsonReader.overrideFlag(): Boolean? = if (peek() == JsonToken.NULL) {
    nextNull()
    null
} else nextBoolean()
