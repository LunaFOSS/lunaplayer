package com.lunaplayer.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.AudioTagSnapshot
import com.lunaplayer.app.data.CoverImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ArtworkEditorDialog(cover: CoverImage?, snapshot: AudioTagSnapshot?, busy: Boolean, error: String?,
    onChoose: () -> Unit, onDismiss: () -> Unit, onSave: () -> Unit, onGrantDocument: (() -> Unit)?) {
    val preview by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, cover) {
        value = withContext(Dispatchers.Default) {
            cover?.let {
                val options = BitmapFactory.Options().apply {
                    inSampleSize = 1
                    while (maxOf(it.width, it.height) / inSampleSize > 512) inSampleSize *= 2
                }
                BitmapFactory.decodeByteArray(it.bytes, 0, it.bytes.size, options)?.asImageBitmap()
            }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("Edit album art") }, text = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (snapshot?.canEditArtwork != true) Text("Artwork in ${snapshot?.format ?: "this format"} is read-only. Editing supports MP3 (ID3v2.3/2.4), FLAC and Ogg Vorbis.")
            else {
                Text("Replaces this file’s front cover. Other images and tags are preserved.", style = MaterialTheme.typography.bodySmall)
                preview?.let { Image(it, "Selected album art", Modifier.fillMaxWidth().heightIn(max = 220.dp).padding(top = 12.dp), contentScale = ContentScale.Fit) }
                TextButton(onChoose, enabled = !busy) { Text(if (cover == null) "Choose image" else "Choose another image") }
                cover?.let { Text("${it.width} × ${it.height} · ${it.mimeType.substringAfter('/').uppercase()}", style = MaterialTheme.typography.labelSmall) }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            if (onGrantDocument != null) TextButton(onGrantDocument, enabled = !busy) { Text("Grant write access") }
        }
    }, confirmButton = { if (snapshot?.canEditArtwork == true) TextButton(onSave, enabled = cover != null && !busy) { Text("Save") } },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text("Close") } })
}
