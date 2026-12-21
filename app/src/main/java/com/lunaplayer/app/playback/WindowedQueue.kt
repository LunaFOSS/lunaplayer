package com.lunaplayer.app.playback

import android.os.Handler
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.lunaplayer.app.data.Track

/** Prepare the selected source immediately; keep three successors ready for gapless transitions. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class WindowedQueue(
    private val player: ExoPlayer,
    private val handler: Handler,
    val logical: LogicalQueue,
    private val resumePosition: (Track) -> Long = { 0L },
    private val changed: () -> Unit,
) {
    var repeatMode = Player.REPEAT_MODE_OFF
    var stopAfterCurrent = false
        set(value) { field = value; player.pauseAtEndOfMediaItems = value }
    private var window = emptyList<Int>()
    private var editing = false
    private var refillPosted = false
    private var active = true

    fun close() { active = false }

    /** Promote an already decoded crossfade deck without closing or seeking its source. */
    fun adopt(index: Int) {
        logical.leaveCurrent(index)
        logical.index = index.coerceIn(logical.tracks.indices)
        window = listOf(logical.index)
        changed()
        scheduleRefill()
    }

    fun select(index: Int, positionMs: Long? = null, play: Boolean = player.playWhenReady) {
        if (logical.tracks.isEmpty()) {
            editing = true
            window = emptyList()
            player.stop(); player.clearMediaItems()
            editing = false
            changed()
            return
        }
        logical.leaveCurrent(index)
        logical.index = index.coerceIn(logical.tracks.indices)
        editing = true
        window = listOf(logical.index)
        player.setMediaItem(requireNotNull(logical.current).toMediaItem(), positionMs ?: resumePosition(requireNotNull(logical.current)))
        player.playWhenReady = play
        if (play) player.prepare()
        editing = false
        changed()
        scheduleRefill()
    }

    fun sync() {
        if (!active || editing || window.isEmpty()) return
        val actual = window.getOrNull(player.currentMediaItemIndex) ?: return
        if (logical.index != actual) {
            logical.leaveCurrent(actual)
            logical.index = actual
            changed()
        }
        scheduleRefill()
    }

    fun refreshUpcoming() {
        editing = true
        val nativeIndex = player.currentMediaItemIndex.coerceAtLeast(0)
        if (player.mediaItemCount > 0) {
            // Preserve the current decoder/source while queue order or shuffle changes.
            window = List(player.mediaItemCount) { logical.index }
            if (nativeIndex + 1 < player.mediaItemCount) player.removeMediaItems(nativeIndex + 1, player.mediaItemCount)
            if (nativeIndex > 0) player.removeMediaItems(0, nativeIndex)
            window = listOf(logical.index)
        }
        editing = false
        changed()
        scheduleRefill()
    }

    fun setRepeat(mode: Int) {
        repeatMode = mode
        player.repeatMode = if (mode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        refreshUpcoming()
    }

    fun nextIndex(): Int? = logical.nextIndex(logical.index, repeatMode == Player.REPEAT_MODE_ALL)
    fun previousIndex(): Int? = when {
        logical.index > 0 -> logical.index - 1
        repeatMode == Player.REPEAT_MODE_ALL && logical.tracks.isNotEmpty() -> logical.tracks.lastIndex
        else -> null
    }
    fun next() { nextIndex()?.let { select(it) } }
    fun previous(restart: Boolean) {
        if (restart && player.currentPosition > 3_000) player.seekTo(0)
        else previousIndex()?.let { select(it) } ?: player.seekTo(0)
    }

    private fun scheduleRefill() {
        if (refillPosted || window.isEmpty()) return
        refillPosted = true
        handler.post { refillPosted = false; refill() }
    }

    private fun refill() {
        if (!active || window.isEmpty() || logical.tracks.isEmpty()) return
        editing = true
        val consumed = player.currentMediaItemIndex.coerceAtLeast(0)
        if (consumed > 0) {
            window = window.drop(consumed)
            player.removeMediaItems(0, consumed)
        }
        val desired = buildList {
            add(logical.index)
            var previous = logical.index
            repeat(3) {
                val next = logical.nextIndex(previous, repeatMode == Player.REPEAT_MODE_ALL) ?: return@buildList
                add(next)
                previous = next
            }
        }
        val retained = window.size.coerceAtMost(desired.size)
        if (window.take(retained) != desired.take(retained)) {
            window = listOf(logical.index)
            if (player.mediaItemCount > 1) player.removeMediaItems(1, player.mediaItemCount)
        }
        val additions = desired.drop(window.size)
        window = desired
        if (additions.isNotEmpty()) player.addMediaItems(additions.map { logical.tracks[it].toMediaItem() })
        editing = false
    }
}
