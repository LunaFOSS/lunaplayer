package com.lunaplayer.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lunaplayer.app.data.*
import com.lunaplayer.app.debug.DebugLog
import com.lunaplayer.app.playback.PlayerConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LibraryState(
    // Identity is checked before the large lists by StateFlow's equality comparison.
    val catalog: LibraryIndex = LibraryIndex.EMPTY,
    val tracks: List<Track> = emptyList(),
    val totalCount: Int = 0,
    val ready: Boolean = false,
    val settingsLoaded: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val favorites: Set<String> = emptySet(),
    val playlists: List<Playlist> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    val messageId: Long = 0,
    val messageCanUndo: Boolean = false,
)

class LunaViewModel(app: Application) : AndroidViewModel(app) {
    val repository = LibraryRepository(app)
    private val store = LibraryStore(app)
    val player = PlayerConnection(app)
    private val playbackRulesStore = PlaybackRulesStore.get(app)
    val playbackRules = playbackRulesStore.state
    fun setPlaybackRule(scope: PlaybackRuleScope, key: String, label: String, feature: PlaybackRuleFeature, value: Boolean?) =
        playbackRulesStore.setRule(scope, key, label, feature, value)
    fun clearPlaybackRules(feature: PlaybackRuleFeature) = playbackRulesStore.clearRules(feature)
    fun resetResumePosition(uri: String?) = playbackRulesStore.resetPositions(uri?.let { setOf(it) })
    fun resetFolderPositions(folder: String) = playbackRulesStore.resetFolder(folder)

    private var scanned = emptyList<Track>()
    private var imported = emptyList<Track>()
    private var fullTracks = emptyList<Track>()
    private var settingsChanged = false
    private var scanQueued = false
    private var externalPlayback: Job? = null
    private val libraryWork = Mutex()
    private val mutable = MutableStateFlow(LibraryState())
    private var messageSequence = 0L
    private var playlistUndo: Pair<Long, PlaylistUndo>? = null
    private var deletedSincePlaylistEdit = emptySet<String>()
    val library = mutable.asStateFlow()
    internal val transfers = SettingsTransfers(
        app, viewModelScope,
        snapshot = { libraryWork.withLock { captureSettings() } },
        apply = ::applySettingsBackup,
    )

    // Call under libraryWork so a scan or playlist edit cannot split a snapshot.
    private suspend fun captureSettings(): BackupSnapshot {
        val app = getApplication<Application>()
        val library = mutable.value
        val playback = player.state.value
        require(library.ready && playback.connected) { "Wait for the library and player to finish loading." }
        return withContext(Dispatchers.IO) {
            val log = DebugLog.get(app)
            log.ready.first { it }
            val settings = PlayerSettings(library.settings, playback.audio, playback.options,
                playback.skipSilence, log.recording.value)
            BackupSnapshot.capture(app, store, player, settings, fullTracks)
        }
    }

    private suspend fun applySettingsBackup(file: BackupDocument, selected: Set<String>,
                                            resolutions: BackupResolutions) = libraryWork.withLock {
        val current = captureSettings()
        val app = getApplication<Application>()
        val result = try {
            withContext(Dispatchers.IO) { file.apply(app, store, player, current, selected, resolutions) }
        } finally {
            if ("favorites" in selected || "playlists" in selected) {
                refreshOrganization()
                if ("playlists" in selected) dismissMessage(mutable.value.messageId)
            }
        }
        val previous = current.settings
        if (result.app != previous.app) settings(result.app)
        if (result.audio != previous.audio) player.setAdvancedAudio(result.audio)
        if (result.options != previous.options) player.setPlaybackOptions(result.options)
        if (result.skipSilence != previous.skipSilence) player.setSkipSilence(result.skipSilence)
        if (result.recordingLog != previous.recordingLog) DebugLog.get(app).setRecording(result.recordingLog)
    }

    internal val deletions = TrackDeletionCoordinator(viewModelScope, TrackDeletionRepository(app), player,
        complete = ::completeSourceDeletion, message = ::message)

