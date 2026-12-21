package com.lunaplayer.app.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** In-process meters avoid pushing an entire MediaSession extras bundle for every audio sample. */
internal object PlaybackTelemetry {
    private val state = MutableStateFlow(AudioPathState())
    val audioPath = state.asStateFlow()
    fun publish(value: AudioPathState) { state.value = value }
    fun clear() { state.value = AudioPathState() }
}
