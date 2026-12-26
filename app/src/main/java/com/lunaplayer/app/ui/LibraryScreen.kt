package com.lunaplayer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.LibraryState
import com.lunaplayer.app.LunaViewModel
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.PlaybackState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private class LibraryFilterRequest(val catalog: LibraryIndex, val query: String, val favorites: Set<String>?)
private class LibraryFilterResult(val request: LibraryFilterRequest?, val catalog: LibraryIndex)
private class PlaylistFilterRequest(val catalog: LibraryIndex, val playlists: List<Playlist>, val query: String,
    val favorites: Set<String>?, val selectedId: String?, val historyRevision: Long)
private class PlaylistFilterResult(val request: PlaylistFilterRequest?, val groups: List<LibraryGroup>,
    val mostPlayedCounts: Map<String, Long> = emptyMap())

/** At most four position slots per context; typing never creates one saved state per query. */
internal fun libraryContentStateKey(category: String, groupId: String?, searching: Boolean, favorites: Boolean): String =
    "$category|${groupId.orEmpty()}|${if (searching) "search" else "all"}|${if (favorites) "favorites" else "any"}"

/** Leaving a page clears its query even if its browsing position is retained. */
@Stable
internal class LibrarySearchState(query: String = "", expanded: Boolean = false) {
    var query by mutableStateOf(query)
    var expanded by mutableStateOf(expanded)

    fun close() {
        query = ""
        expanded = false
    }

    companion object {
        val Saver = listSaver<LibrarySearchState, Any>(
            save = { listOf(it.query, it.expanded) },
            restore = { LibrarySearchState(it[0] as String, it[1] as Boolean) },
        )
    }
}

@Composable
internal fun rememberLibrarySearchState(pageVisit: Any? = Unit): LibrarySearchState =
    rememberSaveable(pageVisit, saver = LibrarySearchState.Saver) { LibrarySearchState() }

