package com.lunaplayer.app.data

import org.jaudiotagger.audio.AudioFile
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.flac.metadatablock.MetadataBlockDataPicture
import org.jaudiotagger.audio.mp3.MP3AudioHeader
import org.jaudiotagger.audio.mp3.MP3File
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.TagField
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.TagTextField
import org.jaudiotagger.tag.flac.FlacTag
import org.jaudiotagger.tag.id3.*
import org.jaudiotagger.tag.id3.framebody.*
import org.jaudiotagger.tag.mp4.Mp4Tag
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTag
import org.jaudiotagger.tag.vorbiscomment.VorbisCommentTagField
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale

data class AudioTagField(val key: String, val values: List<String>, val editable: Boolean = true) {
    val label: String get() = TagNames.label(key)
}

data class AudioTagSnapshot(
    val format: String, val fields: List<AudioTagField>, val canEdit: Boolean,
    val sourceHash: String, val sourceSize: Long,
    val commonMetadata: Map<String, String> = emptyMap(),
) {
    val canEditArtwork: Boolean get() = canEdit && format != M4aTags.FORMAT
}

/** Validated, bounded image selected for a front-cover replacement. */
data class CoverImage(val bytes: ByteArray, val mimeType: String, val width: Int, val height: Int)

/** File-only tag operations. Android URI access and transactional recovery are in TagRepository. */
internal object AudioTags {
    init { TagOptionSingleton.getInstance().isAndroid = true }
    private val numberAndTotal = Regex("[0-9]+(?:/[0-9]+)?")

    fun read(file: File): AudioTagSnapshot {
        val audio = AudioFileIO.read(file)
        val tag = tag(audio)
        val m4a = if (tag is Mp4Tag && file.extension.equals("m4a", true)) {
            try { M4aTags.read(file) } catch (_: Exception) { null }
        } else null
        val editable = file.extension.lowercase(Locale.ROOT) in setOf("mp3", "flac", "ogg", "oga") &&
            (tag is ID3v23Tag || tag is ID3v24Tag || tag is FlacTag || tag is VorbisCommentTag)
        val format = when (tag) {
            is ID3v24Tag -> "ID3v2.4"
            is ID3v23Tag -> "ID3v2.3"
            is ID3v22Tag -> "ID3v2.2"
            is FlacTag -> "FLAC / Vorbis comments"
            is Mp4Tag -> if (file.extension.equals("m4a", true)) M4aTags.FORMAT else audio.audioHeader.format
            is VorbisCommentTag -> "Ogg Vorbis comments"
            else -> audio.audioHeader.format
        }
        val parsed = fields(tag)
        return AudioTagSnapshot(format, m4a?.fields(parsed) ?: parsed, editable || m4a != null,
            hash(file), file.length(), commonMetadata(tag))
    }

    /** Mutates only a staging copy. Every unchanged field and encoded audio packet is validated. */
    fun edit(file: File, baseline: AudioTagSnapshot, requested: List<AudioTagField>): AudioTagSnapshot {
        require(baseline.canEdit) { "This tag format is read-only." }
        require(hash(file) == baseline.sourceHash) { "The file changed after its tags were opened. Reopen track information before saving." }
        require(requested.map { it.key }.distinct().size == requested.size) { "Combine repeated values under the same field name." }
        val audio = AudioFileIO.read(file)
        val tag = tag(audio)
        val m4a = if (tag is Mp4Tag && file.extension.equals("m4a", true)) M4aTags.read(file) else null
        val parsed = fields(tag)
        val original = m4a?.fields(parsed) ?: parsed
        val previous = original.filter { it.editable }.associateBy { it.key }
        val next = requested.filter { it.editable }.associateBy { it.key }
        val protected = original.filterNot(AudioTagField::editable).mapTo(mutableSetOf(), AudioTagField::key)
        require(next.keys.none { it in protected }) {
            "Binary and structured fields cannot be replaced by text."
        }
        val changed = (previous.keys + next.keys).filter { previous[it]?.values != next[it]?.values }.toSet()
        if (changed.isEmpty()) return baseline
        changed.forEach { key ->
            val values = next[key]?.values.orEmpty()
            require(values.all { '\u0000' !in it && it.length <= 1_000_000 }) { "A tag value contains invalid or excessive text." }
        }
        if (m4a != null) {
            m4a.write(file, changed, next)
            val verified = read(file)
            verifyChanges(changed, next, verified.fields)
            return verified
        }
        val audioBefore = audioFingerprint(file, audio)
        val untouched = fieldFingerprints(tag, changed)
        changed.forEach { key ->
            val values = next[key]?.values.orEmpty()
            when (tag) {
                is AbstractID3v2Tag -> replaceId3(tag, key, values)
                is FlacTag -> replaceVorbis(tag.vorbisCommentTag, key, values)
                is VorbisCommentTag -> replaceVorbis(tag, key, values)
                else -> error("This tag format is read-only.")
            }
        }
        audio.tag = tag
        audio.commit()
        val verifiedAudio = AudioFileIO.read(file)
        val verifiedTag = tag(verifiedAudio)
        verifyChanges(changed, next, fields(verifiedTag))
        check(untouched == fieldFingerprints(verifiedTag, changed)) { "An unchanged tag could not be preserved; the original file was not changed." }
        check(audioBefore == audioFingerprint(file, verifiedAudio)) { "Encoded audio changed during tagging; the original file was not changed." }
        return read(file)
    }

