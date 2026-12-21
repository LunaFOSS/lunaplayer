package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Test

class AlphabetIndexTest {
    @Test fun onlyAsciiLettersUseTheAlphabetWithExplicitOtherAndNumberBuckets() {
        listOf("Alpha" to 'A', " zulu" to 'Z', "9 lives" to '#', "１２" to '#',
            "— dash" to '#', "_under" to '#', "'quoted'" to '#', "éclair" to '*',
            "東京" to '*', "Жук" to '*', "🎵 Song" to '*', "" to '*', "  " to '*',
            "ßong" to '*').forEach { (title, expected) -> assertEquals(title, expected, alphabetBucket(title)) }
    }

    @Test fun indexPreservesSourceOrderAndLocatesFirstOccurrenceWithoutResorting() {
        val source = listOf("9 lives", "alpha", "Another", "Zulu", "_punctuation", "東京", "éclair")
        val index = AlphabetIndex.build(source) { it }
        assertEquals(listOf("#", "A", "A", "Z", "#", "*", "*"), source.indices.map(index::labelAt))
        assertEquals(0, index.target('#'))
        assertEquals(1, index.target('A'))
        assertEquals(5, index.target('*'))
        assertNull(index.target('B'))
        assertEquals("9 lives", source.first())
        assertEquals('#', index.nearestSymbol(-1f))
        assertEquals('*', index.nearestSymbol(2f))
    }

    @Test fun reverseRailAndSparseLettersReachEveryPopulatedBucket() {
        val index = AlphabetIndex.build(listOf("東京", "Zulu", "Alpha", "1 song"), descending = true) { it }
        assertEquals('*', index.symbols.first())
        assertEquals('#', index.symbols.last())
        assertEquals('*', index.nearestSymbol(0f))
        assertEquals('#', index.nearestSymbol(1f))
        assertEquals('Z', index.nearestSymbol(1.5f / 28))
        assertEquals(1, index.target('Z'))
        assertNull(AlphabetIndex.build(emptyList<String>()) { it }.nearestSymbol(.5f))
    }

    @Test fun proportionalTargetsHandleEmptySingletonAndVeryLargeLists() {
        assertEquals(0, fastScrollTarget(1f, 0))
        assertEquals(0, fastScrollTarget(1f, 1))
        assertEquals(0, fastScrollTarget(-1f, 200_000))
        assertEquals(99_999, fastScrollTarget(.5f, 200_000))
        assertEquals(199_999, fastScrollTarget(2f, 200_000))
        val source = List(200_000) { if (it < 100_000) "Alpha $it" else "Zulu $it" }
        val index = AlphabetIndex.build(source) { it }
        assertEquals(100_000, index.target('Z'))
        assertEquals("Z", index.labelAt(199_999))
    }

    @Test fun alphabeticSortKeepsNumberPunctuationAndOtherCategoriesContiguous() {
        val values = listOf("東京", "Zulu", "{punctuation", "1 song", "Alpha", "éclair", "_under", "beta", "🎵 Song")
        val sorted = values.sortedWith(alphabeticTextComparator)
        assertEquals(listOf('#', '#', '#', 'A', 'B', 'Z', '*', '*', '*'), sorted.map(::alphabetBucket))
        assertEquals(sorted.reversed(), values.sortedWith(alphabeticTextComparator.reversed()))
        val tracks = values.mapIndexed { index, title ->
            Track(id = "$index", uri = "file:///$index", title = title, artist = title, album = title,
                durationMs = index.toLong(), trackNumber = index)
        }
        listOf("title", "artist", "album").forEach { sort ->
            assertEquals(sorted, tracks.sortedWith(trackComparator(AppSettings(sort = sort))).map { it.title })
        }
        assertEquals(values, tracks.sortedWith(trackComparator(AppSettings(sort = "track"))).map { it.title })
        assertEquals(values, tracks.sortedWith(trackComparator(AppSettings(sort = "duration"))).map { it.title })
    }
}