    init {
        addCloseable(repository.observeMemoryPressure())
        viewModelScope.launch {
            playbackRules.collect { state -> state.error?.let { message(it); playbackRulesStore.clearError() } }
        }
        libraryTask(showBusy = false) {
            restoreLibrary()
            viewModelScope.launch { deletions.recoverPending() }
        }
    }

    private suspend fun restoreLibrary() {
        val (saved, preview, hasCatalog) = withContext(Dispatchers.IO) {
            val state = LibraryState(
                settings = store.settings,
                settingsLoaded = true,
                favorites = store.favorites,
                playlists = store.playlists,
            )
            Triple(state, store.catalogPreview, store.hasCachedCatalog)
        }
        val settings = if (settingsChanged) mutable.value.settings else saved.settings
        DebugLog.event("Appearance", "Loaded theme=${settings.theme}; textScale=${settings.appearance.textScale}")
        mutable.value = if (preview != null && hasCatalog) {
            val index = withContext(Dispatchers.Default) { LibraryIndex.build(preview.tracks, settings) }
            saved.copy(catalog = index, tracks = index.tracks, totalCount = preview.totalCount, settings = settings)
        } else saved.copy(settings = settings)

        // An unreadable snapshot cannot vouch for the imports generation, even if
        // its header survived. Read the independent imports file in that case.
        val (imports, cached, reusedImports) = withContext(Dispatchers.IO) {
            val snapshot = if (hasCatalog) {
                try { store.cachedTracks } catch (_: java.io.IOException) { null }
            } else null
            val fromSnapshot = snapshot?.let(store::importsFromSnapshot)
            Triple(fromSnapshot ?: store.importedTracks, snapshot.orEmpty(), fromSnapshot != null)
        }
        imported = imports
        scanned = withContext(Dispatchers.Default) {
            if (imports === cached) emptyList() else cached.filter { it.id.startsWith("media:") }
        }
        rebuildCatalog(persist = !reusedImports && (cached.isNotEmpty() || imports.isNotEmpty()))
    }

    fun shuffle(tracks: List<Track>) {
        viewModelScope.launch {
            val index = withContext(Dispatchers.Default) {
                // Reservoir sampling picks uniformly without copying a large library.
                val rules = playbackRules.value
                var selected = -1
                var eligible = 0
                tracks.forEachIndexed { i, track ->
                    if (!rules.enabled(track, PlaybackRuleFeature.ExcludeShuffle)) {
                        eligible++
                        if (kotlin.random.Random.nextInt(eligible) == 0) selected = i
                    }
                }
                selected
            }
            if (index < 0) {
                message("No tracks available for shuffle")
            } else {
                player.setShuffle(true)
                player.play(tracks, index)
            }
        }
    }

    fun scan() {
        if (scanQueued) return
        scanQueued = true
        libraryTask {
            try { scanInternal(); message("${mutable.value.totalCount} tracks") }
            finally { scanQueued = false }
        }
    }

