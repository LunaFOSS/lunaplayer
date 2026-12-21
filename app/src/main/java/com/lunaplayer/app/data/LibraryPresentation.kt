package com.lunaplayer.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import kotlin.coroutines.coroutineContext

enum class LibraryTapAction(val label: String, val description: String) {
    PLAY_OPEN("Play and open player", "Start this track and show the player"),
    PLAY_STAY("Play and stay in list", "Start this track and keep browsing"),
    ENQUEUE("Add to queue", "Append this track without changing playback"),
}

enum class LibraryTitleSource(val label: String) { TAG_TITLE("Tag title"), FILE_NAME("Filename") }

enum class LibraryMetadataField(val label: String) {
    ARTIST("Artist"), ALBUM("Album"), ALBUM_ARTIST("Album artist"), YEAR("Year"),
    GENRE("Genre"), DISC_TRACK("Disc / track number"), FOLDER("Folder"), FILE_NAME("Filename"),
}

/** Null metadata choices retain each layout's original defaults. Null sort preserves the
 * indexed library, album disc order, or saved/listening-playlist sequence without sorting again. */
data class LibraryPresentation(
    val showArtwork: Boolean = true,
    val showAlbum: Boolean? = null,
    val showFormat: Boolean = true,
    val showTrackNumber: Boolean? = null,
    val sort: String? = null,
    val descending: Boolean? = null,
    val tapAction: LibraryTapAction = LibraryTapAction.PLAY_OPEN,
    val titleSource: LibraryTitleSource = LibraryTitleSource.TAG_TITLE,
    val metadataFields: List<LibraryMetadataField>? = null,
    val titlesOnly: Boolean = false,
    val showDuration: Boolean? = null,
) {
    fun showsAlbum(layout: String): Boolean = showAlbum ?: (layout != "grid")
    fun showsTrackNumber(layout: String): Boolean = showTrackNumber ?: (layout == "detailed")
    fun showsDuration(layout: String): Boolean = !titlesOnly && (showDuration ?: (layout != "grid"))

    /** Track sorting inherits the global direction. Group sorting starts ascending. */
    fun order(tracks: Boolean, globalDescending: Boolean): LibrarySortOrder? {
        val allowed = if (tracks) libraryTrackSortOptions else libraryGroupSortOptions
        val selected = sort?.takeIf { value -> allowed.any { it.first == value } } ?: return null
        return LibrarySortOrder(selected, descending ?: (tracks && globalDescending))
    }

    internal fun normalized(key: String): LibraryPresentation {
        val validSort = order(key in libraryTrackViewKeys, false)?.sort
        return copy(sort = validSort, descending = descending.takeIf { validSort != null }, metadataFields = metadataFields?.distinct())
    }
}

fun AppSettings.libraryPresentationFor(key: String): LibraryPresentation =
    libraryPresentation[key]?.normalized(key) ?: LibraryPresentation()

internal val libraryTrackSortOptions = listOf(
    "title" to "Title", "filename" to "Filename", "artist" to "Artist", "album" to "Album",
    "folder" to "Folder", "year" to "Year", "track" to "Disc / track number", "duration" to "Duration", "added" to "Date added",
)
internal val libraryGroupSortOptions = listOf("title" to "Name", "count" to "Track count", "duration" to "Duration")

object LibraryPresentationCodec {
    fun encode(values: Map<String, LibraryPresentation>): JSONObject = JSONObject().apply {
        values.forEach { (key, raw) ->
            if (key in libraryViewKeys) {
                val value = raw.normalized(key)
                put(key, JSONObject().apply {
                    put("showArtwork", value.showArtwork)
                    value.showAlbum?.let { put("showAlbum", it) }
                    put("showFormat", value.showFormat)
                    value.showTrackNumber?.let { put("showTrackNumber", it) }
                    value.sort?.let { put("sort", it) }
                    value.descending?.let { put("descending", it) }
                    put("tapAction", value.tapAction.name)
                    put("titleSource", value.titleSource.name)
                    value.metadataFields?.let { fields -> put("metadataFields", JSONArray(fields.map { it.name })) }
                    put("titlesOnly", value.titlesOnly)
                    value.showDuration?.let { put("showDuration", it) }
                })
            }
        }
    }

