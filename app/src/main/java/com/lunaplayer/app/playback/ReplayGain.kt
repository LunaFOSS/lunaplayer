package com.lunaplayer.app.playback

import android.content.Context
import android.net.Uri
import com.lunaplayer.app.data.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale
import kotlin.math.log10
import kotlin.math.min

enum class ReplayGainMode { Off, Track, Album, Smart }

data class ReplayGainSettings(
    val mode: ReplayGainMode = ReplayGainMode.Off,
    val preampDb: Float = 0f,
    val noTagsPreampDb: Float = 0f,
    val preventClipping: Boolean = true,
) {
    fun sanitized() = copy(preampDb = preampDb.safePreamp(), noTagsPreampDb = noTagsPreampDb.safePreamp())
    private fun Float.safePreamp() = if (isFinite()) coerceIn(-24f, 24f) else 0f
}

data class ReplayGainTags(
    val trackGainDb: Float? = null,
    val albumGainDb: Float? = null,
    val trackPeak: Float? = null,
    val albumPeak: Float? = null,
)

enum class ReplayGainSource { Off, Track, Album, Untagged }

data class ReplayGainResult(
    val gainDb: Float,
    val source: ReplayGainSource,
    val clippingLimited: Boolean,
)

/** Pure selection policy. Peak protection predicts only the ReplayGain stage: subsequent EQ,
 * mixing and other DSP still need their own headroom/limiter. No peak is measured during playback. */
object ReplayGainPolicy {
    fun resolve(tags: ReplayGainTags?, settings: ReplayGainSettings, shuffle: Boolean): ReplayGainResult {
        val config = settings.sanitized()
        if (config.mode == ReplayGainMode.Off) return ReplayGainResult(0f, ReplayGainSource.Off, false)
        val album = config.mode == ReplayGainMode.Album || (config.mode == ReplayGainMode.Smart && !shuffle)
        val albumGain = tags?.albumGainDb?.takeIf { it.isFinite() }
        val trackGain = tags?.trackGainDb?.takeIf { it.isFinite() }
        val source = when {
            album && albumGain != null -> ReplayGainSource.Album
            trackGain != null -> ReplayGainSource.Track
            else -> ReplayGainSource.Untagged
        }
        val taggedGain = when (source) {
            ReplayGainSource.Album -> albumGain
            ReplayGainSource.Track -> trackGain
            else -> null
        }
        fun Float?.peak() = this?.takeIf { it.isFinite() && it > 0f }
        val peak = if (source == ReplayGainSource.Album) tags?.albumPeak.peak() ?: tags?.trackPeak.peak()
            else tags?.trackPeak.peak()
        val requested = ((taggedGain?.plus(config.preampDb)) ?: config.noTagsPreampDb).coerceIn(-120f, 60f)
        val applied = if (config.preventClipping && peak != null)
            min(requested.toDouble(), -20.0 * log10(peak.toDouble())).toFloat() else requested
        return ReplayGainResult(applied, source, applied < requested - .0001f)
    }
}

/** Accepts native field names and generic inspector keys such as TXXX:REPLAYGAIN_TRACK_GAIN.
 * Standard ReplayGain values win when both conventions are present. RFC 7845 R128 gains are
 * signed Q7.8 dB relative to -23 LUFS; +5 dB converts them to ReplayGain 2's -18 LUFS target.
 * Opus's mandatory decoder/header output gain is deliberately not applied again here.
 * https://www.rfc-editor.org/rfc/rfc7845.html#section-5.2.1
 * https://wiki.hydrogenaudio.org/index.php?title=Revised_ReplayGain_specification */
object ReplayGainParser {
    internal val keys = setOf("REPLAYGAIN_TRACK_GAIN", "REPLAYGAIN_ALBUM_GAIN", "REPLAYGAIN_TRACK_PEAK",
        "REPLAYGAIN_ALBUM_PEAK", "R128_TRACK_GAIN", "R128_ALBUM_GAIN")
    private val decimal = Regex("^[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)(?:[eE][+-]?[0-9]+)?$")
    internal fun key(value: String) = value.substringAfterLast(':').trim().uppercase(Locale.ROOT)
    internal fun accepts(value: String) = key(value) in keys

