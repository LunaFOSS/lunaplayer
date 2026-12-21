package com.lunaplayer.app.playback

import com.lunaplayer.app.data.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Actual player positions shared with the same-process UI, without controller extrapolation. */
internal object PlaybackClock {
    // Reference equality for queue identity also avoids comparing large queues on every tick.
    class Sample(val source: List<Track>, val sourceIndex: Int, val positionMs: Long)
    private val mutableSample = MutableStateFlow<Sample?>(null)
    val sample = mutableSample.asStateFlow()

    fun publish(source: List<Track>, sourceIndex: Int, positionMs: Long) {
        mutableSample.value = Sample(source, sourceIndex, positionMs.coerceAtLeast(0))
    }
    fun clear() { mutableSample.value = null }
}
