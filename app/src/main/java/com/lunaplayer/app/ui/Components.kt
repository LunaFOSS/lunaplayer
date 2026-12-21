package com.lunaplayer.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.lunaplayer.app.data.*
import kotlinx.coroutines.delay

/** Scrolling lists defer new disk reads; already decoded thumbnails remain visible. */
val LocalArtworkLoading = compositionLocalOf { true }

@Composable
fun Art(track: Track?, repository: LibraryRepository, modifier: Modifier = Modifier, maxSizePx: Int = 720,
        allowEmbedded: Boolean = true, loadAllowed: Boolean = true, cornerRadius: Dp = 6.dp) {
    val shouldLoad = loadAllowed && LocalArtworkLoading.current
    val bitmap by key(repository, track?.uri, track?.size, track?.dateAdded, track?.artworkRevision, track?.artworkUri, maxSizePx, allowEmbedded) {
        val cached = remember { track?.let { repository.cachedThumbnail(it, maxSizePx, allowEmbedded)?.asImageBitmap() } }
        produceState<ImageBitmap?>(cached, shouldLoad) {
            value = if (track == null) null else repository.cachedThumbnail(track, maxSizePx, allowEmbedded)?.asImageBitmap()
            if (track != null && shouldLoad) {
                // Let a touch/fling settle before starting imported-file tag extraction.
                if (value == null && allowEmbedded && maxSizePx <= 384) delay(120)
                value = repository.thumbnail(track, maxSizePx, allowEmbedded)?.asImageBitmap()
            }
        }
    }
    Box(
        modifier.clip(RoundedCornerShape(cornerRadius)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) Image(bitmap!!, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize(.38f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun SmallLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ActionIcon(icon: ImageVector, description: String, onClick: () -> Unit, active: Boolean = false, enabled: Boolean = true) {
    IconButton(onClick, enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(containerColor = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)) {
        Icon(icon, description, tint = if (active) MaterialTheme.colorScheme.primary else if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
    }
}

@Composable
fun FormatBadge(text: String, description: String = text) {
    Text(text, Modifier.clearAndSetSemantics { contentDescription = description },
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun TrackRow(
    track: Track, repository: LibraryRepository, layout: String, presentation: LibraryPresentation,
    favorite: Boolean, playing: Boolean, playCount: Long?, onPlay: () -> Unit, menu: @Composable () -> Unit,
) {
    val compact = layout == "compact"
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(6.dp))
        .semantics { selected = playing }
        .background(if (playing) MaterialTheme.colorScheme.primary.copy(alpha = .08f) else Color.Transparent)
        .clickable(onClick = onPlay).padding(start = 8.dp, top = if (compact) 5.dp else 9.dp, bottom = if (compact) 5.dp else 9.dp), verticalAlignment = Alignment.CenterVertically) {
        if (presentation.showArtwork) Art(track, repository, Modifier.size(if (compact) 42.dp else 52.dp), maxSizePx = 160,
            allowEmbedded = track.id.startsWith("import:") && track.artworkUri == null)
        Column(Modifier.weight(1f).padding(start = if (presentation.showArtwork) 12.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp)) {
            LibraryTrackText(track, presentation, layout, playing, playCount) { TechnicalBadge(track, repository) }
        }
        if (presentation.showsDuration(layout) || favorite) Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(start = 6.dp)) {
            if (presentation.showsDuration(layout)) Text(formatDuration(track.durationMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (favorite) Icon(Icons.Rounded.Favorite, "Favorite", Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
        }
        menu()
    }
}

@Composable
fun TechnicalBadge(track: Track, repository: LibraryRepository) {
    val load = LocalArtworkLoading.current
    val properties by key(track.uri, track.size, track.dateAdded) {
        produceState(repository.audioProperties.cached(track), load) {
            if (load && value == null) { delay(160); value = repository.audioProperties.read(track) }
        }
    }
    FormatBadge(properties?.badge(track.format) ?: track.format, properties?.description(track.format) ?: track.format)
}

@Composable
internal fun TrackMenu(
    track: Track, repository: LibraryRepository, favorite: Boolean, onFavorite: () -> Unit, onNext: () -> Unit,
    onEnqueue: () -> Unit, onPlaylist: () -> Unit, onDetails: () -> Unit, onRemove: (() -> Unit)?,
    onPlaybackRules: () -> Unit, onDelete: () -> Unit,
) {
    var expanded by remember(track.id) { mutableStateOf(false) }
    val share = LocalTrackSharing.current
    val navigate = LocalTrackNavigation.current
    ActionIcon(Icons.Rounded.MoreVert, "Options for ${track.title}", { expanded = true })
    if (expanded) TrackActionsSheet(track, repository, listOf(
        TrackActionGroup("playback", "Playback", buildList {
            add(TrackAction("next", "Play next", Icons.Rounded.SkipNext, onClick = onNext))
            add(TrackAction("enqueue", "Add to queue", Icons.AutoMirrored.Rounded.PlaylistAdd, onClick = onEnqueue))
            add(TrackAction("rules", "Playback rules", Icons.Rounded.Tune, onClick = onPlaybackRules))
        }, twoColumns = true),
        TrackActionGroup("collection", "Collection", buildList {
            add(TrackAction("favorite", if (favorite) "Remove favorite" else "Favorite",
                if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, onClick = onFavorite))
            add(TrackAction("playlist", "Add to playlist", Icons.AutoMirrored.Rounded.PlaylistAdd, onClick = onPlaylist))
            if (onRemove != null) add(TrackAction("remove-playlist", "Remove from playlist", Icons.Rounded.PlaylistRemove, onClick = onRemove))
        }, twoColumns = true),
        trackBrowseActions(track, navigate),
        TrackActionGroup("file", "File and information", buildList {
            add(TrackAction("details", "Track information", Icons.Rounded.Info, onClick = onDetails))
            if (share != null) add(TrackAction("share", "Share audio file", Icons.Rounded.Share) { share(track) })
        }, twoColumns = true),
        TrackActionGroup("device", "On this device", listOf(
            TrackAction("delete", "Delete from device", Icons.Rounded.DeleteForever, destructive = true, onClick = onDelete))),
    ), onDismiss = { expanded = false })
}

@Composable
internal fun TrackTile(
    track: Track, repository: LibraryRepository, presentation: LibraryPresentation,
    playing: Boolean, playCount: Long?, onPlay: () -> Unit, menu: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).semantics { selected = playing }
        .background(when {
            playing -> MaterialTheme.colorScheme.primary.copy(alpha = .08f)
            !presentation.showArtwork -> MaterialTheme.colorScheme.surfaceContainerLow
            else -> Color.Transparent
        }).clickable(onClick = onPlay).padding(if (presentation.showArtwork) 0.dp else 8.dp)) {
        if (presentation.showArtwork) Art(track, repository, Modifier.fillMaxWidth().aspectRatio(1f), maxSizePx = 384,
            allowEmbedded = track.id.startsWith("import:") && track.artworkUri == null)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                LibraryTrackText(track, presentation, "grid", playing, playCount) { TechnicalBadge(track, repository) }
            }
            menu()
        }
        if (presentation.showsDuration("grid")) SmallLabel(formatDuration(track.durationMs))
    }
}