    private suspend fun scanInternal() {
        DebugLog.event("Library", "Scan started")
        val revisions = withContext(Dispatchers.Default) { fullTracks.filter { it.artworkRevision > 0 }.associate { it.uri to it.artworkRevision } }
        scanned = repository.scan(mutable.value.settings.scanRules).let { tracks ->
            withContext(Dispatchers.Default) { tracks.map { track -> revisions[track.uri]?.let { track.copy(artworkRevision = it) } ?: track } }
        }
        rebuildCatalog(persist = true)
        DebugLog.event("Library", "Scan completed; tracks=${mutable.value.totalCount}")
    }

    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        libraryTask {
            DebugLog.event("Library", "Import started; selected=${uris.size}")
            val tracks = repository.importUris(uris)
            imported = withContext(Dispatchers.IO) { store.saveImportedTracks(tracks); store.importedTracks }
            rebuildCatalog(persist = true)
            DebugLog.event("Library", "Import completed; added=${tracks.size}; warnings=${repository.lastImportWarnings.size}")
            message(repository.lastImportWarnings.takeIf { it.isNotEmpty() }?.joinToString("\n")
                ?: "Added ${tracks.size} ${if (tracks.size == 1) "track" else "tracks"}")
        }
    }

    fun playExternal(uri: Uri) {
        externalPlayback?.cancel()
        externalPlayback = viewModelScope.launch {
            try {
                require(uri.scheme == "content" || uri.scheme == "file")
                val address = uri.toString()
                val catalogAtOpen = fullTracks
                suspend fun knownIn(catalog: List<Track>) = withContext(Dispatchers.Default) {
                    catalog.firstOrNull { it.uri == address }
                }
                val track = knownIn(catalogAtOpen) ?: repository.openForPlayback(uri).let { opened ->
                    // The cached catalog may have finished loading while the provider read ran.
                    if (fullTracks === catalogAtOpen) opened else knownIn(fullTracks) ?: opened
                }
                ensureActive()
                player.play(listOf(track))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                DebugLog.event("Playback", "Could not open external audio", failure)
                message("Could not open this audio. Try opening it again from the source app.")
            }
        }
    }

    fun settings(value: AppSettings) {
        settingsChanged = true
        val old = mutable.value.settings
        if (old.theme != value.theme || old.appearance.textScale != value.appearance.textScale) {
            DebugLog.event("Appearance", "Theme=${value.theme}; textScale=${value.appearance.textScale}")
        }
        mutable.value = mutable.value.copy(settings = value)
        libraryTask(showBusy = false) {
            withContext(Dispatchers.IO) { store.settings = value }
            if (old.sort != value.sort || old.descending != value.descending || old.minimumDurationSeconds != value.minimumDurationSeconds || old.scanRules != value.scanRules) {
                val index = withContext(Dispatchers.Default) { LibraryIndex.build(fullTracks, value) }
                mutable.value = mutable.value.copy(catalog = index, tracks = index.tracks)
            }
        }
    }
    fun refreshEditedTrack(updated: Track) = libraryTask(showBusy = false) {
        withContext(Dispatchers.Default) {
            scanned = scanned.map { if (it.id == updated.id) updated else it }
            imported = imported.map { if (it.id == updated.id) updated else it }
        }
        if (updated.id.startsWith("import:")) withContext(Dispatchers.IO) { store.saveImportedTracks(listOf(updated)) }
        rebuildCatalog(persist = true)
        message("Tags saved")
    }

    private suspend fun completeSourceDeletion(target: DeleteTarget, token: String) = libraryWork.withLock {
        val queue = player.state.value.queueSource
        val removed = withContext(Dispatchers.Default) {
            (scanned.asSequence() + imported.asSequence() + queue.asSequence() + sequenceOf(target.track))
                .filter(target::matches).map { it.id to it.uri }.toList()
        }
        val ids = removed.map { it.first }.toSet()
        if (playlistUndo != null) deletedSincePlaylistEdit = deletedSincePlaylistEdit + ids
        val uris = removed.map { it.second }.toSet() + target.uri + target.track.uri
        val organization = withContext(Dispatchers.IO) {
            store.removeDeletedTracks(ids, uris)
            store.favorites to store.playlists
        }
        withContext(Dispatchers.Default) {
            scanned = scanned.filterNot(target::matches)
            imported = imported.filterNot(target::matches)
        }
        mutable.value = mutable.value.copy(favorites = organization.first, playlists = organization.second)
        rebuildCatalog(persist = true)
        player.completeDeletion(token, uris)
    }

    fun favorite(track: Track) {
        if (track.isPlaybackOnly) { message("Use Open audio files in Luna Player to add this track first."); return }
        organization { store.toggleFavorite(track.id) }
    }
    fun createPlaylist(name: String, track: Track? = null) = organization("Playlist created") {
        val list = store.createPlaylist(name.trim())
        if (track != null) store.addToPlaylist(list.id, listOf(track.id))
    }
    fun addToPlaylist(id: String, track: Track) = libraryTask(showBusy = false) {
        val notice = withContext(Dispatchers.IO) {
            val list = store.playlists.firstOrNull { it.id == id }
                ?: return@withContext "That playlist is no longer available"
            if (track.id in list.trackIds) "Already in ${list.name}"
            else { store.addToPlaylist(id, listOf(track.id)); "Added to ${list.name}" }
        }
        refreshOrganization()
        message(notice)
    }
    fun removeFromPlaylist(id: String, track: Track) = libraryTask(showBusy = false) {
        val undo = withContext(Dispatchers.IO) { store.removePlaylistTrackForUndo(id, track.id) }
        refreshOrganization()
        if (undo != null) publishMessage("Removed from ${undo.name}", undo)
    }
    fun deletePlaylist(id: String) = libraryTask(showBusy = false) {
        val undo = withContext(Dispatchers.IO) { store.deletePlaylistForUndo(id) }
        refreshOrganization()
        if (undo != null) publishMessage("Deleted playlist ${undo.name}", undo)
    }
    fun renamePlaylist(id: String, name: String) = organization { store.renamePlaylist(id, name.trim()) }
    fun message(text: String?) { publishMessage(text) }

    private fun publishMessage(text: String?, undo: PlaylistUndo? = null) {
        val id = ++messageSequence
        playlistUndo = undo?.let { id to it }
        deletedSincePlaylistEdit = emptySet()
        mutable.value = mutable.value.copy(message = text, messageId = id, messageCanUndo = undo != null)
    }

    /** An older snackbar must not clear a newer action's feedback or its Undo. */
    fun dismissMessage(id: Long) {
        if (mutable.value.messageId == id) {
            playlistUndo = null
            deletedSincePlaylistEdit = emptySet()
            mutable.value = mutable.value.copy(message = null, messageCanUndo = false)
        }
    }

    fun undoPlaylistChange(id: Long) = libraryTask(showBusy = false) {
        val pending = playlistUndo?.takeIf { it.first == id } ?: return@libraryTask
        val deletedIds = deletedSincePlaylistEdit
        playlistUndo = null // A rapid second tap cannot apply the same edit twice.
        val restored = withContext(Dispatchers.IO) {
            store.restorePlaylistEdit(pending.second, deletedIds)
        }
        refreshOrganization()
        message(if (restored) "Restored ${pending.second.name}" else "This change can no longer be undone")
    }

    private suspend fun refreshOrganization() {
        val updated = withContext(Dispatchers.IO) { store.favorites to store.playlists }
        mutable.value = mutable.value.copy(favorites = updated.first, playlists = updated.second)
    }

    private fun organization(notice: String? = null, edit: () -> Unit) = libraryTask(showBusy = false) {
        val updated = withContext(Dispatchers.IO) { edit(); store.favorites to store.playlists }
        mutable.value = mutable.value.copy(favorites = updated.first, playlists = updated.second)
        if (notice != null) message(notice)
    }

    private fun libraryTask(showBusy: Boolean = true, block: suspend () -> Unit) {
        viewModelScope.launch {
            libraryWork.withLock {
                if (showBusy) mutable.value = mutable.value.copy(busy = true)
                try { block() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    DebugLog.event("Library", "Library operation failed", failure)
                    message(failure.message ?: "Could not update the library.")
                }
                finally { if (showBusy) mutable.value = mutable.value.copy(busy = false) }
            }
        }
    }

    private suspend fun rebuildCatalog(persist: Boolean) {
        val settings = mutable.value.settings
        val prepared = withContext(Dispatchers.Default) {
            val combined = if (imported.isEmpty()) scanned else if (scanned.isEmpty()) imported else {
                val seen = HashSet<String>(scanned.size + imported.size)
                ArrayList<Track>(scanned.size + imported.size).apply {
                    for (track in scanned) if (seen.add(track.uri)) add(track)
                    for (track in imported) if (seen.add(track.uri)) add(track)
                }
            }
            combined to LibraryIndex.build(combined, settings)
        }
        fullTracks = prepared.first
        val index = prepared.second
        mutable.value = mutable.value.copy(catalog = index, tracks = index.tracks, totalCount = fullTracks.size, ready = true)
        if (persist) withContext(Dispatchers.IO) {
            store.cachedTracks = if (settings.minimumDurationSeconds == 0 && !settings.scanRules.hasFilters) index.tracks else fullTracks.sortedWith(trackComparator(settings))
        }
    }
    override fun onCleared() { player.release() }
}
