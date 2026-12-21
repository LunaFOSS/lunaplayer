package com.lunaplayer.app.data

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

class TagWritePermissionRequired(val consent: IntentSender?, val documentGrant: Boolean, message: String,
                                val legacyWritePermission: Boolean = false) : IOException(message)

/** Edits are staged and checked before touching a URI. Recovery copies survive an interrupted write. */
class TagRepository(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val recoveryRoot = File(app.filesDir, "tag-recovery")

    suspend fun read(track: Track): AudioTagSnapshot = withContext(Dispatchers.IO) {
        val uri = Uri.parse(track.uri)
        if (uri.scheme == "file") AudioTags.read(File(requireNotNull(uri.path)))
        else withSourceCopy(track) { AudioTags.read(it) }
    }

    suspend fun hasRecovery(track: Track): Boolean = withContext(Dispatchers.IO) { recoveryDirectory(track) != null }

    suspend fun save(track: Track, baseline: AudioTagSnapshot, fields: List<AudioTagField>): Track =
        transact(track, baseline) { AudioTags.edit(it, baseline, fields) }

    suspend fun saveArtwork(track: Track, baseline: AudioTagSnapshot, cover: CoverImage): Track =
        transact(track, baseline, artworkChanged = true) { AudioTags.editArtwork(it, baseline, cover) }

    /** Decode only a bounded preview; retain original JPEG/PNG bytes for the embedded cover. */
    suspend fun readCover(uri: Uri): CoverImage = withContext(Dispatchers.IO) {
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer); if (count < 0) break
                require(output.size() + count <= 12 * 1024 * 1024) { "Choose an image up to 12 MB." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: throw IOException("The image could not be opened.")
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outMimeType in setOf("image/jpeg", "image/png")) { "Choose a JPEG or PNG image." }
        require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192 && bounds.outWidth.toLong() * bounds.outHeight <= 32_000_000) { "Choose an image up to 8192 pixels per side and 32 megapixels." }
        val options = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 512) inSampleSize *= 2
        }
        val decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(decoded != null) { "The image is damaged or unsupported." }
        decoded.recycle()
        CoverImage(bytes, bounds.outMimeType, bounds.outWidth, bounds.outHeight)
    }

    private suspend fun transact(track: Track, baseline: AudioTagSnapshot, artworkChanged: Boolean = false,
                                 edit: (File) -> AudioTagSnapshot): Track = withContext(Dispatchers.IO) {
        check(!track.isPlaybackOnly && track.isLocalAudio) { "Manage this file in the app that opened it." }
        edits.withLock {
            val uri = Uri.parse(track.uri)
            checkWritable(uri)
            require(recoveryDirectory(track) == null) { "An interrupted edit has a recovery copy. Restore it before starting another edit." }
            recoveryRoot.mkdirs()
            val directory = File(recoveryRoot, UUID.randomUUID().toString()).apply { mkdirs() }
            val original = File(directory, "original.${extension(track)}")
            val staged = File(directory, "edited.${extension(track)}")
            var writing = false
            try {
                require(directory.usableSpace > baseline.sourceSize * 2 + 4 * 1024 * 1024) { "Not enough free app storage to stage this file safely." }
                copyFrom(uri, original)
                require(AudioTags.hash(original) == baseline.sourceHash) { "The file changed after its tags were opened. Reopen track information before saving." }
                original.copyTo(staged)
                val verified = edit(staged)
                val updated = AudioTags.updatedTrack(staged, track).let { if (artworkChanged) it.copy(artworkRevision = maxOf(System.currentTimeMillis(), track.artworkRevision + 1)) else it }
                // This durable manifest makes an interrupted URI overwrite discoverable next time.
                writeManifest(directory, track.uri, original.name)
                withContext(NonCancellable) {
                    writing = true
                    overwrite(uri, staged)
                    check(hashUri(uri) == verified.sourceHash) { "The document provider did not save the complete edited file." }
                    writing = false
                    directory.deleteRecursively()
                }
                requestMediaScan(uri)
                updated
            } catch (failure: Exception) {
                if (!writing) directory.deleteRecursively()
                else withContext(NonCancellable) {
                    val restored = runCatching {
                        overwrite(uri, original)
                        check(hashUri(uri) == AudioTags.hash(original))
                    }.isSuccess
                    if (restored) directory.deleteRecursively()
                    else throw IOException("The provider could not finish the write or restore it. The original is retained in Luna Player. Use Restore original in Track information.", failure)
                }
                throw failure
            }
        }
    }

    suspend fun restoreOriginal(track: Track): Track = withContext(Dispatchers.IO) {
        check(!track.isPlaybackOnly && track.isLocalAudio) { "Manage this file in the app that opened it." }
        edits.withLock {
            val uri = Uri.parse(track.uri)
            checkWritable(uri)
            val directory = recoveryDirectory(track) ?: error("No recovery copy is available.")
            val manifest = JSONObject(File(directory, "recovery.json").readText())
            val original = File(directory, manifest.getString("file"))
            require(original.parentFile == directory && original.isFile) { "The recovery copy is unavailable." }
            val updated = AudioTags.updatedTrack(original, track).copy(artworkRevision = maxOf(System.currentTimeMillis(), track.artworkRevision + 1))
            withContext(NonCancellable) {
                overwrite(uri, original)
                check(hashUri(uri) == AudioTags.hash(original)) { "The provider could not restore the complete original. Recovery copy retained." }
                directory.deleteRecursively()
            }
            requestMediaScan(uri)
            updated
        }
    }

    /** The picker must grant access to the same URI that the user reviewed. */
    fun retainWriteGrant(track: Track, selected: Uri, flags: Int) {
        require(selected == Uri.parse(track.uri)) { "Choose the original audio document to grant write access." }
        val grants = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        require(grants and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0) { "This provider did not grant write access." }
        runCatching { resolver.takePersistableUriPermission(selected, grants) }
    }

    private fun checkWritable(uri: Uri) {
        try {
            if (uri.scheme == "file") {
                require(File(requireNotNull(uri.path)).canWrite()) { "This file is read-only." }
            } else resolver.openFileDescriptor(uri, "rw")?.use { descriptor ->
                // Seekability is required for verifiable replacement and rollback. No bytes change.
                android.system.Os.lseek(descriptor.fileDescriptor, 0, android.system.OsConstants.SEEK_CUR)
            } ?: throw IOException("This provider did not open the audio file for writing.")
        } catch (failure: SecurityException) {
            if (Build.VERSION.SDK_INT <= 28 && uri.authority == MediaStore.AUTHORITY) {
                throw TagWritePermissionRequired(null, false, "Allow storage access to save tags to this audio file.", legacyWritePermission = true)
            }
            if (Build.VERSION.SDK_INT >= 30 && uri.authority == MediaStore.AUTHORITY) {
                val intent = MediaStore.createWriteRequest(resolver, listOf(uri)).intentSender
                throw TagWritePermissionRequired(intent, false, "Allow Android to update this audio file, then the saved edits will be applied.")
            }
            if (Build.VERSION.SDK_INT >= 29 && failure is RecoverableSecurityException) {
                throw TagWritePermissionRequired(failure.userAction.actionIntent.intentSender, false, "Allow Android to update this audio file.")
            }
            throw TagWritePermissionRequired(null, uri.scheme == "content", "Write access is required. Choose this same audio document and allow editing.")
        }
    }

    private inline fun <T> withSourceCopy(track: Track, action: (File) -> T): T {
        val file = File.createTempFile("tag-read-", ".${extension(track)}", app.cacheDir)
        try { copyFrom(Uri.parse(track.uri), file); return action(file) }
        finally { file.delete() }
    }

    private fun copyFrom(uri: Uri, file: File) {
        resolver.openInputStream(uri)?.use { source ->
            FileOutputStream(file).use { output -> source.copyTo(output, 128 * 1024); output.fd.sync() }
        } ?: throw IOException("The audio file could not be opened.")
    }

    private fun overwrite(uri: Uri, source: File) {
        resolver.openFileDescriptor(uri, "rw")?.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).use { output ->
                output.channel.position(0)
                source.inputStream().use { it.copyTo(output, 128 * 1024) }
                output.channel.truncate(source.length())
                output.fd.sync()
            }
        } ?: throw IOException("The provider did not open the audio file for writing.")
    }

    private fun hashUri(uri: Uri): String = resolver.openInputStream(uri)?.use { input ->
        val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(128 * 1024)
        while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        digest.digest().joinToString("") { "%02x".format(it) }
    } ?: throw IOException("The saved file could not be checked.")

    private fun writeManifest(directory: File, uri: String, fileName: String) {
        FileOutputStream(File(directory, "recovery.json")).use {
            it.write(JSONObject().put("uri", uri).put("file", fileName).toString().toByteArray())
            it.fd.sync()
        }
    }

    private fun recoveryDirectory(track: Track): File? = recoveryRoot.listFiles()?.firstOrNull { directory ->
        runCatching { JSONObject(File(directory, "recovery.json").readText()).getString("uri") == track.uri }.getOrDefault(false)
    }

    private fun extension(track: Track): String {
        val named = track.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (named in setOf("mp3", "flac", "ogg", "oga", "m4a", "mp4", "wav", "aif", "aiff", "wma", "dsf")) return named
        return when (track.mimeType) {
            "audio/mpeg" -> "mp3"; "audio/flac", "audio/x-flac" -> "flac"; "audio/ogg", "application/ogg" -> "ogg"
            "audio/mp4" -> "m4a"; "audio/wav", "audio/x-wav" -> "wav"
            else -> throw IOException("Raw tag inspection is unavailable for this file format.")
        }
    }

    @Suppress("DEPRECATION")
    private fun requestMediaScan(uri: Uri) {
        val path = if (uri.scheme == "file") uri.path else if (uri.authority == MediaStore.AUTHORITY) runCatching {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() else null
        if (!path.isNullOrEmpty()) runCatching { MediaScannerConnection.scanFile(app, arrayOf(path), null, null) }
    }

    private companion object { val edits = Mutex() }
}
