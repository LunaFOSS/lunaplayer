package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Test

class MetadataTextTest {
    @Test fun recoversStrictUtf8Latin1DisplayRunsIncludingTheReportedTitle() {
        val expected = "SAKURAスキップ"
        val garbled = String(expected.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        assertEquals(expected, MetadataText.display(garbled))
        assertEquals("Pastel à la mode · $expected", MetadataText.display("Pastel à la mode · $garbled"))
    }

    @Test fun validUnicodeAmbiguousTextAndMalformedByteSequencesStayUntouched() {
        listOf("Pastel à la mode", "SAKURAスキップ", "Björk", "Ãlbum", "Ã©", "a\u0082z", "ã\u0082!", "😀 音楽").forEach {
            assertEquals(it, MetadataText.display(it))
        }
    }
}
