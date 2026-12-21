package com.lunaplayer.app.data

import android.util.AtomicFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

data class CatalogPreview(val tracks: List<Track>, val totalCount: Int)

/** Binary streaming avoids a second giant JSON object tree when reopening a large catalog. */
internal class CatalogCache(directory: File, catalogName: String = "library-catalog-v2.bin", previewName: String? = "library-preview-v2.bin") {
    private val catalog = AtomicFile(File(directory, catalogName))
    private val preview = previewName?.let { AtomicFile(File(directory, it)) }
    val exists: Boolean get() = catalog.baseFile.exists() || File(catalog.baseFile.path + ".bak").exists()
    fun generation(): Long = readGeneration(source = false)
    fun sourceGeneration(): Long = readGeneration(source = true)

    fun read(): List<Track> = if (!exists) emptyList() else readFile(catalog).tracks
    fun readPreview(): CatalogPreview? = preview?.let { runCatching { readFile(it) }.getOrNull() }
    fun write(tracks: List<Track>, sourceGeneration: Long = 0) {
        val generation = UUID.randomUUID().mostSignificantBits
        writeFile(catalog, tracks, tracks.size, generation, sourceGeneration)
        preview?.let { writeFile(it, tracks.take(256), tracks.size, generation, sourceGeneration) }
    }

    private fun DataInputStream.checkHeader() {
        if (readInt() != MAGIC || readInt() != VERSION) throw IOException("Unsupported cached music catalog.")
    }

    private fun readGeneration(source: Boolean): Long {
        if (!exists) return 0
        return DataInputStream(BufferedInputStream(catalog.openRead(), 64)).use {
            it.checkHeader()
            val generation = it.readLong()
            if (source) it.readLong() else generation
        }
    }

    private fun readFile(file: AtomicFile): CatalogPreview = DataInputStream(BufferedInputStream(file.openRead(), 128 * 1024)).use { input ->
        input.checkHeader()
        input.readLong(); input.readLong() // Snapshot generation and the imported catalog generation it includes.
        val total = input.readInt()
        val count = input.readInt()
        if (count !in 0..2_000_000 || total < count) throw IOException("Invalid cached music catalog.")
        val commonStrings = HashMap<String, String>()
        fun text(shared: Boolean = false): String {
            val length = input.readInt()
            if (length !in 0..16_777_216) throw IOException("Invalid cached music metadata.")
            if (length == 0) return ""
            val bytes = ByteArray(length)
            input.readFully(bytes)
            val value = String(bytes, Charsets.UTF_8)
            return if (shared) commonStrings.getOrPut(value) { value } else value
        }
        val tracks = ArrayList<Track>(count)
        repeat(count) {
            val track = Track(id = text(), uri = text(), title = text(), artist = text(true), album = text(true),
                albumArtist = text(true), durationMs = input.readLong(), trackNumber = input.readInt(),
                discNumber = input.readInt(), year = input.readInt(), genre = text(true), composer = text(true),
                mimeType = text(true), fileName = text(), folder = text(true), size = input.readLong(),
                dateAdded = input.readLong(), artworkUri = text(true).ifEmpty { null },
                artworkRevision = input.readLong())
            if (track.isLocalAudio) tracks.add(track.withDisplayMetadata())
        }
        CatalogPreview(tracks, total - (count - tracks.size))
    }

    private fun writeFile(file: AtomicFile, tracks: List<Track>, totalCount: Int, generation: Long, sourceGeneration: Long) {
        val stream = file.startWrite()
        try {
            val output = DataOutputStream(BufferedOutputStream(stream, 128 * 1024))
            fun text(value: String) { val bytes = value.toByteArray(Charsets.UTF_8); output.writeInt(bytes.size); output.write(bytes) }
            output.writeInt(MAGIC); output.writeInt(VERSION); output.writeLong(generation); output.writeLong(sourceGeneration)
            output.writeInt(totalCount); output.writeInt(tracks.size)
            for (track in tracks) {
                text(track.id); text(track.uri); text(track.title); text(track.artist); text(track.album)
                text(track.albumArtist); output.writeLong(track.durationMs); output.writeInt(track.trackNumber)
                output.writeInt(track.discNumber); output.writeInt(track.year); text(track.genre); text(track.composer)
                text(track.mimeType); text(track.fileName); text(track.folder); output.writeLong(track.size)
                output.writeLong(track.dateAdded); text(track.artworkUri.orEmpty()); output.writeLong(track.artworkRevision)
            }
            output.flush()
            file.finishWrite(stream)
        } catch (error: Exception) { file.failWrite(stream); throw error }
    }

    private companion object { const val MAGIC = 0x4C554E41; const val VERSION = 3 }
}
