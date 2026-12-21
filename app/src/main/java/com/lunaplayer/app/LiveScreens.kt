package com.lunaplayer.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackState
import com.lunaplayer.app.ui.AppearanceScreen
import com.lunaplayer.app.ui.AppearanceSection
import com.lunaplayer.app.ui.ArtworkPlayerTheme
import com.lunaplayer.app.ui.DockMiniPlayer
import com.lunaplayer.app.ui.LibraryScreen
import com.lunaplayer.app.ui.LibrarySearchState
import com.lunaplayer.app.ui.LocalPlayerBackdropProvided
import com.lunaplayer.app.ui.PlayerScreen
import com.lunaplayer.app.ui.QueueSearchState
import com.lunaplayer.app.ui.QueueSheet
import com.lunaplayer.app.ui.SettingsScreen
import com.lunaplayer.app.ui.SoundScreen
import com.lunaplayer.app.ui.SoundTab
import com.lunaplayer.app.ui.SettingsTransferScreen
import com.lunaplayer.app.ui.rememberSoundActions
import com.lunaplayer.app.widget.PlaybackWidgets
import com.lunaplayer.app.widget.WidgetConfigurationActivity
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Keep the playback clock out of the library/navigation composition scope. */
@Composable
internal fun LiveLibraryScreen(vm: LunaViewModel, library: LibraryState, scan: () -> Unit, openFiles: () -> Unit,
    details: (Track) -> Unit, playlist: (Track) -> Unit, player: () -> Unit, playlistsOnly: Boolean = false,
    destination: String? = null, destinationRequestId: Long = 0L,
    onNavigateBack: (() -> Unit)? = null, backDescription: String = "Back",
    searchState: LibrarySearchState, active: Boolean) {
    val currentTrack by remember(vm.player) { vm.player.state.map { it.currentTrack }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = null)
    val selection = remember(currentTrack) { PlaybackState(currentTrack = currentTrack) }
    val parts = remember(destination) { destination?.split('/', limit = 3) }
    LibraryScreen(vm, library, selection, scan, openFiles, details, playlist, player, playlistsOnly = playlistsOnly,
        destinationRequestId = destinationRequestId,
        destinationCategory = parts?.getOrNull(1),
        destinationGroup = parts?.getOrNull(2)?.let(Uri::decode).takeUnless { parts?.getOrNull(1) == "Tracks" },
        destinationTrackId = parts?.getOrNull(2)?.let(Uri::decode).takeIf { parts?.getOrNull(1) == "Tracks" },
        onNavigateBack = onNavigateBack, onDelete = vm.deletions::request, onNavigateBackDescription = backDescription,
        searchState = searchState, active = active)
}

@Composable
internal fun LiveMiniPlayer(vm: LunaViewModel, library: LibraryState, onOpen: () -> Unit) {
    val state by vm.player.state.collectAsStateWithLifecycle()
    DockMiniPlayer(state, vm.repository, vm.player, library.settings.appearance.navigation, onOpen,
        favorite = state.currentTrack?.id in library.favorites, onFavorite = { state.currentTrack?.let(vm::favorite) })
}

@Composable
internal fun LivePlayerScreen(vm: LunaViewModel, library: LibraryState, onLibrary: () -> Unit,
    onQueue: () -> Unit, onSound: () -> Unit, onDetails: (Track) -> Unit, onPlaylist: (Track) -> Unit,
    onArtist: (Track) -> Unit, onAlbum: (Track) -> Unit, onTitle: (Track) -> Unit, onCustomize: () -> Unit,
    onDelete: (Track) -> Unit, onDismiss: () -> Unit) {
    val state by vm.player.state.collectAsStateWithLifecycle()
    PlayerScreen(vm, library, state, onLibrary, onQueue, onSound, onDetails, onPlaylist, onArtist = onArtist, onAlbum = onAlbum,
        onTitle = onTitle, onCustomize = onCustomize, onDelete = onDelete, onDismiss = onDismiss)
}

