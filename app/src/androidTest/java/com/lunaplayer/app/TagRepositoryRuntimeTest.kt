package com.lunaplayer.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.*
import kotlinx.coroutines.runBlocking
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.flac.metadatablock.MetadataBlockDataPicture
import org.jaudiotagger.tag.flac.FlacTag
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.images.AndroidArtwork
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64

/** Real Android file-descriptor writes and release-shrunk jaudiotagger; no bundled application audio. */
@RunWith(AndroidJUnit4::class)
class TagRepositoryRuntimeTest {
    @Test fun selectedImagesReplaceOnlyFrontCoversThroughVerifiedAndroidWrites() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = TagRepository(context)
        val image = File.createTempFile("cover-selection-", ".png", context.cacheDir)
        val bitmap = android.graphics.Bitmap.createBitmap(32, 24, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.MAGENTA)
        }
        image.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        try {
            val cover = repository.readCover(android.net.Uri.fromFile(image))
            assertEquals(32, cover.width); assertEquals(24, cover.height)
            for (extension in listOf("mp3", "flac", "ogg")) {
                val file = File.createTempFile("cover-write-", ".$extension", context.cacheDir)
                try {
                    instrumentation.context.assets.open("tag-fixtures/tone.$extension").use { input -> file.outputStream().use { input.copyTo(it) } }
                    val audio = AudioFileIO.read(file)
                    audio.tag.setField(FieldKey.TITLE, "Cover edit · 星")
                    val back = MetadataBlockDataPicture(cover.bytes, 4, "image/png", "Preserve back cover", 32, 24, 24, 0)
                    when (val tag = audio.tag) {
                        is org.jaudiotagger.tag.id3.AbstractID3v2Tag -> tag.addField(tag.createFrame("APIC").apply {
                            body = org.jaudiotagger.tag.id3.framebody.FrameBodyAPIC(1, "image/png", 4, "Preserve back cover", cover.bytes)
                        })
                        is FlacTag -> tag.addField(back)
                        is org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag -> tag.addField(
                            org.jaudiotagger.tag.vorbiscomment.VorbisCommentTagField("METADATA_BLOCK_PICTURE", Base64.getEncoder().encodeToString(back.rawContent)))
                    }
                    audio.commit()
                    val track = Track("art-test:$extension", file.toURI().toString(), "Cover edit · 星", fileName = file.name, size = file.length())
                    val before = repository.read(track)
                    val stream = AudioTags.audioFingerprint(file, includePictures = false)
                    val updated = repository.saveArtwork(track, before, cover)
                    assertTrue(updated.artworkRevision > 0)
                    assertEquals(stream, AudioTags.audioFingerprint(file, includePictures = false))
                    val after = repository.read(updated)
                    assertEquals(before.fields.filter { it.editable }, after.fields.filter { it.editable })
                    val pictures = AudioFileIO.read(file).tag.artworkList
                    assertEquals(listOf(3, 4), pictures.map { it.pictureType })
                    assertArrayEquals(cover.bytes, pictures[0].binaryData)
                    assertEquals("Preserve back cover", pictures[1].description)
                    assertArrayEquals(cover.bytes, pictures[1].binaryData)
                    assertFalse(repository.hasRecovery(updated))
                    val library = LibraryRepository(context)
                    val refreshed = requireNotNull(library.thumbnail(updated, 64, allowEmbedded = false))
                    assertTrue("Edited covers are immediately visible without a MediaStore rescan", android.graphics.Color.red(refreshed.getPixel(0, 0)) > 200)
                } finally { file.delete() }
            }
            image.writeText("not an image")
            try { repository.readCover(android.net.Uri.fromFile(image)); fail("Invalid artwork should be rejected") }
            catch (_: IllegalArgumentException) { }
        } finally { image.delete() }
    }

    @Test fun m4aEditsRetainAudioCoverAndRepeatedFreeformValues() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = TagRepository(context)
        val file = File.createTempFile("tag-test-", ".m4a", context.cacheDir)
        try {
            instrumentation.context.assets.open("tag-fixtures/tone.m4a").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val track = Track("tag-test:m4a", file.toURI().toString(), "Before", fileName = file.name, mimeType = "audio/mp4")
            val before = repository.read(track)
            val stream = AudioTags.audioFingerprint(file)
            val cover = AudioFileIO.read(file).tag.firstArtwork.binaryData
            val edits = before.fields.filterNot { it.key == "©nam" } + AudioTagField("©nam", listOf("保存したタイトル"))
            val updated = repository.save(track, before, edits)
            assertEquals("保存したタイトル", updated.title)
            assertEquals("3/13", repository.read(updated).commonMetadata["Track"])
            assertEquals(stream, AudioTags.audioFingerprint(file))
            assertArrayEquals(cover, AudioFileIO.read(file).tag.firstArtwork.binaryData)
            assertTrue(file.readText(Charsets.ISO_8859_1).contains("CAT-002"))
            assertFalse(repository.hasRecovery(updated))
        } finally { file.delete() }
    }

    @Test fun stagedMp3AndFlacEditsPreserveAudioArtAndRepeatedCustomValues() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = TagRepository(context)
        TagOptionSingleton.getInstance().isAndroid = true
        val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Zl1sAAAAASUVORK5CYII=")
        for (extension in listOf("mp3", "flac")) {
            val file = File.createTempFile("luna-tag-test-", ".$extension", context.cacheDir)
            try {
                instrumentation.context.assets.open("tag-fixtures/tone.$extension").use { input -> file.outputStream().use { input.copyTo(it) } }
                val audio = AudioFileIO.read(file)
                if (audio.tag is FlacTag) audio.tag.addField(MetadataBlockDataPicture(png, 3, "image/png", "Keep cover", 1, 1, 16, 0))
                else audio.tag.addField(AndroidArtwork().apply {
                    binaryData = png; mimeType = "image/png"; pictureType = 3; width = 1; height = 1; description = "Keep cover"
                })
                audio.tag.setField(FieldKey.TITLE, "SAKURAスキップ")
                audio.tag.setField(FieldKey.ALBUM, "Pastel à la mode")
                audio.commit()
                val track = Track("tag-test:$extension", file.toURI().toString(), "Before", mimeType = if (extension == "mp3") "audio/mpeg" else "audio/flac", fileName = file.name, size = file.length())
                val before = repository.read(track)
                assertEquals("SAKURAスキップ", before.commonMetadata["Title"])
                assertEquals("Pastel à la mode", before.commonMetadata["Album"])
                assertEquals("SAKURAスキップ", MetadataText.display(String("SAKURAスキップ".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)))
                val hashBefore = AudioTags.audioFingerprint(file)
                val title = if (extension == "mp3") "TIT2" else "TITLE"
                val artists = if (extension == "mp3") "TXXX:ARTISTS" else "ARTISTS"
                val release = if (extension == "mp3") "TXXX:Catalog reference" else "CATALOG_REFERENCE"
                val edits = before.fields.filterNot { it.key == title } + listOf(
                    AudioTagField(title, listOf("保存したタイトル")), AudioTagField(artists, listOf("Clara", "Karen")),
                    AudioTagField(release, listOf("test-release-id")))
                val updated = repository.save(track, before, edits)
                val after = repository.read(updated)
                assertEquals("保存したタイトル", updated.title)
                assertEquals(file.length(), updated.size)
                assertEquals(listOf("Clara", "Karen"), after.fields.single { it.key == artists }.values)
                assertEquals(listOf("test-release-id"), after.fields.single { it.key == release }.values)
                assertEquals(hashBefore, AudioTags.audioFingerprint(file))
                assertArrayEquals(png, AudioFileIO.read(file).tag.firstArtwork.binaryData)
                assertFalse(repository.hasRecovery(updated))
            } finally { file.delete() }
        }
    }
}
