package com.lunaplayer.app.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.lunaplayer.app.LibraryState
import com.lunaplayer.app.LunaViewModel
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.*
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(
    vm: LunaViewModel, library: LibraryState, state: PlaybackState,
    onLibrary: () -> Unit, onQueue: () -> Unit, onSound: () -> Unit,
    onDetails: (Track) -> Unit, onPlaylist: (Track) -> Unit, modifier: Modifier = Modifier,
    onArtist: (Track) -> Unit = {}, onAlbum: (Track) -> Unit = {}, onTitle: (Track) -> Unit = {},
    onCustomize: () -> Unit = {}, onDelete: (Track) -> Unit = {},
    onDismiss: () -> Unit = onLibrary,
) {
    val track = state.currentTrack
    if (track == null) {
        Column(modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Text("Player", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(top = 16.dp))
            Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(state.error ?: "No track selected", style = MaterialTheme.typography.titleLarge,
                    color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onLibrary, Modifier.padding(top = 12.dp)) { Text("Open library") }
            }
        }
        return
    }
    var bookmark by remember { mutableStateOf(false) }
    var sleep by remember { mutableStateOf(false) }
    var sleepDuration by remember { mutableStateOf(false) }
    var showRules by remember { mutableStateOf(false) }
    var showPlaybackError by remember(track.id) { mutableStateOf(false) }
    if (showPlaybackError) PlaybackErrorDialog(state.error ?: "Playback is available again.",
        onRetry = if (playbackFeedback(state).retry) vm.player::togglePlayPause else null,
        onDismiss = { showPlaybackError = false })
    val rules by vm.playbackRules.collectAsState()
    if (bookmark) NameDialog("Bookmark at ${formatDuration(state.positionMs)}", onDismiss = { bookmark = false }) {
        vm.player.addBookmark(it); bookmark = false
    }
    if (showRules) TrackPlaybackRulesDialog(track, rules, vm::setPlaybackRule,
        onResetPosition = { vm.resetResumePosition(track.uri) }, onClose = { showRules = false })
    if (sleep) AlertDialog(onDismissRequest = { sleep = false }, title = { Text("Sleep timer") }, text = {
        Text(if (state.sleepEndTimeMs != null || state.sleepFinishingTrack) "A sleep timer is active." else "Choose when playback stops.")
    }, confirmButton = { TextButton({ sleep = false; sleepDuration = true }) { Text("Set duration") } },
        dismissButton = { TextButton({ vm.player.cancelSleepTimer(); sleep = false },
            enabled = state.sleepEndTimeMs != null || state.sleepFinishingTrack) { Text("Cancel timer") } })
    if (sleepDuration) SoundNumberDialog("Sleep timer minutes", 30f, 1f..1440f, { sleepDuration = false }) {
        vm.player.setSleepTimer(it.toInt()); sleepDuration = false
    }
    val context = LocalContext.current.applicationContext
    val waveforms = remember(context) { WaveformRepository(context) }
    val waveformAnalysis = if (library.settings.waveformSeekbar) {
        val observation = remember(track.uri, track.size, track.dateAdded) { waveforms.observe(track) }
        observation.collectAsState().value
    } else null
    val content: @Composable () -> Unit = {
        PlayerLayout(
            track = track, state = state, modifier = modifier,
            artwork = { item, size -> Art(item, vm.repository, size, cornerRadius = 0.dp) },
            menu = { PlayerMenu(vm, library, state, onSound, onDetails, onPlaylist, onCustomize, onDelete) },
            favorite = track.id in library.favorites, onFavorite = { vm.favorite(track) },
            onPlaylist = { onPlaylist(track) },
            onPlayPause = vm.player::togglePlayPause, onPrevious = vm.player::previous,
            onNext = vm.player::next, onSeek = vm.player::seekTo,
            onPreviousGesture = { restart -> if (restart) vm.player.seekTo(0) else vm.player.previousTrack() },
            onShuffle = { vm.player.setShuffle(!state.shuffle) }, onQueue = onQueue,
            onLibrary = onLibrary, onDismiss = onDismiss, gesturesEnabled = library.settings.playerGestures,
            onArtist = { onArtist(track) }, onAlbum = { onAlbum(track) }, onTitle = { onTitle(track) },
            onRepeat = vm.player::cycleRepeat,
            waveform = waveformAnalysis?.waveform, waveformLoading = waveformAnalysis?.running == true,
            waveformError = waveformAnalysis?.error, onWaveformRetry = { waveforms.retry(track) },
            technicalInfo = { TechnicalBadge(track, vm.repository) },
            appearance = library.settings.appearance.player,
            landscapeAppearance = library.settings.appearance.landscapePlayer, onSound = onSound,
            onDetails = { onDetails(track) }, onCustomize = onCustomize,
            onBookmark = { bookmark = true }, onSleep = { sleep = true }, onRules = { showRules = true },
            onStopAfter = { vm.player.setPlaybackOptions(state.options.copy(stopAfterCurrent = !state.options.stopAfterCurrent)) },
            onPlaybackError = { showPlaybackError = true },
        )
    }
    if (LocalPlayerBackdropProvided.current) content()
    else ArtworkPlayerTheme(track, vm.repository, library.settings.artworkBackground,
        library.settings.animateArtworkBackground, appearance = library.settings.appearance, content = content)
}