@Composable
internal fun LiveSoundScreen(vm: LunaViewModel, initialTab: SoundTab = SoundTab.Equalizer, onBack: (() -> Unit)? = null) {
    val state by remember(vm.player) {
        vm.player.state.map { it.copy(positionMs = 0, durationMs = 0) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = PlaybackState())
    SoundScreen(vm.player, state, initialTab = initialTab, onBack = onBack)
}

@Composable
internal fun LiveQueueSheet(vm: LunaViewModel, onDismiss: () -> Unit,
    onDetails: (Track) -> Unit, onPlaylist: (Track) -> Unit, listState: LazyListState,
    positionAtCurrent: Boolean, onPositioned: () -> Unit, snackbarHost: @Composable () -> Unit,
    searchState: QueueSearchState) {
    val initialState = remember(vm.player) { vm.player.state.value.copy(positionMs = 0, durationMs = 0) }
    val state by remember(vm.player) {
        vm.player.state.map { it.copy(positionMs = 0, durationMs = 0) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialState)
    QueueSheet(state, vm, onDismiss, onDetails, onPlaylist, listState, positionAtCurrent, onPositioned, snackbarHost, searchState)
}

/** Only track identity reaches the window backdrop, never the playback clock. The same drawing
 * covers the transparent status bar and the player instead of painting a separate color strip. */
@Composable
internal fun PlayerWindowTheme(vm: LunaViewModel, settings: AppSettings, active: Boolean, content: @Composable () -> Unit) {
    val track by remember(vm.player) { vm.player.state.map { it.currentTrack }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = null)
    // Keep the Scaffold at one composition location so its navigation fade and saved state
    // survive the switch between the neutral library and the artwork-backed player.
    ArtworkPlayerTheme(track, vm.repository, active && settings.artworkBackground && settings.appearance.background != "solid",
        settings.animateArtworkBackground && settings.appearance.player.motion != "off", systemStatusBar = true, appearance = settings.appearance) {
        CompositionLocalProvider(LocalPlayerBackdropProvided provides true, content = content)
    }
}

@Composable
internal fun LiveSettingsScreen(vm: LunaViewModel, settings: AppSettings, onScan: () -> Unit, onImport: () -> Unit,
    onScanRules: () -> Unit, onAppearance: () -> Unit, onNavigateSetting: (String) -> Unit, active: Boolean) {
    val rules by vm.playbackRules.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SettingsScreen(settings, vm::settings, onScan, onImport, onScanRules, onAppearance = onAppearance, onNavigateSetting = onNavigateSetting,
        rules = rules, onRule = vm::setPlaybackRule, onClearRules = vm::clearPlaybackRules,
        onResetPosition = vm::resetResumePosition, onResetFolderPositions = vm::resetFolderPositions,
        onAddCompactWidget = { PlaybackWidgets.requestPin(context, false) },
        onAddArtworkWidget = { PlaybackWidgets.requestPin(context, true) },
        onCustomizeWidgets = { context.startActivity(Intent(context, WidgetConfigurationActivity::class.java)) },
        active = active)
}

@Composable
internal fun LiveAppearanceScreen(vm: LunaViewModel, settings: AppSettings, onBack: () -> Unit,
    destination: String, onPreviousBehavior: () -> Unit, active: Boolean) {
    val track by remember(vm.player) { vm.player.state.map { it.currentTrack }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(initialValue = null)
    val routeParts = destination.split('/', limit = 3)
    AppearanceScreen(settings = settings, onSettingsChange = vm::settings, onBack = onBack,
        track = track, repository = vm.repository, onPreviousBehavior = onPreviousBehavior,
        initialSection = AppearanceSection.entries.firstOrNull { it.name == routeParts.getOrNull(1) } ?: AppearanceSection.PLAYER,
        initialGroup = routeParts.getOrNull(2)?.toIntOrNull(),
        initialProfiles = destination == "Appearance/Profiles", active = active)
}

@Composable
internal fun LiveTransferScreen(vm: LunaViewModel, settings: AppSettings, onBack: () -> Unit,
    onProfiles: () -> Unit, initialPresets: Boolean, active: Boolean) {
    val player = vm.player
    val playback by remember(player) {
        player.state.map { PlaybackState(connected = it.connected, audio = it.audio, options = it.options,
            skipSilence = it.skipSilence, presets = it.presets) }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = PlaybackState())
    SettingsTransferScreen(settings, vm::settings, playback, rememberSoundActions(player),
        onBack, onProfiles, initialPresets, active)
}
