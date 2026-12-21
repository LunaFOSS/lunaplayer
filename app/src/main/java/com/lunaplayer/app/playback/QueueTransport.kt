package com.lunaplayer.app.playback

import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import java.util.IdentityHashMap

/** Native transport controls operate on the complete logical queue, not its prepared window. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class QueueTransport(
    player: Player,
    private val queue: WindowedQueue,
    private val replace: (List<MediaItem>, Int, Long) -> Unit,
    private val edit: (PlaybackQueue.Edit) -> Unit,
    private val shuffleChanged: (Boolean) -> Unit,
    private val beforePlay: () -> Boolean,
    private val playbackBlocked: () -> Boolean = { false },
    private val repeatChanged: () -> Unit = {},
    private val advance: (() -> Unit)? = null,
    private val back: ((Boolean) -> Unit)? = null,
    private val seek: ((Long) -> Unit)? = null,
    private val pauseRequested: (() -> Unit)? = null,
    private val volumeRequested: ((Float) -> Unit)? = null,
    private val displayedVolume: (() -> Float)? = null,
) : ForwardingPlayer(player) {
    private val observers = IdentityHashMap<Player.Listener, Player.Listener>()
    override fun addListener(listener: Player.Listener) {
        val adapter = ListenerAdapter(listener)
        observers[listener] = adapter
        super.addListener(adapter)
    }
    // Player.Listener's Java methods all have empty defaults. Kotlin interface delegation does
    // not forward those defaults: explicitly forward them or controllers miss READY, metadata,
    // errors and position changes while the underlying audio keeps playing.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private inner class ListenerAdapter(private val listener: Player.Listener) : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = listener.onEvents(this@QueueTransport, events)
        override fun onTimelineChanged(timeline: Timeline, reason: Int) = listener.onTimelineChanged(timeline, reason)
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = listener.onMediaItemTransition(mediaItem, reason)
        override fun onTracksChanged(tracks: Tracks) = listener.onTracksChanged(tracks)
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = listener.onMediaMetadataChanged(mediaMetadata)
        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) = listener.onPlaylistMetadataChanged(mediaMetadata)
        override fun onIsLoadingChanged(isLoading: Boolean) = listener.onIsLoadingChanged(isLoading)
        override fun onLoadingChanged(isLoading: Boolean) = listener.onLoadingChanged(isLoading)
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
            listener.onAvailableCommandsChanged(this@QueueTransport.getAvailableCommands())
        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) = listener.onTrackSelectionParametersChanged(parameters)
        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) = listener.onPlayerStateChanged(playWhenReady, playbackState)
        override fun onPlaybackStateChanged(playbackState: Int) = listener.onPlaybackStateChanged(playbackState)
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = listener.onPlayWhenReadyChanged(playWhenReady, reason)
        override fun onPlaybackSuppressionReasonChanged(reason: Int) = listener.onPlaybackSuppressionReasonChanged(reason)
        override fun onIsPlayingChanged(isPlaying: Boolean) = listener.onIsPlayingChanged(isPlaying)
        override fun onRepeatModeChanged(repeatMode: Int) = listener.onRepeatModeChanged(queue.repeatMode)
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = listener.onShuffleModeEnabledChanged(queue.logical.shuffle)
        override fun onPlayerError(error: PlaybackException) = listener.onPlayerError(error)
        override fun onPlayerErrorChanged(error: PlaybackException?) = listener.onPlayerErrorChanged(error)
        override fun onPositionDiscontinuity(reason: Int) = listener.onPositionDiscontinuity(reason)
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) = listener.onPositionDiscontinuity(old, new, reason)
        override fun onPlaybackParametersChanged(parameters: PlaybackParameters) = listener.onPlaybackParametersChanged(parameters)
        override fun onSeekBackIncrementChanged(incrementMs: Long) = listener.onSeekBackIncrementChanged(incrementMs)
        override fun onSeekForwardIncrementChanged(incrementMs: Long) = listener.onSeekForwardIncrementChanged(incrementMs)
        override fun onMaxSeekToPreviousPositionChanged(positionMs: Long) = listener.onMaxSeekToPreviousPositionChanged(positionMs)
        override fun onAudioSessionIdChanged(audioSessionId: Int) = listener.onAudioSessionIdChanged(audioSessionId)
        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) = listener.onAudioAttributesChanged(audioAttributes)
        override fun onVolumeChanged(volume: Float) = listener.onVolumeChanged(this@QueueTransport.volume)
        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = listener.onSkipSilenceEnabledChanged(skipSilenceEnabled)
        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = listener.onDeviceInfoChanged(deviceInfo)
        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = listener.onDeviceVolumeChanged(volume, muted)
        override fun onVideoSizeChanged(videoSize: VideoSize) = listener.onVideoSizeChanged(videoSize)
        override fun onSurfaceSizeChanged(width: Int, height: Int) = listener.onSurfaceSizeChanged(width, height)
        override fun onRenderedFirstFrame() = listener.onRenderedFirstFrame()
        override fun onCues(cues: MutableList<Cue>) = listener.onCues(cues)
        override fun onCues(cueGroup: CueGroup) = listener.onCues(cueGroup)
        override fun onMetadata(metadata: Metadata) = listener.onMetadata(metadata)
    }

    override fun removeListener(listener: Player.Listener) { super.removeListener(observers.remove(listener) ?: listener) }
    override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
        .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).remove(Player.COMMAND_SEEK_TO_PREVIOUS)
        .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).remove(Player.COMMAND_SEEK_TO_NEXT)
        .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, queue.previousIndex() != null)
        .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, queue.logical.current != null)
        .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, queue.nextIndex() != null)
        .addIf(Player.COMMAND_SEEK_TO_NEXT, queue.nextIndex() != null).build()
    override fun isCommandAvailable(command: Int): Boolean = getAvailableCommands().contains(command)
    override fun seekToNextMediaItem() { if (!playbackBlocked()) advance?.invoke() ?: queue.next() }
    override fun seekToNext() = seekToNextMediaItem()
    override fun seekToPreviousMediaItem() { if (!playbackBlocked()) back?.invoke(false) ?: queue.previous(restart = false) }
    override fun seekToPrevious() { if (!playbackBlocked()) back?.invoke(true) ?: queue.previous(restart = true) }
    override fun seekTo(positionMs: Long) { if (!playbackBlocked()) seek?.invoke(positionMs) ?: super.seekTo(positionMs) }
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (!playbackBlocked()) {
            if (mediaItemIndex == currentMediaItemIndex && seek != null) seek.invoke(positionMs)
            else super.seekTo(mediaItemIndex, positionMs)
        }
    }
    override fun pause() { pauseRequested?.invoke() ?: super.pause() }
    override fun getVolume(): Float = displayedVolume?.invoke() ?: super.getVolume()
    override fun setVolume(volume: Float) { volumeRequested?.invoke(volume) ?: super.setVolume(volume) }
    override fun prepare() { if (!playbackBlocked()) super.prepare() }
    override fun getShuffleModeEnabled(): Boolean = queue.logical.shuffle
    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) = shuffleChanged(shuffleModeEnabled)
    override fun getRepeatMode(): Int = queue.repeatMode
    override fun setRepeatMode(repeatMode: Int) {
        queue.setRepeat(repeatMode)
        notifyOrderChanged()
        // Repeat-all intentionally maps to native repeat-off; its logical change still needs
        // immediate persistence when it comes from a notification with no activity running.
        repeatChanged()
    }
    override fun play() {
        if (!beforePlay()) { if (getPlaybackState() == Player.STATE_IDLE) super.prepare(); super.play() }
    }
    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!playWhenReady && pauseRequested != null) { pauseRequested.invoke(); return }
        if (!playWhenReady || !beforePlay()) {
            if (playWhenReady && getPlaybackState() == Player.STATE_IDLE) super.prepare()
            super.setPlayWhenReady(playWhenReady)
        }
    }
    override fun setMediaItem(mediaItem: MediaItem) = replace(listOf(mediaItem), 0, 0)
    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) = replace(listOf(mediaItem), 0, startPositionMs)
    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) = replace(listOf(mediaItem), 0, if (resetPosition) 0 else getCurrentPosition())
    override fun setMediaItems(mediaItems: MutableList<MediaItem>) = replace(mediaItems, 0, 0)
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) = replace(mediaItems, 0, if (resetPosition) 0 else getCurrentPosition())
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) =
        replace(mediaItems, if (startIndex == C.INDEX_UNSET) 0 else startIndex, if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs)
    override fun clearMediaItems() = edit(PlaybackQueue.Edit.Clear)
    override fun removeMediaItem(index: Int) = edit(PlaybackQueue.Edit.Remove(index))
    override fun moveMediaItem(currentIndex: Int, newIndex: Int) = edit(PlaybackQueue.Edit.Move(currentIndex, newIndex))
    override fun addMediaItem(mediaItem: MediaItem) = edit(PlaybackQueue.Edit.Add(listOf(mediaItem.toTrack())))
    override fun addMediaItems(mediaItems: MutableList<MediaItem>) = edit(PlaybackQueue.Edit.Add(mediaItems.map { it.toTrack() }))

    fun notifyOrderChanged() {
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
            .add(Player.EVENT_REPEAT_MODE_CHANGED).add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED).build())
        observers.keys.toList().forEach {
            it.onShuffleModeEnabledChanged(queue.logical.shuffle)
            it.onRepeatModeChanged(queue.repeatMode)
            it.onAvailableCommandsChanged(getAvailableCommands())
            it.onEvents(this, events)
        }
    }

    fun notifyCommandsChanged() {
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED).build())
        observers.keys.toList().forEach {
            it.onAvailableCommandsChanged(getAvailableCommands())
            it.onEvents(this, events)
        }
    }
}
