package com.lunaplayer.app.data

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.flac.metadatablock.MetadataBlockDataPicture
import org.jaudiotagger.audio.mp3.MP3File
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.flac.FlacTag
import org.jaudiotagger.tag.id3.ID3v23Tag
import org.jaudiotagger.tag.id3.framebody.FrameBodyAPIC
import org.jaudiotagger.tag.id3.framebody.FrameBodyPRIV
import org.jaudiotagger.tag.id3.framebody.FrameBodyTPOS
import org.jaudiotagger.tag.id3.framebody.FrameBodyTRCK
import org.jaudiotagger.tag.id3.framebody.FrameBodyTXXX
import org.jaudiotagger.tag.id3.framebody.FrameBodyUFID
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTagField
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class AudioTagsTest {
    @get:Rule val directory = TemporaryFolder()
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Zl1sAAAAASUVORK5CYII=")
    @Before fun androidMode() { TagOptionSingleton.getInstance().isAndroid = true }

    @Test fun id3v24EditsCustomFieldsAndMultivaluesWithoutChangingAudioArtworkOrUnknownFrames() { roundTripMp3(false) }
    @Test fun id3v23PreservesTagVersionAndUnicodeAcrossTheSameSafeEdit() { roundTripMp3(true) }

    private fun roundTripMp3(version23: Boolean) {
        val file = fixture("mp3")
        val audio = AudioFileIO.read(file) as MP3File
        val tag = if (version23) ID3v23Tag(audio.getID3v2Tag()) else audio.getID3v2Tag()
        tag.setFrame(tag.createFrame("TXXX").apply { body = FrameBodyTXXX(1, "Catalog reference", "release-before") })
        tag.addField(tag.createFrame("TXXX").apply { body = FrameBodyTXXX(1, "Unrelated custom", "keep exactly") })
        tag.setFrame(tag.createFrame("UFID").apply { body = FrameBodyUFID("https://catalog.example/", "original-identifier".toByteArray()) })
        tag.setFrame(tag.createFrame("PRIV").apply { body = FrameBodyPRIV("luna.test", byteArrayOf(0, 8, 42, -1, 5)) })
        tag.setFrame(tag.createFrame("APIC").apply { body = FrameBodyAPIC(1, "image/png", 3, "Original cover", png) })
        audio.tag = tag; audio.commit()
        val baseline = AudioTags.read(file)
        val encoded = AudioTags.audioFingerprint(file)
        assertTrue(baseline.fields.any { it.key == "APIC" && !it.editable })
        val edited = baseline.fields.map { when (it.key) {
            "TIT2" -> it.copy(values = listOf("星の歌 – Edited"))
            "TXXX:Catalog reference" -> it.copy(values = listOf("release-after"))
            else -> it
        } } + listOf(AudioTagField("TPE1", listOf("ClariS", "Guest artist")),
            AudioTagField("TRCK", listOf("4/12")), AudioTagField("TPOS", listOf("2")),
            AudioTagField("TXXX:ARTISTS", listOf("Clara", "Karen")))
        val after = AudioTags.edit(file, baseline, edited)
        assertEquals(baseline.format, after.format)
        assertEquals(listOf("4/12"), after.fields.single { it.key == "TRCK" }.values)
        assertEquals(listOf("2"), after.fields.single { it.key == "TPOS" }.values)
        assertEquals(listOf("release-after"), after.fields.single { it.key == "TXXX:Catalog reference" }.values)
        assertEquals(encoded, AudioTags.audioFingerprint(file))
        assertEquals(listOf("ClariS", "Guest artist"), after.fields.single { it.key == "TPE1" }.values)
        assertEquals(listOf("Clara", "Karen"), after.fields.single { it.key == "TXXX:ARTISTS" }.values)
        assertEquals(listOf("keep exactly"), after.fields.single { it.key == "TXXX:Unrelated custom" }.values)
        val reread = (AudioFileIO.read(file) as MP3File).getID3v2Tag()
        assertArrayEquals(png, ((reread.getFields("APIC").single() as org.jaudiotagger.tag.id3.AbstractID3v2Frame).body as FrameBodyAPIC).imageData)
        assertEquals("星の歌 – Edited", AudioTags.updatedTrack(file, Track("id", file.toURI().toString(), "Old", fileName = file.name)).title)
        val deleted = AudioTags.edit(file, after, after.fields.filterNot { it.key == "TXXX:Catalog reference" })
        assertFalse(deleted.fields.any { it.key == "TXXX:Catalog reference" })
        assertTrue(deleted.fields.any { it.key == "TXXX:Unrelated custom" })
    }

    @Test fun titleEditPreservesPaddedAndNonstandardPositions() {
        val file = fixture("mp3")
        val audio = AudioFileIO.read(file) as MP3File
        val tag = audio.getID3v2Tag()
        tag.setFrame(tag.createFrame("TRCK").apply { body = FrameBodyTRCK(0, "03/09") })
        tag.setFrame(tag.createFrame("TPOS").apply { body = FrameBodyTPOS(0, "Side A") })
        audio.commit()
        val before = AudioTags.read(file)
        val draft = before.fields.filter { it.editable && it.key != "TIT2" } + AudioTagField("TIT2", listOf("Changed"))
        val after = AudioTags.edit(file, before, draft)
        assertEquals(AudioTagField("TRCK", listOf("03/09")), after.fields.single { it.key == "TRCK" })
        assertEquals(AudioTagField("TPOS", listOf("Side A"), editable = false), after.fields.single { it.key == "TPOS" })
    }

    @Test fun flacPreservesPicturesAndUnknownCommentsWhenEditingRepeatedFields() { roundTripVorbis("flac") }
    @Test fun oggRewritesCommentsWithoutChangingAnyEncodedAudioPackets() { roundTripVorbis("ogg") }

    private fun roundTripVorbis(extension: String) {
        val file = fixture(extension)
        val audio = AudioFileIO.read(file)
        val tag = when (val container = audio.tag) { is FlacTag -> container.vorbisCommentTag; else -> container as VorbisCommentTag }
        tag.addField(VorbisCommentTagField("CATALOG_REFERENCE", "release-before"))
        tag.addField(VorbisCommentTagField("PERFORMER", "Alice (violin)"))
        tag.addField(VorbisCommentTagField("PERFORMER", "Bob (piano)"))
        tag.addField(VorbisCommentTagField("UNRECOGNIZED_CUSTOM", "Preserve this"))
        val picture = MetadataBlockDataPicture(png, 3, "image/png", "Original cover", 1, 1, 16, 0)
        if (audio.tag is FlacTag) {
            audio.tag.addField(picture)
            audio.tag.addField(MetadataBlockDataPicture("https://example.test/cover.jpg".toByteArray(), 4, "-->", "Linked cover", 0, 0, 0, 0))
        }
        else tag.addField(VorbisCommentTagField("METADATA_BLOCK_PICTURE", Base64.getEncoder().encodeToString(picture.rawContent)))
        audio.commit()
        val baseline = AudioTags.read(file)
        val encoded = AudioTags.audioFingerprint(file)
        val edited = baseline.fields.map { if (it.key == "TITLE") it.copy(values = listOf("Étoiles")) else it } +
            listOf(AudioTagField("ARTIST", listOf("Artist one", "Artist two")), AudioTagField("RELEASECOUNTRY", listOf("JP")))
        val after = AudioTags.edit(file, baseline, edited)
        assertEquals(encoded, AudioTags.audioFingerprint(file))
        assertEquals(listOf("Artist one", "Artist two"), after.fields.single { it.key == "ARTIST" }.values)
        assertEquals(listOf("Alice (violin)", "Bob (piano)"), after.fields.single { it.key == "PERFORMER" }.values)
        assertEquals(listOf("Preserve this"), after.fields.single { it.key == "UNRECOGNIZED_CUSTOM" }.values)
        assertArrayEquals(png, AudioFileIO.read(file).tag.firstArtwork.binaryData)
        if (extension == "flac") assertTrue(after.fields.any { it.values.any { value -> value.contains("https://example.test/cover.jpg") } })
        assertFalse(after.fields.single { it.key == "VENDOR" }.editable)
    }

    @Test fun concurrentFileChangesAndInvalidRawKeysAreRejectedBeforeMutation() {
        val file = fixture("mp3")
        val baseline = AudioTags.read(file)
        file.appendBytes(byteArrayOf(4, 5, 6))
        val changedBytes = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) { AudioTags.edit(file, baseline, baseline.fields + AudioTagField("TXXX:Test", listOf("value"))) }
        assertArrayEquals(changedBytes, file.readBytes())
        val flac = fixture("flac")
        val before = flac.readBytes()
        val tags = AudioTags.read(flac)
        assertThrows(IllegalArgumentException::class.java) { AudioTags.edit(flac, tags, tags.fields + AudioTagField("BAD=KEY", listOf("value"))) }
        assertArrayEquals(before, flac.readBytes())
    }

    @Test fun everyUfidOwnerUsesTheSameReadOnlyBinaryRepresentation() {
        val file = fixture("mp3")
        val audio = AudioFileIO.read(file) as MP3File
        val tag = audio.getID3v2Tag()
        listOf("https://catalog.example/", "urn:any-vendor:catalog").forEach { owner ->
            tag.addField(tag.createFrame("UFID").apply { body = FrameBodyUFID(owner, "same-value".toByteArray()) })
        }
        audio.commit()
        val snapshot = AudioTags.read(file)
        val identifiers = snapshot.fields.filter { it.key.startsWith("UFID:") }
        assertEquals(2, identifiers.size)
        assertTrue(identifiers.none { it.editable })
        assertEquals(identifiers[0].values, identifiers[1].values)
        assertTrue(identifiers[0].values.single().contains("UTF-8: same-value"))
        assertEquals("TXXX:CATALOG_REFERENCE", TagNames.normalizeNewKey("CATALOG_REFERENCE", "ID3v2.4"))
        assertFalse(TagNames.suggestions("ID3v2.4").any { it.first.contains("catalog_reference", true) || it.second.contains("catalog_reference", true) })
    }

    @Test fun declaredId3EncodingsReadUnicodeWithoutChangingValidLatin1() {
        data class Case(val version: Int, val encoding: Int, val title: String, val charset: java.nio.charset.Charset)
        val cases = listOf(
            Case(3, 0, "Pastel à la mode", Charsets.ISO_8859_1),
            Case(3, 1, "SAKURAスキップ", Charsets.UTF_16),
            Case(4, 0, "Pastel à la mode", Charsets.ISO_8859_1),
            Case(4, 1, "SAKURAスキップ", Charsets.UTF_16),
            Case(4, 2, "SAKURAスキップ", Charsets.UTF_16BE),
            Case(4, 3, "SAKURAスキップ", Charsets.UTF_8),
        )
        cases.forEach { case ->
            val file = fixture("mp3")
            val source = AudioFileIO.read(file) as MP3File
            val encodedAudio = file.readBytes().copyOfRange((source.audioHeader as org.jaudiotagger.audio.mp3.MP3AudioHeader).mp3StartByte.toInt(), file.length().toInt())
            val payload = byteArrayOf(case.encoding.toByte()) + case.title.toByteArray(case.charset)
            fun size(value: Int, syncSafe: Boolean): ByteArray = if (syncSafe) byteArrayOf(
                ((value shr 21) and 127).toByte(), ((value shr 14) and 127).toByte(), ((value shr 7) and 127).toByte(), (value and 127).toByte())
                else java.nio.ByteBuffer.allocate(4).putInt(value).array()
            val frame = "TIT2".toByteArray() + size(payload.size, case.version == 4) + byteArrayOf(0, 0) + payload
            file.writeBytes("ID3".toByteArray() + byteArrayOf(case.version.toByte(), 0, 0) + size(frame.size, true) + frame + encodedAudio)
            val snapshot = AudioTags.read(file)
            assertEquals("ID3v2.${case.version}, encoding ${case.encoding}", case.title, snapshot.fields.single { it.key == "TIT2" }.values.single())
            assertEquals(case.title, snapshot.commonMetadata["Title"])
            assertEquals(case.title, MetadataText.display(snapshot.commonMetadata.getValue("Title")))
        }
    }

    @Test fun rawMojibakeRemainsInspectableAndUnrelatedEditsDoNotRewriteIt() {
        val file = fixture("mp3")
        val garbled = String("SAKURAスキップ".toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        val audio = AudioFileIO.read(file)
        audio.tag.setField(org.jaudiotagger.tag.FieldKey.TITLE, garbled)
        audio.commit()
        val before = AudioTags.read(file)
        assertEquals(garbled, before.fields.single { it.key == "TIT2" }.values.single())
        assertEquals("SAKURAスキップ", MetadataText.display(before.commonMetadata.getValue("Title")))
        val after = AudioTags.edit(file, before, before.fields + AudioTagField("TXXX:Any owner value", listOf("unchanged encoding")))
        assertEquals(garbled, after.fields.single { it.key == "TIT2" }.values.single())
        val updated = AudioTags.updatedTrack(file, Track("encoding", file.toURI().toString(), "Before", fileName = file.name))
        assertEquals("SAKURAスキップ", updated.title)
        assertEquals(garbled, AudioTags.read(file).fields.single { it.key == "TIT2" }.values.single())
    }

    @Test fun m4aEditsPreserveMediaCoverAndEveryValueOfFreeformFields() {
        val file = fixture("m4a")
        val baseline = AudioTags.read(file)
        assertTrue(baseline.canEdit)
        assertFalse(baseline.canEditArtwork)
        assertEquals("3/13", baseline.commonMetadata["Track"])
        assertEquals("1/3", baseline.commonMetadata["Disc"])
        assertEquals("©nam", TagNames.normalizeNewKey("Title", baseline.format))
        assertEquals("Track number", baseline.fields.single { it.key == "trkn" }.label)
        assertFalse(baseline.fields.single { it.key.startsWith("----:") }.editable)
        val encoded = AudioTags.audioFingerprint(file)
        val cover = AudioFileIO.read(file).tag.firstArtwork.binaryData
        // Read the original box independently. The tag library only exposes CAT-001.
        fun customBox(): ByteArray {
            val bytes = file.readBytes()
            val start = bytes.toString(Charsets.ISO_8859_1).indexOf("----") - 4
            val length = java.nio.ByteBuffer.wrap(bytes).getInt(start)
            return bytes.copyOfRange(start, start + length)
        }
        val custom = customBox()
        assertTrue(custom.toString(Charsets.UTF_8).contains("CAT-002"))
        val title = "星の歌".repeat(1000)
        val changes = mapOf("©nam" to title, "trkn" to "4/12", "disk" to "2")
        val edits = baseline.fields.map { field ->
            changes[field.key]?.let { field.copy(values = listOf(it)) } ?: field
        } + AudioTagField("©alb", listOf("New album"))
        val grown = AudioTags.edit(file, baseline, edits)
        assertEquals(title, grown.commonMetadata["Title"])
        assertEquals("New album", grown.commonMetadata["Album"])
        assertEquals("4/12", grown.commonMetadata["Track"])
        assertEquals("2", grown.commonMetadata["Disc"])
        val track = AudioTags.updatedTrack(file, Track("id", file.toURI().toString(), "Old", fileName = file.name))
        assertEquals(4, track.trackNumber)
        assertEquals(2, track.discNumber)
        val shorter = AudioTags.edit(file, grown, grown.fields.filterNot { it.key in setOf("©alb", "©nam") })
        assertFalse(shorter.fields.any { it.key in setOf("©alb", "©nam") })
        assertEquals("Original artist", shorter.commonMetadata["Artist"])
        assertArrayEquals(custom, customBox())
        assertArrayEquals(cover, AudioFileIO.read(file).tag.firstArtwork.binaryData)
        assertEquals(encoded, AudioTags.audioFingerprint(file))
    }

    @Test fun everySuggestedM4aFieldCanBeSavedAndReadBack() {
        val file = fixture("m4a")
        val before = AudioTags.read(file)
        val requested = TagNames.suggestions(before.format).map { (label, key) ->
            val value = if (key == "disk" || key == "trkn") "2/4" else "New $label · 星"
            AudioTagField(key, listOf(value))
        }
        val result = AudioTags.edit(file, before, requested)
        assertEquals(requested, result.fields.filter { it.editable })
    }

    @Test fun m4aRejectsUnsupportedOrAmbiguousChangesBeforeWriting() {
        val file = fixture("m4a")
        val snapshot = AudioTags.read(file)
        val invalid = listOf(
            AudioTagField("covr", listOf("replace")),
            AudioTagField("----:com.apple.iTunes:CATALOGNUMBER", listOf("replace")),
            AudioTagField("©nam", listOf("one", "two")),
            AudioTagField("trkn", listOf("2 of 4")),
            AudioTagField("disk", listOf("99999")),
            AudioTagField("abcd", listOf("text")),
        )
        invalid.forEach { field ->
            val requested = snapshot.fields.filterNot { it.key == field.key } + field
            assertThrows(IllegalArgumentException::class.java) { AudioTags.edit(file, snapshot, requested) }
            assertEquals(snapshot.sourceHash, AudioTags.hash(file))
        }
        // Two media regions cannot be verified by the single-track writer.
        file.appendBytes(byteArrayOf(0, 0, 0, 9) + "mdat".toByteArray() + byteArrayOf(0))
        assertFalse(AudioTags.read(file).canEdit)
    }

    private fun fixture(extension: String): File = directory.newFile("tone-${System.nanoTime()}.$extension").also { target ->
        requireNotNull(javaClass.getResourceAsStream("/tag-fixtures/tone.$extension")).use { input -> target.outputStream().use { input.copyTo(it) } }
    }
}
