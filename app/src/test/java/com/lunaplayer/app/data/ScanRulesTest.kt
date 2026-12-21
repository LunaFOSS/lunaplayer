package com.lunaplayer.app.data

import org.junit.Assert.*
import org.junit.Test

class ScanRulesTest {
    @Test fun foldersRespectSegmentBoundariesAndAbsoluteVolumes() {
        val rules = ScanRules(includedFolders = listOf("Music"), excludedFolders = listOf("Music/Voice")).compile()
        assertTrue(rules.acceptsFolder("Music/Albums", "/storage/emulated/0/Music/Albums"))
        assertFalse(rules.acceptsFolder("Musicbox"))
        assertFalse(rules.acceptsFolder("Music/Voice/Sub"))
        assertTrue(rules.acceptsFolder("Music/Voices"))
        val absolute = ScanRules(includedFolders = listOf("/storage/AAAA/Music")).compile()
        assertTrue(absolute.acceptsFolder("Music", "/storage/AAAA/Music"))
        assertFalse(absolute.acceptsFolder("Music", "/storage/emulated/0/Music"))
    }
    @Test fun filenameRulesIgnoreCaseAndRejectInvalidRegex() {
        val rules = ScanRules(blockedNames = listOf("cover.mp3"), blockedPatterns = listOf("^voice.*\\.m4a$", "sample")).compile()
        assertFalse(rules.acceptsName("COVER.MP3"))
        assertFalse(rules.acceptsName("Voice 123.M4A"))
        assertFalse(rules.acceptsName("01 - sample track.flac"))
        assertTrue(rules.acceptsName("Cover version.mp3"))
        assertNotNull(ScanRules(blockedPatterns = listOf("[")).validationError())
        assertNotNull(ScanRules(blockedPatterns = listOf("(?=voice)")).validationError())
        assertNull(ScanRules(blockedPatterns = listOf("(a+)+$")).validationError())
    }
    @Test fun importsBypassDirectoryScopeButNotFilenameExclusions() {
        val filter = ScanRules(includedFolders = listOf("Music"), blockedNames = listOf("blocked.mp3")).compile()
        assertTrue(filter.accepts(Track("import:1", "uri", "title", folder = "Downloads", fileName = "song.mp3")))
        assertFalse(filter.accepts(Track("import:1", "uri", "title", folder = "Downloads", fileName = "blocked.mp3")))
        assertFalse(filter.accepts(Track("media:1", "uri", "title", folder = "Downloads", fileName = "song.mp3")))
        assertTrue(filter.accepts(Track("media:1", "uri", "title", folder = "/storage/emulated/0/Music/Album", fileName = "song.mp3")))
    }
    @Test fun sqlUsesBoundArgumentsAndEscapesWildcards() {
        val (sql, args) = ScanRules(includedFolders = listOf("Music_100%"), excludedFolders = listOf("/storage/AAAA/Voice")).compile().sqlSelection(true)
        assertTrue(sql!!.contains("relative_path"))
        assertTrue(sql.contains("NOT ("))
        assertTrue(sql.contains("_data"))
        assertArrayEquals(arrayOf("Music\\_100\\%/%", "/storage/AAAA/Voice/%"), args)
        assertEquals(null to null, ScanRules().compile().sqlSelection(true))
    }
    @Test fun indexAppliesRulesWithoutRemovingSourceRecords() {
        val source = listOf(Track("media:1", "uri", "Visible", folder = "Music"), Track("media:2", "uri2", "Hidden", folder = "Voice"))
        val filtered = LibraryIndex.build(source, AppSettings(scanRules = ScanRules(includedFolders = listOf("Music"))))
        assertEquals(listOf("Visible"), filtered.tracks.map { it.title })
        assertEquals(2, LibraryIndex.build(source, AppSettings()).tracks.size)
    }
}
