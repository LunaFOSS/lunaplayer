package com.lunaplayer.app.playback

import androidx.media3.common.Player
import com.lunaplayer.app.data.Track

data class PlaybackState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val queueSource: List<Track> = queue,
    val queueOrder: IntArray? = null,
    val index: Int = 0,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val volume: Float = 1f,
    val sleepEndTimeMs: Long? = null,
    val sleepFinishingTrack: Boolean = false,
    val error: String? = null,
    val connected: Boolean = false,
    val skipSilence: Boolean = false,
    val parameterChanges: Int = 0,
    val engineRecoveries: Int = 0,
    val audioUnderruns: Int = 0,
    val audio: AdvancedAudioSettings = AdvancedAudioSettings(),
    val options: PlaybackOptions = PlaybackOptions(),
    val audioPath: AudioPathState = AudioPathState(),
    val loop: LoopRegion? = null,
    val bookmarks: List<PlaybackBookmark> = emptyList(),
    val presets: List<String> = emptyList(),
    val outputProfile: String? = null,
    // Audible playback and requested playback differ while buffering or awaiting audio focus.
    val playWhenReady: Boolean = isPlaying,
    // A rejected setting/queue command is feedback, not a failed audio source to retry.
    val retryablePlaybackError: Boolean = false,
)

internal object PlaybackCommands {
    const val WIDGET = "com.lunaplayer.app.WIDGET"
    const val QUEUE = "com.lunaplayer.app.QUEUE"
    const val QUEUE_TOKEN = "queueToken"
    const val RESET_SOUND = "resetSound"
    const val SOUND = "com.lunaplayer.app.SOUND"
    const val PARAMETERS = "com.lunaplayer.app.PARAMETERS"
    const val PARAMETER_TOKEN = "parameterToken"
    const val SPEED = "speed"
    const val PITCH = "pitch"
    const val SLEEP = "com.lunaplayer.app.SLEEP"
    const val SKIP_SILENCE = "skipSilence"
    const val SLEEP_MINUTES = "sleepMinutes"
    const val ADVANCED = "com.lunaplayer.app.ADVANCED"
    const val ADVANCED_TOKEN = "advancedToken"
    const val AUDIO = "advancedAudio"
    const val OPTIONS = "playbackOptions"
    const val ACTION = "advancedAction"
    const val VALUE = "advancedValue"
}
