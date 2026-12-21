package com.lunaplayer.app.data

/** Repair display strings from Android and cached catalogs without changing source tags or paths. */
fun Track.withDisplayMetadata(): Track {
    val displayTitle = MetadataText.display(title)
    val displayArtist = MetadataText.display(artist)
    val displayAlbum = MetadataText.display(album)
    val displayAlbumArtist = MetadataText.display(albumArtist)
    val displayGenre = MetadataText.display(genre)
    val displayComposer = MetadataText.display(composer)
    if (displayTitle == title && displayArtist == artist && displayAlbum == album &&
        displayAlbumArtist == albumArtist && displayGenre == genre && displayComposer == composer) return this
    return copy(title = displayTitle, artist = displayArtist, album = displayAlbum,
        albumArtist = displayAlbumArtist, genre = displayGenre, composer = displayComposer)
}
