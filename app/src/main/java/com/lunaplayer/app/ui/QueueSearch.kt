package com.lunaplayer.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.LibraryListIdentity
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.matchesSearch
import com.lunaplayer.app.data.searchTerms
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Saved independently from the full queue's viewport; no queue records enter saved state. */
@Stable
class QueueSearchState internal constructor(
    expanded: Boolean = false,
    query: String = "",
    val resultsListState: LazyListState = LazyListState(),
    focusRequest: Int = 0,
    consumedFocusRequest: Int = 0,
    editing: Boolean = false,
) {
    var expanded by mutableStateOf(expanded)
        internal set
    var query by mutableStateOf(query)
        private set
    internal var focusRequest by mutableIntStateOf(focusRequest)
        private set
    internal var consumedFocusRequest by mutableIntStateOf(consumedFocusRequest)
        private set
    internal var editing by mutableStateOf(editing)

    internal fun open() { expanded = true; editing = true; focusRequest++ }
    internal fun updateQuery(value: String) {
        if (query != value) {
            query = value
            resultsListState.requestScrollToItem(0)
        }
    }
    internal fun clearQuery() { updateQuery(""); editing = true; focusRequest++ }
    internal fun consumeFocusRequest(request: Int) {
        if (request == focusRequest) consumedFocusRequest = request
    }

    /** Fresh queue opens and Show current deliberately leave the previous search. */
    fun reset() {
        query = ""
        expanded = false
        editing = false
        consumedFocusRequest = focusRequest
        resultsListState.requestScrollToItem(0)
    }

    internal companion object {
        val Saver = listSaver<QueueSearchState, Any>(
            save = { listOf(it.expanded, it.query, it.resultsListState.firstVisibleItemIndex,
                it.resultsListState.firstVisibleItemScrollOffset, it.focusRequest, it.consumedFocusRequest, it.editing) },
            restore = { QueueSearchState(it[0] as Boolean, it[1] as String,
                LazyListState(it[2] as Int, it[3] as Int), it[4] as Int, it[5] as Int, it[6] as Boolean) },
        )
    }
}

@Composable
fun rememberQueueSearchState(): QueueSearchState =
    rememberSaveable(saver = QueueSearchState.Saver) { QueueSearchState() }

internal data class QueueSearchResult(val source: LibraryListIdentity, val query: String, val indices: IntArray) {
    fun isCurrent(queue: List<Track>, query: String): Boolean = source == LibraryListIdentity(queue) && this.query == query
}

/** Returns occurrences, not unique track IDs, in the queue's existing play order. */
internal suspend fun searchQueueIndices(queue: List<Track>, query: String): IntArray {
    val terms = searchTerms(query)
    val matches = IntArray(queue.size)
    var count = 0
    val context = currentCoroutineContext()
    queue.forEachIndexed { index, track ->
        if (index and 255 == 0) context.ensureActive()
        if (track.matchesSearch(terms)) matches[count++] = index
    }
    context.ensureActive()
    return matches.copyOf(count)
}

@Composable
internal fun QueueSearchField(state: QueueSearchState, onClose: () -> Unit, onSearchFinished: () -> Unit) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(state.query, state::updateQuery,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = StandardScrollContentEnd, bottom = 8.dp)
            .testTag("Queue search").focusRequester(requester).onFocusChanged {
                // Initial attachment is unfocused even when restoring an active editor.
                // Only an actual focus gain starts editing; Done/reset explicitly end it.
                if (it.isFocused) state.editing = true
            },
        singleLine = true, placeholder = { Text("Search this queue") },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { IconButton({ if (state.query.isEmpty()) onClose() else state.clearQuery() }) {
            Icon(Icons.Rounded.Close, if (state.query.isEmpty()) "Close queue search" else "Clear queue search")
        } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { state.editing = false; onSearchFinished() }))
    LaunchedEffect(state.focusRequest) {
        val request = state.focusRequest
        withFrameNanos { }
        if (request != state.consumedFocusRequest || state.editing) {
            requester.requestFocus()
            keyboard?.show()
            state.consumeFocusRequest(request)
        } else onSearchFinished()
    }
}