    private fun verifyChanges(changed: Set<String>, next: Map<String, AudioTagField>, verified: List<AudioTagField>) {
        val actual = verified.filter { it.editable }.associateBy { it.key }
        changed.forEach { key ->
            check(actual[key]?.values.orEmpty() == next[key]?.values.orEmpty()) { "Tag verification failed for $key; the original file was not changed." }
        }
    }

    /** Replace only the first front cover, preserving every other image and raw field. */
    fun editArtwork(file: File, baseline: AudioTagSnapshot, cover: CoverImage): AudioTagSnapshot {
        require(baseline.canEditArtwork) { "Artwork editing is unavailable for this format." }
        require(hash(file) == baseline.sourceHash) { "The file changed. Reopen track information before saving." }
        require(cover.bytes.size in 1..(12 * 1024 * 1024) && cover.mimeType in setOf("image/jpeg", "image/png")) { "Choose a JPEG or PNG up to 12 MB." }
        require(cover.width in 1..8192 && cover.height in 1..8192 && cover.width.toLong() * cover.height <= 32_000_000) { "The image dimensions are too large." }
        val audio = AudioFileIO.read(file)
        val tag = tag(audio)
        val encoded = audioFingerprint(file, audio, includePictures = false)
        // Older Vorbis files store the primary cover in COVERART; keeping that field stale
        // would make older readers display it instead of the new METADATA_BLOCK_PICTURE.
        if (tag is VorbisCommentTag && tag.getFields("COVERART").isNotEmpty()) {
            val changed = setOf("COVERART", "COVERARTMIME")
            val protected = fieldFingerprints(tag, changed)
            val tails = changed.associateWith { key -> tag.getFields(key).drop(1).map { digest(it.rawContent) } }
            for ((key, value) in listOf("COVERART" to java.util.Base64.getEncoder().encodeToString(cover.bytes), "COVERARTMIME" to cover.mimeType)) {
                val remaining = tag.getFields(key).drop(1)
                tag.deleteField(key)
                tag.addField(VorbisCommentTagField(key, value)); remaining.forEach(tag::addField)
            }
            audio.tag = tag; audio.commit()
            val verified = AudioFileIO.read(file)
            val actual = tag(verified)
            check(protected == fieldFingerprints(actual, changed) && tails == changed.associateWith { key -> actual.getFields(key).drop(1).map { digest(it.rawContent) } }) {
                "An unchanged tag or image could not be preserved; the original file was not changed."
            }
            check(encoded == audioFingerprint(file, verified, includePictures = false)) { "Encoded audio changed; the original file was not changed." }
            check(actual.firstArtwork?.binaryData?.contentEquals(cover.bytes) == true) { "The new cover could not be verified; the original file was not changed." }
            return read(file)
        }
        val protectedFields = fieldFingerprints(tag, setOf("APIC", "METADATA_BLOCK_PICTURE"))
        val pictures = artworkFields(tag)
        val replace = pictures.indexOfFirst { pictureType(it) == 3 }
        val preserved = pictures.filterIndexed { index, _ -> index != replace }
        val preservedHashes = preserved.map { digest(it.rawContent) }
        val picture = MetadataBlockDataPicture(cover.bytes, 3, cover.mimeType, "", cover.width, cover.height, 24, 0)
        when (tag) {
            is AbstractID3v2Tag -> {
                val front = tag.createFrame("APIC").apply {
                    body = FrameBodyAPIC(if (tag is ID3v23Tag) 1.toByte() else 3.toByte(), cover.mimeType, 3.toByte(), "", cover.bytes)
                }
                tag.setFrame("APIC", listOf(front) + preserved)
            }
            is FlacTag -> { tag.images.clear(); tag.images.add(picture); preserved.forEach { tag.images.add(it as MetadataBlockDataPicture) } }
            is VorbisCommentTag -> {
                tag.deleteField("METADATA_BLOCK_PICTURE")
                tag.addField(VorbisCommentTagField("METADATA_BLOCK_PICTURE", java.util.Base64.getEncoder().encodeToString(picture.rawContent)))
                preserved.forEach(tag::addField)
            }
            else -> error("Artwork editing is unavailable for this format.")
        }
        audio.tag = tag
        audio.commit()
        val verified = AudioFileIO.read(file)
        val verifiedTag = tag(verified)
        check(protectedFields == fieldFingerprints(verifiedTag, setOf("APIC", "METADATA_BLOCK_PICTURE"))) { "An unchanged tag could not be preserved; the original file was not changed." }
        check(encoded == audioFingerprint(file, verified, includePictures = false)) { "Encoded audio changed; the original file was not changed." }
        val after = artworkFields(verifiedTag)
        check(after.size == preserved.size + 1 && preservedHashes == after.drop(1).map { digest(it.rawContent) }) { "Other artwork could not be preserved; the original file was not changed." }
        check(verifiedTag.firstArtwork?.binaryData?.contentEquals(cover.bytes) == true) { "The new cover could not be verified; the original file was not changed." }
        return read(file)
    }

