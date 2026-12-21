package com.lunaplayer.app.data

/** Preserve punctuation and diacritics. Each term can match a different field. */
internal fun searchTerms(query: String): List<String> = buildList {
    var start = -1
    query.forEachIndexed { index, character ->
        if (character.isWhitespace()) {
            if (start >= 0) {
                add(query.substring(start, index))
                start = -1
            }
        } else if (start < 0) start = index
    }
    if (start >= 0) add(query.substring(start))
}

internal fun Track.matchesSearch(terms: List<String>): Boolean = terms.all { term ->
    title.contains(term, true) || artist.contains(term, true) || album.contains(term, true) ||
        albumArtist.contains(term, true) || genre.contains(term, true) || composer.contains(term, true) ||
        folder.contains(term, true) || fileName.contains(term, true) || (year > 0 && year.toString().contains(term))
}
