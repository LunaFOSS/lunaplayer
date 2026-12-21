package com.lunaplayer.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.DeletionPermission
import com.lunaplayer.app.DeletionPermissionResult
import com.lunaplayer.app.TrackDeletionCoordinator
import com.lunaplayer.app.data.Track

@Composable
internal fun TrackDeletionHost(coordinator: TrackDeletionCoordinator) {
    val state by coordinator.state.collectAsState()
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        coordinator.permissionResult(DeletionPermissionResult(it.resultCode == Activity.RESULT_OK))
    }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        coordinator.permissionResult(DeletionPermissionResult(it.resultCode == Activity.RESULT_OK && it.data?.data != null,
            it.data?.data, it.data?.flags ?: 0))
    }
    val storage = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        coordinator.permissionResult(DeletionPermissionResult(it))
    }
    val current = state ?: return
    val prompt = current.prompt
    LaunchedEffect(prompt?.id) {
        if (prompt != null && !prompt.launched) {
            coordinator.promptLaunched(prompt.id)
            try {
                when (val permission = prompt.permission) {
                    is DeletionPermission.System -> system.launch(IntentSenderRequest.Builder(permission.sender).build())
                    DeletionPermission.Storage -> storage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    DeletionPermission.Document -> document.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        type = "audio/*"; addCategory(Intent.CATEGORY_OPENABLE)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                        putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(current.track.uri))
                    })
                }
            } catch (failure: Exception) {
                coordinator.launchFailed("Android could not open deletion permission. The file was kept. ${failure.message.orEmpty()}")
            }
        }
    }
    DeleteFromDeviceDialog(current.track, current.busy, prompt != null, coordinator::cancel, coordinator::confirm)
}

@Composable
internal fun DeleteFromDeviceDialog(track: Track, busy: Boolean, awaitingPermission: Boolean = false,
    onCancel: () -> Unit, onConfirm: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(busy) { if (!busy) cancelFocus.requestFocus() }
    AlertDialog(onDismissRequest = { if (!busy) onCancel() }, title = { Text("Delete FROM DEVICE?") }, text = {
        val scroll = rememberScrollState()
        Box {
            Column(Modifier.verticalScroll(scroll).padding(end = StandardScrollContentEnd), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("IRREVERSIBLE", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)
                Text("This permanently deletes the audio file from device storage. It cannot be undone.")
                Text(track.title, style = MaterialTheme.typography.titleMedium)
                Text(Uri.parse(track.uri).let { if (it.scheme == "file") it.path.orEmpty() else track.uri },
                    style = MaterialTheme.typography.bodySmall)
                if (Uri.parse(track.uri).scheme == "file") Text("This is Luna Player’s imported copy. The original file outside Luna Player is unchanged.",
                    style = MaterialTheme.typography.bodySmall)
                Text("All references to this file will also be removed from the library, favorites, playlists, and playback queue.",
                    style = MaterialTheme.typography.bodySmall)
                if (busy) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(if (awaitingPermission) "Waiting for Android’s permission…" else "Checking and deleting…", style = MaterialTheme.typography.bodySmall)
                }
            }
            FastScrollOverlay(scroll)
        }
    }, confirmButton = {
        TextButton(onConfirm, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Text("Delete from device")
        }
    }, dismissButton = {
        TextButton(onCancel, enabled = !busy, modifier = Modifier.focusRequester(cancelFocus)) { Text("Cancel") }
    })
}