    private fun artworkFields(tag: Tag): List<TagField> = when (tag) {
        is AbstractID3v2Tag -> tag.getFields("APIC")
        is FlacTag -> tag.images.toList()
        is VorbisCommentTag -> tag.getFields("METADATA_BLOCK_PICTURE")
        else -> emptyList()
    }

    private fun pictureType(field: TagField): Int = when (field) {
        is AbstractID3v2Frame -> (field.body as? FrameBodyAPIC)?.pictureType?.toInt() ?: -1
        is MetadataBlockDataPicture -> field.pictureType
        is VorbisCommentTagField -> runCatching {
            java.nio.ByteBuffer.wrap(java.util.Base64.getDecoder().decode(field.content)).int
        }.getOrDefault(-1)
        else -> -1
    }

    fun updatedTrack(file: File, original: Track): Track {
        val audio = AudioFileIO.read(file)
        val tag = tag(audio)
        fun value(key: FieldKey) = runCatching { tag.getAll(key).joinToString("; ") }.getOrDefault("")
        fun number(key: FieldKey) = value(key).substringBefore('/').toIntOrNull() ?: 0
        return original.copy(title = value(FieldKey.TITLE).ifBlank { original.fileName.substringBeforeLast('.') },
            artist = value(FieldKey.ARTIST).ifBlank { "Unknown artist" }, album = value(FieldKey.ALBUM).ifBlank { "Unknown album" },
            albumArtist = value(FieldKey.ALBUM_ARTIST), genre = value(FieldKey.GENRE), composer = value(FieldKey.COMPOSER),
            trackNumber = number(FieldKey.TRACK), discNumber = number(FieldKey.DISC_NO),
            year = value(FieldKey.YEAR).take(4).toIntOrNull() ?: 0, size = file.length()).withDisplayMetadata()
    }

    private fun tag(audio: AudioFile): Tag = if (audio is MP3File) audio.getID3v2Tag()
        ?: (audio.getID3v1Tag()?.let { ID3v24Tag(it) } ?: ID3v24Tag()).also { audio.tag = it }
        else audio.tagOrCreateAndSetDefault

