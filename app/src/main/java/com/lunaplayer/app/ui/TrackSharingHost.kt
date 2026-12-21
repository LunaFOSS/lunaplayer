package com.lunaplayer.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.trackShareChooser
import com.lunaplayer.app.debug.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal val LocalTrackSharing = staticCompositionLocalOf<((Track) -> Unit)?> { null }
internal const val SHARE_INTERRUPTED = "Sharing stopped when you left Luna Player. Tap Share again."

// A provider read or log export can finish after the user leaves the activity.
internal fun Context.launchShareChooser(chooser: Intent, lifecycle: Lifecycle): Boolean {
    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
    startActivity(chooser)
    return true
}

/** Keeps sharing alive when its originating track menu or information dialog closes. */
@Composable
internal fun TrackSharingHost(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showProgress by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var request by remember { mutableIntStateOf(0) }
    fun cancel() {
        if (busy) DebugLog.event("Sharing", "Audio share preparation cancelled")
        request++; job?.cancel(); job = null; busy = false; showProgress = false
    }
    LaunchedEffect(busy) {
        showProgress = false
        if (busy) { delay(250); showProgress = true }
    }
    val share: (Track) -> Unit = { track ->
        cancel(); failure = null; busy = true
        DebugLog.event("Sharing", "Audio share preparation started")
        val token = request
        job = scope.launch {
            try {
                val chooser = trackShareChooser(context, track)
                ensureActive()
                if (token != request) return@launch
                if (context.launchShareChooser(chooser, lifecycle)) {
                    DebugLog.event("Sharing", "Android audio share chooser opened")
                } else {
                    failure = SHARE_INTERRUPTED
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: ActivityNotFoundException) {
                DebugLog.event("Sharing", "Audio share handler unavailable", error)
                if (token == request) failure = "No installed app can share this audio file."
            }
            catch (error: SecurityException) {
                DebugLog.event("Sharing", "Audio share permission unavailable", error)
                if (token == request) failure = "Luna Player no longer has permission to share this file. Import it again to restore access."
            }
            catch (error: Exception) {
                DebugLog.event("Sharing", "Audio share preparation failed", error)
                if (token == request) failure = error.message ?: "The audio file could not be shared."
            }
            finally { if (token == request) { busy = false; job = null } }
        }
    }
    CompositionLocalProvider(LocalTrackSharing provides share, content = content)
    if (showProgress && busy) AlertDialog(onDismissRequest = ::cancel,
        title = { Text("Preparing audio file") }, text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                Text("Checking that the file is available…")
            }
        }, confirmButton = { TextButton(::cancel) { Text("Cancel") } })
    failure?.let { message -> AlertDialog(onDismissRequest = { failure = null },
        title = { Text("Couldn’t share audio file") }, text = { Text(message) },
        confirmButton = { TextButton({ failure = null }) { Text("Close") } }) }
}
