package com.lunaplayer.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Run disk access on an IO dispatcher. Favorites and settings never rewrite the catalog. */
class LibraryStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("luna_library_v1", Context.MODE_PRIVATE)
    private val filesDir = context.applicationContext.filesDir
    private val importsFile = CatalogCache(filesDir, "library-imports-v2.bin", null)
    private var importedCache: List<Track>? = null
    private val catalogFile = CatalogCache(filesDir)
    private var catalogCache: List<Track>? = null

    val hasCachedCatalog: Boolean get() = catalogFile.exists
    val catalogPreview: CatalogPreview? get() = catalogFile.readPreview()
    var cachedTracks: List<Track>
        @Synchronized get() = catalogCache ?: catalogFile.read().also { catalogCache = it }
        @Synchronized set(value) { catalogFile.write(value, importsFile.generation()); catalogCache = value }

    /** Reuse imported Track objects already present in a coherent combined snapshot on warm starts. */
    @Synchronized fun importsFromSnapshot(snapshot: List<Track>): List<Track>? {
        if (catalogFile.sourceGeneration() != importsFile.generation()) return null
        val imports = if (snapshot.none { it.id.startsWith("media:") }) snapshot
            else snapshot.filterNot { it.id.startsWith("media:") }
        importedCache = imports
        return imports
    }

    var settings: AppSettings
        get() = readObject("settings")?.let { value ->
            AppSettings(
                theme = value.optString("theme", "system"),
                minimumDurationSeconds = value.optInt("minimumDurationSeconds", 0).coerceAtLeast(0),
                sort = value.optString("sort", "title"),
                descending = value.optBoolean("descending", false),
                keepScreenOn = value.optBoolean("keepScreenOn", false),
                artworkBackground = value.optBoolean("artworkBackground", true),
                animateArtworkBackground = value.optBoolean("animateArtworkBackground", true),
                waveformSeekbar = value.optBoolean("waveformSeekbar", false),
                playerGestures = value.optBoolean("playerGestures", true),
                appearance = AppearanceCodec.decode(value.optJSONObject("appearance")),
                libraryViews = readLibraryViews(value),
                libraryPresentation = LibraryPresentationCodec.decode(value.optJSONObject("libraryPresentation")),
                scanRules = value.optJSONObject("scanRules")?.let { rules -> ScanRules(
                    rules.optJSONArray("includedFolders").strings(), rules.optJSONArray("excludedFolders").strings(),
                    rules.optJSONArray("blockedNames").strings(), rules.optJSONArray("blockedPatterns").strings(),
                ).normalized() } ?: ScanRules(),
            )
        } ?: AppSettings()
        set(value) {
            write("settings", JSONObject().apply {
                put("theme", value.theme)
                put("minimumDurationSeconds", value.minimumDurationSeconds.coerceAtLeast(0))
                put("sort", value.sort)
                put("descending", value.descending)
                put("keepScreenOn", value.keepScreenOn)
                put("artworkBackground", value.artworkBackground)
                put("animateArtworkBackground", value.animateArtworkBackground)
                put("waveformSeekbar", value.waveformSeekbar)
                put("playerGestures", value.playerGestures)
                put("appearance", AppearanceCodec.encode(value.appearance))
                put("libraryViews", JSONObject(value.libraryViews))
                put("libraryPresentation", LibraryPresentationCodec.encode(value.libraryPresentation))
                put("scanRules", JSONObject().apply {
                    put("includedFolders", JSONArray(value.scanRules.includedFolders))
                    put("excludedFolders", JSONArray(value.scanRules.excludedFolders))
                    put("blockedNames", JSONArray(value.scanRules.blockedNames))
                    put("blockedPatterns", JSONArray(value.scanRules.blockedPatterns))
                })
            })
        }

    var favorites: Set<String>
        get() = preferences.getStringSet("favorites", emptySet())?.toSet().orEmpty()
        set(value) { preferences.edit().putStringSet("favorites", value.toSet()).apply() }

    var playlists: List<Playlist>
        get() = readArray("playlists").objects().mapNotNull { value ->
            val id = value.optString("id")
            val name = value.optString("name")
            if (id.isBlank() || name.isBlank()) null
            else Playlist(id, name, value.optJSONArray("trackIds").strings().distinct())
        }
        set(value) { write("playlists", encodePlaylists(value)) }

    /** A playlist's identity survives renames. Matching IDs keep their place and new
     * playlists follow in backup order, even when two playlist names coincide. */
    @Synchronized
    internal fun mergeCollections(additions: Set<String>, lists: List<Playlist>) {
        val combined = if (lists.isEmpty()) null else {
            val byId = playlists.associateByTo(linkedMapOf()) { it.id }
            lists.forEach { byId[it.id] = it }
            byId.values.toList()
        }
        replaceCollections(if (additions.isEmpty()) null else favorites + additions, combined)
    }

    private fun replaceCollections(favorites: Set<String>?, playlists: List<Playlist>?) {
        if (favorites == null && playlists == null) return
        val edit = preferences.edit()
        if (favorites != null) edit.putStringSet("favorites", favorites)
        if (playlists != null) edit.putString("playlists", encodePlaylists(playlists).toString())
        check(edit.commit()) { "Could not save the updated favorites and playlists." }
    }

    private fun encodePlaylists(lists: List<Playlist>) = JSONArray().apply {
        lists.distinctBy { it.id }.forEach { playlist ->
            put(JSONObject().apply {
                put("id", playlist.id)
                put("name", playlist.name)
                put("trackIds", JSONArray(playlist.trackIds.distinct()))
            })
        }
    }

    var importedTracks: List<Track>
        @Synchronized get() = importedCache ?: importsFile.read().also { importedCache = it }
        @Synchronized set(value) {
            val tracks = value.distinctBy { it.id }
            importsFile.write(tracks)
            importedCache = tracks
        }

    @Synchronized
    fun toggleFavorite(trackId: String): Boolean {
        val next = favorites.toMutableSet()
        val nowFavorite = if (trackId in next) { next.remove(trackId); false } else { next.add(trackId); true }
        favorites = next
        return nowFavorite
    }

    @Synchronized
    fun createPlaylist(name: String): Playlist {
        val playlist = Playlist(UUID.randomUUID().toString(), checkedName(name), emptyList())
        playlists = playlists + playlist
        return playlist
    }

    @Synchronized
    fun renamePlaylist(id: String, name: String): Playlist? {
        val cleanName = checkedName(name)
        return updatePlaylist(id) { it.copy(name = cleanName) }
    }

    @Synchronized
    fun addToPlaylist(id: String, trackIds: List<String>): Playlist? =
        updatePlaylist(id) { it.copy(trackIds = (it.trackIds + trackIds).distinct()) }

    @Synchronized
    fun removePlaylistTrackForUndo(id: String, trackId: String): PlaylistUndo.RemovedTrack? {
        val list = playlists.firstOrNull { it.id == id } ?: return null
        val index = list.trackIds.indexOf(trackId)
        if (index < 0) return null
        val undo = PlaylistUndo.RemovedTrack(id, list.name, trackId, index,
            list.trackIds.getOrNull(index - 1), list.trackIds.getOrNull(index + 1))
        updatePlaylist(id) { it.copy(trackIds = it.trackIds - trackId) }
        return undo
    }

    @Synchronized
    fun deletePlaylistForUndo(id: String): PlaylistUndo.RemovedPlaylist? {
        val lists = playlists
        val index = lists.indexOfFirst { it.id == id }
        if (index < 0) return null
        playlists = lists.filterNot { it.id == id }
        return PlaylistUndo.RemovedPlaylist(lists[index], index)
    }

    /** Merge the removed item back without overwriting later edits or reviving deleted audio. */
    @Synchronized
    fun restorePlaylistEdit(edit: PlaylistUndo, deletedTrackIds: Set<String> = emptySet()): Boolean = when (edit) {
        is PlaylistUndo.RemovedPlaylist -> {
            val current = playlists
            if (current.any { it.id == edit.playlist.id }) false
            else {
                val restored = edit.playlist.copy(trackIds = edit.playlist.trackIds.filterNot(deletedTrackIds::contains))
                playlists = current.toMutableList().apply { add(edit.index.coerceIn(0, size), restored) }
                true
            }
        }
        is PlaylistUndo.RemovedTrack -> {
            val current = playlists.firstOrNull { it.id == edit.playlistId }
            if (current == null || edit.trackId in deletedTrackIds) false
            else if (edit.trackId in current.trackIds) true
            else {
                val ids = current.trackIds.toMutableList()
                val next = edit.nextId?.let(ids::indexOf) ?: -1
                val previous = edit.previousId?.let(ids::indexOf) ?: -1
                val index = when {
                    next >= 0 -> next
                    previous >= 0 -> previous + 1
                    else -> edit.index.coerceIn(0, ids.size)
                }
                ids.add(index, edit.trackId)
                updatePlaylist(edit.playlistId) { it.copy(trackIds = ids) }
                true
            }
        }
    }

    @Synchronized
    fun saveImportedTracks(tracks: List<Track>) {
        val updated = importedTracks.associateByTo(linkedMapOf()) { it.id }
        tracks.forEach { updated[it.id] = it }
        importedTracks = updated.values.toList()
    }

    /** Commit favorites and playlists together after verified deletion. The deletion journal
     * remains until the catalog and playback cleanup both complete. */
    @Synchronized
    fun removeDeletedTracks(ids: Set<String>, uris: Set<String>) {
        val allIds = ids + importedTracks.filter { it.uri in uris }.map { it.id }
        val retainedImports = importedTracks.filterNot { it.id in allIds || it.uri in uris }
        val retained = playlists.map { it.copy(trackIds = it.trackIds.filterNot(allIds::contains)) }
        replaceCollections(favorites - allIds, retained)
        // Keep alias IDs discoverable until organization references are durably removed.
        // If import persistence is interrupted, journal replay can safely repeat this cleanup.
        importedTracks = retainedImports
    }

    private fun updatePlaylist(id: String, transform: (Playlist) -> Playlist): Playlist? {
        var updated: Playlist? = null
        playlists = playlists.map { if (it.id == id) transform(it).also { next -> updated = next } else it }
        return updated
    }

    private fun checkedName(name: String): String = name.trim().also {
        require(it.isNotEmpty()) { "Give the playlist a name." }
        require(it.length <= 120) { "Playlist names can contain up to 120 characters." }
    }

    private fun readLibraryViews(value: JSONObject): Map<String, String> {
        val stored = value.optJSONObject("libraryViews") ?: return emptyMap()
        return buildMap {
            for (key in libraryViewKeys) {
                val mode = stored.optString(key)
                if (mode in libraryViewModes) put(key, mode)
            }
        }
    }

    private fun write(key: String, value: Any) { preferences.edit().putString(key, value.toString()).apply() }
    private fun readObject(key: String): JSONObject? = preferences.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
    private fun readArray(key: String): JSONArray = preferences.getString(key, null)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)
private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else
    (0 until length()).mapNotNull { index -> optString(index).takeIf { it.isNotBlank() } }