    fun parse(fields: Iterable<Pair<String, String>>): ReplayGainTags {
        val values = fields.groupBy({ key(it.first) }, { it.second })
        fun number(key: String, gain: Boolean = false, positive: Boolean = false): Float? = values[key]?.firstNotNullOfOrNull { raw ->
            val text = raw.trim().trimEnd('\u0000').trim().let {
                if (gain && it.endsWith("db", ignoreCase = true)) it.dropLast(2).trim() else it
            }
            text.takeIf { decimal.matches(it) }?.replace(',', '.')?.toFloatOrNull()?.takeIf { it.isFinite() && (!positive || it > 0f) }
        }
        fun r128(key: String): Float? = values[key]?.firstNotNullOfOrNull { value ->
            value.trim().toIntOrNull()?.takeIf { it in -32768..32767 }?.let { it / 256f + 5f }
        }
        return ReplayGainTags(
            number("REPLAYGAIN_TRACK_GAIN", true) ?: r128("R128_TRACK_GAIN"),
            number("REPLAYGAIN_ALBUM_GAIN", true) ?: r128("R128_ALBUM_GAIN"),
            number("REPLAYGAIN_TRACK_PEAK", positive = true),
            number("REPLAYGAIN_ALBUM_PEAK", positive = true),
        )
    }
}

/** Cache hits and scheduling are memory-only. A single IO worker reads bounded metadata blocks;
 * it never copies an audio file, hashes audio, decodes PCM, or walks through its audio payload. */
class ReplayGainRepository(context: Context) {
    private val cache = shared(context.applicationContext)
    fun cached(track: Track): ReplayGainTags? = cache.cached(track)
    suspend fun load(track: Track): ReplayGainTags = cache.load(track)
    fun prefetch(tracks: List<Track>) = cache.prefetch(tracks)
    fun invalidate(uri: String) = cache.invalidate(uri)

    companion object {
        @Volatile private var instance: ReplayGainCache? = null
        private fun shared(app: Context): ReplayGainCache = instance ?: synchronized(this) {
            instance ?: ReplayGainCache { track ->
                val uri = Uri.parse(track.uri)
                if (uri.scheme == "file") ReplayGainMetadata.read(File(requireNotNull(uri.path)))
                else app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                    asset.createInputStream().use { input ->
                        val length = if (asset.declaredLength >= 0) asset.declaredLength
                            else input.channel.size() - asset.startOffset
                        ReplayGainMetadata.read(input.channel, asset.startOffset, length)
                    }
                } ?: ReplayGainTags()
            }.also { instance = it }
        }
    }
}

/** Bounded LRU plus a bounded request queue. New foreground requests replace stale queued work;
 * repeated near-next prefetches share requests. Invalidation also rejects in-flight old results. */
internal class ReplayGainCache(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val capacity: Int = 512,
    private val reader: (Track) -> ReplayGainTags,
) : AutoCloseable {
    private data class Key(val uri: String, val size: Long, val added: Long)
    private class Request(val key: Key, val track: Track) {
        val result = CompletableDeferred<ReplayGainTags>()
        var valid = true
        var started = false
        var job: Job? = null
    }
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val cached = LinkedHashMap<Key, ReplayGainTags>(32, .75f, true)
    private val pending = LinkedHashMap<Key, Request>()
    private fun key(track: Track) = Key(track.uri, track.size, track.dateAdded)
    fun cached(track: Track): ReplayGainTags? = synchronized(lock) { cached[key(track)] }
    suspend fun load(track: Track): ReplayGainTags = request(track, true)!!.await()
    fun prefetch(tracks: List<Track>) { tracks.take(4).forEach { request(it, false) } }
    fun invalidate(uri: String) = synchronized(lock) {
        cached.keys.removeAll { it.uri == uri }
        pending.values.filter { it.key.uri == uri }.forEach { discard(it) }
    }

    private fun discard(request: Request) {
        request.valid = false
        pending.remove(request.key)
        request.result.complete(ReplayGainTags())
        request.job?.cancel()
    }

    private fun request(track: Track, foreground: Boolean): CompletableDeferred<ReplayGainTags>? = synchronized(lock) {
        val key = key(track)
        cached[key]?.let { return@synchronized CompletableDeferred(it) }
        pending[key]?.let { return@synchronized it.result }
        if (pending.size >= 16) {
            if (!foreground) return@synchronized null
            pending.values.firstOrNull { !it.started }?.let(::discard)
                ?: return@synchronized CompletableDeferred(ReplayGainTags())
        }
        val entry = Request(key, track)
        pending[key] = entry
        entry.job = scope.launch {
            synchronized(lock) { entry.started = true }
            val tags = try { reader(track) } catch (_: Exception) { ReplayGainTags() }
            synchronized(lock) {
                if (entry.valid) {
                    cached[key] = tags
                    while (cached.size > capacity.coerceAtLeast(1)) cached.remove(cached.keys.first())
                    pending.remove(key)
                    entry.result.complete(tags)
                }
            }
        }
        entry.result
    }

    override fun close() { synchronized(lock) { pending.values.toList().forEach(::discard) }; scope.cancel() }
}

