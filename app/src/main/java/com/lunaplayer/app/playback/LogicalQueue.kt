package com.lunaplayer.app.playback

import com.lunaplayer.app.data.Track
import kotlin.random.Random

/** Full queue ordering stays independent of the handful of sources prepared by ExoPlayer. */
internal class LogicalQueue {
    var source: List<Track> = emptyList()
        private set
    var order: IntArray? = null
        private set
    var tracks: List<Track> = emptyList()
        private set
    private var inverseOrder: IntArray? = null
    private val manualNext = LinkedHashSet<Int>()
    val explicitNext: IntArray get() = manualNext.toIntArray()
    var onExplicitConsumed: () -> Unit = {}
    fun leaveCurrent(nextIndex: Int) {
        if (index != nextIndex && manualNext.remove(order?.getOrNull(index) ?: index)) onExplicitConsumed()
    }
    var index: Int = 0
    var shuffle: Boolean = false
        private set
    var excludedFromShuffle: (Track) -> Boolean = { false }
    val current: Track? get() = tracks.getOrNull(index)

    fun replace(tracks: List<Track>, index: Int, restoredOrder: IntArray? = null, restoredExplicitNext: IntArray = intArrayOf()) {
        manualNext.clear(); restoredExplicitNext.filterTo(manualNext) { it in tracks.indices }
        source = tracks
        order = restoredOrder
        updateView()
        this.index = index.coerceIn(0, (this.tracks.size - 1).coerceAtLeast(0))
    }

    fun setShuffle(enabled: Boolean, random: Random = Random.Default) {
        if (shuffle == enabled) return
        val sourceIndex = order?.getOrNull(index) ?: index
        shuffle = enabled
        if (enabled && source.isNotEmpty()) {
            // MediaSession shuffle and our Play next command may arrive in either order.
            // Explicit additions retain their intent, ahead of the randomized remainder.
            val pending = manualNext.filter { it != sourceIndex }
            val shuffled = (listOf(sourceIndex) + pending + source.indices.filter {
                it != sourceIndex && it !in manualNext && !excludedFromShuffle(source[it])
            }).toIntArray()
            val randomStart = 1 + pending.size
            for (i in shuffled.lastIndex downTo randomStart + 1) {
                val j = random.nextInt(randomStart, i + 1)
                val value = shuffled[i]; shuffled[i] = shuffled[j]; shuffled[j] = value
            }
            order = shuffled
            index = 0
        } else {
            order = null
            index = sourceIndex
        }
        updateView()
    }

    /** Preserve the current source and surviving order when rules change. */
    fun refreshExclusions() {
        if (!shuffle || source.isEmpty()) return
        val selected = order?.getOrNull(index) ?: if (order == null) index else -1
        val existing = order ?: IntArray(source.size) { it }
        val included = BooleanArray(source.size)
        val next = ArrayList<Int>(existing.size)
        existing.forEach { sourceIndex ->
            if (sourceIndex == selected || sourceIndex in manualNext || !excludedFromShuffle(source[sourceIndex])) {
                included[sourceIndex] = true; next.add(sourceIndex)
            }
        }
        source.indices.forEach { if (!included[it] && !excludedFromShuffle(source[it])) next.add(it) }
        order = next.toIntArray()
        index = next.indexOf(selected).coerceAtLeast(0)
        updateView()
    }
    /** Automatic advance never reinserts a manually selected excluded item on repeat-all. */
    fun nextIndex(from: Int, repeat: Boolean): Int? {
        if (tracks.isEmpty()) return null
        for (step in 1..tracks.size) {
            val candidate = from + step
            if (candidate >= tracks.size && !repeat) return null
            val next = candidate % tracks.size
            if (!shuffle || !excludedFromShuffle(tracks[next]) || next != from && (order?.getOrNull(next) ?: next) in manualNext) return next
        }
        return null
    }

    fun restoreShuffle(enabled: Boolean) { shuffle = enabled }
    fun visibleIndex(sourceIndex: Int): Int = if (order == null) sourceIndex else inverseOrder?.getOrNull(sourceIndex) ?: -1