/** Artwork, metadata and transport fit one viewport; secondary actions adapt to its width. */
@Composable
internal fun PlayerLayout(
    track: Track, state: PlaybackState,
    artwork: @Composable (Track, Modifier) -> Unit,
    menu: @Composable () -> Unit,
    onPlayPause: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit,
    onSeek: (Long) -> Unit, onShuffle: () -> Unit, onQueue: () -> Unit,
    modifier: Modifier = Modifier,
    onLibrary: () -> Unit = {}, gesturesEnabled: Boolean = false, waveform: Waveform? = null,
    technicalInfo: (@Composable () -> Unit)? = null,
    onArtist: () -> Unit = {}, onAlbum: () -> Unit = {}, onRepeat: () -> Unit = {}, onTitle: () -> Unit = {},
    waveformLoading: Boolean = false, waveformError: String? = null, onWaveformRetry: () -> Unit = {},
    favorite: Boolean = false, onFavorite: () -> Unit = {}, onPlaylist: () -> Unit = {},
    appearance: PlayerAppearance = PlayerAppearance(),
    onSound: () -> Unit = {}, onDetails: () -> Unit = {}, onCustomize: () -> Unit = {},
    onBookmark: () -> Unit = {}, onSleep: () -> Unit = {}, onRules: () -> Unit = {}, onStopAfter: () -> Unit = {},
    onPreviousGesture: ((restart: Boolean) -> Unit)? = null,
    landscapeAppearance: PlayerAppearance? = null,
    onPlaybackError: () -> Unit = {},
    onDismiss: () -> Unit = onLibrary,
) {
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().testTag("player-layout")) {
    val feedback = rememberPlaybackFeedback(state)
    // Choose from the actual available viewport, including split-screen and preview windows.
    val look = (if (maxWidth > maxHeight) landscapeAppearance ?: appearance else appearance).normalized()
    var navigationRequest by remember { mutableStateOf<TrackNavigation?>(null) }
    var controlsVisible by remember(track.id) { mutableStateOf(true) }
    LaunchedEffect(controlsVisible, track.id) {
        if (!controlsVisible) { delay(3_000); controlsVisible = true }
    }
    val command: (String) -> Unit = { action ->
        when (action) {
            "queue" -> onQueue()
            "library" -> onLibrary()
            "sound" -> onSound()
            "details" -> onDetails()
            "customize" -> onCustomize()
            "favorite" -> onFavorite()
            "playlist" -> onPlaylist()
            "play" -> onPlayPause()
            "artist" -> onArtist()
            "album" -> onAlbum()
            "shuffle" -> onShuffle()
            "repeat" -> onRepeat()
            "bookmark" -> onBookmark()
            "sleep" -> onSleep()
            "rules" -> onRules()
            "stop-after" -> onStopAfter()
            "controls" -> controlsVisible = !controlsVisible
        }
    }
    val previous = { navigationRequest = TrackNavigation(track.id, -1); onPrevious() }
    val next = { navigationRequest = TrackNavigation(track.id, 1); onNext() }
    val previousGesture: (Boolean) -> Unit = { restart ->
        if (!restart) navigationRequest = TrackNavigation(track.id, -1)
        onPreviousGesture?.invoke(restart) ?: onPrevious()
    }
    val targetIndex: (Int) -> Int? = { direction ->
        val target = state.index + direction
        when {
            target in state.queue.indices -> target
            state.repeatMode == Player.REPEAT_MODE_ALL && state.queue.isNotEmpty() ->
                if (direction > 0) 0 else state.queue.lastIndex
            else -> null
        }
    }
    val changesTrack: (Int) -> Boolean = { direction ->
        targetIndex(direction)?.let { state.queue.getOrNull(it)?.id != track.id } == true
    }
    val requestedDirection = remember(track.id) { navigationRequest?.takeIf { it.sourceId != track.id }?.direction }
    val animatedTrack = AnimatedPlayerTrack(track, state.index, requestedDirection)
    LaunchedEffect(navigationRequest, track.id) {
        val request = navigationRequest ?: return@LaunchedEffect
        if (request.sourceId == track.id) delay(1_500)
        navigationRequest = null
    }
    val gesture = artworkGestures(animatedTrack, gesturesEnabled, previousGesture, next,
        { command(look.swipeUp) }, { if (look.swipeDown == "library") onDismiss() else command(look.swipeDown) },
        downDismisses = look.swipeDown == "library", motion = look.motion,
        upEnabled = look.swipeUp != "none", downEnabled = look.swipeDown != "none",
        skipChangesTrack = changesTrack,
        restartPrevious = { state.options.shouldRestartOnPrevious(state.positionMs) || targetIndex(-1) == null })
        // The mini-player appears as soon as navigation changes. Keep the outgoing
        // player at its original size through the fade instead of reflowing upward.
        var restingSize by remember { mutableStateOf(maxWidth to maxHeight) }
        SideEffect { if (!gesture.departing.value) restingSize = maxWidth to maxHeight }
        val layoutWidth = if (gesture.departing.value) restingSize.first else maxWidth
        val layoutHeight = if (gesture.departing.value) restingSize.second else maxHeight
        val sideBySide = layoutWidth > layoutHeight * 1.15f
        val edge = if (layoutHeight < 300.dp) 8.dp else 12.dp
        val below = look.actionsPlacement in listOf("below", "artwork-bottom", "transport-top", "transport-bottom") && look.actions.isNotEmpty()
        val metadataRows = when (look.metadata) { "none" -> 0; "separate" -> 2; else -> 1 }
        val sizing = playerSizing(layoutWidth - edge * 2, layoutHeight, LocalDensity.current.fontScale,
            (!sideBySide && layoutHeight < 520.dp) || (sideBySide && layoutHeight < 300.dp),
            sideBySide, metadataRows, below)
        val shortLandscape = sideBySide && layoutHeight - edge * 2 < sizing.minimumHeight(metadataRows, below)
        val metadata: (@Composable (Track, Modifier, Boolean) -> Unit)? = if (metadataRows == 0) null else
            { displayed, placement, active ->
                ArtistAlbumLinks(displayed, onArtist, onAlbum, placement, sizing, active, look)
            }
        val actions: @Composable () -> Unit = {
            Box(Modifier.fillMaxWidth().height(48.dp)) {
                AnimatedVisibility(controlsVisible, enter = fadeIn(tween(if (look.motion == "off") 0 else 180)),
                    exit = fadeOut(tween(if (look.motion == "off") 0 else 180))) {
                    PlayerActions(look.actions, state, favorite, look.showQueuePosition, menu, command,
                        Modifier.fillMaxWidth(), overlay = false, appearance = look)
                }
            }
        }
        val cover: @Composable (Modifier) -> Unit = { placement ->
            PlayerArtwork(animatedTrack, state, artwork, gesture, menu, favorite, command, controlsVisible,
                look, placement)
        }
        Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
            .requiredSize(layoutWidth, layoutHeight).graphicsLayer {
            translationY = gesture.translation.value
            val scale = 1f - .025f * (translationY / gesture.limit)
            scaleX = scale; scaleY = scale
            transformOrigin = TransformOrigin(.5f, 0f)
        }.testTag("player-content")) {
            if (sideBySide) {
                val artworkWidth = if (shortLandscape) layoutWidth * .45f
                    else minOf(layoutHeight - edge * 2, layoutWidth * .43f)
                Row(Modifier.fillMaxSize().padding(horizontal = edge, vertical = edge),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.width(artworkWidth).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            val coverHeight = maxHeight
                            val coverWidth = maxWidth
                            if (shortLandscape && metadata != null) {
                                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    cover(Modifier.size(minOf(coverHeight, coverWidth * .47f) * look.artworkScale))
                                    AnimatedPlayerMetadata(animatedTrack, state.queue.size, gesture,
                                        Modifier.weight(1f), look.motion) { displayed, active ->
                                        // Two rows remain readable in a narrow landscape side column.
                                        ArtistAlbumLinks(displayed, onArtist, onAlbum, Modifier.fillMaxWidth(),
                                            sizing, active, look.copy(metadata = if (look.metadata == "combined") "separate" else look.metadata))
                                    }
                                }
                            } else cover(Modifier.size(minOf(maxWidth, maxHeight) * look.artworkScale))
                        }
                        if ((shortLandscape && below) || (!shortLandscape && look.actionsPlacement == "artwork-bottom")) actions()
                    }
                    PlayerTransport(animatedTrack, state, gesture, onPlayPause, previous, next,
                        onSeek, onShuffle, onRepeat, Modifier.weight(1f).fillMaxHeight(), sizing,
                        metadata = if (shortLandscape) null else metadata, metadataRows = if (shortLandscape) 0 else metadataRows,
                        actions = if (below && !shortLandscape && look.actionsPlacement != "artwork-bottom") actions else null, appearance = look,
                        heightBudget = layoutHeight - edge * 2, waveform = waveform,
                        technicalInfo = technicalInfo.takeIf { look.showTechnicalInfo },
                        waveformLoading = waveformLoading, waveformError = waveformError, onWaveformRetry = onWaveformRetry,
                        onTitle = onTitle, titleMenu = menu.takeIf { look.actionsPlacement == "corners" && "menu" !in look.actions },
                        feedback = feedback, onPlaybackError = onPlaybackError)
                }
            } else {
                val artSize = minOf(layoutWidth - edge * 2,
                    layoutHeight - 24.dp - sizing.minimumHeight(metadataRows, below)).coerceAtLeast(0.dp) * look.artworkScale
                Column(Modifier.fillMaxSize().padding(horizontal = edge, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    cover(Modifier.size(artSize))
                    Spacer(Modifier.height(8.dp))
                    if (look.actionsPlacement == "artwork-bottom" && below) actions()
                    PlayerTransport(animatedTrack, state, gesture, onPlayPause, previous, next,
                        onSeek, onShuffle, onRepeat, Modifier.fillMaxWidth().weight(1f, fill = false), sizing,
                        metadata = metadata, metadataRows = metadataRows,
                        actions = if (below && look.actionsPlacement != "artwork-bottom") actions else null,
                        appearance = look, heightBudget = layoutHeight - artSize - 24.dp -
                            (if (below && look.actionsPlacement == "artwork-bottom") 48.dp else 0.dp),
                        waveform = waveform, technicalInfo = technicalInfo.takeIf { look.showTechnicalInfo },
                        waveformLoading = waveformLoading, waveformError = waveformError, onWaveformRetry = onWaveformRetry,
                        onTitle = onTitle, titleMenu = menu.takeIf { look.actionsPlacement == "corners" && "menu" !in look.actions },
                        feedback = feedback, onPlaybackError = onPlaybackError)
                }
            }
        }
    }
}

