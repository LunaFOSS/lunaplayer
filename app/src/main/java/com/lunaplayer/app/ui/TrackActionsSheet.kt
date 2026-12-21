package com.lunaplayer.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.MetadataText
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.formatDuration

/** Stable IDs belong to the action, independently of its current label (for example Favorite). */
internal data class TrackAction(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

internal data class TrackActionGroup(
    val id: String,
    val title: String,
    val actions: List<TrackAction>,
    val twoColumns: Boolean = false,
)

/** One identity and action hierarchy for library tracks, the player, and queue entries.
 * Only cached Track fields are formatted here; Art uses the existing background thumbnail loader.
 * Dismissal precedes every callback so a destination never opens underneath the old sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrackActionsSheet(
    track: Track,
    repository: LibraryRepository,
    groups: List<TrackActionGroup>,
    onDismiss: () -> Unit,
) {
    // Modal sheets own a ComposeView. Carry the app's chosen text scale into that view.
    val contentDensity = LocalDensity.current
    var actionTaken by remember(track.id) { mutableStateOf(false) }
    val visibleGroups = groups.filter { it.actions.isNotEmpty() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = false,
        dragHandle = null,
        sheetMaxWidth = 640.dp,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        CompositionLocalProvider(LocalDensity provides contentDensity) {
            // Keep the sheet's own window full height so its bottom anchor stays correct.
            BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight(.9f).testTag("Track actions sheet")) {
                val compact = maxHeight < 420.dp
                val allowTwoColumns = maxWidth >= 360.dp && contentDensity.fontScale <= 1.2f
                Column(Modifier.fillMaxSize()) {
                    TrackActionsIdentity(track, repository, compact, onDismiss)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
                    val scroll = rememberLazyListState()
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().testTag("Track actions content"),
                            state = scroll,
                            contentPadding = PaddingValues(start = 16.dp, end = StandardScrollContentEnd, top = 8.dp, bottom = 20.dp),
                            overscrollEffect = null,
                        ) {
                            visibleGroups.forEachIndexed { groupIndex, group ->
                                item(key = "${group.id}:heading", contentType = "heading") {
                                    if (groupIndex > 0) HorizontalDivider(
                                        Modifier.padding(top = 12.dp, bottom = 8.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f),
                                    )
                                    Text(group.title, Modifier.padding(start = 8.dp, top = 10.dp, bottom = 8.dp).semantics { heading() },
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                val rows = group.actions.chunked(if (group.twoColumns && allowTwoColumns) 2 else 1)
                                rows.forEach { row ->
                                    item(key = "${group.id}:${row.first().id}", contentType = "actions") {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            row.forEach { action ->
                                                TrackActionButton(action, Modifier.weight(1f), !actionTaken) {
                                                    if (!actionTaken) {
                                                        actionTaken = true
                                                        onDismiss()
                                                        action.onClick()
                                                    }
                                                }
                                            }
                                            if (row.size == 1 && group.twoColumns && allowTwoColumns) Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                        FastScrollOverlay(scroll)
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackActionsIdentity(track: Track, repository: LibraryRepository, compact: Boolean, onDismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag("Track actions header").padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Art(track, repository, Modifier.padding(top = 4.dp).size(if (compact) 56.dp else 80.dp),
            maxSizePx = 256, cornerRadius = 10.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp, top = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(MetadataText.display(track.title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            Text(MetadataText.display(track.artist), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(MetadataText.display(track.album), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(trackActionMetadata(track), Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onDismiss) { Icon(Icons.Rounded.Close, "Close track options") }
    }
}

private fun trackActionMetadata(track: Track): String = buildList {
    if (track.durationMs > 0) add(formatDuration(track.durationMs))
    add(track.format)
}.joinToString(" · ")

@Composable
private fun TrackActionButton(action: TrackAction, modifier: Modifier, sheetEnabled: Boolean, onClick: () -> Unit) {
    val enabled = sheetEnabled && action.enabled
    val foreground = if (action.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val color = if (enabled) foreground else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)
    Surface(modifier = modifier.padding(vertical = 2.dp), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow, contentColor = color) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("Track action ${action.id}")
            .semantics(mergeDescendants = true) {
                if (action.destructive) stateDescription = "Destructive action"
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(action.icon, null, Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(action.label, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