    fun decode(json: JSONObject?): Map<String, LibraryPresentation> = buildMap {
        if (json == null) return@buildMap
        libraryViewKeys.forEach { key ->
            val value = json.optJSONObject(key) ?: return@forEach
            put(key, LibraryPresentation(
                showArtwork = value.opt("showArtwork") as? Boolean ?: true,
                showAlbum = value.opt("showAlbum") as? Boolean,
                showFormat = value.opt("showFormat") as? Boolean ?: true,
                showTrackNumber = value.opt("showTrackNumber") as? Boolean,
                sort = value.opt("sort") as? String,
                descending = value.opt("descending") as? Boolean,
                tapAction = LibraryTapAction.entries.firstOrNull { it.name == value.optString("tapAction") }
                    ?: LibraryTapAction.PLAY_OPEN,
                titleSource = LibraryTitleSource.entries.firstOrNull { it.name == value.optString("titleSource") }
                    ?: LibraryTitleSource.TAG_TITLE,
                metadataFields = value.optJSONArray("metadataFields")?.let { fields ->
                    // Bound work even for malformed arrays.
                    (0 until fields.length().coerceAtMost(64)).mapNotNull { index ->
                        LibraryMetadataField.entries.firstOrNull { it.name == fields.optString(index) }
                    }.distinct()
                },
                titlesOnly = value.opt("titlesOnly") as? Boolean ?: false,
                showDuration = value.opt("showDuration") as? Boolean,
            ).normalized(key))
        }
    }
}

data class LibrarySortOrder(val sort: String, val descending: Boolean)

/** Identity comparisons avoid scanning large lists on the UI thread when Compose keys change. */
internal class LibraryListIdentity(private val source: Any) {
    override fun equals(other: Any?): Boolean = other is LibraryListIdentity && source === other.source
    override fun hashCode(): Int = System.identityHashCode(source)
}

/** Sorting and allocations run on Default. Navigation can reuse sorted lists; visual edits never
 * invalidate this cache. Both entry and item limits bound references retained for large libraries. */
internal class LibraryOrderCache(private val entryLimit: Int = 16, private val itemLimit: Int = 400_000) {
    private data class Key(val source: LibraryListIdentity, val order: LibrarySortOrder, val groups: Boolean)
    private data class Cached(val list: List<*>, val weight: Int)
    private val entries = LinkedHashMap<Key, Cached>(16, .75f, true)
    private var items = 0

    init { require(entryLimit > 0 && itemLimit > 0) }

    @Suppress("UNCHECKED_CAST")
    fun peekTracks(source: List<Track>, order: LibrarySortOrder?): List<Track>? =
        if (order == null || source.size < 2) source else synchronized(entries) {
            entries[Key(LibraryListIdentity(source), order, false)]?.list as? List<Track>
        }

    @Suppress("UNCHECKED_CAST")
    fun peekGroups(source: List<LibraryGroup>, order: LibrarySortOrder?): List<LibraryGroup>? =
        if (order == null || source.size < 2) source else synchronized(entries) {
            entries[Key(LibraryListIdentity(source), order, true)]?.list as? List<LibraryGroup>
        }

    suspend fun tracks(source: List<Track>, order: LibrarySortOrder?): List<Track> {
        peekTracks(source, order)?.let { return it }
        checkNotNull(order)
        return withContext(Dispatchers.Default) {
            peekTracks(source, order)?.let { return@withContext it }
            val sorted = source.sortedWith(trackComparator(AppSettings(sort = order.sort, descending = order.descending)))
            coroutineContext.ensureActive()
            remember(Key(LibraryListIdentity(source), order, false), sorted, sorted.size)
            sorted
        }
    }

    suspend fun groups(source: List<LibraryGroup>, order: LibrarySortOrder?): List<LibraryGroup> {
        peekGroups(source, order)?.let { return it }
        checkNotNull(order)
        return withContext(Dispatchers.Default) {
            peekGroups(source, order)?.let { return@withContext it }
            val names = compareBy<LibraryGroup, String>(alphabeticTextComparator) { it.name }
            val comparator = when (order.sort) {
                "count" -> compareBy<LibraryGroup> { it.tracks.size }.then(names)
                "duration" -> compareBy<LibraryGroup> { it.durationMs }.then(names)
                else -> names
            }
            val sorted = source.sortedWith(if (order.descending) comparator.reversed() else comparator)
            coroutineContext.ensureActive()
            // A small group list can still retain a large filtered catalog through its members.
            val weight = sorted.fold(sorted.size.toLong()) { total, group -> total + group.tracks.size }
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            remember(Key(LibraryListIdentity(source), order, true), sorted, weight)
            sorted
        }
    }

    private fun remember(key: Key, value: List<*>, weight: Int) = synchronized(entries) {
        if (weight > itemLimit) return@synchronized
        entries.put(key, Cached(value, weight))?.let { items -= it.weight }
        items += weight
        val iterator = entries.iterator()
        while (entries.size > entryLimit || items > itemLimit) {
            items -= iterator.next().value.weight
            iterator.remove()
        }
    }
}
