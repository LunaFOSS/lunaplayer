package com.lunaplayer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.*

/** Shared by real rows, real tiles, and the editor: no preview-only metadata rules. */
@Composable
internal fun LibraryTrackText(track: Track, presentation: LibraryPresentation, layout: String, playing: Boolean = false,
    playCount: Long? = null, badge: @Composable () -> Unit) {
    val labels = libraryTrackLabels(track, presentation, layout)
    Text(labels.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = if (layout == "grid") MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
        color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    @Composable fun secondary(value: String) {
        Text(value, maxLines = if (presentation.metadataFields != null && layout in listOf("grid", "detailed")) 2 else 1,
            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val trailingDetails = layout == "detailed" && presentation.metadataFields == null
    (if (trailingDetails) labels.lines.take(1) else labels.lines).forEach { secondary(it) }
    if (playCount != null) secondary(if (playCount == 1L) "1 play" else "$playCount plays")
    if (!presentation.titlesOnly && (presentation.showFormat || labels.yearBesideFormat != null ||
            (layout == "grid" && presentation.metadataFields == null && presentation.showsTrackNumber(layout)))) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (layout == "grid" && presentation.metadataFields == null && presentation.showsTrackNumber(layout))
                LibraryMetadataField.DISC_TRACK.value(track)?.let { SmallLabel(it) }
            if (presentation.showFormat) Box(Modifier.weight(1f, fill = false)) { badge() }
            labels.yearBesideFormat?.let { SmallLabel(it) }
        }
    }
    if (trailingDetails) labels.lines.drop(1).forEach { secondary(it) }
}

private val previewTrack = Track("preview", "", "Northern lights", artist = "Mira Sol", album = "After hours",
    albumArtist = "Mira Sol & friends", year = 2025, genre = "Electronic", trackNumber = 3, discNumber = 1,
    durationMs = 224_000, fileName = "03 - Northern lights.flac", folder = "Music/After hours")

@Composable
internal fun LibraryTrackPreview(layout: String, presentation: LibraryPresentation) {
    Column(Modifier.fillMaxWidth().testTag("List presentation preview").clip(RoundedCornerShape(12.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Preview · example track", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (layout == "grid") {
            Column(Modifier.widthIn(max = 176.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (presentation.showArtwork) PreviewArtwork(Modifier.fillMaxWidth().aspectRatio(1f))
                LibraryTrackText(previewTrack, presentation, layout) { FormatBadge("FLAC · 24-bit · 96 kHz") }
                if (presentation.showsDuration(layout)) SmallLabel(formatDuration(previewTrack.durationMs))
            }
        } else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (presentation.showArtwork) PreviewArtwork(Modifier.size(if (layout == "compact") 42.dp else 52.dp))
            Column(Modifier.weight(1f).padding(start = if (presentation.showArtwork) 12.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(if (layout == "compact") 2.dp else 3.dp)) {
                LibraryTrackText(previewTrack, presentation, layout) { FormatBadge("FLAC · 24-bit · 96 kHz") }
            }
            if (presentation.showsDuration(layout)) SmallLabel(formatDuration(previewTrack.durationMs), Modifier.padding(start = 6.dp))
            Icon(Icons.Rounded.MoreVert, null, Modifier.padding(start = 8.dp).size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PreviewArtwork(modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.MusicNote, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}
