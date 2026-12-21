package com.lunaplayer.app.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

/** A readable stream grant, never a file:// URI or an in-memory copy of the audio. */
internal suspend fun trackShareChooser(context: Context, track: Track): Intent = withContext(Dispatchers.IO) {
    ensureActive()
    val original = Uri.parse(track.uri)
    val displayName = trackShareDisplayName(track)
    val stream = when (original.scheme) {
        "content" -> original
        "file" -> {
            val file = File(requireNotNull(original.path)).canonicalFile
            val imports = File(context.filesDir, "imports").canonicalFile
            require(file.toPath().startsWith(imports.toPath()) && file != imports) {
                "This file is outside Luna Player’s imported music folder. Import the file again before sharing it."
            }
            if (!file.isFile || !file.canRead()) throw IOException("The audio file is no longer available on this device.")
            FileProvider.getUriForFile(context, "${context.packageName}.files", file, displayName)
        }
        else -> throw IOException("This audio source cannot be shared as a file.")
    }
    // Probe availability on a worker thread. Large tracks are shared by descriptor and are
    // never copied into memory or duplicated on disk just to open Android's share sheet.
    context.contentResolver.openAssetFileDescriptor(stream, "r")?.use { }
        ?: throw IOException("The audio file could not be opened. It may have been moved or removed.")
    ensureActive()
    val mimeType = trackShareMimeType(track, context.contentResolver.getType(stream))
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, stream)
        putExtra(Intent.EXTRA_TITLE, displayName)
        clipData = ClipData.newUri(context.contentResolver, displayName, stream)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ensureActive()
    Intent.createChooser(send, "Share audio file").apply {
        // Keep the grant on the chooser too; Android forwards it only to the chosen app.
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = send.clipData
        if (Build.VERSION.SDK_INT >= 29) putExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, false)
    }
}

internal fun trackShareDisplayName(track: Track): String = track.fileName.ifBlank { track.title }
    .substringAfterLast('/').substringAfterLast('\\')
    .filterNot(Char::isISOControl).trim().ifBlank { "Audio file" }

internal fun trackShareMimeType(track: Track, providerType: String?): String {
    val extensionType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
        track.fileName.substringAfterLast('.', "").lowercase(Locale.ROOT))
    return listOf(providerType, track.mimeType, extensionType)
        .firstOrNull { type -> type != null && (type.startsWith("audio/") && type != "audio/*" || type == "application/ogg") }
        ?: "audio/*"
}
