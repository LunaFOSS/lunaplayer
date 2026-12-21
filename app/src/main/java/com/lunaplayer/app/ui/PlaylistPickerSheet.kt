package com.lunaplayer.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.LibraryListIdentity
import com.lunaplayer.app.data.LibraryRepository
import com.lunaplayer.app.data.MetadataText
import com.lunaplayer.app.data.Playlist
import com.lunaplayer.app.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class PlaylistChoice(val playlist: Playlist, val alreadyAdded: Boolean)
private data class PlaylistChoices(val source: LibraryListIdentity, val trackId: String, val query: String, val rows: List<PlaylistChoice>)

/** Choosing a collection carries song identity and makes existing membership explicit. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistPickerSheet(
    track: Track,
    repository: LibraryRepository,
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
    onCreate: () -> Unit,
) {
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable(track.id) { mutableStateOf("") }
    var submitted by remember(track.id) { mutableStateOf(false) }
    val source = LibraryListIdentity(playlists)
    val choices by produceState<PlaylistChoices?>(null, source, track.id, query) {
        value = withContext(Dispatchers.Default) {
            val term = query.trim()
            val rows = buildList {
                for (playlist in playlists) {
                    ensureActive()
                    if (playlist.name.contains(term, ignoreCase = true))
                        add(PlaylistChoice(playlist, track.id in playlist.trackIds))
                }
            }
            PlaylistChoices(source, track.id, query, rows)
        }
    }
    val ready = choices?.let { it.source == source && it.trackId == track.id && it.query == query } == true
    val rows = choices?.rows.orEmpty()
    val scroll = rememberLazyListState()
    LaunchedEffect(query) {
        // Keep the editor visible while filtering, including a short viewport above the IME.
        // The initial empty query leaves the selected track's identity at the top.
        if (query.isNotEmpty()) scroll.scrollToItem(1)
    }
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = false, dragHandle = null, sheetMaxWidth = 640.dp,
        containerColor = MaterialTheme.colorScheme.surface) {
        CompositionLocalProvider(LocalDensity provides density) {
            BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight(.9f).testTag("Playlist picker")) {
                // Large text and the IME can leave very little vertical space. Only the title
                // remains fixed then; creation moves into the same scrolling body.
                val compact = maxHeight < 420.dp * density.fontScale.coerceAtLeast(1f)
                val showSearch = playlists.size > 6 || query.isNotEmpty()
                val create = {
                    if (!submitted) { submitted = true; keyboard?.hide(); onCreate() }
                }
                val identity: @Composable () -> Unit = {
                    PlaylistPickerIdentity(track, repository, compact)
                }
                val search: @Composable () -> Unit = {
                    OutlinedTextField(query, { query = it },
                        modifier = Modifier.fillMaxWidth().testTag("Playlist search")
                            .padding(start = 16.dp, end = StandardScrollContentEnd, bottom = 12.dp),
                        label = { Text("Find a playlist") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Rounded.Close, "Clear playlist search") } },
                        singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }))
                }
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().testTag("Playlist picker header")
                        .padding(start = 20.dp, end = 8.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Add to playlist", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        IconButton(onDismiss) { Icon(Icons.Rounded.Close, "Close playlist picker") }
                    }
                    HorizontalDivider()
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        // Identity and search keep their composition and focus when the IME
                        // changes the available height; only the creation action moves.
                        LazyColumn(Modifier.fillMaxSize().testTag("Playlist choices"), state = scroll,
                            contentPadding = PaddingValues(bottom = 12.dp), overscrollEffect = null) {
                            item(key = "identity") { identity() }
                            if (showSearch) item(key = "search") { search() }
                            if (compact) item(key = "create") {
                                FilledTonalButton(create, enabled = !submitted,
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(start = 16.dp, end = StandardScrollContentEnd, bottom = 8.dp)) {
                                    Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("New playlist")
                                }
                                HorizontalDivider()
                            }
                            if (!ready) item(key = "loading") {
                                Box(Modifier.fillMaxWidth().heightIn(min = 72.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(28.dp))
                                }
                            } else if (rows.isEmpty()) item(key = "empty") {
                                PlaylistPickerEmpty(playlists.isEmpty(), query) { query = "" }
                            } else items(rows, key = { "playlist:${it.playlist.id}" }) { choice ->
                                PlaylistChoiceRow(choice, submitted,
                                    Modifier.padding(start = 16.dp, end = StandardScrollContentEnd)) {
                                    if (!submitted) { submitted = true; keyboard?.hide(); onAdd(choice.playlist.id) }
                                }
                            }
                        }
                        FastScrollOverlay(scroll)
                    }
                    if (!compact) {
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onDismiss) { Text("Cancel") }
                            Spacer(Modifier.width(8.dp))
                            FilledTonalButton(create, enabled = !submitted) {
                                Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("New playlist")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistPickerIdentity(track: Track, repository: LibraryRepository, compact: Boolean) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = if (compact) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Art(track, repository, Modifier.size(if (compact) 40.dp else 56.dp), maxSizePx = 192, cornerRadius = 8.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(MetadataText.display(track.title), style = MaterialTheme.typography.titleMedium,
                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            Text(MetadataText.display(track.artist), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PlaylistPickerEmpty(noPlaylists: Boolean, query: String, modifier: Modifier = Modifier, onClear: () -> Unit) {
    Column(modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Rounded.PlaylistAdd, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (noPlaylists) "No playlists yet" else "No playlists found", style = MaterialTheme.typography.titleMedium)
        Text(if (noPlaylists) "Create a playlist to add this track." else "Try another name or clear your search.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (query.isNotEmpty()) TextButton(onClear) { Text("Clear search") }
    }
}

@Composable
private fun PlaylistChoiceRow(choice: PlaylistChoice, submitted: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val playlist = choice.playlist
    Row(modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("Playlist choice ${playlist.id}")
        .semantics(mergeDescendants = true) {
            if (choice.alreadyAdded) stateDescription = "Already in playlist"
        }
        .clickable(enabled = !submitted && !choice.alreadyAdded, role = Role.Button, onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (choice.alreadyAdded) Icons.Rounded.CheckCircle else Icons.Rounded.PlaylistPlay,
            null, Modifier.size(24.dp), tint = if (choice.alreadyAdded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val count = playlist.trackIds.size
            Text(if (choice.alreadyAdded) "$count ${if (count == 1) "track" else "tracks"} · Already in playlist"
                else "$count ${if (count == 1) "track" else "tracks"}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
