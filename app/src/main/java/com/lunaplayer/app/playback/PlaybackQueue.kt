package com.lunaplayer.app.playback

import com.lunaplayer.app.data.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The activity and playback service deliberately share a process. Transfer immutable queue
 * references here; a session command carries only the token, never thousands of bundled tracks.
 * The service retains the full logical order while Media3 prepares a bounded source window.
 */
internal object PlaybackQueue {
    data class Snapshot(
        val tracks: List<Track> = emptyList(), val index: Int = 0,
        val shuffle: Boolean = false, val repeatMode: Int = 0,
        val source: List<Track> = tracks, val order: IntArray? = null,
    )
    sealed interface Edit {
        data class Play(val tracks: List<Track>, val index: Int) : Edit
        data class Add(val tracks: List<Track>, val next: Boolean = false) : Edit
        // The optional immutable view guards UI positions at service execution, including
        // duplicate songs and a shuffle/edit that was already pending when the user tapped.
        data class Remove(val index: Int, val expectedQueue: List<Track>? = null) : Edit
        data class Move(val from: Int, val to: Int, val expectedQueue: List<Track>? = null) : Edit
        data class Seek(val index: Int, val source: List<Track>? = null, val sourceIndex: Int = index) : Edit
        data class BeginTagEdit(val token: String, val uri: String) : Edit
        data class CompleteTagEdit(val token: String, val updated: Track?) : Edit
        data class BeginDeletion(val token: String, val uri: String) : Edit
        data class CompleteDeletion(val token: String, val deletedUris: Set<String>) : Edit
        class CapturePlayback : Edit {
            val result = CompletableDeferred<Pair<QueueBackup<Track>, TransportBackup>>()
        }
        class RestorePlayback(val queue: QueueBackup<Track>?, val transport: TransportBackup?) : Edit
        data object TogglePlayback : Edit
        data object Clear : Edit
    }

    private val mutableSnapshot = MutableStateFlow(Snapshot())
    val snapshot = mutableSnapshot.asStateFlow()
    private val requests = ConcurrentHashMap<String, Edit>()

    fun publish(tracks: List<Track>, index: Int, shuffle: Boolean = false, repeatMode: Int = 0,
        source: List<Track> = tracks, order: IntArray? = null) {
        mutableSnapshot.value = Snapshot(tracks, index.coerceAtLeast(0), shuffle, repeatMode, source, order)
    }

    fun offer(edit: Edit): String = UUID.randomUUID().toString().also { requests[it] = edit }
    fun take(token: String): Edit? = requests.remove(token)
    fun discard(token: String) { requests.remove(token) }
}
