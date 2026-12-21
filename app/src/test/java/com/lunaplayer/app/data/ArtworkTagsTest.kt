package com.lunaplayer.app.data

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.flac.metadatablock.MetadataBlockDataPicture
import org.jaudiotagger.audio.mp3.MP3File
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.flac.FlacTag
import org.jaudiotagger.tag.id3.AbstractID3v2Tag
import org.jaudiotagger.tag.id3.ID3v23Tag
import org.jaudiotagger.tag.id3.framebody.FrameBodyAPIC
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTagField
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class ArtworkTagsTest {
    @get:Rule val directory = TemporaryFolder()
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Zl1sAAAAASUVORK5CYII=")

    @Test fun frontCoverReplacementPreservesTextUnknownFieldsAudioAndOtherPicturesInAllWritableFormats() {
        for (format in listOf("mp3", "mp3-v23", "flac", "ogg")) {
            val extension = format.substringBefore('-')
            val file = fixture(extension)
            val audio = AudioFileIO.read(file)
            if (format == "mp3-v23") audio.tag = ID3v23Tag((audio as MP3File).getID3v2Tag())
            audio.tag.setField(FieldKey.TITLE, "星の歌")
            val front = picture(3, "Front to replace", byteArrayOf(1, 2, 3))
            val back = picture(4, "Keep back", png)
            val secondFront = picture(3, "Keep second front", byteArrayOf(7, 8, 9))
            for (item in listOf(front, back, secondFront)) when (val tag = audio.tag) {
                is AbstractID3v2Tag -> tag.addField(tag.createFrame("APIC").apply { body = FrameBodyAPIC(1, item.mimeType, item.pictureType.toByte(), item.description, item.imageData) })
                is FlacTag -> tag.addField(item)
                is VorbisCommentTag -> tag.addField(VorbisCommentTagField("METADATA_BLOCK_PICTURE", Base64.getEncoder().encodeToString(item.rawContent)))
            }
            audio.commit()
            val baseline = AudioTags.read(file)
            val encoded = AudioTags.audioFingerprint(file, includePictures = false)
            val beforeArt = AudioFileIO.read(file).tag.artworkList.drop(1).map { it.binaryData }
            val after = AudioTags.editArtwork(file, baseline, CoverImage(png, "image/png", 1, 1))
            assertEquals(format, baseline.format, after.format)
            assertEquals(format, baseline.fields.filter { it.editable }, after.fields.filter { it.editable })
            assertEquals(format, encoded, AudioTags.audioFingerprint(file, includePictures = false))
            val pictures = AudioFileIO.read(file).tag.artworkList
            assertEquals(format, 3, pictures.size)
            assertArrayEquals(png, pictures.first().binaryData)
            pictures.drop(1).forEachIndexed { index, art -> assertArrayEquals(beforeArt[index], art.binaryData) }
            assertEquals("星の歌", after.commonMetadata["Title"])
        }
    }

    @Test fun addingFrontCoverLeavesAnExistingBackCoverIntact() {
        val file = fixture("flac")
        val audio = AudioFileIO.read(file)
        audio.tag.addField(picture(4, "Only back", png)); audio.commit()
        AudioTags.editArtwork(file, AudioTags.read(file), CoverImage(png, "image/png", 1, 1))
        val art = AudioFileIO.read(file).tag.artworkList
        assertEquals(listOf(3, 4), art.map { it.pictureType })
        assertEquals("Only back", art[1].description)
    }

    @Test fun legacyVorbisCoverIsReplacedWithoutTouchingModernSecondaryArtwork() {
        val file = fixture("ogg")
        val audio = AudioFileIO.read(file)
        val tag = audio.tag as VorbisCommentTag
        tag.addField(VorbisCommentTagField("COVERART", Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))))
        tag.addField(VorbisCommentTagField("COVERARTMIME", "image/jpeg"))
        tag.addField(VorbisCommentTagField("METADATA_BLOCK_PICTURE", Base64.getEncoder().encodeToString(picture(4, "Back", png).rawContent)))
        audio.commit()
        val baseline = AudioTags.read(file)
        AudioTags.editArtwork(file, baseline, CoverImage(png, "image/png", 1, 1))
        val actual = AudioFileIO.read(file).tag
        assertEquals(2, actual.artworkList.size)
        assertArrayEquals(png, actual.firstArtwork.binaryData)
        assertEquals("Back", actual.artworkList[1].description)
        assertEquals(baseline.fields.single { it.key == "METADATA_BLOCK_PICTURE" }, AudioTags.read(file).fields.single { it.key == "METADATA_BLOCK_PICTURE" })
    }

    @Test fun staleAndOversizedArtworkCannotModifyStagingFiles() {
        val file = fixture("mp3")
        val baseline = AudioTags.read(file)
        val original = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) { AudioTags.editArtwork(file, baseline, CoverImage(png, "image/png", 8193, 1)) }
        assertArrayEquals(original, file.readBytes())
        file.appendBytes(byteArrayOf(1))
        val changed = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) { AudioTags.editArtwork(file, baseline, CoverImage(png, "image/png", 1, 1)) }
        assertArrayEquals(changed, file.readBytes())
    }

    private fun picture(type: Int, description: String, bytes: ByteArray) = MetadataBlockDataPicture(bytes, type, "image/png", description, 1, 1, 24, 0)
    private fun fixture(extension: String): File = directory.newFile("cover-${System.nanoTime()}.$extension").also { file ->
        requireNotNull(javaClass.getResourceAsStream("/tag-fixtures/tone.$extension")).use { input -> file.outputStream().use { input.copyTo(it) } }
    }
}
