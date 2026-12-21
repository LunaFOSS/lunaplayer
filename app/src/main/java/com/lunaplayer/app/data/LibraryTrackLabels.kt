package com.lunaplayer.app.data

/** Cached catalog fields only: formatting a visible row never opens its audio source. */
data class LibraryTrackLabels(val title: String, val lines: List<String>, val yearBesideFormat: String? = null)

// Cached catalogs, queues and folder playback rules share this key across app renames.
internal const val IMPORTED_FOLDER_KEY = "Imported into LunaPlayer"
internal const val IMPORTED_FOLDER_LABEL = "Imported into Luna Player"
internal val Track.folderLabel: String
    get() = if (folder == IMPORTED_FOLDER_KEY && id.startsWith("import:")) IMPORTED_FOLDER_LABEL else folder

fun libraryFileName(track: Track): String = track.fileName.ifBlank { track.title }
fun libraryFolderName(track: Track): String = track.folderLabel.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')

fun LibraryMetadataField.value(track: Track): String? = when (this) {
    LibraryMetadataField.ARTIST -> track.artist
    LibraryMetadataField.ALBUM -> track.album
    LibraryMetadataField.ALBUM_ARTIST -> track.albumArtist
    LibraryMetadataField.YEAR -> track.year.takeIf { it > 0 }?.toString()
    LibraryMetadataField.GENRE -> track.genre
    LibraryMetadataField.DISC_TRACK -> track.trackNumber.takeIf { it > 0 }?.let { "${track.discNumber.coerceAtLeast(1)}.$it" }
    LibraryMetadataField.FOLDER -> libraryFolderName(track)
    LibraryMetadataField.FILE_NAME -> track.fileName
}?.trim()?.takeIf(String::isNotEmpty)

/** Null is a layout default, while an empty list deliberately displays no secondary fields. */
fun LibraryPresentation.fieldsFor(layout: String): List<LibraryMetadataField> = metadataFields ?: buildList {
    if (layout != "detailed" && showsTrackNumber(layout)) add(LibraryMetadataField.DISC_TRACK)
    add(LibraryMetadataField.ARTIST)
    if (showsAlbum(layout)) add(LibraryMetadataField.ALBUM)
    if (layout != "grid") add(LibraryMetadataField.YEAR)
    if (layout == "detailed") {
        add(LibraryMetadataField.ALBUM_ARTIST)
        add(LibraryMetadataField.GENRE)
        if (showsTrackNumber(layout)) add(LibraryMetadataField.DISC_TRACK)
        add(LibraryMetadataField.FILE_NAME)
    }
}

fun libraryTrackLabels(track: Track, presentation: LibraryPresentation, layout: String): LibraryTrackLabels {
    val title = when (presentation.titleSource) {
        LibraryTitleSource.TAG_TITLE -> track.title.ifBlank { track.fileName }
        LibraryTitleSource.FILE_NAME -> libraryFileName(track)
    }.ifBlank { "Unknown title" }
    if (presentation.titlesOnly) return LibraryTrackLabels(title, emptyList())
    presentation.metadataFields?.let { fields ->
        return LibraryTrackLabels(title, listOf(fields.distinct().mapNotNull { it.value(track) }.joinToString(" · ")).filter(String::isNotBlank))
    }
    val number = LibraryMetadataField.DISC_TRACK.value(track).takeIf { presentation.showsTrackNumber(layout) }
    val lines = when (layout) {
        "grid" -> listOfNotNull(track.artist, track.album.takeIf { presentation.showsAlbum(layout) })
        else -> buildList {
            add(listOfNotNull(number.takeUnless { layout == "detailed" }, track.artist,
                track.album.takeIf { presentation.showsAlbum(layout) }).filter(String::isNotBlank).joinToString(" · "))
            if (layout == "detailed") {
                add(listOfNotNull(track.albumArtist, track.genre, number).filter(String::isNotBlank).joinToString(" · "))
                add(track.fileName.ifBlank { track.folderLabel })
            }
        }
    }.filter(String::isNotBlank)
    return LibraryTrackLabels(title, lines, track.year.takeIf { layout != "grid" && it > 0 }?.toString())
}

/** The alphabet rail follows the actual ordering key, independently of chosen row metadata. */
fun libraryTrackAlphabetLabel(track: Track, sort: String): String = when (sort) {
    "artist" -> track.artist
    "album" -> track.album
    "filename" -> libraryFileName(track)
    "folder" -> libraryFolderName(track)
    else -> track.title
}

val libraryAlphabeticalTrackSorts = setOf("title", "artist", "album", "filename", "folder")
