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
import androidx.compose.runtime.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.LayoutDirection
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
    val landscape = selected != "Player" && isLandscapeWindow()
    val inset = when {
        preview -> Modifier
        landscape -> Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
        else -> Modifier.navigationBarsPadding()
    }
    BoxWithConstraints(Modifier.fillMaxWidth().then(inset).padding(horizontal = if (floating) 12.dp else 0.dp,
        vertical = if (!floating) 0.dp else if (landscape) 4.dp else 6.dp)) {
        val count = preferences.destinations.size
        // Large interface scales can fit unlabelled destinations closer together and
        // still provide at least 48 system dp per touch target.
        val slot = (48.dp / LocalAppearance.current.uiScale.coerceAtLeast(1f)).coerceAtLeast(40.dp)
        val minimumNav = slot * count + 8.dp
        val minLabelSpace = (count * 50).dp * LocalDensity.current.fontScale + 8.dp
        Surface(shape = shape, color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = .96f),
            modifier = Modifier.fillMaxWidth(), tonalElevation = 0.dp) {
            if (landscape) {
                // An empty mini-player measures zero. The navigation then takes the whole bar.
                val labelWidth = if (preferences.showLabels) 68.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f) else 56.dp
                val minimumMini = (preferences.miniPlayerControls.size * 48 + 116).dp +
                    if (preferences.miniPlayerArtwork) 54.dp else 0.dp
                val needsMenu = maxWidth < minimumNav + 164.dp
                val nav = if (needsMenu) (maxWidth * .38f).coerceAtMost(144.dp)
                    else (labelWidth * count + 8.dp).coerceAtMost(maxWidth - minimumMini).coerceAtLeast(minimumNav)
                val miniWidth = maxWidth - nav
                val divider = MaterialTheme.colorScheme.outlineVariant
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.widthIn(max = miniWidth).drawBehind {
                        if (size.width > 0f) {
                            val x = if (layoutDirection == LayoutDirection.Ltr) size.width else 0f
                            drawLine(divider, Offset(x, size.height * .2f), Offset(x, size.height * .8f), 1.dp.toPx())
                        }
                    }) {
                        CompositionLocalProvider(LocalDockInline provides true) { miniPlayer() }
                    }
                    BoxWithConstraints(Modifier.weight(1f)) {
                        // Only consider a menu when we allocated less than a full row. Dp
                        // measured back from pixels may be a fraction below minimumNav.
                        if (needsMenu && maxWidth < minimumNav) {
                            DockMenu(selected, preferences.destinations, onNavigate)
                        } else {
                            DockDestinations(selected, preferences, onNavigate, Modifier.fillMaxWidth(), compact = true,
                                showLabels = preferences.showLabels && maxWidth >= minLabelSpace)
                        }
                    }
                }
            } else {
                Column {
                    miniPlayer()
                    DockDestinations(selected, preferences, onNavigate, Modifier.fillMaxWidth(), compact = landscape)
                }
            }
        }
    }
}

private val LocalDockInline = staticCompositionLocalOf { false }

/** Split-screen or a large interface scale can leave too little space for a row of tabs. */
@Composable
private fun DockMenu(selected: String, destinations: List<String>, onNavigate: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    TextButton({ expanded = true }, Modifier.fillMaxWidth()) {
        Text(selected.substringBefore('/'), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Rounded.ArrowDropDown, "Navigation destinations")
    }
    DropdownMenu(expanded, { expanded = false }) {
        destinations.forEach { destination ->
            DropdownMenuItem({ Text(destination) }, { expanded = false; onNavigate(destination) })
        }
    }
}