@Composable
private fun ArtistAlbumLinks(track: Track, onArtist: () -> Unit, onAlbum: () -> Unit,
    modifier: Modifier, sizing: PlayerSizing, active: Boolean, appearance: PlayerAppearance) {
    val centered = appearance.titleAlignment == "center"
    when (appearance.metadata) {
        "none" -> Unit
        "combined" -> Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (centered) Arrangement.Center else Arrangement.Start) {
            MetadataLink(track.artist, "Open artist: ${track.artist}", onArtist, Modifier.weight(1f, fill = false), sizing, active,
                centered, appearance.motion != "off")
            Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp))
            MetadataLink(track.album, "Open album: ${track.album}", onAlbum, Modifier.weight(1f, fill = false), sizing, active,
                centered, appearance.motion != "off")
        }
        else -> Column(modifier.fillMaxWidth()) {
            MetadataLink(track.artist, "Open artist: ${track.artist}", onArtist, Modifier.fillMaxWidth(), sizing, active,
                centered, appearance.motion != "off")
            if (appearance.metadata == "separate") MetadataLink(track.album, "Open album: ${track.album}", onAlbum,
                Modifier.fillMaxWidth(), sizing, active, centered, appearance.motion != "off")
        }
    }
}

@Composable
private fun PlayerArtwork(animatedTrack: AnimatedPlayerTrack, state: PlaybackState, artwork: @Composable (Track, Modifier) -> Unit,
    gesture: ArtworkGesture, menu: @Composable () -> Unit, favorite: Boolean, command: (String) -> Unit,
    controlsVisible: Boolean, appearance: PlayerAppearance, modifier: Modifier) {
    val tapLabel = when (appearance.artworkTap) {
        "controls" -> if (controlsVisible) "Hide artwork controls" else "Show artwork controls"
        "play" -> playbackFeedback(state).actionLabel
        "queue" -> "Open queue"
        "favorite" -> if (favorite) "Remove favorite" else "Favorite"
        else -> null
    }
    val longLabel = when (appearance.artworkLongPress) {
        "customize" -> "Customize player"; "details" -> "Track information"; "queue" -> "Open queue"
        "favorite" -> if (favorite) "Remove favorite" else "Favorite"; else -> null
    }
    val onTap by rememberUpdatedState { command(appearance.artworkTap) }
    val onLongPress by rememberUpdatedState { command(appearance.artworkLongPress) }
    val interactions = Modifier.pointerInput(appearance.artworkTap, appearance.artworkLongPress) {
        detectTapGestures(onTap = if (tapLabel != null) ({ onTap() }) else null,
            onLongPress = if (longLabel != null) ({ onLongPress() }) else null)
    }.semantics {
        if (tapLabel != null) {
            role = Role.Button
            contentDescription = tapLabel
            onClick(tapLabel) { onTap(); true }
        }
        if (longLabel != null) onLongClick(longLabel) { onLongPress(); true }
    }
    BoxWithConstraints(modifier) {
        AnimatedArtwork(animatedTrack, state.queue.size, artwork, gesture,
            Modifier.fillMaxSize().clip(RoundedCornerShape(appearance.artworkCorners.dp))
                .then(gesture.modifier).then(interactions), appearance.motion)
        if (appearance.motion != "off" && gesture.restartProgress.value > .001f) {
            Box(Modifier.align(Alignment.Center).size(48.dp).graphicsLayer {
                alpha = gesture.restartProgress.value
            }.clip(CircleShape).background(Color.Black.copy(alpha = .32f))
                .testTag("player-restart-feedback")
                .clearAndSetSemantics { contentDescription = "Restart current track" }, contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { gesture.restartProgress.value },
                    modifier = Modifier.fillMaxSize().padding(3.dp), strokeWidth = 1.5.dp,
                    color = Color.White.copy(alpha = .7f), trackColor = Color.Transparent)
                Icon(Icons.Rounded.Replay, null, Modifier.size(24.dp), tint = Color.White.copy(alpha = .9f))
            }
        }
        if (appearance.actionsPlacement == "overlay" || appearance.actionsPlacement == "overlay-top") {
            AnimatedVisibility(controlsVisible, Modifier.align(if (appearance.actionsPlacement == "overlay-top") Alignment.TopCenter else Alignment.BottomCenter)
                .fillMaxWidth().padding(4.dp),
                enter = fadeIn(tween(if (appearance.motion == "off") 0 else 180)),
                exit = fadeOut(tween(if (appearance.motion == "off") 0 else 180))) {
                PlayerActions(appearance.actions, state, favorite, appearance.showQueuePosition, menu, command,
                    Modifier.fillMaxWidth().testTag("player-artwork-toolbar"), overlay = true, appearance = appearance)
            }
        }
        if (appearance.actionsPlacement == "corners") {
            val cornerSlots = listOf(Alignment.TopStart, Alignment.TopEnd, Alignment.BottomStart, Alignment.BottomEnd)
            // Each corner owns one direct action. Never turn the fourth corner into
            // another action menu; normalization/editor also enforce this four-item cap.
            val cornerActions = appearance.actions.take(4)
            if (maxWidth < 112.dp || maxHeight < 112.dp) {
                AnimatedVisibility(controlsVisible, Modifier.align(Alignment.BottomCenter).fillMaxWidth(), enter = fadeIn(), exit = fadeOut()) {
                    PlayerActions(cornerActions, state, favorite, appearance.showQueuePosition, menu, command,
                        Modifier.fillMaxWidth(), overlay = true, appearance = appearance)
                }
            } else cornerActions.forEachIndexed { index, action ->
                AnimatedVisibility(controlsVisible, Modifier.align(cornerSlots[index]).padding(4.dp), enter = fadeIn(), exit = fadeOut()) {
                    PlayerActions(listOf(action), state, favorite, appearance.showQueuePosition, menu, command,
                        Modifier.size(48.dp), overlay = true, appearance = appearance)
                }
            }
        }
        // A permanently hidden/omitted menu needs an escape hatch. Temporary hiding is
        // reversible by tapping the artwork and automatically restores after three seconds.
        if (appearance.actionsPlacement == "hidden" ||
            (appearance.actionsPlacement != "corners" && "menu" !in appearance.actions)) {
            Box(Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = .42f))) {
                CompositionLocalProvider(LocalContentColor provides Color.White) { menu() }
            }
        }
    }
}

