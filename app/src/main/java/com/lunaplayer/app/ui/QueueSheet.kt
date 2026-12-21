package com.lunaplayer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.LunaViewModel
import com.lunaplayer.app.data.LibraryListIdentity
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.formatDuration
import com.lunaplayer.app.data.isPlaybackOnly
import com.lunaplayer.app.playback.PlaybackQueue
import com.lunaplayer.app.playback.PlaybackState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A queue result points to an occurrence in the playback order, even when a song appears twice. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueSheet(state: PlaybackState, vm: LunaViewModel, onDismiss: () -> Unit,
    onDetails: ((Track) -> Unit)? = null, onPlaylist: ((Track) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(initialFirstVisibleItemIndex = state.index.coerceAtLeast(0)),
    positionAtCurrent: Boolean = false, onPositioned: () -> Unit = {}, snackbarHost: @Composable () -> Unit = {},
    searchState: QueueSearchState = rememberQueueSearchState()) {
    var clearing by remember { mutableStateOf(false) }
    // Queue changes invalidate positional actions, including repeated occurrences of a song.
    var optionsIndex by remember(LibraryListIdentity(state.queue)) { mutableStateOf<Int?>(null) }
    val navigate = LocalTrackNavigation.current
    val share = LocalTrackSharing.current
    val queueIdentity = LibraryListIdentity(state.queue)
    val effectiveQuery = searchState.query.trim()
    val filtering = effectiveQuery.isNotEmpty()
    val results by produceState<QueueSearchResult?>(null, queueIdentity, effectiveQuery) {
        if (!filtering) { value = null; return@produceState }
        delay(120)
        value = withContext(Dispatchers.Default) {
            QueueSearchResult(queueIdentity, effectiveQuery, searchQueueIndices(state.queue, effectiveQuery))
        }
    }
    val resultsReady = !filtering || results?.isCurrent(state.queue, effectiveQuery) == true
    val resultIndices = results?.takeIf { resultsReady }?.indices
    val displayedCount = if (filtering) resultIndices?.size ?: 0 else state.queue.size
    val visibleListState = if (filtering) searchState.resultsListState else listState
    // Project result rows without copying the queue. Rail targets are visible row positions;
    // playback and edits still use each row's original queue occurrence below.
    val railTracks = remember(queueIdentity, resultIndices, filtering, resultsReady) {
        val queue = state.queue
        if (!resultsReady) emptyList() else if (!filtering) queue else object : AbstractList<Track>() {
            override val size: Int get() = resultIndices?.size ?: 0
            override fun get(index: Int): Track = queue[requireNotNull(resultIndices)[index]]
        }
    }
    val lettersEnabled = LocalAppearance.current.scrollLetters
    val alphabet = rememberAlphabetIndex(railTracks, "title", descending = false, enabled = lettersEnabled) { it.title }
    val duration by produceState("…", queueIdentity) {
        value = "…"
        value = withContext(Dispatchers.Default) { formatDuration(state.queue.sumOf { it.durationMs }) }
    }
    fun withCurrentQueue(action: () -> Unit) {
        if (vm.player.state.value.queue === state.queue && PlaybackQueue.snapshot.value.tracks === state.queue) action()
        else vm.message("The queue changed. Try that action again.")
    }
    var previousShuffle by rememberSaveable { mutableStateOf(state.shuffle) }
    LaunchedEffect(state.connected, state.shuffle, state.queue.isNotEmpty(), positionAtCurrent) {
        if (state.connected && state.queue.isNotEmpty()) {
            // A fresh open and an explicit shuffle change reveal the playing item. Returning
            // from a track's destinations or recreating the activity preserves the viewport.
            if (positionAtCurrent) {
                searchState.reset()
                listState.requestScrollToItem(state.index.coerceIn(state.queue.indices))
                onPositioned()
            } else if (previousShuffle != state.shuffle && !filtering) {
                listState.requestScrollToItem(state.index.coerceIn(state.queue.indices))
            }
            previousShuffle = state.shuffle
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.fillMaxHeight(.9f),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = false, dragHandle = null) {
        // The search editor lives in the sheet's window, with its own focus owner and IME.
        val keyboard = LocalSoftwareKeyboardController.current
        val focus = LocalFocusManager.current
        val resultsFocus = remember { FocusRequester() }
        val closeSearch = { searchState.reset(); focus.clearFocus(); keyboard?.hide(); Unit }
        BackHandler(searchState.expanded) { closeSearch() }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Queue", style = MaterialTheme.typography.titleLarge)
                    Text(if (filtering) {
                        if (resultsReady) "$displayedCount ${if (displayedCount == 1) "match" else "matches"} in ${state.queue.size} tracks"
                        else "Searching ${state.queue.size} tracks…"
                    } else "${state.queue.size} ${if (state.queue.size == 1) "track" else "tracks"} · $duration",
                        modifier = Modifier.testTag("Queue result count"), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
                ActionIcon(Icons.Rounded.Search, "Search queue", {
                    if (searchState.expanded) closeSearch() else searchState.open()
                }, searchState.expanded, enabled = state.queue.isNotEmpty())
                ActionIcon(Icons.Rounded.MyLocation, "Show current track", {
                    closeSearch()
                    listState.requestScrollToItem(state.index.coerceIn(state.queue.indices))
                }, enabled = state.queue.isNotEmpty())
                ActionIcon(Icons.Rounded.Close, "Close queue", onDismiss)
            }
            if (searchState.expanded) QueueSearchField(searchState, closeSearch, onSearchFinished = {
                // A dialog can reselect its editor after clearFocus. Keep focus in the
                // stable results container while Search hides the keyboard.
                resultsFocus.requestFocus()
                keyboard?.hide()
            })
            if (!searchState.expanded) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ vm.player.setShuffle(!state.shuffle) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Shuffle, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                    Text("Shuffle ${if (state.shuffle) "on" else "off"}")
                }
                TextButton({ clearing = true }, enabled = state.queue.isNotEmpty()) { Text("Clear queue") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.weight(1f).fillMaxWidth().focusRequester(resultsFocus).focusable()) {
              // Do not measure the saved viewport against an empty reconnecting queue.
              // Besides avoiding a false jump to row zero, this makes an empty queue explicit.
              if (state.queue.isEmpty()) Column(Modifier.fillMaxSize().padding(24.dp),
                  horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                  Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(40.dp),
                      tint = MaterialTheme.colorScheme.onSurfaceVariant)
                  Spacer(Modifier.height(12.dp))
                  Text(if (state.connected) "No tracks in queue" else "Connecting to playback…",
                      style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
              } else if (!resultsReady) {
                  Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                      verticalArrangement = Arrangement.Center) {
                      CircularProgressIndicator(Modifier.size(28.dp))
                      Text("Updating queue results…", Modifier.padding(top = 12.dp),
                          style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                  }
              } else if (filtering && displayedCount == 0) {
                  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                      horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                      Icon(Icons.Rounded.SearchOff, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                      Text("No matches in this queue", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                      Text("Try a title, artist, album or filename.", Modifier.padding(top = 6.dp),
                          style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                      TextButton(closeSearch, Modifier.padding(top = 12.dp)) { Text("Show all queued tracks") }
                  }
              } else {
              LazyColumn(state = visibleListState, modifier = Modifier.fillMaxSize().testTag("play-queue-list"),
                contentPadding = PaddingValues(start = 12.dp, end = if (lettersEnabled) 48.dp else StandardScrollContentEnd,
                    top = 8.dp, bottom = 8.dp), overscrollEffect = null) {
                items(displayedCount, key = { row -> if (filtering) resultIndices!![row] else row }, contentType = { "queueTrack" }) { row ->
                    val index = if (filtering) resultIndices!![row] else row
                    val track = state.queue[index]
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                        .testTag("Queue track $index")
                        .background(if (index == state.index) MaterialTheme.colorScheme.primary.copy(alpha = .1f) else Color.Transparent)
                        .clickable { withCurrentQueue { vm.player.playQueueIndex(index, state) } }
                        .padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1}", Modifier.widthIn(min = 24.dp).padding(end = 8.dp),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Art(track, vm.repository, Modifier.size(38.dp), maxSizePx = 160,
                            allowEmbedded = false, loadAllowed = !visibleListState.isScrollInProgress)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        ActionIcon(Icons.Rounded.MoreVert, "Queue options for ${track.title}", { withCurrentQueue { optionsIndex = index } })
                    }
                }
              }
              FastScrollBar(visibleListState, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet,
                  libraryStyle = lettersEnabled)
              }
            }
            snackbarHost()
        }
    }
    optionsIndex?.let { index -> state.queue.getOrNull(index)?.let { track ->
        val library by vm.library.collectAsState()
        val favorite = track.id in library.favorites
        TrackActionsSheet(track, vm.repository, listOf(
            TrackActionGroup("queue", "Queue", listOf(
                TrackAction("move-up", "Move up", Icons.Rounded.ArrowUpward, enabled = index > 0) { withCurrentQueue { vm.player.move(index, index - 1, state) } },
                TrackAction("move-down", "Move down", Icons.Rounded.ArrowDownward, enabled = index < state.queue.lastIndex) { withCurrentQueue { vm.player.move(index, index + 1, state) } },
                TrackAction("remove-queue", "Remove from queue", Icons.Rounded.PlaylistRemove) { withCurrentQueue { vm.player.remove(index, state) } },
            ), twoColumns = true),
            TrackActionGroup("collection", "Collection", buildList {
                if (!track.isPlaybackOnly) {
                    add(TrackAction("favorite", if (favorite) "Remove favorite" else "Favorite",
                        if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder) { vm.favorite(track) })
                    if (onPlaylist != null) add(TrackAction("playlist", "Add to playlist", Icons.AutoMirrored.Rounded.PlaylistAdd) { onPlaylist(track) })
                }
            }, twoColumns = true),
            TrackActionGroup("file", "File and information", buildList {
                if (onDetails != null) add(TrackAction("details", "Track information", Icons.Rounded.Info) { onDetails(track) })
                if (share != null) add(TrackAction("share", "Share audio file", Icons.Rounded.Share) { share(track) })
            }, twoColumns = true),
            trackBrowseActions(track, navigate),
        ), onDismiss = { optionsIndex = null })
    } }
    if (clearing) AlertDialog(onDismissRequest = { clearing = false }, title = { Text("Clear the entire queue?") },
        text = { Text(if (state.queue.size == 1) "The queued track will be removed and playback will stop."
            else "All ${state.queue.size} queued tracks will be removed and playback will stop.") },
        confirmButton = { TextButton({ vm.player.clearQueue(); clearing = false; onDismiss() }) { Text("Clear queue") } },
        dismissButton = { TextButton({ clearing = false }) { Text("Cancel") } })
}