    private fun fields(tag: Tag): List<AudioTagField> {
        val result = linkedMapOf<String, AudioTagField>()
        tag.fields.forEach { field ->
            val item = describe(field)
            val old = result[item.key]
            result[item.key] = if (old == null) item else old.copy(values = old.values + item.values)
        }
        if (tag is FlacTag) tag.artworkList.forEachIndexed { index, artwork ->
            val value = if (artwork.isLinked) "Linked artwork · ${artwork.imageUrl}"
                else "${artwork.mimeType} · ${artwork.binaryData?.size ?: 0} bytes · ${artwork.description}"
            result["PICTURE:${index + 1}"] = AudioTagField("PICTURE:${index + 1}", listOf(value), false)
        }
        return result.values.sortedWith(compareBy<AudioTagField> { TagNames.priority(it.key) }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.key })
    }

    private fun describe(field: TagField): AudioTagField {
        if (field is AbstractID3v2Frame) {
            val body = field.body
            return when (body) {
                is FrameBodyTXXX -> AudioTagField("TXXX:${body.description}", body.values)
                is AbstractFrameBodyTextInfo -> AudioTagField(field.id, body.values)
                // The display value omits the total and leading zeroes. Preserve the raw pair.
                is AbstractFrameBodyNumberTotal -> AudioTagField(field.id, listOf(body.text), numberAndTotal.matches(body.text))
                is FrameBodyCOMM -> AudioTagField("COMM:${body.language}:${body.description}", listOf(body.text))
                is FrameBodyUSLT -> AudioTagField("USLT:${body.language}:${body.description}", listOf(body.lyric))
                is FrameBodyWXXX -> AudioTagField("WXXX:${body.description}", listOf(body.urlLink))
                is AbstractFrameBodyUrlLink -> AudioTagField(field.id, listOf(body.urlLink))
                is FrameBodyUFID -> AudioTagField("UFID:${body.owner}", listOf(identifierDescription(body.uniqueIdentifier)), false)
                is FrameBodyAPIC -> AudioTagField(field.id, listOf("${body.mimeType} · ${body.imageData.size} bytes · ${body.description}"), false)
                else -> AudioTagField(field.id, listOf(if (field.isBinary) "Binary / structured field · ${field.rawContent.size} bytes" else field.content), false)
            }
        }
        if (field is TagTextField && !field.isBinary && field.id !in setOf("METADATA_BLOCK_PICTURE", "COVERART", "COVERARTMIME")) {
            return AudioTagField(field.id, listOf(field.content), field is VorbisCommentTagField && field.id != "VENDOR")
        }
        return AudioTagField(field.id, listOf("Binary / structured field · ${field.rawContent.size} bytes"), false)
    }

    private fun commonMetadata(tag: Tag): Map<String, String> = buildMap {
        listOf("Title" to FieldKey.TITLE, "Artist" to FieldKey.ARTIST, "Album" to FieldKey.ALBUM,
            "Album artist" to FieldKey.ALBUM_ARTIST, "Genre" to FieldKey.GENRE, "Composer" to FieldKey.COMPOSER,
            "Track" to FieldKey.TRACK, "Disc" to FieldKey.DISC_NO, "Year" to FieldKey.YEAR).forEach { (label, key) ->
            val value = runCatching { tag.getAll(key).filter(String::isNotBlank).joinToString("; ") }.getOrDefault("")
            if (value.isNotBlank()) {
                val totalKey = when (key) { FieldKey.TRACK -> FieldKey.TRACK_TOTAL; FieldKey.DISC_NO -> FieldKey.DISC_TOTAL; else -> null }
                val total = totalKey?.let { runCatching { tag.getFirst(it) }.getOrNull() }.orEmpty()
                put(label, if (total.isNotBlank() && '/' !in value) "$value/$total" else value)
            }
        }
    }

    private fun identifierDescription(bytes: ByteArray): String {
        val text = runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }
            .getOrNull()?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) }
        return buildString {
            append("Binary identifier · ${bytes.size} bytes")
            if (text != null) append("\nUTF-8: $text")
            append("\nHex: ")
            append(bytes.take(128).joinToString(" ") { "%02x".format(it) })
            if (bytes.size > 128) append(" …")
        }
    }

    private fun fieldFingerprints(tag: Tag, changed: Set<String>): Map<String, List<String>> {
        val hashes = linkedMapOf<String, MutableList<String>>()
        tag.fields.forEach { field ->
            val key = describe(field).key
            if (key !in changed) hashes.getOrPut(key) { mutableListOf() }.add(digest(field.rawContent))
        }
        return hashes.mapValues { it.value.sorted() }
    }

    private fun replaceVorbis(tag: VorbisCommentTag, key: String, values: List<String>) {
        require(key.isNotBlank() && key.all { it.code in 0x20..0x7d && it != '=' } && key == key.uppercase(Locale.ROOT)) {
            "Vorbis field names must be uppercase ASCII without '='."
        }
        require(key !in setOf("METADATA_BLOCK_PICTURE", "COVERART", "COVERARTMIME", "VENDOR")) { "This is a protected binary or vendor field." }
        tag.deleteField(key)
        values.forEach { tag.addField(VorbisCommentTagField(key, it)) }
    }

    private fun replaceId3(tag: AbstractID3v2Tag, key: String, values: List<String>) {
        val id = key.substringBefore(':')
        require(id.length == 4 && id.all { it in 'A'..'Z' || it in '0'..'9' }) { "Use a four-character ID3 frame, or TXXX:description for a custom field." }
        val remaining = tag.getFields(id).filter { describe(it).key != key }.toMutableList()
        if (values.isNotEmpty()) {
            val frame = tag.createFrame(id)
            val encoding = if (tag is ID3v23Tag) 1.toByte() else 3.toByte()
            val suffix = key.substringAfter(':', "")
            frame.body = when (id) {
                "TXXX" -> { require(suffix.isNotBlank()) { "Custom ID3 text requires a description." }; FrameBodyTXXX(encoding, suffix, values.joinToString("\u0000")) }
                "COMM", "USLT" -> {
                    require(values.size == 1) { "Comments and lyrics each have one text value." }
                    val language = suffix.substringBefore(':')
                    require(language.length == 3) { "Use a three-letter language, for example COMM:eng:description." }
                    val description = suffix.substringAfter(':', "")
                    if (id == "COMM") FrameBodyCOMM(encoding, language, description, values.single())
                    else FrameBodyUSLT(encoding, language, description, values.single())
                }
                "WXXX" -> { require(values.size == 1); FrameBodyWXXX(encoding, suffix, values.single()) }
                else -> frame.body.also { body ->
                    when (body) {
                        is AbstractFrameBodyTextInfo -> { body.textEncoding = encoding; body.text = values.joinToString("\u0000") }
                        is AbstractFrameBodyNumberTotal -> {
                            require(values.size == 1 && numberAndTotal.matches(values.single())) {
                                "Enter one number, optionally followed by a total such as 3/12."
                            }
                            body.text = values.single()
                        }
                        is AbstractFrameBodyUrlLink -> { require(values.size == 1); body.urlLink = values.single() }
                        else -> error("Use TXXX:description for a new custom text field. Binary or structured frames cannot be edited here.")
                    }
                }
            }
            remaining.add(frame)
        }
        if (remaining.isEmpty()) tag.removeFrame(id) else tag.setFrame(id, remaining)
    }

    /** Hash the encoded stream independently of editable tag blocks and page boundaries. */
    internal fun audioFingerprint(file: File, audio: AudioFile = AudioFileIO.read(file), includePictures: Boolean = true): String {
        if (file.extension.equals("m4a", true)) return M4aTags.read(file).fingerprint(file).hex()
        val digest = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file, "r").use { input ->
            when (file.extension.lowercase(Locale.ROOT)) {
                "mp3" -> input.seek((audio.audioHeader as MP3AudioHeader).mp3StartByte)
                "flac" -> {
                    check(input.readInt() == 0x664c6143) { "Invalid FLAC header." }
                    var last: Boolean
                    do {
                        val flags = input.readUnsignedByte(); last = flags and 0x80 != 0
                        val length = (input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                        val block = ByteArray(length); input.readFully(block)
                        // Every non-comment metadata block except padding is immutable, including artwork.
                        if (flags and 0x7f !in setOf(1, 4) && (includePictures || flags and 0x7f != 6)) { digest.update((flags and 0x7f).toByte()); digest.update(block) }
                    } while (!last)
                }
                "ogg", "oga" -> return oggFingerprint(input)
                else -> error("Audio preservation verification is unavailable for this format.")
            }
            val buffer = ByteArray(128 * 1024)
            while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
        }
        return digest.digest().hex()
    }

    private fun oggFingerprint(input: RandomAccessFile): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val packet = ByteArrayOutputStream()
        while (input.filePointer < input.length()) {
            val header = ByteArray(27); input.readFully(header)
            require(String(header, 0, 4, Charsets.US_ASCII) == "OggS") { "Invalid Ogg page." }
            val sizes = ByteArray(header[26].toInt() and 255); input.readFully(sizes)
            sizes.forEach { sizeByte ->
                val size = sizeByte.toInt() and 255
                val bytes = ByteArray(size); input.readFully(bytes); packet.write(bytes)
                require(packet.size() <= 64 * 1024 * 1024) { "An Ogg packet is too large to validate safely." }
                if (size < 255) {
                    val data = packet.toByteArray()
                    val comment = data.size >= 7 && data[0] == 3.toByte() && String(data, 1, 6, Charsets.US_ASCII) == "vorbis"
                    if (!comment) { hash.update(java.nio.ByteBuffer.allocate(4).putInt(data.size).array()); hash.update(data) }
                    packet.reset()
                }
            }
        }
        require(packet.size() == 0) { "Truncated Ogg packet." }
        return hash.digest().hex()
    }

    internal fun hash(file: File): String = file.inputStream().buffered(128 * 1024).use { input ->
        val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(128 * 1024)
        while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        digest.digest().hex()
    }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}