@Composable
private fun DockDestinations(selected: String, preferences: NavigationAppearance,
    onNavigate: (String) -> Unit, modifier: Modifier, compact: Boolean, showLabels: Boolean = preferences.showLabels) {
    Row(modifier.padding(horizontal = 4.dp, vertical = if (compact) 0.dp else 4.dp),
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
            Column(Modifier.weight(1f).heightIn(min = if (showLabels && !compact) 56.dp else 48.dp)
                .clip(RoundedCornerShape(16.dp))
                .selectable(active, role = Role.Tab, onClick = { onNavigate(destination) })
                .semantics { contentDescription = destination }.padding(vertical = if (compact) 3.dp else 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Box(Modifier.clip(RoundedCornerShape(14.dp))
                    .background(if (active && preferences.selectionIndicator == "pill") MaterialTheme.colorScheme.primary.copy(alpha = .14f) else Color.Transparent)
                    .padding(horizontal = if (compact) 10.dp else 14.dp, vertical = 4.dp)) {
                    Icon(icon, null, Modifier.size(23.dp), tint = if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (preferences.selectionIndicator == "dot") Box(Modifier.size(4.dp)
                    .clip(RoundedCornerShape(2.dp)).background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent))
                if (showLabels) Text(destination, style = MaterialTheme.typography.labelSmall,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    val controls: @Composable (Boolean) -> Unit = { collapse ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            val visible = if (collapse) listOf("play") else preferences.miniPlayerControls
            visible.forEach { action ->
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
            if (collapse) {
                var expanded by remember { mutableStateOf(false) }
                Box {
                    MiniPlayerButton(Icons.Rounded.MoreVert, "More playback controls", { expanded = true })
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        for (action in preferences.miniPlayerControls) {
                            val label = when (action) {
                                "next" -> "Next track"
                                "previous" -> "Previous track"
                                "favorite" -> if (favorite) "Remove favorite" else "Favorite"
                                else -> continue
                            }
                            DropdownMenuItem({ Text(label) }, { expanded = false; onAction(action) })
                        }
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val inline = LocalDockInline.current
        val controlsWidth = (preferences.miniPlayerControls.size * 48).dp
        val artworkWidth = if (!preferences.miniPlayerArtwork) 0.dp else if (comfortable) 54.dp else 42.dp
        val minimumTextWidth = (if (inline) 52.dp else 88.dp) * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
        // Keep the title and 48 dp controls usable in a short scaled window.
        val placement = when {
            inline && preferences.miniPlayerControlsPlacement == "below" && maxHeight < 320.dp -> "end"
            !inline && preferences.miniPlayerControls.size == 4 &&
                maxWidth < controlsWidth + artworkWidth + minimumTextWidth + 38.dp -> "below"
            else -> preferences.miniPlayerControlsPlacement
        }
        val besideTitle = inline && placement != "below"
        val collapse = besideTitle && preferences.miniPlayerControls.size > 2 &&
            maxWidth < controlsWidth + minimumTextWidth + 38.dp
        val visibleControls = if (collapse) 96.dp else controlsWidth
        val tight = besideTitle && maxWidth < visibleControls + minimumTextWidth + 38.dp
        val showArtwork = preferences.miniPlayerArtwork && (!besideTitle ||
            maxWidth >= visibleControls + artworkWidth + minimumTextWidth + 38.dp)
        Column(Modifier.fillMaxWidth().background(color).clickable(onClick = onOpen)
            .semantics { contentDescription = "Open player" }) {
            if (preferences.miniPlayerProgressPlacement == "top") progress()
            Row(Modifier.padding(start = if (tight) 4.dp else 12.dp, top = if (inline) 3.dp else if (comfortable) 12.dp else 8.dp,
                bottom = if (inline) 3.dp else if (comfortable) 10.dp else 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (placement == "start") controls(collapse)
                if (showArtwork) artwork(Modifier.size(artworkWidth))
                Column(Modifier.weight(1f).padding(horizontal = if (tight) 4.dp else 10.dp)) {
                    Text(track.title, style = if (comfortable) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val status = when { feedback.error -> "Playback error · Open player"; feedback.loading -> "Loading…"; else -> null }
                    if (status != null || metadata.isNotEmpty()) Text(status ?: metadata, style = MaterialTheme.typography.bodySmall,
                        color = if (feedback.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (placement == "end") controls(collapse)
            }
            if (placement == "below") Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { controls(false) }
            if (preferences.miniPlayerProgressPlacement == "bottom") progress()
        }
    }
}

@Composable
private fun MiniPlayerButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp)) { Icon(icon, label, Modifier.size(24.dp)) }
}
