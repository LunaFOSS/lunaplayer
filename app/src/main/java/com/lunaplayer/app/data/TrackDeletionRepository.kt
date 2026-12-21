package com.lunaplayer.app.data

import android.Manifest
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.AtomicFile
import com.lunaplayer.app.playback.toJson
import com.lunaplayer.app.playback.trackFromJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal enum class DeleteSourceKind { PRIVATE_IMPORT, MEDIA, DOCUMENT }
internal enum class SourcePresence { PRESENT, ABSENT, UNKNOWN }
internal data class DeleteTarget(val track: Track, val uri: String, val kind: DeleteSourceKind, val keys: Set<String>) {
    fun matches(other: Track): Boolean = DeletionIdentity.keys(other).any(keys::contains)
}
internal data class PendingTrackDeletion(val target: DeleteTarget, val guardToken: String, val awaitingSystemResult: Boolean = false)
internal sealed interface DeleteStep {
    data object Deleted : DeleteStep
    data class Consent(val sender: IntentSender, val deletesOnApproval: Boolean) : DeleteStep
    data object DocumentGrant : DeleteStep
    data object StoragePermission : DeleteStep
}

/** Only this repository mutates a source. Every entry point runs on IO and requires a caller
 * holding the playback source lease. An interrupted journal is reconciled, never re-deleted. */
