package com.lunaplayer.app.playback

import com.lunaplayer.app.data.Track
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ReplayGainTest {
    private val tags = ReplayGainTags(-6f, -3f, .9f, 1.1f)
    private val track = Track("rg", "file:///gain.mp3", "Gain", size = 123)

    @Test fun offIsUnityEvenWithPreampAndPeaks() {
        val result = ReplayGainPolicy.resolve(tags, ReplayGainSettings(preampDb = 24f, noTagsPreampDb = -24f), true)
        assertEquals(0f, result.gainDb, 0f)
        assertEquals(ReplayGainSource.Off, result.source)
    }

    @Test fun smartUsesTrackDuringShuffleAndAlbumOtherwise() {
        val settings = ReplayGainSettings(ReplayGainMode.Smart, preampDb = 1f)
        assertEquals(-5f, ReplayGainPolicy.resolve(tags, settings, true).gainDb, .0001f)
        assertEquals(-2f, ReplayGainPolicy.resolve(tags, settings, false).gainDb, .0001f)
        val album = ReplayGainPolicy.resolve(tags.copy(albumGainDb = null), settings, false)
        assertEquals(ReplayGainSource.Track, album.source)
    }

    @Test fun missingGainsUseOnlyTheIndependentUntaggedPreamp() {
        val settings = ReplayGainSettings(ReplayGainMode.Track, preampDb = 12f, noTagsPreampDb = -4f)
        val result = ReplayGainPolicy.resolve(ReplayGainTags(albumGainDb = -2f), settings, false)
        assertEquals(ReplayGainSource.Untagged, result.source)
        assertEquals(-4f, result.gainDb, 0f)
        assertEquals(-4f, ReplayGainPolicy.resolve(null, settings, true).gainDb, 0f)
    }

    @Test fun peakProtectionLimitsTheCombinedGainAndPreampIncludingOverFullScalePeaks() {
        val settings = ReplayGainSettings(ReplayGainMode.Track, preampDb = 4f)
        val peak = 1.25f
        val protected = ReplayGainPolicy.resolve(ReplayGainTags(2f, trackPeak = peak), settings, false)
        assertTrue(protected.clippingLimited)
        assertEquals(-1.9382f, protected.gainDb, .0001f)
        val unlimited = ReplayGainPolicy.resolve(ReplayGainTags(2f, trackPeak = peak), settings.copy(preventClipping = false), false)
        assertEquals(6f, unlimited.gainDb, 0f)
        assertFalse(unlimited.clippingLimited)
        val albumWithTrackPeak = ReplayGainPolicy.resolve(ReplayGainTags(albumGainDb = 4f, trackPeak = .8f),
            settings.copy(mode = ReplayGainMode.Album), false)
        assertEquals(1.9382f, albumWithTrackPeak.gainDb, .0001f)
    }

    @Test fun numericTagsHandleCaseUtf16InspectorKeysDecimalsAndMalformedDuplicates() {
        val parsed = ReplayGainParser.parse(listOf(
            "TXXX:replaygain_track_gain" to " NaN dB ",
            "REPLAYGAIN_TRACK_GAIN" to " +3,25 dB\u0000",
            "----:com.apple.iTunes:replaygain_album_gain" to "-4.5DB",
            "REPLAYGAIN_TRACK_PEAK" to "0", "REPLAYGAIN_TRACK_PEAK" to "1.02e0",
            "REPLAYGAIN_ALBUM_PEAK" to "Infinity", "CATALOG_TRACK_ID" to "ignored",
        ))
        assertEquals(ReplayGainTags(3.25f, -4.5f, 1.02f, null), parsed)
        assertEquals(ReplayGainTags(), ReplayGainParser.parse(listOf(
            "REPLAYGAIN_TRACK_GAIN" to "1 dB trailing", "REPLAYGAIN_ALBUM_GAIN" to "1e1000",
            "REPLAYGAIN_TRACK_PEAK" to "-1", "REPLAYGAIN_ALBUM_PEAK" to "1 dB")))
    }

    @Test fun r128ConvertsQ78FromMinus23ToMinus18AndNeverOverridesReplayGain() {
        val parsed = ReplayGainParser.parse(listOf("R128_TRACK_GAIN" to "-512", "R128_ALBUM_GAIN" to "+256"))
        assertEquals(3f, parsed.trackGainDb!!, 0f)
        assertEquals(6f, parsed.albumGainDb!!, 0f)
        val standard = ReplayGainParser.parse(listOf("R128_TRACK_GAIN" to "256", "REPLAYGAIN_TRACK_GAIN" to "-7 dB"))
        assertEquals(-7f, standard.trackGainDb!!, 0f)
        assertEquals(ReplayGainTags(), ReplayGainParser.parse(listOf("R128_TRACK_GAIN" to "32768", "R128_ALBUM_GAIN" to "1.0")))
    }

    @Test fun invalidSettingsAndMetadataDoNotProduceNonFiniteOutput() {
        assertEquals(ReplayGainSettings(ReplayGainMode.Track, 0f, -24f),
            ReplayGainSettings(ReplayGainMode.Track, Float.NaN, -100f).sanitized())
        val result = ReplayGainPolicy.resolve(ReplayGainTags(Float.NaN, Float.POSITIVE_INFINITY, Float.NaN),
            ReplayGainSettings(ReplayGainMode.Album, Float.POSITIVE_INFINITY, 2f), false)
        assertEquals(2f, result.gainDb, 0f)
    }

    @Test fun readsId3VersionsAndUnicodeTextEncodings() {
        for (version in 2..4) for (encoding in listOf(0, 1, 2, 3)) {
            val bytes = id3(version, frame(version, "REPLAYGAIN_TRACK_GAIN", "-8.25 dB", encoding))
            assertEquals("ID3v2.$version encoding $encoding", -8.25f, parse(bytes).trackGainDb!!, 0f)
        }
        val plain = frame(3, "unrelated", "ÿà", 0) + frame(3, "REPLAYGAIN_ALBUM_GAIN", "-3 dB", 0)
        val unsynced = plain.flatMap { if (it == 0xff.toByte()) listOf(it, 0.toByte()) else listOf(it) }.toByteArray()
        assertEquals(-3f, parse(id3(3, unsynced, 0x80)).albumGainDb!!, 0f)
    }

    @Test fun skipsLargeId3ArtworkAndGigabytesOfAudioWithoutReadingEitherPayload() {
        val artSize = 32 * 1024 * 1024
        val gain = frame(4, "REPLAYGAIN_TRACK_GAIN", "-5.5 dB", 3)
        val header = "ID3".toByteArray() + byteArrayOf(4, 0, 0) + sync(10 + artSize + gain.size)
        val artHeader = "APIC".toByteArray() + sync(artSize) + byteArrayOf(0, 0)
        val length = 5L * 1024 * 1024 * 1024
        val parts = listOf(0L to header, 10L to artHeader, (20L + artSize) to gain)
        val source = ReplayGainMetadata.BoundedSource(length) { at, count ->
            assertFalse("Artwork bytes must be skipped", at < 20L + artSize && at + count > 20)
            ByteArray(count).also { out -> parts.forEach { (start, data) ->
                val from = maxOf(at, start); val until = minOf(at + count, start + data.size)
                if (from < until) data.copyInto(out, (from - at).toInt(), (from - start).toInt(), (until - start).toInt())
            } }
        }
        assertEquals(-5.5f, ReplayGainMetadata.read(source).trackGainDb!!, 0f)
        assertTrue("Metadata reads must be independent of artwork/audio size", source.bytesRead < 512)
    }

    @Test fun readsFlacCommentsAndSkipsArtwork() {
        val comments = comments("REPLAYGAIN_TRACK_GAIN=-4.00 dB", "REPLAYGAIN_ALBUM_PEAK=1.123")
        val bytes = "fLaC".toByteArray() + byteArrayOf(6, 0, 1, 0) + ByteArray(256) +
            byteArrayOf(0x84.toByte()) + be24(comments.size) + comments + ByteArray(64)
        assertEquals(ReplayGainTags(-4f, albumPeak = 1.123f), parse(bytes))
    }

    @Test fun readsOpusCommentsAcrossPagesWithoutReadingAudioPackets() {
        val header = "OpusHead".toByteArray() + ByteArray(11)
        val comments = "OpusTags".toByteArray() + comments("COMMENT=" + "x".repeat(250), "R128_TRACK_GAIN=-256")
        val bytes = page(header, byteArrayOf(header.size.toByte())) +
            page(comments.copyOfRange(0, 255), byteArrayOf(255.toByte())) +
            page(comments.copyOfRange(255, comments.size), byteArrayOf((comments.size - 255).toByte()), continuation = true) +
            byteArrayOf(99, 88, 77) // Not even a valid audio page; parsing must stop at the comments.
        assertEquals(4f, parse(bytes).trackGainDb!!, 0f)
        val vorbis = byteArrayOf(1) + "vorbis".toByteArray()
        val fields = byteArrayOf(3) + "vorbis".toByteArray() + comments("REPLAYGAIN_ALBUM_GAIN=-2.5 dB")
        assertEquals(-2.5f, parse(page(vorbis, byteArrayOf(vorbis.size.toByte())) +
            page(fields, byteArrayOf(fields.size.toByte()))).albumGainDb!!, 0f)
    }

    @Test fun readsApeFooterBeforeId3v1WithoutWalkingAudio() {
        val key = "REPLAYGAIN_TRACK_PEAK".toByteArray()
        val value = "0.8125".toByteArray()
        val item = le32(value.size) + le32(0) + key + byteArrayOf(0) + value
        val footer = "APETAGEX".toByteArray() + le32(2000) + le32(item.size + 32) + le32(1) + ByteArray(12)
        val bytes = ByteArray(4096) + item + footer + "TAG".toByteArray() + ByteArray(125)
        val source = memory(bytes)
        assertEquals(.8125f, ReplayGainMetadata.read(source).trackPeak!!, 0f)
        assertTrue(source.bytesRead < 256)
    }

    @Test fun readsMp4FreeformAfterAudioAndId3ChunksInWavAndAiff() {
        val field = atom("----", atom("mean", ByteArray(4) + "com.apple.iTunes".toByteArray()) +
            atom("name", ByteArray(4) + "replaygain_album_gain".toByteArray()) +
            atom("data", ByteArray(8) + "-1.75 dB".toByteArray()))
        val mp4 = atom("ftyp", "M4A ".toByteArray()) + atom("mdat", ByteArray(65536)) +
            atom("moov", atom("udta", atom("meta", ByteArray(4) + atom("ilst", field))))
        val source = memory(mp4)
        assertEquals(-1.75f, ReplayGainMetadata.read(source).albumGainDb!!, 0f)
        assertTrue(source.bytesRead < 512)
        val id3 = id3(3, frame(3, "REPLAYGAIN_TRACK_GAIN", "-9 dB", 0))
        val pad = ByteArray(id3.size and 1)
        val wav = "WAVEdata".toByteArray() + le32(4096) + ByteArray(4096) + "id3 ".toByteArray() + le32(id3.size) + id3 + pad
        assertEquals(-9f, parse("RIFF".toByteArray() + le32(wav.size) + wav).trackGainDb!!, 0f)
        val aiff = "AIFFID3 ".toByteArray() + be32(id3.size) + id3 + pad
        assertEquals(-9f, parse("FORM".toByteArray() + be32(aiff.size) + aiff).trackGainDb!!, 0f)
    }

    @Test fun readsWmaExtendedUnicodeDescriptors() {
        fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val name = "REPLAYGAIN_TRACK_GAIN\u0000".toByteArray(Charsets.UTF_16LE)
        val value = "-3.75 dB\u0000".toByteArray(Charsets.UTF_16LE)
        val descriptor = le16(1) + le16(name.size) + name + le16(0) + le16(value.size) + value
        val obj = hex("40a4d0d207e3d21197f000a0c95ea850") + le64(24L + descriptor.size) + descriptor
        val file = hex("3026b2758e66cf11a6d900aa0062ce6c") + le64(30L + obj.size) + le32(1) + byteArrayOf(1, 2) + obj
        assertEquals(-3.75f, parse(file).trackGainDb!!, 0f)
    }

    @Test fun malformedLengthsAndTruncationStayBoundedAndDoNotReadOutsideSource() {
        val examples = listOf(
            "ID3".toByteArray() + byteArrayOf(4, 0, 0) + byteArrayOf(127, 127, 127, 127),
            "fLaC".toByteArray() + byteArrayOf(0x84.toByte(), 127, 127, 127),
            atom("ftyp", ByteArray(0)) + byteArrayOf(0, 0, 0, 1) + "moov".toByteArray() + ByteArray(8) { 0x7f },
        )
        examples.forEach { assertEquals(ReplayGainTags(), parse(it)) }
        val valid = id3(4, frame(4, "REPLAYGAIN_TRACK_GAIN", "-1 dB", 3))
        for (length in valid.indices) {
            val source = memory(valid.copyOf(length))
            assertEquals(ReplayGainTags(), ReplayGainMetadata.read(source))
            assertTrue(source.bytesRead <= 2 * 1024 * 1024)
        }
    }

    @Test fun cacheDeduplicatesPrefetchStaysOffCallerThreadAndInvalidatesSameSizeEdits() = runBlocking {
        val count = AtomicInteger()
        val caller = Thread.currentThread()
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val cache = ReplayGainCache(dispatcher, capacity = 2) {
            assertNotSame("Tag files must never be read by the caller", caller, Thread.currentThread())
            ReplayGainTags(trackGainDb = -count.incrementAndGet().toFloat())
        }
        try {
            cache.prefetch(listOf(track, track))
            assertEquals(-1f, cache.load(track).trackGainDb!!, 0f)
            assertEquals(1, count.get())
            assertNotNull(cache.cached(track))
            cache.invalidate(track.uri)
            assertNull(cache.cached(track))
            assertEquals(-2f, cache.load(track).trackGainDb!!, 0f)
            cache.load(track.copy(uri = "file:///two.mp3"))
            cache.load(track.copy(uri = "file:///three.mp3"))
            assertNull("Oldest entries must leave the bounded LRU", cache.cached(track))
        } finally { cache.close(); dispatcher.close() }
    }

    @Test fun invalidationCannotPublishAnOlderInFlightReadAndPrefetchIsBounded() = runBlocking {
        val started = CountDownLatch(1); val release = CountDownLatch(1)
        val count = AtomicInteger()
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val cache = ReplayGainCache(dispatcher) {
            val version = count.incrementAndGet()
            if (version == 1) { started.countDown(); assertTrue(release.await(3, TimeUnit.SECONDS)) }
            ReplayGainTags(trackGainDb = -version.toFloat())
        }
        try {
            cache.prefetch(listOf(track))
            assertTrue(started.await(3, TimeUnit.SECONDS))
            cache.invalidate(track.uri)
            release.countDown()
            assertEquals(-2f, cache.load(track).trackGainDb!!, 0f)
            assertEquals(-2f, cache.cached(track)!!.trackGainDb!!, 0f)
            val next = (1..100).map { track.copy(uri = "file:///next-$it.mp3") }
            cache.prefetch(next)
            cache.load(next[3])
            assertEquals("One prefetch schedules at most four nearby tracks", 6, count.get())
            assertNull(cache.cached(next[4]))
        } finally { release.countDown(); cache.close(); dispatcher.close() }
    }

    private fun parse(bytes: ByteArray) = ReplayGainMetadata.read(memory(bytes))
    private fun memory(bytes: ByteArray) = ReplayGainMetadata.BoundedSource(bytes.size.toLong()) { at, count ->
        bytes.copyOfRange(at.toInt(), at.toInt() + count)
    }
    private fun id3(version: Int, body: ByteArray, flags: Int = 0) =
        "ID3".toByteArray() + byteArrayOf(version.toByte(), 0, flags.toByte()) + sync(body.size) + body
    private fun frame(version: Int, name: String, value: String, encoding: Int): ByteArray {
        val charset = when (encoding) { 0 -> Charsets.ISO_8859_1; 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; else -> Charsets.UTF_8 }
        val body = byteArrayOf(encoding.toByte()) + name.toByteArray(charset) +
            ByteArray(if (encoding in 1..2) 2 else 1) + value.toByteArray(charset)
        return if (version == 2) "TXX".toByteArray() + be24(body.size) + body
        else "TXXX".toByteArray() + (if (version == 4) sync(body.size) else be32(body.size)) + byteArrayOf(0, 0) + body
    }
    private fun comments(vararg fields: String): ByteArray = le32(0) + le32(fields.size) +
        fields.fold(ByteArray(0)) { result, field -> val data = field.toByteArray(); result + le32(data.size) + data }
    private fun page(payload: ByteArray, lacing: ByteArray, continuation: Boolean = false) =
        "OggS".toByteArray() + byteArrayOf(0, if (continuation) 1 else 0) + ByteArray(8) + le32(42) +
            ByteArray(8) + byteArrayOf(lacing.size.toByte()) + lacing + payload
    private fun atom(type: String, payload: ByteArray) = be32(payload.size + 8) + type.toByteArray() + payload
    private fun sync(value: Int) = byteArrayOf((value shr 21 and 127).toByte(), (value shr 14 and 127).toByte(),
        (value shr 7 and 127).toByte(), (value and 127).toByte())
    private fun be24(value: Int) = byteArrayOf((value shr 16).toByte(), (value shr 8).toByte(), value.toByte())
    private fun be32(value: Int) = ByteBuffer.allocate(4).putInt(value).array()
    private fun le16(value: Int) = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()
    private fun le32(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    private fun le64(value: Long) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()
}
