package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Test

class SearchQueryTest {
    @Test fun separatesWhitespaceWithoutChangingLiteralMetadata() {
        assertEquals(listOf("Björk", "夜明け", "AC/DC", "2024"), searchTerms("  Björk\t夜明け\nAC/DC\u30002024  "))
        assertTrue(searchTerms(" \t\n\u2003\u3000").isEmpty())
    }

    @Test fun libraryTermsCanMatchDifferentFieldsAndKeepFavoriteScope() {
        val first = Track("first", "content://first", "Morning light", artist = "Björk", album = "Debut", year = 1993)
        val second = first.copy(id = "second", title = "Evening light", artist = "Another artist")
        val catalog = LibraryIndex.build(listOf(first, second))
        assertEquals(listOf(first), catalog.filtered("  MORNING\tBjörk\u30001993 ").tracks)
        assertTrue(catalog.filtered("morning another").tracks.isEmpty())
        assertTrue(catalog.filtered("morning Björk", setOf(second.id)).tracks.isEmpty())
        assertSame(catalog, catalog.filtered(" \t\n "))
    }
}
