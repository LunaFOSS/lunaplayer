package com.lunaplayer.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.isLocalAudio
import com.lunaplayer.app.data.isPlaybackOnly
import com.lunaplayer.app.debug.DebugLog
import com.lunaplayer.app.playback.toJson
import com.lunaplayer.app.playback.trackFromJson
import com.lunaplayer.app.ui.AppDock
import com.lunaplayer.app.ui.DebugLogScreen
import com.lunaplayer.app.ui.InfoSheet
import com.lunaplayer.app.ui.LocalTrackNavigation
import com.lunaplayer.app.ui.LunaTheme
import com.lunaplayer.app.ui.NameDialog
import com.lunaplayer.app.ui.PlaylistPickerSheet
import com.lunaplayer.app.ui.ScanRulesDialog
import com.lunaplayer.app.ui.SoundTab
import com.lunaplayer.app.ui.TrackBrowseDestination
import com.lunaplayer.app.ui.TrackDeletionHost
import com.lunaplayer.app.ui.TrackSharingHost
import com.lunaplayer.app.ui.imeOpen
import com.lunaplayer.app.ui.isLandscapeWindow
import com.lunaplayer.app.ui.rememberLibrarySearchState
import com.lunaplayer.app.ui.rememberQueueSearchState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/** Owns the application back stack and coordinates dialogs and sheets across destinations. */
@Composable
internal fun LunaApp(vm: LunaViewModel, playerLaunchRequest: Int = 0) {
    val library by vm.library.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    DisposableEffect(library.settings.keepScreenOn, activity) {
        if (library.settings.keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val audioPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) vm.scan() else vm.message("Audio access was not granted. You can still open individual files or enable access in Android settings.")
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.import(it) }
    val scan: () -> Unit = { if (context.checkSelfPermission(audioPermission) == PackageManager.PERMISSION_GRANTED) vm.scan() else permissions.launch(audioPermission) }
    val openFiles: () -> Unit = { files.launch(arrayOf("audio/*")) }
    var navigation by rememberSaveable(stateSaver = AppNavigation.Saver) {
        mutableStateOf(AppNavigation(AppPage(if (playerLaunchRequest > 0) "Player" else "Library")))
    }
    val screen = navigation.page.route
    val librarySearch = rememberLibrarySearchState(navigation.revision)
    val screenStates = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val pageFocus = remember { FocusRequester() }
    fun moveTo(next: AppNavigation) {
        if (navigation.revision != next.revision) {
            // Keep window focus on a non-editor while the search field leaves composition.
            if (!librarySearch.expanded || !pageFocus.requestFocus()) focus.clearFocus(force = true)
            keyboard?.hide()
        }
        navigation.discardedPages(next).forEach { screenStates.removeState(it.stateKey) }
        navigation = next
    }
    var startupApplied by rememberSaveable { mutableStateOf(playerLaunchRequest > 0) }
    LaunchedEffect(library.settingsLoaded) {
        if (library.settingsLoaded && !startupApplied) {
            moveTo(navigation.startAt(library.settings.appearance.navigation.normalized().startDestination))
            startupApplied = true
        }
    }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    // Only the viewport is saved, never the queue: a large logical queue stays in playback.
    val queueListState = rememberLazyListState()
    val queueSearchState = rememberQueueSearchState()
    var positionQueueAtCurrent by rememberSaveable { mutableStateOf(false) }
    var returnToQueueAfterTrackDialog by rememberSaveable { mutableStateOf(false) }
    val openQueue: () -> Unit = {
        queueSearchState.reset()
        positionQueueAtCurrent = true
        showQueue = true
    }
    val goBack: () -> Unit = {
        navigation.previous?.let { origin ->
            showQueue = origin.reopenQueue
            returnToQueueAfterTrackDialog = false
            moveTo(navigation.back())
        }
    }
    fun navigate(route: String, fromQueue: Boolean = false) {
        startupApplied = true
        showQueue = false
        returnToQueueAfterTrackDialog = false
        moveTo(navigation.open(route, fromQueue))
    }
    val openPlayer: () -> Unit = { navigate("Player") }
    val dismissPlayer: () -> Unit = {
        if (navigation.page.route == "Player") {
            if (navigation.previous != null) goBack()
            else moveTo(navigation.startAt("Library"))
        }
    }
    val openAppearance: () -> Unit = { navigate("Appearance") }
    val openTitle: (Track) -> Unit = { track -> navigate("Library/Tracks/${Uri.encode(track.id)}") }
    val openArtist: (Track) -> Unit = { navigate(TrackBrowseDestination.ARTIST.route(it)) }
    val openAlbum: (Track) -> Unit = { navigate(TrackBrowseDestination.ALBUM.route(it)) }
    var showScanRules by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Track?>(null) }
    val playlistTrackSaver = remember {
        Saver<Track?, String>(
            save = { it?.toJson()?.toString().orEmpty() },
            restore = { encoded -> encoded.takeIf(String::isNotEmpty)?.let {
                runCatching { trackFromJson(JSONObject(it)) }.getOrNull()?.takeIf(Track::isLocalAudio)
            } },
        )
    }
    var playlistTrack by rememberSaveable(stateSaver = playlistTrackSaver) { mutableStateOf<Track?>(null) }
    val choosePlaylist: (Track) -> Unit = { track ->
        if (track.isPlaybackOnly) vm.message("Use Open audio files in Luna Player to add this track first.")
        else playlistTrack = track
    }
    var createPlaylistFor by rememberSaveable(stateSaver = playlistTrackSaver) { mutableStateOf<Track?>(null) }
    LaunchedEffect(returnToQueueAfterTrackDialog, detail, playlistTrack, createPlaylistFor) {
        if (returnToQueueAfterTrackDialog && detail == null && playlistTrack == null && createPlaylistFor == null) {
            returnToQueueAfterTrackDialog = false
            showQueue = true
        }
    }
    var handledPlayerLaunch by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(playerLaunchRequest) {
        if (playerLaunchRequest != 0 && playerLaunchRequest != handledPlayerLaunch) {
            handledPlayerLaunch = playerLaunchRequest
            moveTo(navigation.closeQueueReturns())
            navigate("Player")
            detail = null
            playlistTrack = null
            createPlaylistFor = null
            showScanRules = false
        }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(library.messageId) {
        library.message?.let { message ->
            val id = library.messageId
            val result = snackbar.showSnackbar(message,
                actionLabel = if (library.messageCanUndo) "Undo" else null,
                withDismissAction = library.messageCanUndo,
                duration = if (library.messageCanUndo) SnackbarDuration.Long else SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) vm.undoPlaylistChange(id) else vm.dismissMessage(id)
        }
    }
    LaunchedEffect(vm.player) {
        vm.player.state.map { it.error to it.retryablePlaybackError }.distinctUntilChanged().collect { (error, retryable) ->
            error?.let { snackbar.showSnackbar(if (retryable) "Playback is unavailable. Check the player for details." else it) }
        }
    }
    BackHandler(!showQueue && navigation.previous != null, goBack)
    LaunchedEffect(screen) { DebugLog.event("Navigation", screen.substringBefore('/')) }
    LunaTheme(library.settings) {
        CompositionLocalProvider(LocalTrackNavigation provides { track, destination ->
            navigate(destination.route(track), fromQueue = showQueue)
        }) {
            TrackSharingHost {
                PlayerWindowTheme(vm, library.settings, screen == "Player") {
                    val landscape = screen != "Player" && isLandscapeWindow()
                    val editing = landscape && imeOpen()
                    Scaffold(
                        modifier = if (landscape) Modifier.imePadding() else Modifier,
                        containerColor = if (screen == "Player") Color.Transparent else MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onBackground,
                        snackbarHost = { if (screen != "Player" && !showQueue) SnackbarHost(snackbar) },
                        bottomBar = {
                            if (!editing && !screen.startsWith("Appearance") && screen != "Diagnostics" && !screen.startsWith("Transfer")) AppDock(screen, library.settings.appearance.navigation.normalized(),
                                onNavigate = { navigate(it) },
                                miniPlayer = { if (screen != "Player") LiveMiniPlayer(vm, library, openPlayer) })
                        },
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).focusRequester(pageFocus).focusable()) {
                            AnimatedContent(targetState = navigation.page, label = "page-fade",
                                contentKey = { it.stateKey }, transitionSpec = {
                                (fadeIn(tween(130)) togetherWith fadeOut(tween(90))).using(null)
                            }) { page ->
                                val destination = page.route
                                val active = page == navigation.page && !showQueue
                                val prior = navigation.previous
                                screenStates.SaveableStateProvider(page.stateKey) {
                                    when (destination.substringBefore('/')) {
                                        "Library" -> LiveLibraryScreen(vm, library, scan, openFiles, { detail = it }, { playlistTrack = it }, openPlayer,
                                            destinationRequestId = page.visit,
                                            destination = destination.takeIf { it.startsWith("Library/") },
                                            onNavigateBack = goBack.takeIf { destination.startsWith("Library/") && prior != null },
                                            backDescription = when {
                                                prior?.reopenQueue == true -> "Back to queue"
                                                prior?.page?.route == "Player" -> "Back to player"
                                                prior?.page?.route == "Playlists" -> "Back to playlists"
                                                prior?.page?.route?.startsWith("Library") == true -> "Back to library"
                                                else -> "Back"
                                            }, searchState = librarySearch, active = active)
                                        "Playlists" -> LiveLibraryScreen(vm, library, scan, openFiles, { detail = it }, { playlistTrack = it }, openPlayer,
                                            playlistsOnly = true, searchState = librarySearch, active = active)
                                        "Player" -> LivePlayerScreen(vm, library, { navigate("Library") }, openQueue, { navigate("Sound") }, { detail = it }, choosePlaylist,
                                            openArtist, openAlbum, openTitle, openAppearance, vm.deletions::request, dismissPlayer)
                                        "Sound" -> LiveSoundScreen(vm,
                                            SoundTab.entries.firstOrNull { it.name == destination.substringAfter('/', "") } ?: SoundTab.Equalizer,
                                            onBack = goBack.takeIf { prior != null })
                                        "Settings" -> LiveSettingsScreen(vm, library.settings, scan, openFiles, onScanRules = { showScanRules = true },
                                            onAppearance = openAppearance, onNavigateSetting = { navigate(it) }, active = active)
                                        "Appearance" -> LiveAppearanceScreen(vm, library.settings, goBack, destination,
                                            onPreviousBehavior = { navigate("Sound/Playback") }, active = active)
                                        "Transfer" -> LiveTransferScreen(vm, goBack, { navigate("Appearance/Profiles") },
                                            initialPresets = destination == "Transfer/Presets", active = active)
                                        "Diagnostics" -> DebugLogScreen(onBack = goBack, settings = library.settings, active = active)
                                    }
                                }
                            }
                            // Keep transient messages clear of the player's transport and seek controls.
                            if (screen == "Player" && !showQueue) SnackbarHost(snackbar,
                                Modifier.align(Alignment.TopCenter).padding(horizontal = 8.dp, vertical = 8.dp).testTag("player-snackbar"))
                        }
                    }
                }
                if (showScanRules) ScanRulesDialog(library.settings.scanRules, { showScanRules = false }) { rules ->
                    vm.settings(library.settings.copy(scanRules = rules)); showScanRules = false; scan()
                }
                TrackDeletionHost(vm.deletions)
                if (showQueue) LiveQueueSheet(vm, onDismiss = { showQueue = false }, listState = queueListState,
                    searchState = queueSearchState,
                    positionAtCurrent = positionQueueAtCurrent, onPositioned = { positionQueueAtCurrent = false },
                    snackbarHost = { SnackbarHost(snackbar) },
                    onDetails = { showQueue = false; returnToQueueAfterTrackDialog = true; detail = it },
                    onPlaylist = { showQueue = false; returnToQueueAfterTrackDialog = true; playlistTrack = it })
                detail?.let { track -> InfoSheet(track, vm.repository,
                    onSaved = { updated ->
                        vm.refreshEditedTrack(updated)
                        // A committed tag write can finish after a notification has dismissed this
                        // dialog. Refresh the catalog without reopening an obsolete information page.
                        if (detail?.id == track.id) detail = updated
                    },
                    onBeforeSave = { vm.player.prepareForTagEdit(track) },
                    onAfterSave = { token, updated -> vm.player.completeTagEdit(token, updated) },
                    onDismiss = { detail = null }) }
                playlistTrack?.let { track ->
                    PlaylistPickerSheet(track, vm.repository, library.playlists,
                        onDismiss = { playlistTrack = null },
                        onAdd = { id -> vm.addToPlaylist(id, track); playlistTrack = null },
                        onCreate = { createPlaylistFor = track; playlistTrack = null })
                }
                createPlaylistFor?.let { track -> NameDialog("New playlist", onDismiss = { createPlaylistFor = null }) { name -> vm.createPlaylist(name, track); createPlaylistFor = null } }
            }
        }
    }
}
