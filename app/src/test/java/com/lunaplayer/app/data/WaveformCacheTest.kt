package com.lunaplayer.app.data

import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class WaveformCacheTest {
    @Test fun evictionRetainsRecentlyReadResultsAndRemovesInterruptedWrites() {
        val directory = Files.createTempDirectory("luna-waveform-cache").toFile()
        try {
            val files = List(6) { index ->
                File(directory, "$index.wave").apply { writeWaveform(this); setLastModified(1_000L + index) }
            }
            val temporary = File(directory, "interrupted.wave.tmp").apply { writeText("unfinished") }
            val unrelated = File(directory, "unrelated.txt").apply { writeText("keep") }
            assertNotNull(readWaveformCache(files.first())) // Reading refreshes this entry's LRU time.
            pruneWaveformCache(directory, maxEntries = 3)
            assertEquals(setOf("0.wave", "4.wave", "5.wave"), directory.listFiles()!!.filter { it.extension == "wave" }.map { it.name }.toSet())
            assertFalse(temporary.exists())
            assertTrue(unrelated.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun invalidAndIncompleteCacheFilesAreRejectedWithoutInventingSamples() {
        val directory = Files.createTempDirectory("luna-waveform-cache").toFile()
        try {
            val file = File(directory, "cached.wave")
            writeWaveform(file, magic = 0x4C574632)
            assertNull(readWaveformCache(file))
            file.writeBytes(ByteArray(16))
            assertNull(readWaveformCache(file))
            writeWaveform(file)
            assertEquals(384, readWaveformCache(file)!!.peaks.size)
        } finally { directory.deleteRecursively() }
    }

    private fun writeWaveform(file: File, magic: Int = 0x4C574633) {
        DataOutputStream(file.outputStream()).use { output ->
            output.writeInt(magic); output.writeLong(1_000_000); output.writeInt(384)
            repeat(768) { output.writeFloat(.5f) }
        }
    }
}
