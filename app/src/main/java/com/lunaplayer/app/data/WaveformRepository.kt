package com.lunaplayer.app.data

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.os.Build
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import com.lunaplayer.app.debug.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors

/** One process-owned, low-priority decoder. Navigation does not cancel analysis; a newly selected
 * track takes priority, while measured PCM from previous tracks is retained and resumed. Only
 * requested tracks are analyzed. Results are cached independently of any screen's lifetime. */
class WaveformRepository(context: Context) {
    private val engine = engine(context.applicationContext)

    fun observe(track: Track): StateFlow<WaveformAnalysis> = engine.observe(track)
    fun retry(track: Track) = engine.retry(track)

    /** Useful for callers needing a complete result; cancellation never cancels the shared work. */
    suspend fun load(track: Track): Waveform? = observe(track).first { !it.running }.waveform?.takeIf { it.complete }

    @androidx.annotation.OptIn(UnstableApi::class)
    private class Engine(private val app: Context) {
        private val directory = File(app.cacheDir, "waveforms-v3")
        private val lock = Any()
        private val entries = LinkedHashMap<String, Entry>(32, .75f, true)
        private val pending = LinkedHashMap<String, Entry>()
        private var working = false
        private var requestOrder = 0L
        private var storageInitialized = false
        private var writesSincePrune = 0
        private val scope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor { task ->
            Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "LunaWaveform")
        }.asCoroutineDispatcher())

        fun observe(track: Track): StateFlow<WaveformAnalysis> = synchronized(lock) {
            val key = memoryKey(track)
            entries[key]?.let {
                if (it.deferred) {
                    it.deferred = false
                    it.order = ++requestOrder
                    it.state.value = WaveformAnalysis()
                    enqueue(it)
                } else if (it.state.value.running) {
                    it.order = ++requestOrder
                    if (pending.remove(key) != null) pending[key] = it
                }
                return@synchronized it.state
            }
            val entry = Entry(key, track, ++requestOrder)
            entries[key] = entry
            enqueue(entry)
            entry.state
        }

        fun retry(track: Track) = synchronized(lock) {
            val key = memoryKey(track)
            val existing = entries[key]
            if (existing != null && existing.state.value.running) return@synchronized
            val entry = existing ?: Entry(key, track, ++requestOrder).also { entries[key] = it }
            entry.order = ++requestOrder
            entry.deferred = false
            entry.usePlatform = false
            entry.accumulator = null
            entry.state.value = WaveformAnalysis()
            enqueue(entry)
        }

        private fun enqueue(entry: Entry) {
            pending.remove(entry.key)
            pending[entry.key] = entry
            trimPendingAndStates()
            if (!working) {
                working = true
                scope.launch { work() }
            }
        }

        /** Called under lock, including while a decoder is busy with a long source. */
        private fun trimPendingAndStates() {
            while (pending.size > MAX_PENDING) {
                val stale = pending.entries.minBy { it.value.order }
                pending.remove(stale.key)
                stale.value.deferred = true
                stale.value.state.value = WaveformAnalysis(stale.value.accumulator?.snapshot(), false,
                    "Analysis deferred. Tap to retry.")
                stale.value.accumulator = null
            }
            val iterator = entries.entries.iterator()
            while (entries.size > MAX_STATES && iterator.hasNext()) {
                if (!iterator.next().value.state.value.running) iterator.remove()
            }
        }

        private fun work() {
            if (!storageInitialized) {
                runCatching { pruneWaveformCache(directory) }
                storageInitialized = true
            }
            while (true) {
                val entry = synchronized(lock) {
                    val next = pending.entries.maxByOrNull { it.value.order }
                    if (next == null) { working = false; return }
                    pending.remove(next.key)
                    next.value
                }
                try {
                    val cacheFile = File(directory, "${diskKey(entry.track)}.wave")
                    val cached = if (entry.accumulator == null) readWaveformCache(cacheFile) else null
                    val waveform = cached ?: decodeWithFallback(entry)
                    checkNotNull(waveform) { "No decoded audio samples" }
                    if (cached == null) runCatching { writeCache(cacheFile, waveform) }
                    entry.accumulator = null
                    entry.state.value = WaveformAnalysis(waveform, running = false)
                } catch (_: YieldAnalysis) {
                    synchronized(lock) {
                        // Resume this source after newer requests. PCM already measured is retained.
                        val newer = pending.toMap()
                        pending.clear()
                        pending[entry.key] = entry
                        pending.putAll(newer)
                        trimPendingAndStates()
                    }
                } catch (error: Exception) {
                    DebugLog.event("Waveform", "Waveform decoding failed", error)
                    entry.state.value = WaveformAnalysis(entry.accumulator?.snapshot(), false,
                        when (error) {
                            is SecurityException -> "File access denied. Tap to retry."
                            is java.io.FileNotFoundException -> "File unavailable. Tap to retry."
                            else -> "Waveform decoding failed. Tap to retry."
                        })
                    entry.accumulator = null
                }
                synchronized(lock) { trimPendingAndStates() }
            }
        }

        private fun decodeWithFallback(entry: Entry): Waveform? {
            if (entry.usePlatform) return decode(entry, PlatformSource())
            try {
                return checkNotNull(decode(entry, CompatSource(app))) { "No decoded audio samples" }
            } catch (yield: YieldAnalysis) { throw yield }
            catch (first: Exception) {
                // Keep the selected backend across yields so resuming cannot discard its PCM.
                entry.usePlatform = true
                entry.accumulator = null
                entry.state.value = WaveformAnalysis()
                try { return decode(entry, PlatformSource()) }
                catch (second: Exception) { second.addSuppressed(first); throw second }
            }
        }

        private fun decode(entry: Entry, source: Source): Waveform? {
            var decoder: MediaCodec? = null
            try {
                source.open(app, Uri.parse(entry.track.uri))
                val index = (0 until source.trackCount).firstOrNull {
                    source.format(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: error("No audio stream")
                val format = source.format(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: error("Unknown audio codec")
                val duration = format.longOrZero(MediaFormat.KEY_DURATION).takeIf { it > 0 } ?: entry.track.durationMs * 1000
                val accumulator = entry.accumulator ?: PcmWaveform(duration).also { entry.accumulator = it }
                val resumeUs = accumulator.decodedUntilUs
                source.select(index)
                if (resumeUs > 0) {
                    // An MP3 sync frame can still depend on the prior bit reservoir and
                    // synthesis filter state. Warm the replacement codec before accepting
                    // new PCM; ignoreBeforeUs below retains the exact measured boundary.
                    val preRollUs = if (mime == "audio/mpeg") MP3_PREROLL_US else 0L
                    source.seek((resumeUs - preRollUs).coerceAtLeast(0))
                }
                val timeline = PcmTimeline(source.sampleTime)
                fun finish(): Waveform? {
                    // Some decoders report EOF after only a short burst. Do not cache incomplete PCM.
                    check(duration <= 0 || accumulator.decodedUntilUs + 1_000_000 >= duration * .85) {
                        "Decoder ended before the audio duration (${accumulator.decodedUntilUs}/$duration us)"
                    }
                    return accumulator.finish()
                }
                var lastPublish = 0L
                var lastOutput = SystemClock.elapsedRealtime()
                var lastDecodedTime = Long.MIN_VALUE
                val started = lastOutput
                fun publish(bufferEndTimeUs: Long) {
                    val now = SystemClock.elapsedRealtime()
                    if (bufferEndTimeUs > lastDecodedTime) {
                        lastOutput = now
                        lastDecodedTime = bufferEndTimeUs
                    }
                    if (now - lastPublish >= 120) {
                        entry.state.value = WaveformAnalysis(accumulator.snapshot())
                        lastPublish = now
                    }
                    if (now - started >= 250 && synchronized(lock) { pending.values.any { it.order > entry.order } }) throw YieldAnalysis()
                }
                if (mime == "audio/raw") {
                    val buffer = ByteBuffer.allocateDirect(2 * 1024 * 1024)
                    while (true) {
                        buffer.clear()
                        val size = source.read(buffer)
                        if (size < 0) return finish()
                        buffer.position(0); buffer.limit(size)
                        val endTimeUs = accumulator.add(buffer, source.sampleTime, format.sampleRate(), format.channels(), format.pcmEncoding(), resumeUs)
                        if (!source.advance()) return finish()
                        publish(endTimeUs)
                    }
                }
                // Analysis is explicitly best-effort so the native music decoder takes priority.
                format.setInteger(MediaFormat.KEY_PRIORITY, 1)
                // AOSP's MP3 decoder accepts several complete frames per input. Its native
                // maximum is 8 KiB; request that capacity instead of a single-frame allocation.
                if (mime == "audio/mpeg") format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,
                    maxOf(format.intOrZero(MediaFormat.KEY_MAX_INPUT_SIZE), MP3_INPUT_BYTES))
                // Request a standard output layout instead of inheriting any source PCM tag.
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, PcmWaveform.PCM_16)
                val codec = createAnalysisDecoder(format).also { decoder = it }
                val packMp3 = !entry.usePlatform && mime == "audio/mpeg" && codec.name == "c2.android.mp3.decoder"
                var outputFormat = format
                var inputEnded = false
                var sourceEnded = false
                val info = MediaCodec.BufferInfo()
                // Bounded bursts keep decoder buffers busy while allowing track priority changes.
                fun drainOutput(timeoutUs: Long): Int {
                    return when (val outputIndex = codec.dequeueOutputBuffer(info, timeoutUs)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { outputFormat = codec.outputFormat; 1 }
                        MediaCodec.INFO_TRY_AGAIN_LATER -> 0
                        else -> if (outputIndex < 0) 1 else {
                            try {
                                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                    val output = checkNotNull(codec.getOutputBuffer(outputIndex))
                                    output.limit(info.offset + info.size); output.position(info.offset)
                                    val rate = outputFormat.sampleRate()
                                    val channels = outputFormat.channels()
                                    val encoding = outputFormat.pcmEncoding()
                                    val frames = info.size / (pcmBytesPerSample(encoding) * channels)
                                    val startUs = timeline.next(info.presentationTimeUs, frames, rate)
                                    publish(accumulator.add(output, startUs, rate, channels, encoding, resumeUs))
                                }
                            } finally { codec.releaseOutputBuffer(outputIndex, false) }
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) -1 else 1
                        }
                    }
                }
                while (true) {
                    val now = SystemClock.elapsedRealtime()
                    // A stalled old source must not hold a newly selected track hostage.
                    if (now - started >= 250 && synchronized(lock) { pending.values.any { it.order > entry.order } }) throw YieldAnalysis()
                    check(now - lastOutput < STALL_TIMEOUT_MS) { "Audio decoder stopped producing PCM" }
                    var progressed = false
                    for (attempt in 0 until CODEC_BURST) {
                        when (drainOutput(0)) {
                            -1 -> return finish()
                            0 -> break
                            else -> progressed = true
                        }
                    }
                    for (attempt in 0 until CODEC_BURST) {
                        if (inputEnded) break
                        val inputIndex = codec.dequeueInputBuffer(0)
                        if (inputIndex < 0) break
                        val input = checkNotNull(codec.getInputBuffer(inputIndex))
                        input.clear()
                        var bytes = 0
                        var firstTimeUs = 0L
                        var firstHeader = 0
                        var packedFrames = 0
                        while (!sourceEnded) {
                            val sampleTimeUs = source.sampleTime
                            val size = source.read(input, bytes)
                            if (size < 0) { sourceEnded = true; break }
                            if (bytes == 0) {
                                firstTimeUs = sampleTimeUs
                                if (packMp3 && size >= 4) firstHeader = mpegHeader(input, 0)
                            } else if (size < 4 || !compatibleMpegFrames(firstHeader, mpegHeader(input, bytes))) {
                                // Leave a changed-format sample selected for the next input.
                                // It has not advanced, and bytes beyond queueInputBuffer's size
                                // are ignored. Format changes therefore retain their boundary.
                                break
                            }
                            bytes += size
                            packedFrames++
                            sourceEnded = !source.advance()
                            // Media3 caps complete MPEG frames at 4 KiB. Reserve that much
                            // space before reading another, even for variable-bit-rate frames.
                            if (!packMp3 || input.capacity() - bytes < MP3_MAX_FRAME_BYTES || packedFrames >= 32) break
                        }
                        if (bytes == 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else codec.queueInputBuffer(inputIndex, 0, bytes, firstTimeUs, 0)
                        progressed = true
                    }
                    // Block only when neither side can do useful work. No busy-waiting and no
                    // per-frame sleep when PCM/input buffers are already available.
                    if (!progressed && drainOutput(1_000) == -1) return finish()
                }

            } finally {
                runCatching { decoder?.stop() }
                runCatching { decoder?.release() }
                runCatching { source.close() }
            }
        }


        private fun createAnalysisDecoder(format: MediaFormat): MediaCodec {
            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
            // Background MP3 analysis must not depend on a vendor playback/offload decoder or
            // compete with its limited hardware instances. Android supplies a software decoder.
            // Keep the normal platform selection as a fallback on unusual devices.
            val softwareNames = if (mime == "audio/mpeg") runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { codec ->
                    !codec.isEncoder && codec.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                        (codec.name.startsWith("c2.android.") || codec.name.startsWith("OMX.google.") ||
                            (Build.VERSION.SDK_INT >= 29 && codec.isSoftwareOnly))
                }.sortedBy { if (it.name.startsWith("c2.android.") || it.name.startsWith("OMX.google.")) 0 else 1 }
                    .map { it.name }.distinct()
            }.getOrDefault(emptyList()) else emptyList()
            var failure: Exception? = null
            for (name in softwareNames + listOf<String?>(null)) {
                var codec: MediaCodec? = null
                try {
                    val created = if (name == null) MediaCodec.createDecoderByType(mime) else MediaCodec.createByCodecName(name)
                    codec = created
                    created.configure(format, null, null, 0)
                    created.start()
                    DebugLog.event("Waveform", "Analysis decoder started")
                    return created
                } catch (error: Exception) {
                    runCatching { codec?.release() }
                    failure?.let(error::addSuppressed)
                    failure = error
                }
            }
            throw checkNotNull(failure)
        }

        private fun writeCache(file: File, waveform: Waveform) {
            directory.mkdirs()
            val pendingFile = File(directory, "${file.name}.tmp")
            try {
                DataOutputStream(pendingFile.outputStream().buffered()).use { output ->
                    output.writeInt(WAVEFORM_CACHE_MAGIC); output.writeLong(waveform.durationUs); output.writeInt(waveform.peaks.size)
                    waveform.peaks.forEach(output::writeFloat)
                    waveform.rms.forEach(output::writeFloat)
                }
                check(pendingFile.renameTo(file)) { "Waveform cache rename failed" }
                // A large collection should reuse its measured waveforms. Scan for eviction in
                // batches, not on every song; 8,192 entries occupy about 25 MiB of sample data.
                if (++writesSincePrune >= 64) {
                    pruneWaveformCache(directory)
                    writesSincePrune = 0
                }
            } finally { pendingFile.delete() }
        }

        private fun diskKey(track: Track): String {
            val uri = Uri.parse(track.uri)
            val modified = if (uri.scheme == "file") uri.path?.let { File(it).lastModified() } ?: 0 else 0
            return digest("${memoryKey(track)}\u0000$modified")
        }
    }

    private class Entry(val key: String, val track: Track, var order: Long) {
        val state = MutableStateFlow(WaveformAnalysis())
        var accumulator: PcmWaveform? = null
        var deferred = false
        var usePlatform = false
    }
    private class YieldAnalysis : Exception(null, null, false, false)

    private interface Source {
        val trackCount: Int
        val sampleTime: Long
        fun open(context: Context, uri: Uri)
        fun format(index: Int): MediaFormat
        fun select(index: Int)
        fun seek(timeUs: Long)
        fun read(buffer: ByteBuffer, offset: Int = 0): Int
        fun advance(): Boolean
        fun close()
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private class CompatSource(context: Context) : Source {
        private val source = MediaExtractorCompat(LocalAudioExtractors(), localAudioDataSources(context))
        private var ended = false
        private var flac = false
        override val trackCount get() = source.trackCount
        override val sampleTime get() = source.sampleTime
        override fun open(context: Context, uri: Uri) = source.setDataSource(uri, 0L)
        override fun format(index: Int) = source.getTrackFormat(index)
        override fun select(index: Int) {
            flac = source.getTrackFormat(index).getString(MediaFormat.KEY_MIME) == "audio/flac"
            source.selectTrack(index)
        }
        override fun seek(timeUs: Long) {
            ended = false
            source.seekTo(timeUs, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
        }
        override fun read(buffer: ByteBuffer, offset: Int) = if (ended) -1 else source.readSampleData(buffer, offset)
        override fun advance(): Boolean {
            if (ended) return false
            val previous = source.sampleTime
            ended = !source.advance()
            // Media3 1.11's FlacExtractor emits final-frame metadata with RESULT_END_OF_INPUT.
            // MediaExtractorCompat re-reads after EOF and exposes that same final frame forever.
            // FLAC frames carry strictly increasing sample numbers, so this repeated timestamp
            // is the extractor's EOF echo, not another audio frame. Latch EOF before feeding it.
            if (!ended && flac && previous >= 0 && source.sampleTime == previous) {
                DebugLog.event("Waveform", "Discarded repeated final FLAC sample")
                ended = true
            }
            return !ended
        }
        override fun close() = source.release()
    }

    private class PlatformSource : Source {
        private val source = MediaExtractor()
        override val trackCount get() = source.trackCount
        override val sampleTime get() = source.sampleTime
        override fun open(context: Context, uri: Uri) = source.setDataSource(context, uri, null)
        override fun format(index: Int) = source.getTrackFormat(index)
        override fun select(index: Int) = source.selectTrack(index)
        override fun seek(timeUs: Long) = source.seekTo(timeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        override fun read(buffer: ByteBuffer, offset: Int) = source.readSampleData(buffer, offset)
        override fun advance() = source.advance()
        override fun close() = source.release()
    }

    companion object {
        @Volatile private var shared: Engine? = null
        private fun engine(context: Context): Engine = shared ?: synchronized(this) {
            shared ?: Engine(context).also { shared = it }
        }
        private fun memoryKey(track: Track) = "${track.uri}\u0000${track.size}\u0000${track.dateAdded}\u0000${track.durationMs}"
        private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
        private fun MediaFormat.sampleRate() = getInteger(MediaFormat.KEY_SAMPLE_RATE)
        private fun MediaFormat.channels() = getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        private fun MediaFormat.pcmEncoding() = if (containsKey(MediaFormat.KEY_PCM_ENCODING)) getInteger(MediaFormat.KEY_PCM_ENCODING) else PcmWaveform.PCM_16
        private fun MediaFormat.intOrZero(key: String) = if (containsKey(key)) getInteger(key) else 0
        private fun MediaFormat.longOrZero(key: String) = if (containsKey(key)) getLong(key) else 0L
        private const val MP3_INPUT_BYTES = 8192
        private const val MP3_MAX_FRAME_BYTES = 4096
        private const val MP3_PREROLL_US = 500_000L
        private const val CODEC_BURST = 16
        private const val STALL_TIMEOUT_MS = 20_000
        private const val MAX_PENDING = 12
        private const val MAX_STATES = 32
    }
}

private const val WAVEFORM_CACHE_MAGIC = 0x4C574633

internal fun readWaveformCache(file: File): Waveform? = runCatching {
    DataInputStream(file.inputStream().buffered()).use { input ->
        if (input.readInt() != WAVEFORM_CACHE_MAGIC) return null
        val duration = input.readLong()
        val count = input.readInt()
        if (duration <= 0 || count != 384 || file.length() != 16L + count * 8L) return null
        val peaks = List(count) { input.readFloat() }
        val rms = List(count) { input.readFloat() }
        if ((peaks + rms).any { !it.isFinite() || it !in 0f..1f }) return null
        file.setLastModified(System.currentTimeMillis())
        Waveform(duration, peaks, rms)
    }
}.getOrNull()

/** Worker-only LRU pruning; the write batch can temporarily retain up to 63 extra entries. */
internal fun pruneWaveformCache(directory: File, maxEntries: Int = 8192) {
    val files = directory.listFiles() ?: return
    files.filter { it.extension == "tmp" }.forEach { it.delete() }
    val completed = files.filter { it.extension == "wave" }
    if (completed.size > maxEntries) completed.sortedByDescending { it.lastModified() }
        .drop(maxEntries).forEach { it.delete() }
}

private fun mpegHeader(data: ByteBuffer, offset: Int): Int =
    ((data.get(offset).toInt() and 255) shl 24) or ((data.get(offset + 1).toInt() and 255) shl 16) or
        ((data.get(offset + 2).toInt() and 255) shl 8) or (data.get(offset + 3).toInt() and 255)

/** Keep codec format changes between input buffers; bitrate and padding can vary within a batch. */
internal fun compatibleMpegFrames(first: Int, next: Int): Boolean {
    val sync = 0xffe00000.toInt()
    val format = 0xfffe0cc0.toInt() // Sync, MPEG version/layer, sample rate and channel mode.
    return (first and sync) == sync && (next and sync) == sync && (first and format) == (next and format)
}
