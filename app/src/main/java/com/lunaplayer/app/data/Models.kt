package com.lunaplayer.app.data

data class Track(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String = "Unknown artist",
    val album: String = "Unknown album",
    val albumArtist: String = "",
    val durationMs: Long = 0,
    val trackNumber: Int = 0,
    val discNumber: Int = 0,
    val year: Int = 0,
    val genre: String = "",
    val composer: String = "",
    val mimeType: String = "",
    val fileName: String = "",
    val folder: String = "",
    val size: Long = 0,
    val dateAdded: Long = 0,
    val artworkUri: String? = null,
    val artworkRevision: Long = 0,
) {
    val format: String get() = fileName.substringAfterLast('.', "").uppercase().ifBlank {
        mimeType.substringAfter('/').uppercase().removePrefix("X-").ifBlank { "AUDIO" }
    }
}

data class TrackDetails(val values: List<Pair<String, String>>, val artwork: ByteArray? = null)
internal val Track.isPlaybackOnly: Boolean get() = id.startsWith("external:")
internal val Track.isLocalAudio: Boolean get() = uri.startsWith("content://") || uri.startsWith("file:/")

data class Playlist(val id: String, val name: String, val trackIds: List<String>)

data class AppSettings(
    val theme: String = "system",
    val minimumDurationSeconds: Int = 0,
    val sort: String = "title",
    val descending: Boolean = false,
    val keepScreenOn: Boolean = false,
    val artworkBackground: Boolean = true,
    val animateArtworkBackground: Boolean = true,
    val waveformSeekbar: Boolean = false,
    val playerGestures: Boolean = true,
    val libraryViews: Map<String, String> = emptyMap(),
    val scanRules: ScanRules = ScanRules(),
    val appearance: AppearancePreferences = AppearancePreferences(),
    val libraryPresentation: Map<String, LibraryPresentation> = emptyMap(),
)

internal val libraryViewModes = setOf("list", "compact", "grid", "detailed")
internal val libraryTrackViewKeys = setOf("Tracks", "Albums:tracks", "Artists:tracks", "Folders:tracks", "Genres:tracks", "Playlists:tracks")
internal val libraryViewKeys = libraryTrackViewKeys + setOf("Albums", "Artists", "Folders", "Genres", "Playlists")

/** Each category and its track contents keep their own presentation. */
fun AppSettings.libraryView(key: String): String = libraryViews[key]?.takeIf { it in libraryViewModes }
    ?: when {
        key == "Albums" -> "grid"
        key in libraryTrackViewKeys -> "compact"
        else -> "list"
    }

fun formatDuration(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0) / 1000)
    val tail = (seconds % 60).toString().padStart(2, '0')
    return if (seconds >= 3600) "${seconds / 3600}:${(seconds / 60 % 60).toString().padStart(2, '0')}:$tail"
    else "${seconds / 60}:$tail"
}

internal fun trackComparator(settings: AppSettings): Comparator<Track> {
    val comparator = when (settings.sort) {
        "artist" -> compareBy<Track, String>(alphabeticTextComparator) { it.artist }.thenBy { it.album }.thenBy { it.discNumber }.thenBy { it.trackNumber }
        "album" -> compareBy<Track, String>(alphabeticTextComparator) { it.album }.thenBy { it.discNumber }.thenBy { it.trackNumber }
        "filename" -> compareBy<Track, String>(alphabeticTextComparator, ::libraryFileName).thenBy { it.title }
        "folder" -> compareBy<Track, String>(alphabeticTextComparator, ::libraryFolderName).thenBy { it.folder }.thenBy(alphabeticTextComparator, ::libraryFileName)
        "year" -> compareBy<Track> { it.year }.thenBy(alphabeticTextComparator) { it.album }.thenBy { it.discNumber }.thenBy { it.trackNumber }
        "duration" -> compareBy { it.durationMs }
        "added" -> compareBy { it.dateAdded }
        "track" -> compareBy<Track> { it.discNumber }.thenBy { it.trackNumber }.thenBy { it.title }
        else -> compareBy(alphabeticTextComparator) { it.title }
    }
    return if (settings.descending) comparator.reversed() else comparator
}
