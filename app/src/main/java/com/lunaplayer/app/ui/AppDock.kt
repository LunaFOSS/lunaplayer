package com.lunaplayer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.NavigationAppearance
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackState
import com.lunaplayer.app.playback.PlayerConnection

/** Navigation and the mini-player share one surface; only the mini-player observes the clock. */
@Composable
internal fun AppDock(selected: String, preferences: NavigationAppearance, onNavigate: (String) -> Unit,
    miniPlayer: @Composable () -> Unit = {}, preview: Boolean = false) {
    if (selected == "Player" && preferences.hideOnPlayer) return
    val floating = preferences.style == "floating"
    val shape = RoundedCornerShape(if (floating) LocalAppearance.current.cornerRadius.dp + 8.dp else 0.dp)
    Column(Modifier.fillMaxWidth().then(if (preview) Modifier else Modifier.navigationBarsPadding()).padding(horizontal = if (floating) 12.dp else 0.dp,
        vertical = if (floating) 6.dp else 0.dp)) {
        Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .96f),
            modifier = Modifier.fillMaxWidth(), tonalElevation = 0.dp) {
            Column {
                miniPlayer()
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    preferences.destinations.forEach { destination ->
                        val active = selected.substringBefore('/') == destination
                        val icon = when (destination) {
                            "Library" -> Icons.Rounded.LibraryMusic
                            "Playlists" -> Icons.AutoMirrored.Rounded.QueueMusic
                            "Player" -> Icons.Rounded.Album
                            "Sound" -> Icons.Rounded.Tune
                            else -> Icons.Rounded.Settings
                        }
                        Column(Modifier.weight(1f).heightIn(min = if (preferences.showLabels) 56.dp else 48.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .selectable(active, role = Role.Tab, onClick = { onNavigate(destination) })
                            .semantics { contentDescription = destination }.padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Box(Modifier.clip(RoundedCornerShape(14.dp))
                                .background(if (active && preferences.selectionIndicator == "pill") MaterialTheme.colorScheme.primary.copy(alpha = .14f) else Color.Transparent)
                                .padding(horizontal = 14.dp, vertical = 4.dp)) {
                                Icon(icon, null, Modifier.size(23.dp), tint = if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (preferences.selectionIndicator == "dot") Box(Modifier.size(4.dp)
                                .clip(RoundedCornerShape(2.dp)).background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent))
                            if (preferences.showLabels) Text(destination, style = MaterialTheme.typography.labelSmall,
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DockMiniPlayer(state: PlaybackState, repository: LibraryRepository, connection: PlayerConnection,
    preferences: NavigationAppearance, onOpen: () -> Unit, favorite: Boolean = false, onFavorite: () -> Unit = {}) {
    val track = state.currentTrack ?: return
    MiniPlayerLayout(track, state.isPlaying, state.positionMs, state.durationMs, preferences,
        artwork = { modifier -> Art(track, repository, modifier, maxSizePx = 160,
            cornerRadius = (LocalAppearance.current.cornerRadius / 2).dp) },
        onOpen = onOpen, onAction = { action -> when (action) {
            "previous" -> connection.previous()
            "next" -> connection.next()
            "play" -> connection.togglePlayPause()
            "favorite" -> onFavorite()
        } }, favorite = favorite, playbackState = state)
}

/** Shared by the dock and editor so every mini-player arrangement has an accurate preview. */
@Composable
internal fun MiniPlayerLayout(track: Track, isPlaying: Boolean, positionMs: Long, durationMs: Long,
    preferences: NavigationAppearance, artwork: @Composable (Modifier) -> Unit,
    onOpen: () -> Unit = {}, onAction: (String) -> Unit = {}, favorite: Boolean = false,
    playbackState: PlaybackState? = null) {
    val feedback = rememberPlaybackFeedback(playbackState ?: PlaybackState(currentTrack = track, isPlaying = isPlaying))
    val comfortable = preferences.miniPlayerLayout == "comfortable"
    val color = if (preferences.miniPlayerBackground == "accent") MaterialTheme.colorScheme.primary.copy(alpha = .1f) else Color.Transparent
    val metadata = when (preferences.miniPlayerMetadata) {
        "album" -> track.album
        "combined" -> listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · ")
        "none" -> ""
        else -> track.artist
    }
    val progress: @Composable () -> Unit = {
        if (preferences.miniPlayerProgress) LinearProgressIndicator(
            progress = { (positionMs.toFloat() / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(2.dp),
            color = MaterialTheme.colorScheme.primary.copy(alpha = .7f), trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .06f),
            drawStopIndicator = {},
        )
    }
    val controls: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            preferences.miniPlayerControls.forEach { action ->
                when (action) {
                    "previous" -> MiniPlayerButton(Icons.Rounded.SkipPrevious, "Previous track", { onAction(action) })
                    "next" -> MiniPlayerButton(Icons.Rounded.SkipNext, "Next track", { onAction(action) })
                    "play" -> IconButton({ onAction(action) }, Modifier.size(48.dp)) {
                        PlaybackActionIcon(feedback, 22.dp)
                    }
                    "favorite" -> MiniPlayerButton(if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (favorite) "Remove favorite" else "Favorite", { onAction(action) })
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val controlsWidth = (preferences.miniPlayerControls.size * 48).dp
    val artworkWidth = if (!preferences.miniPlayerArtwork) 0.dp else if (comfortable) 54.dp else 42.dp
    val minimumTextWidth = 88.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    val placement = if (preferences.miniPlayerControls.size == 4 && maxWidth < controlsWidth + artworkWidth + minimumTextWidth + 38.dp)
        "below" else preferences.miniPlayerControlsPlacement
    Column(Modifier.fillMaxWidth().background(color).clickable(onClick = onOpen)
        .semantics { contentDescription = "Open player" }) {
        if (preferences.miniPlayerProgressPlacement == "top") progress()
        Row(Modifier.padding(start = 12.dp, top = if (comfortable) 12.dp else 8.dp,
            bottom = if (comfortable) 10.dp else 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (placement == "start") controls()
            if (preferences.miniPlayerArtwork) artwork(Modifier.size(if (comfortable) 54.dp else 42.dp))
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(track.title, style = if (comfortable) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val status = when { feedback.error -> "Playback error · Open player"; feedback.loading -> "Loading…"; else -> null }
                if (status != null || metadata.isNotEmpty()) Text(status ?: metadata, style = MaterialTheme.typography.bodySmall,
                    color = if (feedback.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (placement == "end") controls()
        }
        if (placement == "below") Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { controls() }
        if (preferences.miniPlayerProgressPlacement == "bottom") progress()
    }
    }
}

@Composable
private fun MiniPlayerButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp)) { Icon(icon, label, Modifier.size(24.dp)) }
}
