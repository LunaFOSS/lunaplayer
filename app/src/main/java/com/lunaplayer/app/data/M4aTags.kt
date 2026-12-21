package com.lunaplayer.app.data

import org.jaudiotagger.audio.mp4.Mp4AtomTree
import org.jaudiotagger.audio.mp4.Mp4TagWriter
import org.jaudiotagger.audio.mp4.atom.Mp4BoxHeader
import org.jaudiotagger.tag.TagField
import org.jaudiotagger.tag.mp4.Mp4Tag
import org.jaudiotagger.tag.mp4.field.Mp4DiscNoField
import org.jaudiotagger.tag.mp4.field.Mp4TagRawBinaryField
import org.jaudiotagger.tag.mp4.field.Mp4TagTextField
import org.jaudiotagger.tag.mp4.field.Mp4TrackField
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * A parsed iTunes freeform field can expose only the first of several data boxes.
 * Copy untouched ilst children verbatim in their original order to preserve every value.
 */
internal class M4aTags private constructor(
    private val items: List<Mp4TagRawBinaryField>,
    private val media: Mp4BoxHeader,
    private val trackHash: ByteArray,
) {
    private val byId = items.groupBy { it.id }

    /** Only one unlocalized UTF-8 value or a conventional track/disc pair can be replaced. */
    private fun editable(key: String): Boolean {
        if (key !in names.values || (key == "©gen" && "gnre" in byId)) return false
        val existing = byId[key] ?: return true
        val data = existing.singleOrNull()?.data ?: return false
        val box = ByteBuffer.wrap(data)
        if (data.size < 16 || box.int != data.size || box.int != DATA) return false
        val type = box.int
        if (box.int != 0) return false
        if (key != "trkn" && key != "disk") return type == 1
        return type == 0 && (box.remaining() == 6 || box.remaining() == 8) && box.short.toInt() == 0 &&
            box.short > 0 && box.short >= 0 && (!box.hasRemaining() || box.short.toInt() == 0)
    }

    fun fields(parsed: List<AudioTagField>): List<AudioTagField> = parsed.map { field ->
        field.copy(editable = field.key in byId && editable(field.key) && field.values.size == 1)
    }

    fun fingerprint(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(trackHash)
        RandomAccessFile(file, "r").use { input ->
            input.seek(media.filePos + Mp4BoxHeader.HEADER_LENGTH)
            val buffer = ByteArray(128 * 1024)
            var remaining = media.dataLength
            while (remaining > 0) {
                val size = minOf(remaining, buffer.size)
                input.readFully(buffer, 0, size)
                digest.update(buffer, 0, size)
                remaining -= size
            }
        }
        return digest.digest()
    }

    fun write(file: File, changed: Set<String>, next: Map<String, AudioTagField>) {
        val replacements = changed.associateWith { key ->
            require(editable(key)) { "This M4A field is read-only." }
            val values = next[key]?.values.orEmpty()
            require(values.size <= 1) { "Use one value per M4A field." }
            values.singleOrNull()?.let { replacement(key, it) }
        }
        val ordered = mutableListOf<TagField>()
        items.forEach { item ->
            if (item.id !in changed) ordered.add(item)
            else replacements[item.id]?.let(ordered::add)
        }
        replacements.forEach { (key, field) -> if (key !in byId && field != null) ordered.add(field) }
        // Mp4Tag.addField groups repeated IDs, including unrelated freeform fields.
        val tag = object : Mp4Tag() {
            override fun getFields(): MutableIterator<TagField> = ordered.iterator()
        }
        val before = fingerprint(file)
        Mp4TagWriter("m4a").write(tag, file.toPath())
        val result = read(file)
        check(before.contentEquals(result.fingerprint(file))) {
            "M4A audio or chunk offsets changed. The original file was not changed."
        }
        val saved = result.items
        check(saved.size == ordered.size && saved.indices.all { saved[it].rawContent.contentEquals(ordered[it].rawContent) }) {
            "M4A metadata could not be preserved. The original file was not changed."
        }
    }

    private fun replacement(key: String, value: String): TagField {
        if (key != "trkn" && key != "disk") return Mp4TagTextField(key, value)
        val parts = value.split('/')
        fun validNumber(text: String): Boolean {
            val number = text.toShortOrNull() ?: return false
            return number > 0 && text == number.toString()
        }
        require(parts.size in 1..2 && parts.all(::validNumber)) {
            "Enter a number from 1 to 32767, optionally followed by a total such as 3/12."
        }
        return if (key == "trkn") Mp4TrackField(value) else Mp4DiscNoField(value)
    }

    companion object {
        const val FORMAT = "M4A / iTunes"
        private const val DATA = 0x64617461 // data
        val names: Map<String, String> = linkedMapOf(
            "Title" to "©nam", "Artist" to "©ART", "Album" to "©alb", "Album artist" to "aART",
            "Date" to "©day", "Genre" to "©gen", "Composer" to "©wrt", "Track number" to "trkn",
            "Disc number" to "disk", "Comment" to "©cmt", "Lyrics" to "©lyr", "Grouping" to "©grp",
            "Copyright" to "cprt", "Artist sort" to "soar", "Album sort" to "soal",
            "Album artist sort" to "soaa", "Title sort" to "sonm", "Composer sort" to "soco",
        )

        /**
         * Verify the track header, codec and sample tables too. Growing metadata can move mdat,
         * so normalize stco in the in-memory track buffer before hashing it.
         */
        private fun trackHash(track: ByteBuffer, offsets: ByteBuffer, media: Mp4BoxHeader): ByteArray {
            require(offsets.int == 0)
            val count = offsets.int
            require(count > 0 && count.toLong() * 4 == offsets.remaining().toLong())
            val start = media.filePos + Mp4BoxHeader.HEADER_LENGTH
            while (offsets.hasRemaining()) {
                val offset = offsets.getInt(offsets.position()) - start
                require(offset in 0L until media.dataLength.toLong()) { "Invalid M4A audio offset." }
                offsets.putInt(offset.toInt())
            }
            return MessageDigest.getInstance("SHA-256").apply { update(track) }.digest()
        }

        // The writer consumes adjacent padding, or grows a trailing moov in place. Do not
        // allow other top-level metadata to be overwritten on a size-changing edit.
        private fun checkLayout(file: File) = RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            require(length <= Int.MAX_VALUE)
            var movie = false
            var media = false
            val id = ByteArray(4)
            while (input.filePointer < length) {
                val start = input.filePointer
                val size = input.readInt()
                require(size >= 8 && start + size <= length)
                input.readFully(id)
                when (String(id, Charsets.US_ASCII)) {
                    "ftyp" -> require(start == 0L)
                    "moov" -> {
                        require(!movie && size <= 32 * 1024 * 1024)
                        require(!media || start + size == length)
                        movie = true
                    }
                    "mdat" -> {
                        require(!media)
                        media = true
                    }
                    "free" -> require(size <= 32 * 1024 * 1024)
                    "wide" -> require(!movie && size == 8)
                    else -> error("Unsupported M4A layout.")
                }
                input.seek(start + size)
            }
            require(movie && media)
        }

        fun read(file: File): M4aTags {
            checkLayout(file)
            val tree = file.inputStream().use { Mp4AtomTree(it.channel) }
            require(tree.trakNodes.size == 1 && tree.stcoNodes.size == 1 && tree.ilstNode != null)
            require(tree.ilstNode.parent === tree.metaNode && tree.metaNode.parent === tree.udtaNode &&
                tree.udtaNode.parent === tree.moovNode)
            // The library can turn a separate Nero tags box into padding when ilst grows.
            require(tree.tagsNode == null)
            fun payload(header: Mp4BoxHeader): ByteBuffer {
                // The moov buffer omits its own header. Child positions include theirs.
                val start = (header.filePos - tree.moovHeader.filePos).toInt()
                val buffer = tree.moovBuffer.duplicate()
                buffer.clear()
                buffer.position(start)
                buffer.limit(start + header.dataLength)
                return buffer.slice()
            }
            val track = tree.getBoxHeader(tree.trakNodes.single())
            val stco = tree.getBoxHeader(tree.stcoNodes.single())
            require(stco.filePos > track.filePos && stco.fileEndPos <= track.fileEndPos)
            val media = tree.getBoxHeader(tree.mdatNode)
            val metadata = payload(tree.getBoxHeader(tree.ilstNode))
            val items = mutableListOf<Mp4TagRawBinaryField>()
            while (metadata.hasRemaining()) {
                val header = Mp4BoxHeader(metadata)
                require(header.dataLength in 0..metadata.remaining() && items.size < 16384)
                items.add(Mp4TagRawBinaryField(header, metadata))
            }
            return M4aTags(items, media, trackHash(payload(track), payload(stco), media))
        }
    }
}
