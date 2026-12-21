package com.lunaplayer.app.data

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFormat
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.inspector.MetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Uses Android's local media index; selected documents also work without broad library permission. */
class LibraryRepository(context: Context) {
    private val context = context.applicationContext
    private val resolver = this.context.contentResolver
    val audioProperties = AudioPropertiesRepository(this.context)
    private val artworkCache = object : LruCache<String, ByteArray>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val noArtwork = LinkedHashSet<String>()
    private val thumbnails = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).coerceAtMost(24L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val missingThumbnails = object : LruCache<String, Boolean>(8_192) {}
    private val artworkSlots = Semaphore(2)
    private val artworkLocks = Array(32) { Mutex() }
    private val thumbnailDirectory by lazy { File(this.context.cacheDir, "art-thumbnails-v1").apply { mkdirs() } }
    private var thumbnailWrites = 0

    internal fun observeMemoryPressure(clearExtra: () -> Unit = {}): AutoCloseable {
        val callbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Suppress("DEPRECATION")
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) clear()
            }

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onLowMemory() = clear()

            private fun clear() {
                // A composed row or RemoteViews may still be drawing a cached bitmap.
                thumbnails.evictAll()
                artworkCache.evictAll()
                clearExtra()
            }
        }
        context.registerComponentCallbacks(callbacks)
        return AutoCloseable { context.unregisterComponentCallbacks(callbacks) }
    }

    /** UI cache lookup never performs I/O or decodes an image. */
    fun cachedThumbnail(track: Track, maxSizePx: Int = 160, allowEmbedded: Boolean = false): Bitmap? {
        thumbnails.get(thumbnailKey(track, maxSizePx, allowEmbedded))?.let { return it }
        for (bucket in intArrayOf(64, 192, 512, 1024)) {
            if (bucket < thumbnailBucket(maxSizePx)) continue
            thumbnails.get(thumbnailKey(track, bucket, !allowEmbedded))?.let { return it }
            thumbnails.get(thumbnailKey(track, bucket, allowEmbedded))?.let { return it }
        }
        return null
    }

    /** Rows use album thumbnails only. Embedded tag extraction is reserved for selected artwork. */
    suspend fun thumbnail(track: Track, maxSizePx: Int = 160, allowEmbedded: Boolean = false): Bitmap? {
        cachedThumbnail(track, maxSizePx, allowEmbedded)?.let { return it }
        if (!allowEmbedded && track.artworkUri == null && track.artworkRevision == 0L) return null
        val key = thumbnailKey(track, maxSizePx, allowEmbedded)
        thumbnails.get(key)?.let { return it }
        if (missingThumbnails.get(key) == true) return null
        return artworkLocks[(key.hashCode() and Int.MAX_VALUE) % artworkLocks.size].withLock {
            thumbnails.get(key)?.let { return@withLock it }
            if (missingThumbnails.get(key) == true) return@withLock null
            artworkSlots.withPermit {
                withContext(Dispatchers.IO) {
                    val size = thumbnailBucket(maxSizePx)
                    val diskFile = File(thumbnailDirectory, "${stableHash(key)}.jpg")
                    var bitmap = if (diskFile.exists()) BitmapFactory.decodeFile(diskFile.path) else null
                    if (bitmap == null && diskFile.exists()) diskFile.delete()
                    if (bitmap == null && track.artworkRevision == 0L) bitmap = track.artworkUri?.let { artUri ->
                        runCatching {
                            val uri = Uri.parse(artUri)
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                            val options = thumbnailOptions(bounds.outWidth, bounds.outHeight, size)
                            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                        }.getOrNull()
                    }
                    if (bitmap == null && (allowEmbedded || track.artworkRevision > 0)) {
                        val bytes = artwork(track)
                        if (bytes != null) {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                                thumbnailOptions(bounds.outWidth, bounds.outHeight, size))
                        }
                    }
                    ensureActive()
                    val decoded = bitmap
                    if (decoded == null) missingThumbnails.put(key, true) else {
                        thumbnails.put(key, decoded)
                        if (!diskFile.exists()) runCatching {
                            diskFile.outputStream().use { decoded.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                            if (++thumbnailWrites % 32 == 0) trimThumbnailDiskCache()
                        }
                    }
                    bitmap
                }
            }
        }
    }

    private fun thumbnailOptions(width: Int, height: Int, size: Int) = BitmapFactory.Options().apply {
        var sample = 1
        while (maxOf(width, height) / sample > size) sample *= 2
        inSampleSize = sample
    }
    private fun thumbnailBucket(size: Int): Int = when { size <= 64 -> 64; size <= 192 -> 192; size <= 512 -> 512; else -> 1024 }
    private fun thumbnailKey(track: Track, size: Int, embedded: Boolean): String =
        "${if (track.artworkRevision > 0) "${track.uri}:${track.artworkRevision}" else track.artworkUri ?: "${track.uri}:${track.size}:${track.dateAdded}"}|${thumbnailBucket(size)}|$embedded"

    private fun trimThumbnailDiskCache() {
        val files = thumbnailDirectory.listFiles()?.sortedBy(File::lastModified) ?: return
        var bytes = files.sumOf(File::length)
        var count = files.size
        for (file in files) {
            if (bytes <= 64L * 1024 * 1024 && count <= 1024) break
            val size = file.length()
            if (file.delete()) { bytes -= size; count-- }
        }
    }

    @Volatile
    var lastImportWarnings: List<String> = emptyList()
        private set

    suspend fun scan(rules: ScanRules = ScanRules()): List<Track> = withContext(Dispatchers.IO) {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Allow audio access to scan the device library, or select individual audio files.")
        }
        val filter = rules.compile()
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = mutableListOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR, MediaStore.Audio.Media.COMPOSER,
            MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DATA,
        ).apply {
            if (Build.VERSION.SDK_INT >= 29) add(MediaStore.Audio.Media.RELATIVE_PATH)
            if (Build.VERSION.SDK_INT >= 30) {
                add(MediaStore.Audio.Media.ALBUM_ARTIST)
                add(MediaStore.Audio.Media.GENRE)
                add(MediaStore.Audio.Media.DISC_NUMBER)
            }
        }
        val result = ArrayList<Track>()
        val (selection, arguments) = filter.sqlSelection(Build.VERSION.SDK_INT >= 29)
        val cursor = resolver.query(uri, projection.toTypedArray(), selection, arguments, null)
            ?: throw IOException("Android's media library is temporarily unavailable. Try scanning again.")
        cursor.use {
            while (it.moveToNext()) {
                ensureActive()
                val id = it.long(MediaStore.Audio.Media._ID)
                val encodedTrack = it.long(MediaStore.Audio.Media.TRACK).toInt()
                val fileName = it.text(MediaStore.Audio.Media.DISPLAY_NAME)
                val absoluteFolder = it.text(MediaStore.Audio.Media.DATA).substringBeforeLast('/', "")
                val folder = if (Build.VERSION.SDK_INT >= 29) it.text(MediaStore.Audio.Media.RELATIVE_PATH).trimEnd('/') else relativeFolder(absoluteFolder)
                if (!filter.acceptsName(fileName) || !filter.acceptsFolder(folder, absoluteFolder)) continue
                val albumId = it.long(MediaStore.Audio.Media.ALBUM_ID)
                result += Track(
                    id = "media:$id", uri = ContentUris.withAppendedId(uri, id).toString(),
                    title = it.text(MediaStore.Audio.Media.TITLE).ifBlank { fileName.substringBeforeLast('.').ifBlank { "Untitled" } },
                    artist = known(it.text(MediaStore.Audio.Media.ARTIST), "Unknown artist"),
                    album = known(it.text(MediaStore.Audio.Media.ALBUM), "Unknown album"),
                    albumArtist = it.text("album_artist"), durationMs = it.long(MediaStore.Audio.Media.DURATION).coerceAtLeast(0),
                    trackNumber = if (encodedTrack >= 1000) encodedTrack % 1000 else encodedTrack,
                    discNumber = parseNumber(it.text("disc_number")).takeIf { number -> number > 0 } ?: (encodedTrack / 1000),
                    year = it.long(MediaStore.Audio.Media.YEAR).toInt(), genre = it.text("genre"),
                    composer = it.text(MediaStore.Audio.Media.COMPOSER), mimeType = it.text(MediaStore.Audio.Media.MIME_TYPE),
                    fileName = fileName,
                    folder = absoluteFolder.ifBlank { folder },
                    size = it.long(MediaStore.Audio.Media.SIZE), dateAdded = it.long(MediaStore.Audio.Media.DATE_ADDED),
                    artworkUri = if (albumId > 0) "content://media/external/audio/albumart/$albumId" else null,
                ).withDisplayMetadata()
            }
        }
        result
    }

    /** If a document provider cannot retain access, make an app-private copy before importing. */
    suspend fun importUris(uris: List<Uri>): List<Track> = withContext(Dispatchers.IO) {
        val imported = ArrayList<Track>()
        val warnings = ArrayList<String>()
        uris.distinct().forEach { original ->
            ensureActive()
            var copiedFile: File? = null
            try {
                require(original.scheme == "content" || original.scheme == "file") { "Choose an audio file on this device." }
                val (fileName, size) = documentInfo(original)
                val mimeType = resolver.getType(original).orEmpty()
                val durable = if (retainReadAccess(original)) original else {
                    val directory = File(context.filesDir, "imports").apply { mkdirs() }
                    val suffix = fileName.substringAfterLast('.', "audio").replace(Regex("[^a-zA-Z0-9]"), "").take(10).ifBlank { "audio" }
                    val destination = File(directory, "${stableHash(original.toString())}.$suffix")
                    if (!destination.exists()) {
                        val temporary = File.createTempFile("import-", ".partial", directory)
                        try {
                            resolver.openInputStream(original)?.use { input ->
                                temporary.outputStream().use { output -> input.copyTo(output) }
                            } ?: throw IOException("The provider did not return a readable file.")
                            if (!temporary.renameTo(destination)) throw IOException("Could not save the selected audio.")
                            copiedFile = destination
                        } finally { temporary.delete() }
                    }
                    Uri.fromFile(destination)
                }
                val track = readTrackMetadata(durable, Track(
                    id = "import:${stableHash(original.toString())}", uri = durable.toString(),
                    title = fileTitle(fileName), mimeType = mimeType, fileName = fileName,
                    folder = if (durable.scheme == "file") IMPORTED_FOLDER_KEY else "Selected documents",
                    size = size.takeIf { it > 0 } ?: if (durable.scheme == "file") File(durable.path.orEmpty()).length() else 0,
                    dateAdded = System.currentTimeMillis() / 1000,
                ))
                imported += track
            } catch (exception: Exception) {
                ensureActive()
                copiedFile?.delete()
                warnings += "${original.lastPathSegment?.substringAfterLast('/') ?: "Selected file"}: ${exception.message ?: "Could not read audio"}"
            }
        }
        lastImportWarnings = warnings
        if (imported.isEmpty() && uris.isNotEmpty()) throw IOException(warnings.firstOrNull() ?: "No readable audio files were selected.")
        imported
    }

    /** A VIEW intent supplies a temporary read grant. Keep the original URI for this session. */
    internal suspend fun openForPlayback(uri: Uri): Track = withContext(Dispatchers.IO) {
        require(uri.scheme == "content" || uri.scheme == "file")
        val (fileName, size) = documentInfo(uri)
        val mimeType = resolver.getType(uri).orEmpty()
        readTrackMetadata(uri, Track(
            id = "external:${stableHash(uri.toString())}", uri = uri.toString(), title = fileTitle(fileName),
            mimeType = mimeType, fileName = fileName, size = size,
        ))
    }

    suspend fun details(track: Track): TrackDetails = withContext(Dispatchers.IO) {
        val values = linkedMapOf<String, String>()
        fun add(label: String, value: String?) { if (!value.isNullOrBlank()) values[label] = value }
        add("Title", track.title); add("Artist", track.artist); add("Album", track.album)
        add("Album artist", track.albumArtist); add("Genre", track.genre); add("Composer", track.composer)
        if (track.trackNumber > 0) add("Track", track.trackNumber.toString())
        if (track.discNumber > 0) add("Disc", track.discNumber.toString())
        if (track.year > 0) add("Year", track.year.toString())
        if (track.durationMs > 0) add("Duration", "${formatDuration(track.durationMs)} (${track.durationMs} ms)")
        add("Container MIME", track.mimeType)
        val readErrors = mutableListOf<String>()
        try {
            retrieve(Uri.parse(track.uri)) { reader ->
                listOf(
                    "Title" to MediaMetadataRetriever.METADATA_KEY_TITLE,
                    "Artist" to MediaMetadataRetriever.METADATA_KEY_ARTIST,
                    "Album" to MediaMetadataRetriever.METADATA_KEY_ALBUM,
                    "Album artist" to MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
                    "Genre" to MediaMetadataRetriever.METADATA_KEY_GENRE,
                    "Composer" to MediaMetadataRetriever.METADATA_KEY_COMPOSER,
                    "Author" to MediaMetadataRetriever.METADATA_KEY_AUTHOR,
                    "Writer" to MediaMetadataRetriever.METADATA_KEY_WRITER,
                    "Track" to MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER,
                    "Disc" to MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER,
                    "Track count" to MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS,
                    "Year" to MediaMetadataRetriever.METADATA_KEY_YEAR,
                    "Date tag" to MediaMetadataRetriever.METADATA_KEY_DATE,
                    "Compilation tag" to MediaMetadataRetriever.METADATA_KEY_COMPILATION,
                    "Container MIME" to MediaMetadataRetriever.METADATA_KEY_MIMETYPE,
                ).forEach { (name, key) -> add(name, reader.metadata(key)) }
                reader.metadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let {
                    add("Duration", "${formatDuration(it)} ($it ms)")
                }
                reader.metadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.takeIf { it > 0 }?.let {
                    add("Bit rate", "${decimal(it / 1000.0)} kb/s")
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    reader.metadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()?.takeIf { it > 0 }?.let { add("Sample rate", "$it Hz") }
                    reader.metadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.takeIf { it > 0 }?.let { add("Source bit depth", "$it bit") }
                }
            }
        } catch (_: Exception) { readErrors += "Embedded tags could not be read." }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, Uri.parse(track.uri), null)
            val audioFormats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                .filter { it.string(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            audioFormats.firstOrNull()?.let { format ->
                add("Audio MIME", format.string(MediaFormat.KEY_MIME))
                format.integer(MediaFormat.KEY_SAMPLE_RATE)?.let { add("Sample rate", "$it Hz") }
                format.integer(MediaFormat.KEY_CHANNEL_COUNT)?.let { channels ->
                    add("Channels", when (channels) { 1 -> "1 · Mono"; 2 -> "2 · Stereo"; else -> channels.toString() })
                }
                format.integer(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 }?.let { add("Bit rate", "${decimal(it / 1000.0)} kb/s") }
                add("Language", format.string(MediaFormat.KEY_LANGUAGE))
                if (format.string(MediaFormat.KEY_MIME) == "audio/raw") {
                    val bits = when (format.integer(MediaFormat.KEY_PCM_ENCODING)) {
                        AudioFormat.ENCODING_PCM_8BIT -> 8
                        AudioFormat.ENCODING_PCM_16BIT -> 16
                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
                        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
                        else -> null
                    }
                    bits?.let { add("Source bit depth", "$it bit${if (format.integer(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT) " float" else " PCM"}") }
                }
                if (audioFormats.size > 1) add("Audio streams", audioFormats.size.toString())
            }
        } catch (_: Exception) { readErrors += "Technical stream information could not be read." }
        finally { runCatching { extractor.release() } }

        add("File name", track.fileName); add("Folder", track.folderLabel)
        if (track.size > 0) add("File size", "${String.format(Locale.getDefault(), "%,d", track.size)} bytes")
        if (track.dateAdded > 0) add("Added", DateFormat.getDateTimeInstance().format(Date(track.dateAdded * 1000)))
        add("Source", if (track.id.startsWith("media:")) "Android media library" else "Selected audio document")
        add("URI", track.uri)
        if (readErrors.isNotEmpty()) add("Read status", readErrors.joinToString(" "))
        TrackDetails(values.toList(), artwork(track))
    }

    suspend fun artwork(track: Track): ByteArray? = withContext(Dispatchers.IO) {
        val key = "${track.uri}:${track.size}:${track.artworkRevision}"
        artworkCache.get(key)?.let { return@withContext it }
        synchronized(noArtwork) { if (key in noArtwork) return@withContext null }
        var bytes = runCatching { retrieve(Uri.parse(track.uri)) { it.embeddedPicture } }.getOrNull()
            ?.takeIf { it.size <= MAX_ARTWORK_BYTES }
        if (bytes == null && track.artworkUri != null) {
            bytes = runCatching {
                resolver.openInputStream(Uri.parse(track.artworkUri))?.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_ARTWORK_BYTES) return@use null
                        output.write(buffer, 0, read)
                    }
                    output.toByteArray().takeIf { it.isNotEmpty() }
                }
            }.getOrNull()
        }
        if (bytes != null) artworkCache.put(key, bytes)
        else synchronized(noArtwork) {
            noArtwork += key
            if (noArtwork.size > 256) noArtwork.remove(noArtwork.first())
        }
        bytes
    }

    private fun fileTitle(fileName: String) = fileName.substringBeforeLast('.').ifBlank { "Untitled" }

    private suspend fun readTrackMetadata(uri: Uri, base: Track): Track {
        val track = try {
            retrieve(uri) { reader ->
                val reportedMime = reader.metadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
                val hasAudio = reader.metadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                if (hasAudio != "yes" && !reportedMime.startsWith("audio/") && !base.mimeType.startsWith("audio/")) {
                    throw IOException("This document does not contain readable audio.")
                }
                base.copy(
                    title = reader.metadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: base.title,
                    artist = reader.metadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: base.artist,
                    album = reader.metadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: base.album,
                    albumArtist = reader.metadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty(),
                    durationMs = reader.metadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
                    trackNumber = parseNumber(reader.metadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)),
                    discNumber = parseNumber(reader.metadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)),
                    year = parseNumber(reader.metadata(MediaMetadataRetriever.METADATA_KEY_YEAR)),
                    genre = reader.metadata(MediaMetadataRetriever.METADATA_KEY_GENRE).orEmpty(),
                    composer = reader.metadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER).orEmpty(),
                    mimeType = reportedMime.ifBlank { base.mimeType },
                )
            }
        } catch (platformError: Exception) {
            // Some MP3 files play through our reader even when Android cannot open their tags.
            runInterruptible { readCompatibleMp3(uri, base, platformError) }
        }
        return track.withDisplayMetadata()
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun readCompatibleMp3(uri: Uri, base: Track, platformError: Exception): Track {
        try {
            val factory = DefaultMediaSourceFactory(localAudioDataSources(context), LocalAudioExtractors())
            MetadataRetriever.Builder(context, MediaItem.fromUri(uri)).setMediaSourceFactory(factory).build().use { retriever ->
                val groups = retriever.retrieveTrackGroups().get(5, TimeUnit.SECONDS)
                val format = (0 until groups.length).firstNotNullOfOrNull { group ->
                    val formats = groups[group]
                    (0 until formats.length).firstNotNullOfOrNull { index ->
                        formats.getFormat(index).takeIf { it.sampleMimeType == MimeTypes.AUDIO_MPEG }
                    }
                } ?: throw platformError
                val duration = retriever.retrieveDurationUs().get(5, TimeUnit.SECONDS).coerceAtLeast(0) / 1000
                val tags = MediaMetadata.Builder().apply {
                    format.metadata?.let { metadata ->
                        for (index in 0 until metadata.length()) metadata[index].populateMediaMetadata(this)
                    }
                }.build()
                return base.copy(
                    title = tags.title?.toString()?.takeIf { it.isNotBlank() } ?: base.title,
                    artist = tags.artist?.toString()?.takeIf { it.isNotBlank() } ?: base.artist,
                    album = tags.albumTitle?.toString()?.takeIf { it.isNotBlank() } ?: base.album,
                    albumArtist = tags.albumArtist?.toString().orEmpty(),
                    durationMs = duration,
                    trackNumber = tags.trackNumber ?: 0,
                    discNumber = tags.discNumber ?: 0,
                    year = tags.releaseYear ?: tags.recordingYear ?: 0,
                    genre = tags.genre?.toString().orEmpty(),
                    composer = tags.composer?.toString().orEmpty(),
                    mimeType = MimeTypes.AUDIO_MPEG,
                )
            }
        } catch (interrupted: InterruptedException) {
            throw interrupted
        } catch (_: Exception) {
            throw platformError
        }
    }

    private fun documentInfo(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/').orEmpty().ifBlank { "Selected audio" }
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                name = it.text(OpenableColumns.DISPLAY_NAME).ifBlank { name }
                size = it.long(OpenableColumns.SIZE)
            }
        }
        return name to size
    }

    private fun retainReadAccess(uri: Uri): Boolean {
        if (uri.scheme != "content") return false
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            return true
        } catch (_: SecurityException) { /* Provider may offer read access only. */ }
        if (resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }) return true
        return try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (_: SecurityException) { false }
    }

    private inline fun <T> retrieve(uri: Uri, block: (MediaMetadataRetriever) -> T): T {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, uri)
            return block(reader)
        } finally { runCatching { reader.release() } }
    }

    private fun MediaMetadataRetriever.metadata(key: Int): String? =
        runCatching { extractMetadata(key)?.let(MetadataText::display)?.trim()?.takeIf { it.isNotBlank() && it != "<unknown>" } }.getOrNull()

    private fun Cursor.text(column: String): String = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString).orEmpty()
    private fun Cursor.long(column: String): Long = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getLong) ?: 0
    private fun MediaFormat.string(key: String): String? = runCatching { if (containsKey(key)) getString(key) else null }.getOrNull()
    private fun MediaFormat.integer(key: String): Int? = runCatching { if (containsKey(key)) getInteger(key) else null }.getOrNull()
    private fun known(value: String, fallback: String): String = value.takeUnless { it.isBlank() || it == "<unknown>" } ?: fallback
    private fun parseNumber(value: String?): Int = value?.substringBefore('/')?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
    private fun stableHash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
    private fun decimal(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

    private companion object { const val MAX_ARTWORK_BYTES = 12 * 1024 * 1024 }
}