/** Random-access metadata reader for ID3v2, FLAC/Vorbis, Ogg Vorbis/Opus, MP4 freeform and APEv2.
 * WAV/AIFF ID3 chunks and WMA extended text descriptors are also recognized. Unknown, oversized,
 * encrypted, or non-seekable metadata falls back to untagged playback. Audio/picture blocks are
 * skipped by their declared lengths. Every parse has an aggregate 2 MiB / 16k read-call budget. */
internal object ReplayGainMetadata {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_VALUE = 4096
    private const val MAX_ITEMS = 4096

    fun read(file: File): ReplayGainTags = RandomAccessFile(file, "r").use { read(it.channel, 0, it.length()) }
    fun read(channel: FileChannel, start: Long, length: Long): ReplayGainTags =
        read(BoundedSource(length) { offset, count ->
            val buffer = ByteBuffer.allocate(count)
            var read = 0
            while (buffer.hasRemaining()) {
                val amount = channel.read(buffer, start + offset + read)
                if (amount <= 0) throw IOException("Incomplete metadata")
                read += amount
            }
            buffer.array()
        })

    internal fun read(source: BoundedSource): ReplayGainTags {
        val fields = mutableListOf<Pair<String, String>>()
        try {
            if (source.length < 4) return ReplayGainTags()
            var start = 0L
            val header = source.bytes(0, min(16L, source.length).toInt())
            if (header.text(0, 3) == "ID3") start = id3(source, 0, source.length, fields)
            if (start + 4 <= source.length) {
                val format = source.bytes(start, min(16L, source.length - start).toInt())
                when {
                    format.text(0, 4) == "fLaC" -> flac(source, start, fields)
                    format.text(0, 4) == "OggS" -> ogg(source, start, fields)
                    format.text(0, 4) in setOf("RIFF", "FORM") -> chunks(source, start, format.text(0, 4) == "RIFF", fields)
                    format.text(4, 4) in setOf("ftyp", "moov", "free", "wide") -> atoms(source, start, source.length, fields, 0)
                    format.contentEquals(ASF_HEADER) -> asf(source, fields)
                }
            }
            ape(source, fields)
        } catch (_: IOException) { /* Preserve any complete tags preceding a malformed block. */ }
        return ReplayGainParser.parse(fields)
    }

    internal class BoundedSource(val length: Long, private val readAt: (Long, Int) -> ByteArray) {
        var bytesRead = 0; private set
        private var calls = 0
        fun bytes(at: Long, count: Int): ByteArray {
            if (at < 0 || count < 0 || at > length - count || count > MAX_BYTES - bytesRead || ++calls > 16_384)
                throw IOException("Metadata exceeds bounded read limits")
            bytesRead += count
            return readAt(at, count).also { if (it.size != count) throw IOException("Incomplete metadata") }
        }
    }

    private fun id3(source: BoundedSource, at: Long, boundary: Long, fields: MutableList<Pair<String, String>>): Long {
        val header = source.bytes(at, 10)
        if (header.text(0, 3) != "ID3") return at
        val version = header.u8(3)
        val flags = header.u8(5)
        val size = header.sync(6)
        val end = at + 10 + size
        if (end > boundary || version !in 2..4 || (version == 2 && flags and 0x40 != 0)) return end
        if (version < 4 && flags and 0x80 != 0) {
            if (size <= MAX_BYTES / 2) {
                val body = unsync(source.bytes(at + 10, size))
                val bodySource = BoundedSource(body.size.toLong()) { offset, count -> body.copyOfRange(offset.toInt(), offset.toInt() + count) }
                id3Frames(bodySource, 0, body.size.toLong(), version, flags and 0x7f, fields)
            }
        } else id3Frames(source, at + 10, end, version, flags, fields)
        return end + if (version == 4 && flags and 0x10 != 0) 10 else 0
    }

