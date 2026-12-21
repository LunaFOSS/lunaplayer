package com.lunaplayer.app.ui

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.staticCompositionLocalOf
import com.lunaplayer.app.data.Track

internal enum class TrackBrowseDestination(val category: String) {
    ARTIST("Artists"), ALBUM("Albums"), FOLDER("Folders"), GENRE("Genres");

    fun groupId(track: Track): String = when (this) {
        ARTIST -> track.artist
        ALBUM -> "${track.album}\u0001${track.albumArtist.ifBlank { track.artist }}"
        FOLDER -> track.folder.ifBlank { "Other audio" }
        GENRE -> track.genre.ifBlank { "Untagged" }
    }

    fun route(track: Track): String = "Library/$category/${Uri.encode(groupId(track))}"
}

internal val LocalTrackNavigation = staticCompositionLocalOf<((Track, TrackBrowseDestination) -> Unit)?> { null }

internal fun trackBrowseActions(track: Track, navigate: ((Track, TrackBrowseDestination) -> Unit)?): TrackActionGroup =
    TrackActionGroup("browse", "Browse", if (navigate == null) emptyList() else listOf(
        TrackAction("artist", "Go to artist", Icons.Rounded.Person) { navigate(track, TrackBrowseDestination.ARTIST) },
        TrackAction("album", "Go to album", Icons.Rounded.Album) { navigate(track, TrackBrowseDestination.ALBUM) },
        TrackAction("folder", "Go to folder", Icons.Rounded.Folder) { navigate(track, TrackBrowseDestination.FOLDER) },
        TrackAction("genre", "Go to genre", Icons.Rounded.Category) { navigate(track, TrackBrowseDestination.GENRE) },
    ), twoColumns = true)
