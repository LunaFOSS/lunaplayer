package com.lunaplayer.app.data

/** A single collection edit, never an audio-file deletion or a complete library snapshot. */
sealed interface PlaylistUndo {
    val name: String

    data class RemovedPlaylist(val playlist: Playlist, val index: Int) : PlaylistUndo {
        override val name: String get() = playlist.name
    }

    data class RemovedTrack(
        val playlistId: String,
        override val name: String,
        val trackId: String,
        val index: Int,
        val previousId: String?,
        val nextId: String?,
    ) : PlaylistUndo
}
