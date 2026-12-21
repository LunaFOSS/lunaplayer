package com.lunaplayer.app.data

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Source properties, read for visible rows only; never decodes audio or indexes the library. */
data class AudioProperties(val sampleRate: Int = 0, val bitDepth: Int = 0, val bitrate: Int = 0) {
    fun badge(format: String): String {
        val rate = sampleRate.takeIf { it > 0 }?.let { (it / 1000.0).toString().removeSuffix(".0") }
        val precision = when { bitDepth > 0 -> bitDepth.toString(); bitrate > 0 -> (bitrate / 1000).toString(); else -> null }
        val values = listOfNotNull(rate, precision).joinToString("/")
        return if (values.isEmpty()) format else "$format ($values)"
    }

    fun description(format: String): String = buildList {
        add(format)
        if (sampleRate > 0) add("$sampleRate Hz")
        if (bitDepth > 0) add("$bitDepth bit") else if (bitrate > 0) add("${bitrate / 1000} kilobits per second")
    }.joinToString(", ")
}

class AudioPropertiesRepository(context: Context) {
    private val context = context.applicationContext
    private val memory = LruCache<String, AudioProperties>(8192)
    private val slots = Semaphore(2)
    private val locks = Array(16) { Mutex() }
    private val directory by lazy { File(this.context.cacheDir, "audio-properties-v1").apply { mkdirs() } }
    private var writes = 0
    private fun key(track: Track) = "${track.uri}:${track.size}:${track.dateAdded}"
    fun cached(track: Track): AudioProperties? = memory.get(key(track))

    suspend fun read(track: Track): AudioProperties = withContext(Dispatchers.IO) {
        val key = key(track)
        memory.get(key)?.let { return@withContext it }
        locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            memory.get(key)?.let { return@withLock it }
            slots.withPermit {
                val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
                val file = File(directory, hash)
                val saved = runCatching { file.readText().split(',').map(String::toInt).let { AudioProperties(it[0], it[1], it[2]) } }
                    .getOrNull()?.takeIf { it.sampleRate > 0 || it.bitDepth > 0 || it.bitrate > 0 }
                val properties = saved ?: inspect(track)
                ensureActive()
                if (properties.sampleRate > 0 || properties.bitDepth > 0 || properties.bitrate > 0) memory.put(key, properties)
                if (saved == null && (properties.sampleRate > 0 || properties.bitDepth > 0 || properties.bitrate > 0)) runCatching {
                    file.writeText("${properties.sampleRate},${properties.bitDepth},${properties.bitrate}")
                    if (++writes % 64 == 0) directory.listFiles()?.let { files ->
                        if (files.size > 8192) files.sortedBy(File::lastModified).take(files.size - 8192).forEach(File::delete)
                    }
                }
                properties
            }
        }
    }

    private fun inspect(track: Track): AudioProperties {
        val uri = Uri.parse(track.uri)
        // FLAC STREAMINFO describes source precision, unlike a decoder's PCM output depth.
        val flac = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val header = ByteArray(42)
                var read = 0
                while (read < header.size) { val count = input.read(header, read, header.size - read); if (count < 0) break; read += count }
                parseFlacProperties(header.take(read).toByteArray())
            }
        }.getOrNull()
        var rate = flac?.sampleRate ?: 0
        var bits = flac?.bitDepth ?: 0
        var bitrate = 0
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) continue
                fun integer(key: String) = runCatching { format.getInteger(key) }.getOrDefault(0)
                rate = rate.takeIf { it > 0 } ?: integer(MediaFormat.KEY_SAMPLE_RATE)
                bitrate = integer(MediaFormat.KEY_BIT_RATE)
                // Only raw PCM/lossless sources have a meaningful source bit depth.
                if (bits == 0 && format.getString(MediaFormat.KEY_MIME) in listOf("audio/raw", "audio/flac", "audio/alac")) {
                    bits = integer("bits-per-sample").takeIf { it in 8..64 } ?: if (format.getString(MediaFormat.KEY_MIME) == "audio/raw") {
                        when (integer(MediaFormat.KEY_PCM_ENCODING)) {
                            3 -> 8; 2 -> 16; 21, 0x20000000 -> 24; 4, 22, 0x30000000 -> 32; else -> 0
                        }
                    } else 0
                }
                break
            }
        } catch (_: Exception) { /* Format-only badge remains useful for unreadable providers. */ }
        finally { runCatching { extractor.release() } }
        if (bitrate == 0 && bits == 0) {
            val metadata = MediaMetadataRetriever()
            try {
                metadata.setDataSource(context, uri)
                bitrate = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            } catch (_: Exception) { /* Keep the source properties that were readable. */ }
            finally { runCatching { metadata.release() } }
        }
        return AudioProperties(rate, bits, bitrate)
    }
}

internal fun parseFlacProperties(header: ByteArray): AudioProperties? {
    if (header.size < 42 || String(header, 0, 4, Charsets.US_ASCII) != "fLaC" || header[4].toInt() and 0x7f != 0) return null
    fun byte(index: Int) = header[index].toInt() and 255
    if ((byte(5) shl 16 or (byte(6) shl 8) or byte(7)) != 34) return null
    val rate = byte(18) shl 12 or (byte(19) shl 4) or (byte(20) shr 4)
    val bits = ((byte(20) and 1) shl 4 or (byte(21) shr 4)) + 1
    return AudioProperties(sampleRate = rate, bitDepth = bits)
}