@Composable
private fun PlayerActions(actions: List<String>, state: PlaybackState, favorite: Boolean, queuePosition: Boolean,
    menu: @Composable () -> Unit, command: (String) -> Unit, modifier: Modifier, overlay: Boolean,
    appearance: PlayerAppearance) {
    val repeat = when (state.repeatMode) { Player.REPEAT_MODE_ONE -> "one"; Player.REPEAT_MODE_ALL -> "all"; else -> "off" }
    val labels = mapOf("queue" to "Open queue", "favorite" to if (favorite) "Remove favorite" else "Favorite",
        "playlist" to "Add to playlist", "sound" to "Sound", "details" to "Track information",
        "artist" to "Open artist", "album" to "Open album", "library" to "Open library",
        "shuffle" to "Shuffle ${if (state.shuffle) "on" else "off"}", "repeat" to "Repeat $repeat",
        "bookmark" to "Bookmark position", "sleep" to "Sleep timer", "rules" to "Playback rules",
        "stop-after" to if (state.options.stopAfterCurrent) "Cancel stop after track" else "Stop after this track")
    val icons = mapOf("queue" to Icons.AutoMirrored.Rounded.QueueMusic,
        "favorite" to if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
        "playlist" to Icons.AutoMirrored.Rounded.PlaylistAdd, "sound" to Icons.Rounded.Tune,
        "details" to Icons.Rounded.Info, "artist" to Icons.Rounded.Person, "album" to Icons.Rounded.Album,
        "library" to Icons.Rounded.LibraryMusic, "shuffle" to Icons.Rounded.Shuffle,
        "repeat" to if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
        "bookmark" to Icons.Rounded.BookmarkAdd, "sleep" to Icons.Rounded.Bedtime,
        "rules" to Icons.Rounded.Rule, "stop-after" to Icons.Rounded.Stop)
    val color = if (overlay) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val largeText = LocalDensity.current.fontScale > 1.6f
    val queueLabel = remember(state.index, state.queue.size, largeText) {
        val position = (state.index + 1).coerceIn(0, state.queue.size)
        if (state.queue.size < 1_000 && !largeText) "$position/${state.queue.size}"
        else compactQueuePosition(position, largeText)
    }
    BoxWithConstraints(modifier.alpha(appearance.actionsOpacity)) {
        // Spare actions move into a menu rather than shrinking their touch targets.
        val capacity = (maxWidth.value / 48f).toInt().coerceAtLeast(1)
        val visible = if (actions.size <= capacity) actions else actions.take((capacity - 1).coerceAtLeast(0))
        val overflow = actions.drop(visible.size)
        val arrangement = when (appearance.actionsAlignment) {
            "start" -> Arrangement.Start
            "end" -> Arrangement.End
            "center" -> Arrangement.Center
            else -> Arrangement.SpaceEvenly
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = arrangement) {
            CompositionLocalProvider(LocalContentColor provides color) {
                visible.forEach { action ->
                    val active = when (action) {
                        "favorite" -> favorite; "shuffle" -> state.shuffle
                        "repeat" -> state.repeatMode != Player.REPEAT_MODE_OFF
                        "sleep" -> state.sleepEndTimeMs != null || state.sleepFinishingTrack
                        "stop-after" -> state.options.stopAfterCurrent; else -> false
                    }
                    Box(Modifier.size(48.dp).then(if (overlay) Modifier.clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = .42f)) else Modifier)) {
                        if (action == "menu") menu()
                        else IconButton({ command(action) }, Modifier.fillMaxSize()) {
                            if (action == "queue" && queuePosition) Column(horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.semantics {
                                    contentDescription = "Open queue"
                                    stateDescription = "Track ${(state.index + 1).coerceIn(0, state.queue.size)} of ${state.queue.size}"
                                }) {
                                Icon(icons.getValue(action), null, Modifier.size(19.dp))
                                Text(queueLabel, style = MaterialTheme.typography.labelSmall,
                                    fontSize = if (largeText) 9.sp else 10.sp,
                                    lineHeight = if (largeText) 11.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Clip)
                            } else Icon(icons.getValue(action), labels.getValue(action), Modifier.size(22.dp),
                                tint = if (active) MaterialTheme.colorScheme.primary else color)
                        }
                    }
                }
                if (overflow.isNotEmpty()) {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        IconButton({ expanded = true }, Modifier.size(48.dp)) { Icon(Icons.Rounded.MoreHoriz, "More player actions") }
                        DropdownMenu(expanded, { expanded = false }) {
                            overflow.forEach { action ->
                                if (action == "menu") Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { menu() }
                                else DropdownMenuItem(text = { Text(labels.getValue(action)) }, onClick = {
                                    expanded = false; command(action)
                                }, leadingIcon = { Icon(icons.getValue(action), null) })
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun compactQueuePosition(position: Int, largeText: Boolean = false): String = when {
    position >= 1_000_000 -> "${position / 1_000_000}m"
    position >= 10_000 || (largeText && position >= 1_000) -> "${position / 1_000}k"
    position >= 1_000 -> java.lang.String.format(java.util.Locale.ROOT, "%.1fk", position / 1_000f).replace(".0k", "k")
    else -> position.toString()
}

@Composable
private fun MetadataLink(text: String, description: String, onClick: () -> Unit, modifier: Modifier,
    sizing: PlayerSizing, active: Boolean, centered: Boolean, marquee: Boolean) {
    Box(modifier.widthIn(min = 48.dp).heightIn(min = sizing.metadataHeight).clip(RoundedCornerShape(8.dp))
        .clickable(enabled = active, onClick = onClick).semantics { contentDescription = description }.padding(horizontal = 4.dp),
        contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart) {
        Text(text, modifier = if (marquee) Modifier.basicMarquee(iterations = Int.MAX_VALUE,
            initialDelayMillis = 1_500, repeatDelayMillis = 2_000, velocity = 24.dp) else Modifier,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = sizing.metadataFont.sp, lineHeight = sizing.metadataLine.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private class TrackNavigation(val sourceId: String, val direction: Int)

@Composable
private fun PlayerTransport(
    animatedTrack: AnimatedPlayerTrack, state: PlaybackState, gesture: ArtworkGesture,
    onPlayPause: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit,
    onSeek: (Long) -> Unit, onShuffle: () -> Unit, onRepeat: () -> Unit,
    modifier: Modifier, sizing: PlayerSizing, metadata: (@Composable (Track, Modifier, Boolean) -> Unit)? = null,
    metadataRows: Int = 1, actions: (@Composable () -> Unit)? = null, appearance: PlayerAppearance,
    heightBudget: Dp = Dp.Infinity, waveform: Waveform? = null,
    technicalInfo: (@Composable () -> Unit)? = null,
    waveformLoading: Boolean = false, waveformError: String? = null, onWaveformRetry: () -> Unit = {},
    onTitle: () -> Unit, titleMenu: (@Composable () -> Unit)? = null,
    feedback: PlaybackFeedback, onPlaybackError: () -> Unit,
) {
    val track = animatedTrack.track
    Column(modifier, verticalArrangement = Arrangement.SpaceBetween) {
        AnimatedPlayerMetadata(animatedTrack, state.queue.size, gesture, Modifier.fillMaxWidth(), appearance.motion) { displayed, active ->
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    // A four-corner layout never gains a fifth artwork button. Reuse the
                    // title row for its omitted menu, balancing centered titles on both sides.
                    if (titleMenu != null && appearance.titleAlignment == "center") Spacer(Modifier.width(48.dp))
                    Box(Modifier.weight(1f).heightIn(min = sizing.titleHeight).clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = active, onClick = onTitle).semantics { contentDescription = "Open track: ${displayed.title}" },
                        contentAlignment = if (appearance.titleAlignment == "center") Alignment.Center else Alignment.CenterStart) {
                        Text(displayed.title, style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = sizing.titleFont.sp, lineHeight = sizing.titleLine.sp),
                            modifier = if (appearance.motion == "off") Modifier else Modifier.basicMarquee(iterations = Int.MAX_VALUE,
                                initialDelayMillis = 1_500, repeatDelayMillis = 2_000, velocity = 24.dp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (titleMenu != null) Box(Modifier.size(48.dp)) {
                        // Outgoing metadata must not expose a menu bound to the new track.
                        if (active) titleMenu()
                    }
                }
                metadata?.invoke(displayed, Modifier.fillMaxWidth(), active)
            }
        }
        if (appearance.actionsPlacement == "below") actions?.invoke()
        var scrub by remember(track.id) { mutableStateOf<Float?>(null) }
        val duration = (state.durationMs.takeIf { it > 0 } ?: track.durationMs).coerceAtLeast(1)
        val seekbar: @Composable () -> Unit = {
          Column {
            WaveformSeekbar(value = scrub ?: state.positionMs.toFloat().coerceIn(0f, duration.toFloat()), onValueChange = { scrub = it },
                onValueChangeFinished = { scrub?.let { onSeek(it.toLong()) }; scrub = null },
                duration = duration.toFloat(), waveform = waveform, waveformLoading = waveformLoading, controlHeight = sizing.seekHeight,
                waveformError = waveformError, onWaveformRetry = onWaveformRetry,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Track position" })
            // Times can yield to controls in unusually short windows. Touch targets retain their size.
            val timeRowFits = heightBudget >= sizing.minimumHeight(metadataRows, actions != null)
            if (timeRowFits) Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(formatDuration(scrub?.toLong() ?: state.positionMs), style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = sizing.timeFont.sp, lineHeight = sizing.timeLine.sp),
                    fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (feedback.statusLabel != null || technicalInfo != null) Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    if (feedback.statusLabel != null) Text(feedback.statusLabel!!,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = sizing.timeFont.sp, lineHeight = sizing.timeLine.sp),
                        color = if (feedback.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable(enabled = feedback.error, onClick = onPlaybackError)
                            .semantics { contentDescription = if (feedback.error) "Playback error details" else "Loading audio" })
                    else technicalInfo?.invoke()
                }
                val rightTime = if (appearance.remainingTime)
                    "−${formatDuration((duration - (scrub?.toLong() ?: state.positionMs)).coerceAtLeast(0))}"
                    else formatDuration(duration)
                Text(rightTime, style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = sizing.timeFont.sp, lineHeight = sizing.timeLine.sp),
                    fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        }
        val transport: @Composable () -> Unit = {
          Row(Modifier.fillMaxWidth().padding(top = if (sizing.compact) 0.dp else 6.dp),
            horizontalArrangement = if (appearance.transportModes) Arrangement.SpaceBetween else Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            if (appearance.transportModes) PlayerTransportIcon(Icons.Rounded.Shuffle, "Shuffle ${if (state.shuffle) "on" else "off"}", onShuffle,
                sizing.auxiliarySize, (24 + 4 * sizing.expansion).dp, state.shuffle, appearance.controlsStyle)
            PlayerTransportIcon(Icons.Rounded.SkipPrevious, "Previous track", onPrevious,
                sizing.stepSize, (30 + 8 * sizing.expansion).dp, style = appearance.controlsStyle)
            FilledIconButton(onPlayPause, Modifier.size(sizing.playSize),
                shape = if (appearance.controlsStyle == "round") CircleShape else RoundedCornerShape((14 + 8 * sizing.expansion).dp)) {
                PlaybackActionIcon(feedback, (32 + 14 * sizing.expansion).dp)
            }
            PlayerTransportIcon(Icons.Rounded.SkipNext, "Next track", onNext,
                sizing.stepSize, (30 + 8 * sizing.expansion).dp, style = appearance.controlsStyle)
            if (appearance.transportModes) PlayerTransportIcon(if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                "Repeat ${when (state.repeatMode) { Player.REPEAT_MODE_ONE -> "one"; Player.REPEAT_MODE_ALL -> "all"; else -> "off" }}",
                onRepeat, sizing.auxiliarySize, (24 + 4 * sizing.expansion).dp, state.repeatMode != Player.REPEAT_MODE_OFF,
                appearance.controlsStyle)
        }
        }
        if (appearance.seekbarPlacement != "below") seekbar()
        if (appearance.actionsPlacement == "transport-top") actions?.invoke()
        transport()
        if (appearance.actionsPlacement == "transport-bottom") actions?.invoke()
        if (appearance.seekbarPlacement == "below") seekbar()
    }
}

@Composable
private fun PlayerTransportIcon(icon: ImageVector, description: String, action: () -> Unit,
    size: Dp, iconSize: Dp, active: Boolean = false, style: String = "round") {
    val shape = if (style == "round") CircleShape else RoundedCornerShape(14.dp)
    IconButton(action, Modifier.size(size).clip(shape).background(
        if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent),
        colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Transparent)) {
        Icon(icon, description, Modifier.size(iconSize), tint = MaterialTheme.colorScheme.onSurface)
    }
}

/** Consume spare portrait space by growing useful controls, while retaining the full-width cover.
 * Font scaling participates in the height budget; short windows keep the compact dimensions. */
private data class PlayerSizing(val compact: Boolean, val expansion: Float, val fontScale: Float) {
    val titleFont = if (compact) 16f else 20f + 6f * expansion
    val titleLine = if (compact) 22f else 27f + 7f * expansion
    val titleHeight = maxOf((48 + 12 * expansion).dp, titleLine.dp * fontScale)
    val metadataFont = 14f + 4f * expansion
    val metadataLine = 20f + 4f * expansion
    val metadataHeight = maxOf((48 + 4 * expansion).dp, metadataLine.dp * fontScale)
    val seekHeight = (48 + 16 * expansion).dp
    val timeFont = 11f + 2f * expansion
    val timeLine = 15f + 4f * expansion
    val playSize = (if (compact) 48f else 56f + 28f * expansion).dp
    val stepSize = (48 + 16 * expansion).dp
    val auxiliarySize = (48 + 8 * expansion).dp
    fun minimumHeight(metadataRows: Int, actions: Boolean = false) = titleHeight + metadataHeight * metadataRows +
        (if (actions) 48.dp else 0.dp) + seekHeight + timeLine.dp * fontScale + playSize + (if (compact) 0.dp else 6.dp)
}

private fun playerSizing(width: Dp, height: Dp, fontScale: Float, compact: Boolean, landscape: Boolean,
    metadataRows: Int, actions: Boolean): PlayerSizing {
    if (compact || landscape) return PlayerSizing(compact, 0f, fontScale)
    val available = height - 24.dp - width
    var low = 0f
    var high = ((width.value - 248f) / 76f).coerceIn(0f, 1f)
    val largest = PlayerSizing(false, high, fontScale)
    if (largest.minimumHeight(metadataRows, actions) <= available) return largest
    repeat(12) {
        val middle = (low + high) / 2
        if (PlayerSizing(false, middle, fontScale).minimumHeight(metadataRows, actions) <= available) low = middle else high = middle
    }
    return PlayerSizing(false, low, fontScale)
}

@Composable
private fun PlayerMenu(
    vm: LunaViewModel, library: LibraryState, state: PlaybackState,
    onSound: () -> Unit, onDetails: (Track) -> Unit, onPlaylist: (Track) -> Unit, onCustomize: () -> Unit, onDelete: (Track) -> Unit,
) {
    val track = state.currentTrack ?: return
    val share = LocalTrackSharing.current
    val navigate = LocalTrackNavigation.current
    val rules by vm.playbackRules.collectAsState()
    // A song change closes the old menu rather than silently retargeting its file actions.
    var expanded by remember(track.id) { mutableStateOf(false) }
    var showRules by remember(track.id) { mutableStateOf(false) }
    var showError by remember { mutableStateOf(false) }
    var showLoop by remember { mutableStateOf(false) }
    var bookmark by remember { mutableStateOf(false) }
    val context = LocalContext.current
    IconButton({ expanded = true }, Modifier.size(48.dp)) {
        Icon(if (state.error != null) Icons.Rounded.ErrorOutline else Icons.Rounded.MoreVert,
            "Player options", tint = LocalContentColor.current)
    }
    if (expanded) TrackActionsSheet(track, vm.repository, listOf(
        TrackActionGroup("track", "Track", buildList {
            add(TrackAction("details", "Track information", Icons.Rounded.Info) { onDetails(track) })
            if (share != null) add(TrackAction("share", "Share audio file", Icons.Rounded.Share) { share(track) })
            add(TrackAction("search", "Search", Icons.Rounded.Search) { launchTrackSearch(context, track) })
            if (!track.isPlaybackOnly) {
                val favorite = track.id in library.favorites
                add(TrackAction("favorite", if (favorite) "Remove favorite" else "Favorite",
                    if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder) { vm.favorite(track) })
                add(TrackAction("playlist", "Add to playlist", Icons.AutoMirrored.Rounded.PlaylistAdd) { onPlaylist(track) })
            }
        }, twoColumns = true),
        TrackActionGroup("playback", "Playback", listOf(
            TrackAction("shuffle", "Shuffle ${if (state.shuffle) "on" else "off"}", Icons.Rounded.Shuffle) { vm.player.setShuffle(!state.shuffle) },
            TrackAction("loop", if (state.loop?.endMs != null) "A–B repeat · on" else "A–B repeat", Icons.Rounded.Repeat) { showLoop = true },
            TrackAction("bookmark", "Bookmark position", Icons.Rounded.BookmarkAdd) { bookmark = true },
            TrackAction("stop-after", if (state.options.stopAfterCurrent) "Cancel stop after track" else "Stop after this track", Icons.Rounded.Stop) {
                vm.player.setPlaybackOptions(state.options.copy(stopAfterCurrent = !state.options.stopAfterCurrent))
            },
            TrackAction("rules", "Playback rules", Icons.Rounded.Tune) { showRules = true },
        ), twoColumns = true),
        trackBrowseActions(track, navigate),
        TrackActionGroup("player", "Player", buildList {
            add(TrackAction("sound", "Sound", Icons.Rounded.Tune, onClick = onSound))
            add(TrackAction("customize", "Customize player", Icons.Rounded.Palette, onClick = onCustomize))
            if (state.error != null) add(TrackAction("error", "Playback error", Icons.Rounded.ErrorOutline) { showError = true })
        }, twoColumns = true),
        TrackActionGroup("device", "On this device", if (track.isPlaybackOnly) emptyList() else listOf(
            TrackAction("delete", "Delete from device", Icons.Rounded.DeleteForever, destructive = true) { onDelete(track) })),
    ), onDismiss = { expanded = false })
    if (showRules) TrackPlaybackRulesDialog(track, rules, vm::setPlaybackRule,
        onResetPosition = { vm.resetResumePosition(track.uri) }, onClose = { showRules = false })
    if (showError) PlaybackErrorDialog(state.error ?: "Playback is available again.",
        onRetry = if (playbackFeedback(state).retry) vm.player::togglePlayPause else null,
        onDismiss = { showError = false })
    if (showLoop) AlertDialog(onDismissRequest = { showLoop = false }, title = { Text("A–B repeat") }, text = {
        Column {
            Text("A: ${state.loop?.startMs?.let(::formatDuration) ?: "—"}    B: ${state.loop?.endMs?.let(::formatDuration) ?: "—"}")
            Row {
                TextButton({ vm.player.setLoopA() }) { Text("Set A") }
                TextButton({ vm.player.setLoopB() }, enabled = state.loop != null && state.positionMs > state.loop.startMs + 250) { Text("Set B") }
                TextButton({ vm.player.clearLoop() }, enabled = state.loop != null) { Text("Clear") }
            }
        }
    }, confirmButton = { TextButton({ showLoop = false }) { Text("Close") } })
    if (bookmark) NameDialog("Bookmark at ${formatDuration(state.positionMs)}", onDismiss = { bookmark = false }) {
        vm.player.addBookmark(it); bookmark = false
    }
}