    fun refresh(updated: Track): Boolean {
        if (source.none { it.id == updated.id || it.uri == updated.uri }) return false
        source = source.map { old ->
            if (old.id == updated.id || old.uri == updated.uri) updated.copy(id = old.id, uri = old.uri) else old
        }
        updateView()
        return true
    }

    fun add(added: List<Track>, next: Boolean) {
        if (added.isEmpty()) return
        val insertion = if (next && tracks.isNotEmpty()) index + 1 else tracks.size
        val oldSize = source.size
        if (order == null) {
            val shifted = manualNext.map { if (it >= insertion) it + added.size else it }
            manualNext.clear()
            if (next) added.indices.forEach { manualNext.add(insertion + it) }
            manualNext.addAll(shifted)
            source = source.toMutableList().apply { addAll(insertion, added) }
        } else {
            if (next) {
                val pending = manualNext.toList()
                manualNext.clear()
                added.indices.forEach { manualNext.add(oldSize + it) }
                manualNext.addAll(pending)
            }
            source = source + added
            order = order!!.toMutableList().apply { addAll(insertion, added.indices.map { oldSize + it }) }.toIntArray()
        }
        updateView()
        refreshExclusions()
    }

    fun remove(position: Int) {
        if (position !in tracks.indices) return
        val removedSource = order?.get(position) ?: position
        val retainedManual = manualNext.filter { it != removedSource }.map { if (it > removedSource) it - 1 else it }
        manualNext.clear(); manualNext.addAll(retainedManual)
        source = source.toMutableList().apply { removeAt(removedSource) }
        order = order?.filterIndexed { index, _ -> index != position }
            ?.map { if (it > removedSource) it - 1 else it }?.toIntArray()
        if (position < index || index >= (order?.size ?: source.size)) index = (index - 1).coerceAtLeast(0)
        updateView()
    }

    /** Remove every URI alias in one pass while retaining shuffle and explicit-next order. */
    fun removeSources(uris: Set<String>): Boolean {
        if (uris.isEmpty() || source.none { it.uri in uris }) return false
        val oldOrder = order
        val visible = oldOrder ?: IntArray(source.size) { it }
        val remap = IntArray(source.size) { -1 }
        val retained = ArrayList<Track>(source.size)
        source.forEachIndexed { old, track -> if (track.uri !in uris) { remap[old] = retained.size; retained.add(track) } }
        val selected = visible.getOrNull(index)?.takeIf { remap[it] >= 0 }
            ?: visible.asSequence().drop(index + 1).firstOrNull { remap[it] >= 0 }
            ?: visible.asSequence().take(index).lastOrNull { remap[it] >= 0 }
        val pending = manualNext.mapNotNull { remap.getOrNull(it)?.takeIf { mapped -> mapped >= 0 } }
        source = retained
        order = oldOrder?.map { remap[it] }?.filter { it >= 0 }?.toIntArray()
        manualNext.clear(); manualNext.addAll(pending)
        updateView()
        index = selected?.let { visibleIndex(remap[it]) }?.coerceAtLeast(0) ?: 0
        return true
    }

    fun move(from: Int, to: Int) {
        if (from !in tracks.indices || to !in tracks.indices || from == to) return
        if (order == null) {
            val moved = manualNext.map {
                when {
                    it == from -> to
                    from < it && to >= it -> it - 1
                    from > it && to <= it -> it + 1
                    else -> it
                }
            }
            manualNext.clear(); manualNext.addAll(moved)
            source = source.toMutableList().apply { add(to, removeAt(from)) }
        } else order = order!!.toMutableList().apply { add(to, removeAt(from)) }.toIntArray()
        index = when {
            index == from -> to
            from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1
            else -> index
        }
        updateView()
    }

    private fun updateView() {
        val ordered = order
        val items = source
        inverseOrder = ordered?.let { indices -> IntArray(items.size) { -1 }.apply {
            indices.forEachIndexed { position, sourceIndex -> this[sourceIndex] = position }
        } }
        tracks = if (ordered == null) items else object : AbstractList<Track>() {
            override val size: Int get() = ordered.size
            override fun get(index: Int): Track = items[ordered[index]]
        }
    }
}