object TagNames {
    // Only container-standard aliases. Custom descriptions and names remain exact raw keys.
    private val standard = linkedMapOf("TITLE" to "TIT2", "ARTIST" to "TPE1", "ALBUM" to "TALB", "ALBUMARTIST" to "TPE2",
        "DATE" to "TDRC", "GENRE" to "TCON", "COMPOSER" to "TCOM", "TRACKNUMBER" to "TRCK", "DISCNUMBER" to "TPOS",
        "ARTISTSORT" to "TSOP", "ALBUMSORT" to "TSOA", "ALBUMARTISTSORT" to "TSO2", "TITLESORT" to "TSOT",
        "CONDUCTOR" to "TPE3", "LYRICIST" to "TEXT", "ISRC" to "TSRC", "COPYRIGHT" to "TCOP", "LABEL" to "TPUB", "BPM" to "TBPM")
    private val labels = mapOf("TITLE" to "Title", "ARTIST" to "Artist", "ALBUM" to "Album", "ALBUMARTIST" to "Album artist",
        "DATE" to "Date", "GENRE" to "Genre", "COMPOSER" to "Composer", "TRACKNUMBER" to "Track number", "DISCNUMBER" to "Disc number")
    fun label(key: String): String = M4aTags.names.entries.find { it.value == key }?.key ?: labels[key] ?: standard.entries.find { it.value == key }?.key?.let { labels[it] }
        ?: when { key == "TYER" -> "Year"; key.startsWith("TXXX:") -> key.removePrefix("TXXX:"); else -> key }
    fun priority(key: String): Int = M4aTags.names.values.indexOf(key).takeIf { it >= 0 }
        ?: standard.entries.indexOfFirst { it.key == key || it.value == key }.takeIf { it >= 0 } ?: 100
    fun suggestions(format: String): List<Pair<String, String>> = if (format == M4aTags.FORMAT) M4aTags.names.toList() else standard.entries.map { (key, frame) ->
        (labels[key] ?: key.lowercase().replaceFirstChar(Char::uppercase)) to if (format.startsWith("ID3")) {
            if (format == "ID3v2.3" && frame == "TDRC") "TYER" else frame
        } else key
    }
    fun normalizeNewKey(key: String, format: String): String {
        val text = key.trim()
        require(text.isNotEmpty() && '\u0000' !in text) { "Enter a valid field name." }
        if (format == M4aTags.FORMAT) {
            return M4aTags.names.entries.find { it.key.replace(" ", "").equals(text.replace(" ", ""), true) || it.value == text }?.value
                ?: throw IllegalArgumentException("Choose a supported M4A field.")
        }
        return if (format.startsWith("ID3")) {
            standard[text.uppercase(Locale.ROOT)]?.let { if (format == "ID3v2.3" && it == "TDRC") "TYER" else it }
                ?: if (text.contains(':') || text.matches(Regex("[A-Z0-9]{4}"))) text else "TXXX:$text"
        } else text.uppercase(Locale.ROOT)
    }
}