internal class TrackDeletionRepository(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val journal = AtomicFile(File(app.filesDir, "pending-track-deletion.json"))

    suspend fun prepare(track: Track): DeleteTarget = withContext(Dispatchers.IO) {
        val original = Uri.parse(track.uri)
        val keys = DeletionIdentity.keys(track).toMutableSet()
        if (original.scheme == "file") {
            val file = checkedPrivateImport(original)
            require(file.isFile) { "The imported audio file is no longer available. Nothing was deleted." }
            keys += "file:${file.path}"
            return@withContext DeleteTarget(track, original.toString(), DeleteSourceKind.PRIVATE_IMPORT, keys)
        }
        require(original.scheme == "content") { "This source cannot be deleted from Luna Player." }
        val document = DocumentsContract.isDocumentUri(app, original)
        val media = if (original.authority == MediaStore.AUTHORITY) original else if (Build.VERSION.SDK_INT >= 29 && document)
            runCatching { MediaStore.getMediaUri(app, original) }.getOrNull() else null
        val uri = media ?: original
        val kind = when {
            uri.authority == MediaStore.AUTHORITY -> DeleteSourceKind.MEDIA
            document -> DeleteSourceKind.DOCUMENT
            else -> throw IOException("This provider does not support deleting the audio document. The file and library entry were kept.")
        }
        keys += DeletionIdentity.uriKeys(uri)
        if (kind == DeleteSourceKind.DOCUMENT) {
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null)?.use { cursor ->
                require(cursor.moveToFirst()) { "The audio document is no longer available. Nothing was deleted." }
                val flags = cursor.getInt(0)
                require(flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0) {
                    "This provider marks the document as not deletable. The file and library entry were kept."
                }
            } ?: throw IOException("The document provider is unavailable. Nothing was deleted.")
        } else {
            // DATA is only used to recognize aliases of this exact file, never as a write path.
            runCatching { resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0)?.takeIf { path -> path.startsWith('/') }?.let { path -> keys.add("file:${File(path).normalize().path}") }
            } }
            // Resolve aliases through Android's actual row, not a guessed ID shared across volumes.
            if (Build.VERSION.SDK_INT >= 29) runCatching {
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns._ID), null, null, null)?.use {
                    if (it.moveToFirst()) {
                        val volume = it.getString(0)
                        val id = it.getLong(1)
                        keys.add("media:$volume:$id")
                        val aggregate = android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                        resolver.query(aggregate, arrayOf(MediaStore.MediaColumns.VOLUME_NAME), null, null, null)?.use { alias ->
                            if (alias.moveToFirst() && alias.getString(0) == volume) keys.add("media:external:$id")
                        }
                    }
                }
            }
        }
        val target = DeleteTarget(track, uri.toString(), kind, keys)
        require(probeNow(target) == SourcePresence.PRESENT) { "The audio source could not be verified. Nothing was deleted." }
        target
    }

    suspend fun delete(target: DeleteTarget, permissionRetried: Boolean = false): DeleteStep = withContext(Dispatchers.IO) {
        val uri = Uri.parse(target.uri)
        if (target.kind == DeleteSourceKind.MEDIA && Build.VERSION.SDK_INT >= 30) {
            // Approval itself deletes the file. Never call resolver.delete again afterwards.
            return@withContext DeleteStep.Consent(MediaStore.createDeleteRequest(resolver, listOf(uri)).intentSender, true)
        }
        if (target.kind == DeleteSourceKind.MEDIA && Build.VERSION.SDK_INT <= 28 &&
            app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            return@withContext DeleteStep.StoragePermission
        }
        try {
            val removed = when (target.kind) {
                DeleteSourceKind.PRIVATE_IMPORT -> checkedPrivateImport(uri).delete()
                DeleteSourceKind.MEDIA -> resolver.delete(uri, null, null) > 0
                DeleteSourceKind.DOCUMENT -> DocumentsContract.deleteDocument(resolver, uri)
            }
            check(removed) { "The provider did not delete the file. The library entry was kept." }
            check(probeNow(target) == SourcePresence.ABSENT) { "Deletion could not be verified. The library entry was kept; check the file before trying again." }
            DeleteStep.Deleted
        } catch (failure: SecurityException) {
            if (!permissionRetried && target.kind == DeleteSourceKind.MEDIA && Build.VERSION.SDK_INT == 29 && failure is RecoverableSecurityException)
                DeleteStep.Consent(failure.userAction.actionIntent.intentSender, false)
            else if (!permissionRetried && target.kind == DeleteSourceKind.DOCUMENT) DeleteStep.DocumentGrant
            else throw IOException("Permission to delete this file was not granted. The file and library entry were kept.", failure)
        }
    }

    suspend fun verifySystemDeletion(target: DeleteTarget): Boolean = withContext(Dispatchers.IO) {
        probeNow(target) == SourcePresence.ABSENT
    }
    suspend fun probe(target: DeleteTarget): SourcePresence = withContext(Dispatchers.IO) { probeNow(target) }

    private fun probeNow(target: DeleteTarget): SourcePresence = try {
        val uri = Uri.parse(target.uri)
        if (target.kind == DeleteSourceKind.PRIVATE_IMPORT) {
            val file = checkedPrivateImport(uri)
            if (file.exists()) SourcePresence.PRESENT else SourcePresence.ABSENT
        } else {
            val column = if (target.kind == DeleteSourceKind.DOCUMENT) DocumentsContract.Document.COLUMN_DOCUMENT_ID else MediaStore.MediaColumns._ID
            resolver.query(uri, arrayOf(column), null, null)?.use {
                if (it.moveToFirst()) SourcePresence.PRESENT else SourcePresence.ABSENT
            } ?: if (target.kind == DeleteSourceKind.DOCUMENT) {
                // DocumentsProvider may translate a missing-document query into null.
                // An acquired client distinguishes a missing source from no live provider.
                resolver.acquireUnstableContentProviderClient(uri)?.use { client ->
                    try {
                        client.openFile(uri, "r", null)?.use { SourcePresence.PRESENT } ?: SourcePresence.UNKNOWN
                    } catch (_: FileNotFoundException) { SourcePresence.ABSENT }
                } ?: SourcePresence.UNKNOWN
            } else SourcePresence.UNKNOWN
        }
    } catch (_: FileNotFoundException) { SourcePresence.ABSENT }
      catch (_: Exception) { SourcePresence.UNKNOWN }

    private fun checkedPrivateImport(uri: Uri): File {
        val selected = File(requireNotNull(uri.path)).absoluteFile
        val file = selected.canonicalFile
        val root = File(app.filesDir, "imports").canonicalFile
        // Android can expose the same app directory as /data/user/0 and /data/data.
        // Resolve the parent, while still rejecting traversal and a redirected leaf file.
        require(selected == selected.normalize() && selected.parentFile?.canonicalFile == root &&
            file == File(root, selected.name)) {
            "Only Luna Player’s own imported audio copies can be deleted through a file path."
        }
        require(!file.isDirectory) { "Folders cannot be deleted here." }
        return file
    }

    suspend fun retainDocumentGrant(target: DeleteTarget, selected: Uri, flags: Int) = withContext(Dispatchers.IO) {
        require(selected == Uri.parse(target.uri)) { "Choose the exact original audio document. No other file will be deleted." }
        val granted = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        require(granted and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0) { "The provider did not grant permission to delete this document." }
        runCatching { resolver.takePersistableUriPermission(selected, granted) }
    }

    suspend fun remember(target: DeleteTarget, guardToken: String, awaitingSystemResult: Boolean = false) = withContext(Dispatchers.IO) {
        val record = JSONObject().put("version", 1).put("track", target.track.toJson()).put("uri", target.uri)
            .put("kind", target.kind.name).put("keys", JSONArray(target.keys.toList())).put("guardToken", guardToken)
            .put("awaitingSystemResult", awaitingSystemResult)
        val output = journal.startWrite()
        try { output.write(record.toString().toByteArray()); journal.finishWrite(output) }
        catch (failure: Exception) { journal.failWrite(output); throw failure }
    }
    suspend fun pending(): PendingTrackDeletion? = withContext(Dispatchers.IO) {
        if (!journal.baseFile.exists() && !File(journal.baseFile.path + ".bak").exists()) return@withContext null
        val value = journal.openRead().bufferedReader().use { JSONObject(it.readText()) }
        val track = requireNotNull(trackFromJson(value.getJSONObject("track")))
        val keys = value.getJSONArray("keys").let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }
        PendingTrackDeletion(DeleteTarget(track, value.getString("uri"), DeleteSourceKind.valueOf(value.getString("kind")), keys), value.getString("guardToken"), value.optBoolean("awaitingSystemResult", false))
    }
    suspend fun forget() = withContext(Dispatchers.IO) { journal.delete() }
}

