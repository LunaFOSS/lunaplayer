package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.playback.PlaybackState
import kotlinx.coroutines.delay

/** One interpretation of playback for the player, dock, artwork action and accessibility. */
internal data class PlaybackFeedback(
    val pause: Boolean,
    val retry: Boolean,
    val loading: Boolean,
    val error: Boolean,
) {
    val actionLabel get() = when { retry -> "Retry playback"; pause -> "Pause"; else -> "Play" }
    val statusLabel get() = when {
        error && retry -> "Can't play · Details"
        error -> "Playback issue · Details"
        loading -> "Loading…"
        else -> null
    }
}

internal fun playbackFeedback(state: PlaybackState, showLoading: Boolean = state.isLoading): PlaybackFeedback {
    val retry = state.error != null && state.retryablePlaybackError && !state.isPlaying && !state.isLoading
    return PlaybackFeedback(pause = !retry && (state.playWhenReady || state.isPlaying), retry = retry,
        loading = showLoading, error = state.error != null)
}

@Composable
internal fun rememberPlaybackFeedback(state: PlaybackState): PlaybackFeedback {
    var loading by remember(state.currentTrack?.id) { mutableStateOf(false) }
    LaunchedEffect(state.currentTrack?.id, state.isLoading) {
        loading = false
        // Fast local opens should not flash a spinner between every pair of songs.
        if (state.isLoading) { delay(200); loading = true }
    }
    return playbackFeedback(state, showLoading = loading && state.isLoading)
}

@Composable
internal fun PlaybackActionIcon(feedback: PlaybackFeedback, iconSize: Dp) {
    Box(Modifier.size(iconSize + 10.dp), contentAlignment = Alignment.Center) {
        if (feedback.loading) CircularProgressIndicator(Modifier.fillMaxSize().testTag("Playback loading")
            .semantics { contentDescription = "Loading audio" }, strokeWidth = 1.5.dp,
            color = LocalContentColor.current.copy(alpha = .65f))
        Icon(when { feedback.retry -> Icons.Rounded.Refresh; feedback.pause -> Icons.Rounded.Pause
            else -> Icons.Rounded.PlayArrow }, feedback.actionLabel, Modifier.size(iconSize))
    }
}

@Composable
internal fun PlaybackErrorDialog(error: String, onRetry: (() -> Unit)?, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Playback error") },
        text = { Text(error) }, confirmButton = {
            if (onRetry != null) TextButton({ onDismiss(); onRetry() }) { Text("Retry playback") }
            else TextButton(onDismiss) { Text("Close") }
        }, dismissButton = { if (onRetry != null) TextButton(onDismiss) { Text("Close") } })
}