    private fun id3Frames(source: BoundedSource, start: Long, end: Long, version: Int, flags: Int,
        fields: MutableList<Pair<String, String>>) {
        var at = start
        if (version > 2 && flags and 0x40 != 0) {
            val size = source.bytes(at, 4).let { if (version == 4) it.sync(0).toLong() else it.be32(0) + 4 }
            if (size < 4 || size > end - at) return
            at += size
        }
        val headerSize = if (version == 2) 6 else 10
        repeat(MAX_ITEMS) {
            if (at + headerSize > end) return
            val header = source.bytes(at, headerSize)
            val name = header.text(0, if (version == 2) 3 else 4)
            if (name.all { it == '\u0000' }) return
            val size = when (version) { 2 -> header.be24(3).toLong(); 4 -> header.sync(4).toLong(); else -> header.be32(4) }
            if (size <= 0 || size > end - at - headerSize) return
            val frameFlags = if (version == 2) 0 else header.u8(9)
            val unsupported = if (version == 3) frameFlags and 0xc0 != 0 else frameFlags and 0x0c != 0
            if ((name == "TXXX" || name == "TXX") && !unsupported && size <= MAX_VALUE) {
                var data = source.bytes(at + headerSize, size.toInt())
                if (version == 4 && (frameFlags and 2 != 0 || flags and 0x80 != 0)) data = unsync(data)
                val prefix = (if (version == 3 && frameFlags and 0x20 != 0 || version == 4 && frameFlags and 0x40 != 0) 1 else 0) +
                    (if (version == 4 && frameFlags and 1 != 0) 4 else 0)
                if (prefix < data.size) textFrame(data.copyOfRange(prefix, data.size))?.let { fields.add(it) }
            }
            at += headerSize + size
        }
    }

    private fun textFrame(data: ByteArray): Pair<String, String>? {
        if (data.size < 3) return null
        val encoding = data.u8(0)
        val step = if (encoding == 1 || encoding == 2) 2 else 1
        val charset = when (encoding) { 0 -> Charsets.ISO_8859_1; 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> return null }
        var end = 1
        while (end + step <= data.size) {
            if (data[end] == 0.toByte() && (step == 1 || data[end + 1] == 0.toByte())) break
            end += step
        }
        if (end + step > data.size) return null
        val name = String(data, 1, end - 1, charset).trim('\u0000', '\uFEFF')
        if (!ReplayGainParser.accepts(name)) return null
        // ID3 UTF-16 strings may reuse the description's byte order without a second BOM.
        val valueCharset = if (encoding == 1 && data.size > 2 && data.u8(1) == 0xff && data.u8(2) == 0xfe)
            Charsets.UTF_16LE else charset
        val value = String(data, end + step, data.size - end - step, valueCharset).trim('\u0000', '\uFEFF')
        return name to value
    }