@Composable
internal fun LibraryScreen(
    vm: LunaViewModel, library: LibraryState, playback: PlaybackState,
    onScan: () -> Unit, onImport: () -> Unit, onDetails: (Track) -> Unit,
    onPlaylist: (Track) -> Unit, onPlaying: () -> Unit, modifier: Modifier = Modifier, playlistsOnly: Boolean = false,
    destinationCategory: String? = null, destinationGroup: String? = null, destinationTrackId: String? = null, onNavigateBack: (() -> Unit)? = null, onDelete: (Track) -> Unit = {},
    onNavigateBackDescription: String = "Back",
    destinationRequestId: Long = 0,
    searchState: LibrarySearchState = rememberLibrarySearchState(),
    active: Boolean = true,
) {
    val configuredCategories = library.settings.appearance.navigation.libraryCategories
    // Player metadata links can still open a hidden category without losing their destination.
    val categories = remember(configuredCategories, destinationCategory) {
        buildList {
            addAll(configuredCategories)
            if (destinationCategory != null && destinationCategory in libraryCategoryIds && destinationCategory !in this) add(destinationCategory)
        }
    }
    var rulesTrack by remember { mutableStateOf<Track?>(null) }
    var rulesFolderTrack by remember { mutableStateOf<Track?>(null) }
    // AnimatedContent keeps the outgoing list mounted briefly. Keep its result viewport
    // stable while the new visit uses its own empty query and can accept input.
    var lastActiveSearch by remember { mutableStateOf(searchState) }
    if (active && lastActiveSearch !== searchState) SideEffect { lastActiveSearch = searchState }
    val pageSearch = if (active) searchState else lastActiveSearch
    val query = pageSearch.query
    val searching = pageSearch.expanded
    var selectedCategory by rememberSaveable { mutableStateOf(destinationCategory ?: "Tracks") }
    val category = if (playlistsOnly) "Playlists" else selectedCategory.takeIf { it in categories } ?: "Tracks"
    var groupId by rememberSaveable { mutableStateOf(destinationGroup) }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }
    var listOptionsOpen by rememberSaveable { mutableStateOf(false) }
    var playlistDialog by rememberSaveable { mutableStateOf(false) }
    var renameId by rememberSaveable { mutableStateOf<String?>(null) }
    var renameInitial by rememberSaveable { mutableStateOf("") }
    val rename = library.playlists.find { it.id == renameId }
    var deleting by remember { mutableStateOf<Playlist?>(null) }
    var locatedDestinationTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var deliveredDestinationCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var deliveredDestinationGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var deliveredDestinationTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var deliveredDestinationRequestId by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(categories, library.ready) {
        if (!playlistsOnly && library.ready && selectedCategory !in categories) {
            selectedCategory = "Tracks"
            groupId = null
        }
    }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocus = remember { FocusRequester() }
    val closeSearch = { pageSearch.close(); focus.clearFocus(); keyboard?.hide(); Unit }
    LaunchedEffect(active, destinationCategory, destinationGroup, destinationTrackId, destinationRequestId) {
        // A restored detail screen has already consumed its navigation request. Replaying it
        // would erase the user's search and favorites filter after rotation or returning here.
        if (active && destinationCategory != null && (destinationRequestId != deliveredDestinationRequestId || destinationCategory != deliveredDestinationCategory ||
                destinationGroup != deliveredDestinationGroup || destinationTrackId != deliveredDestinationTrackId)) {
            deliveredDestinationCategory = destinationCategory
            deliveredDestinationGroup = destinationGroup
            deliveredDestinationTrackId = destinationTrackId
            deliveredDestinationRequestId = destinationRequestId
            selectedCategory = destinationCategory
            groupId = destinationGroup
            pageSearch.close()
            onlyFavorites = false
            locatedDestinationTrackId = null
        }
    }
    val returnToOrigin = onNavigateBack.takeIf { category == destinationCategory && groupId == destinationGroup }
    val leaveGroup: () -> Unit = { if (returnToOrigin != null) returnToOrigin() else groupId = null }
    val openGroup: (LibraryGroup) -> Unit = { target ->
        // A collection-name match discovers the whole playlist. Once opened, search means
        // track metadata, so consume that discovery query instead of showing a false empty list.
        if (category == "Playlists" && effectivePlaylistNameMatch(target.name, query)) closeSearch()
        groupId = target.id
    }
    val settings = library.settings
    val favoriteFilter = if (onlyFavorites) library.favorites else null
    val effectiveQuery = query.trim()
    val filterRequest = remember(library.catalog, effectiveQuery, favoriteFilter) {
        LibraryFilterRequest(library.catalog, effectiveQuery, favoriteFilter)
    }
    val filtered by produceState(LibraryFilterResult(null, library.catalog), filterRequest, playlistsOnly) {
        val result = if (playlistsOnly || (effectiveQuery.isEmpty() && favoriteFilter == null)) library.catalog
            else {
                if (effectiveQuery.isNotEmpty()) delay(120)
                withContext(Dispatchers.Default) { filterRequest.catalog.filtered(filterRequest.query, filterRequest.favorites) }
            }
        value = LibraryFilterResult(filterRequest, result)
    }
    val hasFilter = effectiveQuery.isNotEmpty() || onlyFavorites
    val catalog = if (playlistsOnly || !hasFilter) library.catalog else filtered.catalog
    val context = LocalContext.current
    val listeningHistory = remember(context) { ListeningHistory.get(context) }
    val historyRevision = if (playlistsOnly) listeningHistory.revision.collectAsState().value else 0L
    val playlistRequest = remember(library.catalog, library.playlists, effectiveQuery, favoriteFilter, groupId, historyRevision) {
        PlaylistFilterRequest(library.catalog, library.playlists, effectiveQuery, favoriteFilter, groupId, historyRevision)
    }
    val playlistResult by produceState(PlaylistFilterResult(null, emptyList()), playlistRequest, playlistsOnly) {
        if (playlistsOnly) {
            if (effectiveQuery.isNotEmpty()) delay(120)
            val stats = listeningHistory.snapshot()
            value = withContext(Dispatchers.Default) {
                val smart = listeningLists(playlistRequest.catalog, stats)
                val smartPlaylists = smart.map { Playlist(it.id, it.name, it.tracks.map(Track::id)) }
                val matched = searchedPlaylists(playlistRequest.catalog, smartPlaylists + playlistRequest.playlists,
                    playlistRequest.query, playlistRequest.favorites, playlistRequest.selectedId)
                val groups = smart.mapNotNull { group -> matched.find { it.id == group.id } } + matched.filterNot { isListeningList(it.id) }
                // Publish counts with the same history snapshot that ranked this list.
                val counts = buildMap {
                    groups.firstOrNull { it.id == SMART_MOST_PLAYED }?.tracks?.forEach { track ->
                        stats[track.id]?.let { put(track.id, it.playCount) }
                    }
                }
                PlaylistFilterResult(playlistRequest, groups, counts)
            }
        }
    }
    val playlistGroups = playlistResult.groups
    val updatingResults = if (playlistsOnly) playlistResult.request !== playlistRequest
        else hasFilter && filtered.request !== filterRequest
    val sourceGroups = if (category == "Playlists") playlistGroups else catalog.groups(category)
    val group = if (category == "Playlists") sourceGroups.find { it.id == groupId }
        else filteredLibraryGroup(catalog, library.catalog, category, groupId)
    val playCounts = if (group?.id == SMART_MOST_PLAYED) playlistResult.mostPlayedCounts else emptyMap()
    val editablePlaylist = category == "Playlists" && group != null && !isListeningList(group.id)
    val viewKey = category + if (group != null) ":tracks" else ""
    val viewMode = settings.libraryView(viewKey)
    val presentation = settings.libraryPresentationFor(viewKey)
    val isTrackList = group != null || category == "Tracks"
    val sourceTracks = group?.tracks ?: catalog.tracks
    val orderCache = remember(library.catalog) { LibraryOrderCache() }
    val order = presentation.order(isTrackList, settings.descending)
    // Only source identity and order restart these producers. Layout/artwork/metadata changes
    // reuse the same list, and opening a recently visited group hits the bounded order cache.
    val visibleTracks by key(orderCache, LibraryListIdentity(sourceTracks), if (isTrackList) order else null) {
        val trackOrder = if (isTrackList) order else null
        val ordered = remember { mutableStateOf(orderCache.peekTracks(sourceTracks, trackOrder) ?: sourceTracks, referentialEqualityPolicy()) }
        LaunchedEffect(Unit) { ordered.value = orderCache.tracks(sourceTracks, trackOrder) }
        ordered
    }
    val groups by key(orderCache, LibraryListIdentity(sourceGroups), if (isTrackList) null else order) {
        val groupOrder = if (isTrackList) null else order
        val ordered = remember { mutableStateOf(orderCache.peekGroups(sourceGroups, groupOrder) ?: sourceGroups, referentialEqualityPolicy()) }
        LaunchedEffect(Unit) { ordered.value = orderCache.groups(sourceGroups, groupOrder) }
        ordered
    }
    val visibleCategory = category
    val duration = remember(group, catalog) {
        val ms = group?.durationMs ?: catalog.durationMs
        if (ms > 0L) " · ${formatDuration(ms)}" else ""
    }
    val contentStates = rememberSaveableStateHolder()
    val contentKey = libraryContentStateKey(category, groupId, effectiveQuery.isNotEmpty(), onlyFavorites)
    var recentGroups by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    LaunchedEffect(contentKey) {
        if (groupId != null) {
            val updated = ArrayList(recentGroups).apply { remove(contentKey); add(contentKey) }
            while (updated.size > 32) contentStates.removeState(updated.removeAt(0))
            recentGroups = updated
        }
    }
    BackHandler(active && groupId != null) { leaveGroup() }
    BackHandler(active && (searching || query.isNotBlank()), closeSearch)

    val landscape = isLandscapeWindow()
    val title = if (playlistsOnly) "Playlists" else "Library"
    val showSummary = library.tracks.isNotEmpty() || playlistsOnly
    val trackCount = if (updatingResults) "Updating results…" else if (!library.ready && group == null) "${library.totalCount} tracks" else
        "${visibleTracks.size} ${if (onlyFavorites && !landscape) "favorite " else ""}${if (visibleTracks.size == 1) "track" else "tracks"}$duration"
    val groupCount = if (updatingResults) "Updating results…" else "${groups.size} ${visibleCategory.lowercase()}"
    val backDescription = if (returnToOrigin != null) onNavigateBackDescription else "Back to $category"
    val groupActions: @Composable (Boolean) -> Unit = { compact ->
        if (group != null && visibleCategory == "Folders") ActionIcon(Icons.Rounded.Tune, "Folder playback rules", {
            rulesFolderTrack = group.tracks.firstOrNull()
        })
        if (editablePlaylist) {
            val playlist = library.playlists.find { it.id == group.id }
            val renamePlaylist = {
                renameId = playlist?.id
                renameInitial = playlist?.name.orEmpty()
            }
            if (compact) {
                var options by remember { mutableStateOf(false) }
                Box {
                    ActionIcon(Icons.Rounded.MoreVert, "Playlist options", { options = true })
                    DropdownMenu(options, { options = false }) {
                        DropdownMenuItem({ Text("Rename playlist") }, { options = false; renamePlaylist() })
                        DropdownMenuItem({ Text("Delete playlist") }, { options = false; deleting = playlist })
                    }
                }
            } else {
                ActionIcon(Icons.Rounded.Edit, "Rename playlist", renamePlaylist)
                ActionIcon(Icons.Rounded.DeleteOutline, "Delete playlist", { deleting = playlist })
            }
        }
    }
    val playActions: @Composable (Boolean) -> Unit = { compact ->
        val enabled = visibleTracks.isNotEmpty() && !updatingResults
        val shuffleAll = { vm.shuffle(visibleTracks) }
        val playAll = {
            vm.player.setShuffle(false)
            vm.player.play(visibleTracks, 0)
        }
        if (compact) {
            var expanded by remember { mutableStateOf(false) }
            Box {
                ActionIcon(Icons.AutoMirrored.Rounded.PlaylistPlay, "Play options", { expanded = true }, enabled = enabled)
                DropdownMenu(expanded, { expanded = false }) {
                    DropdownMenuItem({ Text("Play all") }, { expanded = false; playAll() })
                    DropdownMenuItem({ Text("Shuffle all") }, { expanded = false; shuffleAll() })
                }
            }
        } else {
            ActionIcon(Icons.Rounded.Shuffle, "Shuffle all", shuffleAll, enabled = enabled)
            ActionIcon(Icons.Rounded.PlayArrow, "Play all", playAll, enabled = enabled)
        }
    }
    val newPlaylist: @Composable () -> Unit = {
        TextButton({ playlistDialog = true }) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("New playlist")
        }
    }
    val tools: @Composable () -> Unit = {
        ActionIcon(if (onlyFavorites) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if (onlyFavorites) "Show all tracks" else "Show favorites", { onlyFavorites = !onlyFavorites }, onlyFavorites)
        if (!landscape || !searching) ActionIcon(Icons.Rounded.Search, "Search library",
            { if (searching) closeSearch() else pageSearch.expanded = true }, active && searching, enabled = active)
        ActionIcon(Icons.Rounded.Tune, "List options", { listOptionsOpen = true })
    }
    val search: @Composable (Modifier) -> Unit = { field ->
        OutlinedTextField(query, { pageSearch.query = it }, field.testTag("Library search").focusRequester(searchFocus),
            singleLine = true, placeholder = { Text(if (playlistsOnly && groupId == null) "Search playlists and tracks" else "Search tracks, artists, tags",
                maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { ActionIcon(Icons.Rounded.Close, if (query.isEmpty()) "Close search" else "Clear search", {
                if (query.isEmpty()) closeSearch() else {
                    pageSearch.query = ""
                    searchFocus.requestFocus()
                    keyboard?.show()
                }
            }) }, shape = RoundedCornerShape(6.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); keyboard?.hide() }))
        LaunchedEffect(Unit) {
            // Attach the editor before requesting both focus and the IME.
            withFrameNanos { }
            searchFocus.requestFocus()
            keyboard?.show()
        }
    }

    Column(modifier.fillMaxSize()) {
        val selectCategory: (Int) -> Unit = { selectedCategory = categories[it]; groupId = null }
        if (landscape) {
            val detail = if (isTrackList) trackCount else groupCount
            val extra = group?.subtitle?.takeIf { category in listOf("Albums", "Artists", "Folders") && !updatingResults }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val availableWidth = maxWidth
                val inlineEdits = availableWidth >= 540.dp && !searching
                val picker = !playlistsOnly && maxHeight < 160.dp + 16.dp * LocalDensity.current.fontScale
                val compactPlay = availableWidth < (if (group != null || searching) 540.dp else 430.dp)
                val summary = buildList {
                    if (onlyFavorites) add("Favorites only")
                    if (showSummary) add(detail)
                    if (extra != null) add(extra)
                }.joinToString(" · ")
                Column {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .padding(start = if (group == null || searching) 16.dp else 4.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (searching && active) {
                            search(Modifier.weight(1f).padding(vertical = 2.dp, horizontal = 4.dp))
                            if (availableWidth >= 640.dp || onlyFavorites) {
                                Text(if (onlyFavorites) "Favorites only" else detail, Modifier.widthIn(max = availableWidth * .23f).padding(horizontal = 6.dp),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            if (group != null) ActionIcon(Icons.AutoMirrored.Rounded.ArrowBack, backDescription, leaveGroup)
                            LibraryHeading(group?.name ?: if (picker) category else title, summary, onlyFavorites,
                                if (picker && group == null) categories else emptyList(), selectCategory, Modifier.weight(1f))
                        }
                        if (!searching) groupActions(!inlineEdits)
                        if (showSummary && (isTrackList || playlistsOnly)) {
                            if (isTrackList) playActions(compactPlay)
                            else if (compactPlay) ActionIcon(Icons.Rounded.Add, "New playlist", { playlistDialog = true })
                            else newPlaylist()
                            VerticalDivider(Modifier.height(24.dp).padding(horizontal = 4.dp))
                        }
                        tools()
                    }
                    if (!playlistsOnly && !picker && !(searching && imeOpen())) {
                        AdaptiveTabRow(categories, categories.indexOf(category), selectCategory)
                    }
                }
            }
        } else {
            PageHeader(title) { tools() }
            if (active && searching) search(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp))
            if (!playlistsOnly) AdaptiveTabRow(categories, categories.indexOf(category), selectCategory)
        }
        if (onlyFavorites && !landscape) FavoritesFilterNotice { onlyFavorites = false }
        if (library.busy || updatingResults || !library.ready) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        else Spacer(Modifier.fillMaxWidth().height(2.dp))
        contentStates.SaveableStateProvider(contentKey) {
        val listState = rememberLazyGridState()
        val gridState = rememberLazyGridState()
        var lastResultsQuery by rememberSaveable { mutableStateOf(effectiveQuery) }
        LaunchedEffect(effectiveQuery, updatingResults) {
            if (!updatingResults && effectiveQuery != lastResultsQuery) {
                // The other layout may not be composed, so do not await its first layout.
                listState.requestScrollToItem(0)
                gridState.requestScrollToItem(0)
                lastResultsQuery = effectiveQuery
            }
        }
        val alphabeticalOrder = if (isTrackList) {
            (order?.sort ?: settings.sort.takeUnless { group != null && category in listOf("Albums", "Playlists") })
                ?.takeIf { it in libraryAlphabeticalTrackSorts }
        } else (order?.sort ?: "title".takeUnless { category == "Playlists" })?.takeIf { it == "title" }
        // Album, saved-playlist and listening order also support letter jumps. Index the
        // displayed name in place; navigating the rail must never reorder these collections.
        val alphabetSort = alphabeticalOrder ?: if (isTrackList && presentation.titleSource == LibraryTitleSource.FILE_NAME)
            "filename" else "title"
        val alphabetDescending = alphabeticalOrder != null && (order?.descending ?: (isTrackList && settings.descending))
        val alphabet = if (isTrackList) rememberAlphabetIndex(visibleTracks, alphabetSort, alphabetDescending,
            settings.appearance.scrollLetters) { track ->
            libraryTrackAlphabetLabel(track, alphabetSort)
        } else rememberAlphabetIndex(groups, alphabetSort, alphabetDescending, settings.appearance.scrollLetters) { it.name }
        LaunchedEffect(destinationTrackId, library.ready, LibraryListIdentity(visibleTracks), category, groupId, viewMode) {
            if (destinationTrackId == null) locatedDestinationTrackId = null
            if (destinationTrackId != null && destinationTrackId != locatedDestinationTrackId && category == "Tracks" && groupId == null && library.ready) {
                val target = withContext(Dispatchers.Default) { visibleTracks.indexOfFirst { it.id == destinationTrackId } }
                if (target >= 0) {
                    if (viewMode == "grid") gridState.scrollToItem(target) else listState.scrollToItem(target)
                    locatedDestinationTrackId = destinationTrackId
                }
            }
        }
        val visibleState = if (viewMode == "grid") gridState else listState
        val scrolling by remember(visibleState) { derivedStateOf { visibleState.isScrollInProgress } }
        CompositionLocalProvider(LocalArtworkLoading provides !scrolling) {
        when {
            library.tracks.isEmpty() && (!library.ready || library.busy) -> LibraryLoadingState("Loading your library…", Modifier.weight(1f))
            library.tracks.isEmpty() && !library.busy && library.ready && !playlistsOnly -> EmptyLibrary(onScan, onImport, Modifier.weight(1f))
            group != null || visibleCategory == "Tracks" -> {
                if (!landscape && group != null) Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon(Icons.AutoMirrored.Rounded.ArrowBack, backDescription, leaveGroup)
                    Column(Modifier.weight(1f)) {
                        Text(group.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val subtitle = if (category == "Playlists" && hasFilter) {
                            if (updatingResults) "Updating results…" else
                                "${group.tracks.size} ${if (effectiveQuery.isNotEmpty()) "matching " else ""}${if (onlyFavorites && !landscape) "favorite " else ""}${if (group.tracks.size == 1) "track" else "tracks"}"
                        } else group.subtitle
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    groupActions(false)
                }
                if (!landscape) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(trackCount, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    playActions(false)
                }
                if (visibleTracks.isEmpty() && updatingResults) LibraryLoadingState("Updating results…", Modifier.weight(1f))
                else if (visibleTracks.isEmpty() && !library.busy) LibraryNoResults(effectiveQuery, onlyFavorites,
                    category, group?.name, group?.id, { pageSearch.query = "" }, { onlyFavorites = false }, Modifier.weight(1f))
                else LibraryItems(visibleState, alphabet, viewMode == "grid", true, Modifier.weight(1f)) { showTiles ->
                    val currentTrackId = playback.currentTrack?.id
                    val favorites = library.favorites
                    itemsIndexed(visibleTracks, key = { _, track -> track.id }, contentType = { _, _ -> "track" }) { index, track ->
                        val favorite = track.id in favorites
                        val playing = currentTrackId == track.id
                        val enqueue = {
                            vm.player.enqueue(listOf(track))
                            vm.message("Added to queue")
                        }
                        val onTap: () -> Unit = {
                            if (presentation.tapAction == LibraryTapAction.ENQUEUE) enqueue()
                            else {
                                vm.player.play(visibleTracks, index)
                                if (presentation.tapAction == LibraryTapAction.PLAY_OPEN) onPlaying()
                            }
                        }
                        val menu: @Composable () -> Unit = {
                            TrackMenu(track, vm.repository, favorite,
                                onFavorite = { vm.favorite(track) },
                                onNext = { vm.player.addNext(track); vm.message("Playing next: ${track.title}") },
                                onEnqueue = enqueue,
                                onPlaylist = { onPlaylist(track) },
                                onDetails = { onDetails(track) },
                                onRemove = if (editablePlaylist) ({ vm.removeFromPlaylist(group.id, track) }) else null,
                                onPlaybackRules = { rulesTrack = track },
                                onDelete = { onDelete(track) })
                        }
                        if (showTiles) {
                            TrackTile(track, vm.repository, presentation, playing, playCounts[track.id], onTap, menu)
                        } else {
                            TrackRow(track, vm.repository, viewMode, presentation, favorite, playing, playCounts[track.id], onTap, menu)
                        }
                    }
                }
            }
            else -> {
                if (!landscape) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(groupCount, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    if (visibleCategory == "Playlists") newPlaylist()
                }
                if (groups.isEmpty() && updatingResults) LibraryLoadingState("Updating results…", Modifier.weight(1f))
                else if (groups.isEmpty()) LibraryNoResults(effectiveQuery, onlyFavorites, category, null, null,
                    { pageSearch.query = "" }, { onlyFavorites = false }, Modifier.weight(1f))
                else LibraryItems(visibleState, alphabet, viewMode == "grid", false, Modifier.weight(1f)) { showTiles ->
                    if (showTiles) {
                        items(groups, key = { it.id }) { album ->
                            Column(Modifier.clip(RoundedCornerShape(6.dp))
                                .background(if (presentation.showArtwork) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainerLow)
                                .clickable { openGroup(album) }.padding(if (presentation.showArtwork) 0.dp else 12.dp)) {
                                if (presentation.showArtwork) Art(album.tracks.firstOrNull(), vm.repository, Modifier.fillMaxWidth().aspectRatio(1f), maxSizePx = 384,
                                    allowEmbedded = album.tracks.firstOrNull()?.id?.startsWith("import:") == true)
                                Text(album.name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(album.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } else {
                        items(groups, key = { it.id }) { entry ->
                            val compact = viewMode == "compact"
                            val artworkSize = if (compact) 36.dp else 48.dp
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { openGroup(entry) }
                                .padding(horizontal = 8.dp, vertical = if (compact) 6.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (presentation.showArtwork) {
                                    if (visibleCategory == "Folders" || visibleCategory == "Playlists") Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                        Box(Modifier.size(artworkSize), contentAlignment = Alignment.Center) {
                                            Icon(if (visibleCategory == "Folders") Icons.Rounded.FolderOpen else Icons.AutoMirrored.Rounded.QueueMusic, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    } else Art(entry.tracks.firstOrNull(), vm.repository, Modifier.size(artworkSize), maxSizePx = 160,
                                        allowEmbedded = entry.tracks.firstOrNull()?.id?.startsWith("import:") == true)
                                }
                                Column(Modifier.weight(1f).padding(start = if (presentation.showArtwork) 12.dp else 0.dp, end = 12.dp)) {
                                    Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(entry.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (viewMode == "detailed") {
                                        val count = if (entry.tracks.size == 1) "1 track" else "${entry.tracks.size} tracks"
                                        val length = if (entry.durationMs > 0) " · ${formatDuration(entry.durationMs)}" else ""
                                        Text(count + length, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                                    }
                                }
                                Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.outline)
                            }
                        }
                    }
                }
            }
        }
        }
        }
    }
    if (listOptionsOpen) LibraryListOptionsSheet(
        contextLabel = if (group != null) "Tracks in ${category.lowercase()}" else category,
        trackList = isTrackList, layout = viewMode, presentation = presentation,
        globalDescending = settings.descending,
        defaultOrderDescription = when {
            group != null && category == "Albums" -> "Disc and track order"
            group != null && category == "Playlists" -> "Playlist order"
            !isTrackList -> if (category == "Playlists") "Listening lists, then playlist names" else "Name, ascending"
            else -> "${libraryTrackSortOptions.firstOrNull { it.first == settings.sort }?.second ?: "Title"}, ${if (settings.descending) "descending" else "ascending"}"
        },
        onLayout = { vm.settings(settings.copy(libraryViews = settings.libraryViews + (viewKey to it))) },
        onPresentation = { vm.settings(settings.copy(libraryPresentation = settings.libraryPresentation + (viewKey to it))) },
        onReset = { vm.settings(settings.copy(libraryViews = settings.libraryViews - viewKey,
            libraryPresentation = settings.libraryPresentation - viewKey)) },
        onScan = { listOptionsOpen = false; onScan() }, onImport = { listOptionsOpen = false; onImport() },
        onDismiss = { listOptionsOpen = false },
    )
    rulesTrack?.let { track ->
        val playbackRules by vm.playbackRules.collectAsState()
        TrackPlaybackRulesDialog(track, playbackRules, vm::setPlaybackRule,
            { vm.resetResumePosition(track.uri) }) { rulesTrack = null }
    }
    rulesFolderTrack?.let { track ->
        val playbackRules by vm.playbackRules.collectAsState()
        AlertDialog(onDismissRequest = { rulesFolderTrack = null }, title = { Text("Folder playback rules") },
            text = {
                Column {
                    Text(track.folderLabel, style = MaterialTheme.typography.bodySmall)
                    FolderPlaybackRules(track.folder, playbackRules, vm::setPlaybackRule)
                }
            },
            confirmButton = { TextButton({ rulesFolderTrack = null }) { Text("Done") } })
    }
    if (playlistDialog || rename != null) NameDialog(if (rename != null) "Rename playlist" else "New playlist",
        if (rename != null) renameInitial else "", { playlistDialog = false; renameId = null }) { name ->
        if (rename != null) vm.renamePlaylist(rename.id, name) else vm.createPlaylist(name)
        playlistDialog = false; renameId = null
    }
    deleting?.let { playlist ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete ${playlist.name}?") },
            text = { Text("Tracks will stay in the library.") },
            confirmButton = { TextButton({ vm.deletePlaylist(playlist.id); deleting = null; groupId = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
}

/** Keep one scroll state per presentation as the number of columns changes. Each item
 * retains its source index for playback, alphabet jumps and saved selection. */
@Composable
private fun LibraryItems(
    state: LazyGridState, alphabet: AlphabetIndex?, grid: Boolean, tracks: Boolean,
    modifier: Modifier, content: LazyGridScope.(showTiles: Boolean) -> Unit,
) {
    val landscape = isLandscapeWindow()
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Use the horizontal artwork row if a square would push even its title below the fold.
        val labels = (if (tracks) 88.dp else 60.dp) * fontScale
        val tiles = grid && (!landscape || maxHeight >= labels + 88.dp)
        val contentEnd = if (landscape && !LocalAppearance.current.scrollLetters) StandardScrollContentEnd else 48.dp
        val start = if (tracks) (if (tiles) 16.dp else 8.dp) else (if (tiles) 20.dp else 12.dp)
        val gap = if (tiles && tracks) 12.dp else 16.dp
        val minRowWidth = 164.dp + 148.dp * fontScale
        val columns = when {
            tiles && landscape -> {
                val target = (maxHeight - labels).coerceIn(if (tracks) 112.dp else 92.dp, 168.dp)
                val available = maxWidth - start - contentEnd
                val count = ((available + gap) / (target + gap)).roundToInt().coerceAtLeast(1)
                GridCells.Fixed(count)
            }
            tiles -> GridCells.Adaptive(145.dp)
            landscape && maxWidth - start - contentEnd >= minRowWidth * 2 + gap -> GridCells.Fixed(2)
            else -> GridCells.Fixed(1)
        }
        val padding = when {
            tiles -> if (tracks && !landscape) 16.dp else 8.dp
            tracks -> 0.dp
            else -> 4.dp
        }
        LazyVerticalGrid(columns, Modifier.fillMaxSize(), state = state,
            contentPadding = PaddingValues(start = start, end = contentEnd, top = padding,
                bottom = if (tracks && !tiles) 12.dp else padding),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(if (!tiles) 0.dp else if (tracks) 16.dp else 20.dp),
            content = { content(tiles) })
        FastScrollBar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), alphabet, libraryStyle = true)
    }
}

/** A matching playlist name includes all its tracks in the index. Inside a playlist,
 * search applies only to the tracks. Call on the Default dispatcher. */
internal fun searchedPlaylists(catalog: LibraryIndex, playlists: List<Playlist>, query: String, favorites: Set<String>?, selectedId: String? = null): List<LibraryGroup> {
    val terms = searchTerms(query)
    val matchingIds = if (terms.isEmpty()) emptySet() else catalog.tracks.asSequence()
        .filter { favorites == null || it.id in favorites }
        .filter { it.matchesSearch(terms) }.mapTo(HashSet()) { it.id }
    return playlists.mapNotNull { playlist ->
        val nameMatches = terms.isEmpty() || (playlist.id != selectedId && terms.all { playlist.name.contains(it, true) })
        val tracks = playlist.trackIds.mapNotNull { id ->
            catalog.byId[id]?.takeIf { (favorites == null || id in favorites) && (nameMatches || id in matchingIds) }
        }
        if (!nameMatches && tracks.isEmpty() && playlist.id != selectedId) null else LibraryGroup(playlist.id, playlist.name,
            "${tracks.size} ${if (tracks.size == 1) "track" else "tracks"}", tracks, tracks.sumOf(Track::durationMs))
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}

/** Only nonempty collection-name queries are consumed when opening an index result. */
internal fun effectivePlaylistNameMatch(name: String, query: String): Boolean =
    searchTerms(query).let { terms -> terms.isNotEmpty() && terms.all { name.contains(it, ignoreCase = true) } }

/** Keep the selected collection open when a filter removes its last visible track. */
internal fun filteredLibraryGroup(filtered: LibraryIndex, source: LibraryIndex, category: String, id: String?): LibraryGroup? =
    filtered.group(category, id) ?: source.group(category, id)?.let {
        LibraryGroup(it.id, it.name, if (category in listOf("Artists", "Genres")) "0 tracks" else it.subtitle, emptyList(), 0L)
    }

@Composable
internal fun FavoritesFilterNotice(onClear: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .45f),
        modifier = Modifier.fillMaxWidth().testTag("Favorites filter")) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp).heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Favorite, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Text("Favorites only", Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClear) { Text("Show all") }
        }
    }
}

@Composable
private fun LibraryHeading(
    title: String, summary: String, filtered: Boolean, categories: List<String>, selectCategory: (Int) -> Unit, modifier: Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val picker = categories.size > 1
    val click = if (picker) Modifier.clickable(onClickLabel = "Choose category") { expanded = true } else Modifier
    Box(modifier) {
        Column(Modifier.fillMaxWidth().then(click).padding(end = 8.dp, top = 3.dp, bottom = 3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (picker) Icon(Icons.Rounded.ArrowDropDown, "Library categories")
            }
            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall,
                color = if (filtered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (picker) DropdownMenu(expanded, { expanded = false }) {
            categories.forEachIndexed { index, name ->
                DropdownMenuItem({ Text(name) }, { expanded = false; selectCategory(index) })
            }
        }
    }
}

@Composable
private fun EmptyLibrary(onScan: () -> Unit, onImport: () -> Unit, modifier: Modifier) {
    val landscape = isLandscapeWindow()
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState(), overscrollEffect = null)
        .padding(if (landscape) 12.dp else 24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("No tracks", style = MaterialTheme.typography.titleLarge)
        FlowRow(Modifier.padding(top = if (landscape) 8.dp else 20.dp),
            maxItemsInEachRow = if (landscape) 2 else 1,
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(onScan, shape = RoundedCornerShape(6.dp)) { Text("Scan device") }
            TextButton(onImport) { Text("Open audio files") }
        }
    }
}

@Composable
private fun LibraryLoadingState(label: String, modifier: Modifier) {
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun LibraryNoResults(
    query: String, onlyFavorites: Boolean, category: String, groupName: String?, groupId: String?,
    onClearSearch: () -> Unit, onClearFavorites: () -> Unit, modifier: Modifier = Modifier,
) {
    val searching = query.isNotBlank()
    val title = when {
        searching -> if (onlyFavorites) "No matching favorites" else "No matches"
        onlyFavorites -> "No favorite tracks"
        category == "Playlists" && groupId != null && !isListeningList(groupId) -> "This playlist is empty"
        else -> "No tracks yet"
    }
    val explanation = when {
        searching -> "Nothing matches “$query” ${groupName?.let { "in $it" } ?: if (category == "Playlists") "in your playlists" else "in your library"}."
        onlyFavorites -> "Tap a track’s heart to add it to favorites."
        groupId == SMART_MOST_PLAYED || groupId == SMART_RECENTLY_PLAYED -> "Tracks appear here as you listen."
        groupId == SMART_NEVER_PLAYED -> "Every track in your library has been played."
        category == "Playlists" -> "Add tracks from their options menu."
        else -> "This collection has no tracks."
    }
    val landscape = isLandscapeWindow()
    Column(modifier.fillMaxWidth().testTag("Library empty results")
        .verticalScroll(rememberScrollState(), overscrollEffect = null).padding(if (landscape) 10.dp else 24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (!landscape) Icon(if (searching) Icons.Rounded.SearchOff else if (onlyFavorites) Icons.Rounded.FavoriteBorder else Icons.AutoMirrored.Rounded.QueueMusic,
            null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.outline)
        Text(title, Modifier.padding(top = if (landscape) 0.dp else 12.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(explanation, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (searching || onlyFavorites) FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (searching) FilledTonalButton(onClearSearch) { Text("Clear search") }
            if (onlyFavorites) TextButton(onClearFavorites) { Text("Show all tracks") }
        }
    }
}

@Composable
fun NameDialog(title: String, initial: String = "", onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable(title, initial) { mutableStateOf(initial) }
    var submitted by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val tooLong = name.trim().length > 120
    val submit = {
        if (name.isNotBlank() && !tooLong && !submitted) {
            submitted = true
            keyboard?.hide()
            onSave(name.trim())
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it }, modifier = Modifier.focusRequester(focus), label = { Text("Name") }, singleLine = true,
                isError = tooLong, supportingText = if (tooLong) ({ Text("Use 120 characters or fewer") }) else null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }))
            // Dialog content is attached in its own composition, after the parent's effects.
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = { TextButton(submit, enabled = name.isNotBlank() && !tooLong && !submitted) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}
