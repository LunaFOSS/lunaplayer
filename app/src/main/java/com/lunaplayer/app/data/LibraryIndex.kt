package com.lunaplayer.app.data

import java.util.Locale

/** Immutable catalog identity. Tabs and groups retain the same lists until the catalog changes. */
class LibraryIndex private constructor(
    val tracks: List<Track>,
    val byId: Map<String, Track>,
    private val sections: Map<String, List<LibraryGroup>>,
    private val groupIds: Map<String, Map<String, LibraryGroup>>,
    val durationMs: Long,
) {
    fun groups(category: String): List<LibraryGroup> = sections[category].orEmpty()
    fun group(category: String, id: String?): LibraryGroup? = id?.let { groupIds[category]?.get(it) }

    /** Invoked only when search/favorite filters change, never when changing tabs or scrolling. */
    fun filtered(query: String, favorites: Set<String>? = null): LibraryIndex {
        val terms = searchTerms(query.lowercase(Locale.ROOT))
        if (terms.isEmpty() && favorites == null) return this
        val selected = tracks.filter { track ->
            (favorites == null || track.id in favorites) && track.matchesSearch(terms)
        }
        return assemble(selected)
    }

    fun playlistGroups(playlists: List<Playlist>): List<LibraryGroup> = playlists.map { playlist ->
        val entries = playlist.trackIds.mapNotNull(byId::get)
        LibraryGroup(playlist.id, playlist.name, "${entries.size} tracks", entries, entries.sumOf(Track::durationMs))
    }.sortedWith(compareBy(alphabeticTextComparator) { it.name })

    companion object {
        val EMPTY = assemble(emptyList())

        /** Build on Dispatchers.Default. All ordinary category and group access is then O(1). */
        fun build(tracks: List<Track>, settings: AppSettings = AppSettings()): LibraryIndex {
            if (tracks.isEmpty()) return EMPTY
            val rules = settings.scanRules.takeIf { it.hasFilters }?.compile()
            val included = if (settings.minimumDurationSeconds <= 0 && rules == null) tracks
                else tracks.filter { it.durationMs >= settings.minimumDurationSeconds * 1000L && (rules?.accepts(it) != false) }
            return assemble(included.sortedWith(trackComparator(settings)))
        }

        private fun assemble(tracks: List<Track>): LibraryIndex {
            val byId = HashMap<String, Track>(tracks.size * 4 / 3 + 1)
            val albums = HashMap<String, MutableList<Track>>()
            val artists = HashMap<String, MutableList<Track>>()
            val folders = HashMap<String, MutableList<Track>>()
            val genres = HashMap<String, MutableList<Track>>()
            var duration = 0L
            for (track in tracks) {
                byId[track.id] = track
                duration += track.durationMs
                albums.getOrPut("${track.album}\u0001${track.albumArtist.ifBlank { track.artist }}") { ArrayList() }.add(track)
                artists.getOrPut(track.artist) { ArrayList() }.add(track)
                folders.getOrPut(track.folder.ifBlank { "Other audio" }) { ArrayList() }.add(track)
                genres.getOrPut(track.genre.ifBlank { "Untagged" }) { ArrayList() }.add(track)
            }
            val discOrder = compareBy<Track> { it.discNumber }.thenBy { it.trackNumber }.thenBy { it.title }
            val sections = mapOf(
                "Albums" to albums.map { (id, entries) -> LibraryGroup(id, entries[0].album,
                    entries[0].albumArtist.ifBlank { entries[0].artist }, entries.sortedWith(discOrder), entries.sumOf(Track::durationMs)) },
                "Artists" to artists.map { (id, entries) -> LibraryGroup(id, id,
                    "${entries.mapTo(HashSet()) { it.album }.size} albums", entries, entries.sumOf(Track::durationMs)) },
                "Folders" to folders.map { (id, entries) ->
                    val label = entries.first().folderLabel.ifBlank { id }
                    LibraryGroup(id, label.trimEnd('/').substringAfterLast('/'), label, entries, entries.sumOf(Track::durationMs))
                },
                "Genres" to genres.map { (id, entries) -> LibraryGroup(id, id, "${entries.size} tracks", entries, entries.sumOf(Track::durationMs)) },
            ).mapValues { (_, entries) -> entries.sortedWith(compareBy(alphabeticTextComparator) { it.name }) }
            return LibraryIndex(tracks, byId, sections, sections.mapValues { (_, groups) -> groups.associateBy(LibraryGroup::id) }, duration)
        }
    }
}

class LibraryGroup(val id: String, val name: String, val subtitle: String, val tracks: List<Track>, val durationMs: Long)