    private fun unsync(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size)
        var at = 0
        while (at < data.size) {
            val value = data[at++]
            out.write(value.toInt())
            if (value == 0xff.toByte() && at < data.size && data[at] == 0.toByte()) at++
        }
        return out.toByteArray()
    }

    private fun flac(source: BoundedSource, start: Long, fields: MutableList<Pair<String, String>>) {
        var at = start + 4
        repeat(MAX_ITEMS) {
            val header = source.bytes(at, 4)
            val size = header.be24(1)
            if (size > source.length - at - 4) return
            if (header.u8(0) and 0x7f == 4) comments(source, at + 4, at + 4 + size, fields)
            at += 4 + size
            if (header.u8(0) and 0x80 != 0) return
        }
    }

    private fun comments(source: BoundedSource, start: Long, end: Long, fields: MutableList<Pair<String, String>>) {
        if (start + 8 > end) return
        val vendor = source.bytes(start, 4).le32(0)
        var at = start + 4 + vendor
        if (at + 4 > end) return
        val count = source.bytes(at, 4).le32(0).coerceAtMost(MAX_ITEMS.toLong()).toInt()
        at += 4
        repeat(count) {
            if (at + 4 > end) return
            val size = source.bytes(at, 4).le32(0)
            at += 4
            if (size > end - at) return
            if (size <= MAX_VALUE) {
                val field = String(source.bytes(at, size.toInt()), Charsets.UTF_8)
                val split = field.indexOf('=')
                if (split > 0 && ReplayGainParser.accepts(field.substring(0, split)))
                    fields.add(field.substring(0, split) to field.substring(split + 1))
            }
            at += size
        }
    }

    private fun ogg(source: BoundedSource, start: Long, fields: MutableList<Pair<String, String>>) {
        var at = start
        var serial: Long? = null
        var codec = ""
        var packets = 0
        val packet = ByteArrayOutputStream()
        repeat(128) {
            val page = source.bytes(at, 27)
            if (page.text(0, 4) != "OggS" || page.u8(4) != 0) return
            val currentSerial = page.le32(14)
            if (serial == null) serial = currentSerial
            if (serial != currentSerial) return
            val lacing = source.bytes(at + 27, page.u8(26))
            at += 27 + lacing.size
            for (segment in lacing) {
                val size = segment.toInt() and 0xff
                if (packet.size() + size > MAX_BYTES / 2) return
                packet.write(source.bytes(at, size)); at += size
                if (size < 255) {
                    val data = packet.toByteArray(); packet.reset()
                    if (packets++ == 0) {
                        codec = when {
                            data.text(0, 8) == "OpusHead" -> "opus"
                            data.u8OrNull(0) == 1 && data.text(1, 6) == "vorbis" -> "vorbis"
                            data.u8OrNull(0) == 0x7f && data.text(1, 4) == "FLAC" -> "flac"
                            else -> return
                        }
                    } else {
                        val offset = when {
                            codec == "opus" && data.text(0, 8) == "OpusTags" -> 8
                            codec == "vorbis" && data.u8OrNull(0) == 3 && data.text(1, 6) == "vorbis" -> 7
                            codec == "flac" && data.u8OrNull(0)?.and(0x7f) == 4 -> 4
                            else -> return
                        }
                        val memory = BoundedSource(data.size.toLong()) { position, count -> data.copyOfRange(position.toInt(), position.toInt() + count) }
                        comments(memory, offset.toLong(), data.size.toLong(), fields)
                        return
                    }
                }
            }
        }
    }

    private fun ape(source: BoundedSource, fields: MutableList<Pair<String, String>>) {
        if (source.length < 32) return
        var end = source.length
        if (end >= 128 && source.bytes(end - 128, 3).text(0, 3) == "TAG") end -= 128
        if (end < 32) return
        val footer = source.bytes(end - 32, 32)
        if (footer.text(0, 8) != "APETAGEX") return
        val size = footer.le32(12)
        if (size < 32 || size > end) return
        var at = end - size
        repeat(footer.le32(16).coerceAtMost(MAX_ITEMS.toLong()).toInt()) {
            if (at + 8 > end - 32) return
            val header = source.bytes(at, 8)
            val valueSize = header.le32(0)
            at += 8
            val keyBytes = source.bytes(at, min(256L, end - 32 - at).toInt())
            val zero = keyBytes.indexOf(0)
            if (zero < 0) return
            val key = String(keyBytes, 0, zero, Charsets.UTF_8)
            at += zero + 1
            if (valueSize > end - 32 - at) return
            if (header.le32(4) and 6L == 0L && valueSize <= MAX_VALUE && ReplayGainParser.accepts(key))
                fields.add(key to String(source.bytes(at, valueSize.toInt()), Charsets.UTF_8).substringBefore('\u0000'))
            at += valueSize
        }
    }

    private fun chunks(source: BoundedSource, start: Long, little: Boolean, fields: MutableList<Pair<String, String>>) {
        var at = start + 12
        repeat(MAX_ITEMS) {
            if (at + 8 > source.length) return
            val header = source.bytes(at, 8)
            val size = if (little) header.le32(4) else header.be32(4)
            if (size > source.length - at - 8) return
            if (header.text(0, 4).trim().equals("ID3", true)) id3(source, at + 8, at + 8 + size, fields)
            at += 8 + size + (size and 1L)
        }
    }

    private fun atoms(source: BoundedSource, start: Long, end: Long, fields: MutableList<Pair<String, String>>, depth: Int) {
        if (depth > 6) return
        var at = start
        repeat(MAX_ITEMS) {
            val atom = atom(source, at, end) ?: return
            when (atom.type) {
                "moov", "udta", "ilst" -> atoms(source, atom.content, atom.end, fields, depth + 1)
                "meta" -> atoms(source, atom.content + 4, atom.end, fields, depth + 1)
                "----" -> freeform(source, atom.content, atom.end, fields)
            }
            at = atom.end
        }
    }

    private data class Atom(val type: String, val content: Long, val end: Long)
    private fun atom(source: BoundedSource, at: Long, end: Long): Atom? {
        if (at + 8 > end) return null
        val header = source.bytes(at, 8)
        val size32 = header.be32(0)
        val headerSize = if (size32 == 1L) 16 else 8
        val size = when (size32) { 0L -> end - at; 1L -> source.bytes(at + 8, 8).be64(0); else -> size32 }
        if (size < headerSize || size > end - at) return null
        return Atom(header.text(4, 4), at + headerSize, at + size)
    }

    private fun freeform(source: BoundedSource, start: Long, end: Long, fields: MutableList<Pair<String, String>>) {
        var at = start
        var name: String? = null
        var value: String? = null
        repeat(16) {
            val child = atom(source, at, end) ?: return@repeat
            val skip = if (child.type == "data") 8 else 4
            val size = child.end - child.content - skip
            if (size in 0..MAX_VALUE && child.type in setOf("name", "data")) {
                val text = String(source.bytes(child.content + skip, size.toInt()), Charsets.UTF_8).trim('\u0000')
                if (child.type == "name") name = text else value = text
            }
            at = child.end
        }
        if (name != null && value != null && ReplayGainParser.accepts(name!!)) fields.add(name!! to value!!)
    }

    private val ASF_HEADER = byteArrayOf(0x30, 0x26, 0xb2.toByte(), 0x75, 0x8e.toByte(), 0x66, 0xcf.toByte(), 0x11,
        0xa6.toByte(), 0xd9.toByte(), 0, 0xaa.toByte(), 0, 0x62, 0xce.toByte(), 0x6c)
    private val ASF_EXTENDED = byteArrayOf(0x40, 0xa4.toByte(), 0xd0.toByte(), 0xd2.toByte(), 7, 0xe3.toByte(), 0xd2.toByte(), 0x11,
        0x97.toByte(), 0xf0.toByte(), 0, 0xa0.toByte(), 0xc9.toByte(), 0x5e, 0xa8.toByte(), 0x50)
    private fun asf(source: BoundedSource, fields: MutableList<Pair<String, String>>) {
        val header = source.bytes(16, 14)
        val end = min(header.le64(0), source.length)
        var at = 30L
        repeat(header.le32(8).coerceAtMost(MAX_ITEMS.toLong()).toInt()) {
            if (at + 24 > end) return
            val objectHeader = source.bytes(at, 24)
            val size = objectHeader.le64(16)
            if (size < 24 || size > end - at) return
            if (objectHeader.copyOfRange(0, 16).contentEquals(ASF_EXTENDED)) {
                var position = at + 26
                val count = source.bytes(at + 24, 2).le16(0)
                repeat(count.coerceAtMost(MAX_ITEMS)) {
                    if (position + 2 > at + size) return
                    val nameLength = source.bytes(position, 2).le16(0); position += 2
                    if (position + nameLength + 4 > at + size) return
                    val name = if (nameLength <= MAX_VALUE) String(source.bytes(position, nameLength), Charsets.UTF_16LE).trim('\u0000') else ""
                    position += nameLength
                    val descriptor = source.bytes(position, 4); position += 4
                    val valueLength = descriptor.le16(2)
                    if (position + valueLength > at + size) return
                    if (descriptor.le16(0) == 0 && valueLength <= MAX_VALUE && ReplayGainParser.accepts(name))
                        fields.add(name to String(source.bytes(position, valueLength), Charsets.UTF_16LE).trim('\u0000'))
                    position += valueLength
                }
            }
            at += size
        }
    }

    private fun ByteArray.text(at: Int, count: Int) = if (at >= 0 && at + count <= size) String(this, at, count, Charsets.ISO_8859_1) else ""
    private fun ByteArray.u8(at: Int) = this[at].toInt() and 0xff
    private fun ByteArray.u8OrNull(at: Int) = getOrNull(at)?.toInt()?.and(0xff)
    private fun ByteArray.be24(at: Int) = (u8(at) shl 16) or (u8(at + 1) shl 8) or u8(at + 2)
    private fun ByteArray.be32(at: Int) = (0..3).fold(0L) { value, index -> (value shl 8) or u8(at + index).toLong() }
    private fun ByteArray.be64(at: Int) = (0..7).fold(0L) { value, index -> (value shl 8) or u8(at + index).toLong() }
    private fun ByteArray.le16(at: Int) = u8(at) or (u8(at + 1) shl 8)
    private fun ByteArray.le32(at: Int) = (3 downTo 0).fold(0L) { value, index -> (value shl 8) or u8(at + index).toLong() }
    private fun ByteArray.le64(at: Int) = (7 downTo 0).fold(0L) { value, index -> (value shl 8) or u8(at + index).toLong() }
    private fun ByteArray.sync(at: Int): Int {
        if ((0..3).any { u8(at + it) and 0x80 != 0 }) throw IOException("Invalid ID3 synchsafe length")
        return (0..3).fold(0) { value, index -> (value shl 7) or u8(at + index) }
    }
}