/** No provider queries per catalog entry. These identities cover media/document aliases and
 * exact paths; titles, albums, and bare filenames are never identities. */
internal object DeletionIdentity {
    fun keys(track: Track): Set<String> = uriKeys(Uri.parse(track.uri))
    fun uriKeys(uri: Uri): Set<String> = buildSet {
        add("uri:${uri.normalizeScheme()}")
        if (uri.scheme == "file") uri.path?.let { add("file:${File(it).absoluteFile.normalize().path}") }
        val parts = uri.pathSegments
        if (uri.authority == MediaStore.AUTHORITY && parts.size >= 3 && parts.last().toLongOrNull() != null &&
            (parts.contains("audio") || parts.contains("file"))) add("media:${parts.first()}:${parts.last()}")
        val documentPosition = parts.indexOf("document")
        if (documentPosition >= 0 && documentPosition + 1 < parts.size) {
            val id = parts[documentPosition + 1]
            add("document:${uri.authority}:$id")
            if (uri.authority == "com.android.providers.media.documents" && id.startsWith("audio:")) add("media:external:${id.substringAfter(':')}")
            if (uri.authority == "com.android.externalstorage.documents") {
                val volume = id.substringBefore(':')
                val path = id.substringAfter(':', "")
                val root = if (volume.equals("primary", true)) Environment.getExternalStorageDirectory().path else "/storage/$volume"
                if (path.isNotEmpty()) add("file:${File(root, path).normalize().path}")
            }
        }
    }
}
