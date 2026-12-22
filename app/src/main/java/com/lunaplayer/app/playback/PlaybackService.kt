package com.lunaplayer.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.common.util.Util
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.lunaplayer.app.MainActivity
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.isLocalAudio
import com.lunaplayer.app.data.isPlaybackOnly
import com.lunaplayer.app.data.localAudioDataSources
import com.lunaplayer.app.data.ListeningHistory
import com.lunaplayer.app.data.LocalAudioExtractors
import com.lunaplayer.app.data.PlaybackRulesStore
import com.lunaplayer.app.data.PlaybackRuleFeature
import com.lunaplayer.app.data.TrackDeletionRepository
import com.lunaplayer.app.debug.DebugLog
import com.lunaplayer.app.widget.PlaybackWidgets
import com.lunaplayer.app.widget.WidgetControlsReceiver
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import kotlin.math.pow

/**
 * Owns the MediaSession, decoder decks, and output configuration independently of the activity.
 * Queue changes and deck transitions run on the playback looper. Background metadata reads
 * return to that looper and recheck the deck and track before applying their results.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private class StaleQueueSnapshot : IllegalStateException("The displayed queue has changed")
    private lateinit var player: ExoPlayer
    private lateinit var preferences: SharedPreferences
    private var session: MediaSession? = null
    private val listening by lazy { ListeningTracker(ListeningHistory.get(this)::record) }
    private var listeningDiscontinuity = false
    private var listeningNewVisit = false
    private val playbackThread = HandlerThread("LunaPlayback")
    private lateinit var handler: Handler
    private val readySession = CompletableFuture<MediaSession>()
    private class WidgetStart(val track: Track) {
        val result = SettableFuture.create<SessionResult>()
    }
    // Only the player looper mutates this. Notification updates read it on the main thread.
    @Volatile private var widgetStart: WidgetStart? = null
    private val widgetHandoffs = LinkedHashSet<SettableFuture<SessionResult>>()
    private var audio = AdvancedAudioSettings()
    private var options = PlaybackOptions()
    private lateinit var presets: AudioPresetStore
    private lateinit var environment: AudioEnvironment
    private val metadataScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val replayGain by lazy { ReplayGainRepository(this) }
    private var advancedToken: String? = null
    private var userVolume = 1f
    private var duckGain = 1f
    private var loop: LoopRegion? = null
    private var sleepAfterTrack = false
    private var crossfades = 0
    private var overlapMs = 0L
    private var lastAutomationAt = 0L
    private var deckSequence = 0L
    private data class Deck(val engine: ExoPlayer, val dsp: DspAudioProcessor, val chain: LunaAudioProcessorChain, val configuration: PlaybackOptions,
        val serial: Long, var path: AudioPathState = AudioPathState(), var gain: Float = 1f, var released: Boolean = false,
        var gainTrackId: String? = null)
    private lateinit var activeDeck: Deck
    private val decks = ArrayList<Deck>(3)
    private var preparedDeck: Deck? = null
    private var preparedIndex: Int? = null
    private var preparedTrackId: String? = null
    private var manualTarget: Int? = null
    private var prepareDeadline = 0L
    private var tailDeck: Deck? = null
    private var fadeStarted = 0L
    private var fadeDuration = 0L
    private var transportRamp: VolumeRamp? = null
    private data class VolumeRamp(val start: Long, val duration: Long, val from: Float, val to: Float, val finish: () -> Unit)
    private var gapResumeAt = 0L
    private var outputProfileKey = ""
    private var errorSkips = 0
    private var sleepEndTimeMs: Long? = null
    private val logical = LogicalQueue()
    private val playbackRules by lazy { PlaybackRulesStore.get(this) }
    private var podcastRevision = 0L
    private val podcastPositions = HashMap<String, Long>()
    private val rulesListener: (PlaybackRulesStore.Change) -> Unit = { change -> handler.post {
        if (!destroyed && ::player.isInitialized) when (change) {
            PlaybackRulesStore.Change.Rules -> {
                cancelPrepared()
                logical.refreshExclusions(); queue.refreshUpcoming()
                transport.notifyOrderChanged(); persistQueue()
            }
            is PlaybackRulesStore.Change.Reset -> {
                podcastRevision = change.revision
                if (change.uris == null) podcastPositions.clear() else change.uris.forEach(podcastPositions::remove)
                cancelPrepared()
                val current = player.currentMediaItem?.toTrack()
                val resetCurrent = current != null && (change.folder?.let { folder ->
                    val path = com.lunaplayer.app.data.normalizePlaybackFolder(current.folder)
                    path == folder || path.startsWith("$folder/")
                } ?: (change.uris == null || current.uri in change.uris))
                if (resetCurrent && playbackRules.state.value.enabled(current, PlaybackRuleFeature.Podcast)) {
                    val position = if (change.restored) playbackRules.state.value.resumePosition(current) else 0L
                    if (tagEditToken != null) tagEditPositionMs = position else seekWithinTrack(position)
                    savePlayback()
                }
            }
        }
    } }
    private lateinit var queue: WindowedQueue
    private lateinit var transport: QueueTransport
    private var parameterRequest: PlaybackParameters? = null
    private var parameterRequestToken: String? = null
    private var appliedParameterToken: String? = null
    private var parameterChanges = 0
    private var engineRecoveries = 0
    private var audioUnderruns = 0
    private var lastRecoveryMs = Long.MIN_VALUE
    private var parametersScheduled = false
    private val applyParameters = Runnable {
        parametersScheduled = false
        parameterRequest?.let { parameters ->
            parameterRequest = null
            if (player.playbackParameters != parameters) player.playbackParameters = parameters
            preparedDeck?.engine?.playbackParameters = parameters
            tailDeck?.engine?.playbackParameters = parameters
            appliedParameterToken = parameterRequestToken
            parameterRequestToken = null
            publishSoundState()
        }
    }
    private var queueGeneration = 0L
    private var destroyed = false
    private var restoreComplete = false
    private var tagEditToken: String? = null
    private var deletionResume = false
    private var tagEditUri: String? = null
    private var tagEditPositionMs: Long? = null
    private var sourceReleaseFailure: Throwable? = null
    private var advertisedRepeatMode: Int? = null
    private var advertisedShuffle: Boolean? = null

    private val saveProgress = object : Runnable {
        override fun run() {
            savePlayback()
            handler.postDelayed(this, 5000)
        }
    }
    private val updateClock = object : Runnable {
        override fun run() {
            publishClock()
            publishAudioPath()
            handler.postDelayed(this, if (player.isPlaying) 100L else 1000L)
        }
    }
    private val automation = object : Runnable {
        override fun run() {
            if (destroyed || !::player.isInitialized) return
            updateAutomation()
            handler.postDelayed(this, if (player.isPlaying || tailDeck != null || transportRamp != null || manualTarget != null) 20L else 200L)
        }
    }
    private val sleepAction = Runnable {
        sleepEndTimeMs = null
        preferences.edit().remove("sleepEndTimeMs").apply()
        if (options.sleepFinishTrack && player.isPlaying) {
            sleepAfterTrack = true; updateEndPolicy()
        } else requestPause(options.sleepFadeMs)
        publishSoundState()
        savePlayback()
    }

    override fun onCreate() {
        super.onCreate()
        DebugLog.event("Playback", "Service created")
        playbackThread.start()
        handler = Handler(playbackThread.looper)
        handler.post {
            runCatching { initializePlayback() }.onFailure {
                DebugLog.event("Playback", "Service initialization failed", it)
                readySession.completeExceptionally(it)
            }
        }
    }

    private fun initializePlayback() {
        preferences = getSharedPreferences("luna_playback", MODE_PRIVATE)
        audio = AdvancedAudioSettings.deserialize(preferences.getString("advancedAudio", null))
        options = PlaybackOptions.deserialize(preferences.getString("playbackOptions", null))
        userVolume = preferences.getFloat("volume", 1f).coerceIn(0f, 1f)
        presets = AudioPresetStore(this)
        playbackRules.awaitReady()
        podcastRevision = playbackRules.resetRevision
        playbackRules.addListener(rulesListener)
        logical.excludedFromShuffle = { playbackRules.state.value.enabled(it, PlaybackRuleFeature.ExcludeShuffle) }
        logical.onExplicitConsumed = { handler.post { if (!destroyed) persistQueue() } }
        environment = AudioEnvironment(this, handler, { options }, { ::player.isInitialized && player.playWhenReady },
            pause = { pauseImmediately() }, resume = { if (tagEditToken == null && logical.current != null) transport.play() },
            duck = { value -> duckGain = value; applyDeckVolumes() }, devicesChanged = { publishAudioPath() })
        PlaybackQueue.publish(emptyList(), 0)
        PlaybackClock.clear()
        restoreDeletionGuard()
        createEngine()
        val builder = MediaSession.Builder(this, transport).setId("LunaPlayer")
            .setCallback(SessionCallback())
            .setMediaButtonPreferences(notificationButtons(queue.repeatMode, logical.shuffle))
        val openPlayer = Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        builder.setSessionActivity(PendingIntent.getActivity(this, 0, openPlayer,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        session = builder.build()
        // Controllers can connect while the queue loads. Announce restoration separately.
        readySession.complete(requireNotNull(session))
        restorePlayback()
        publishSoundState()
        handler.post(updateClock)
        handler.post(automation)
        handler.postDelayed(saveProgress, 5000)
        DebugLog.event("Playback", "Service ready")
    }

    /** A notification/widget can create this service without any Activity or library VM.
     * Attach the durable deletion lease before exposing a session or restoring native sources.
     * initializePlayback runs on our player looper; journal IO is explicitly dispatched away
     * from both that looper and Android's main thread. Startup never retries a file deletion. */
    private fun restoreDeletionGuard() {
        try {
            val pending = runBlocking(Dispatchers.IO) { TrackDeletionRepository(applicationContext).pending() } ?: return
            tagEditToken = pending.guardToken
            tagEditUri = pending.target.track.uri
            tagEditPositionMs = preferences.getLong("positionMs", 0).coerceAtLeast(0)
            deletionResume = false
            DebugLog.event("Playback", "Restored pending deletion source protection before queue preparation")
        } catch (failure: Exception) {
            // An unreadable journal cannot establish whether Android still owns deletion
            // consent. Fail closed instead of reopening a potentially changing source.
            tagEditToken = "unreadable-pending-deletion-journal"
            tagEditPositionMs = preferences.getLong("positionMs", 0).coerceAtLeast(0)
            DebugLog.event("Playback", "Pending deletion journal could not be read. Playback remains protected", failure)
        }
    }

    // Session construction is small and never reads or deserializes a saved queue. Playlist work
    // runs after connection, on the dedicated player looper and storage executor.
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        runCatching { readySession.get(3, TimeUnit.SECONDS) }.getOrNull()

    override fun onUpdateNotificationAsync(session: MediaSession, startInForegroundRequired: Boolean): ListenableFuture<Void?> {
        val start = widgetStart
        val update = super.onUpdateNotificationAsync(session, startInForegroundRequired || start != null)
        update.addListener({
            val failure = runCatching { update.get() }.exceptionOrNull()
            // Media3 completes this future after publishing the foreground notification.
            // Releasing a widget's last binding sooner can destroy a cold, bound-only service.
            val foreground = isPlaybackOngoing
            handler.post {
                if (start != null && start === widgetStart && (foreground || failure != null)) {
                    finishWidgetStart(start, foreground && failure == null)
                }
                if (failure != null) completeWidgetHandoffs(SessionError.ERROR_UNKNOWN)
                else if (foreground || !player.playWhenReady) completeWidgetHandoffs(SessionResult.RESULT_SUCCESS)
            }
        }, ContextCompat.getMainExecutor(this))
        return update
    }

    // Android 15 requires foreground playback service status before a background
    // audio focus request. Prepare the restored item so Media3 can post its notification.
    private fun startFromWidget(track: Track): ListenableFuture<SessionResult> {
        // A second press before the service reaches foreground cancels the first.
        if (widgetStart != null) {
            cancelWidgetStart()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
        val start = WidgetStart(track)
        widgetStart = start
        if (transport.playbackState == Player.STATE_IDLE) transport.prepare()
        ContextCompat.getMainExecutor(this).execute {
            if (widgetStart === start) triggerNotificationUpdate()
        }
        handler.postDelayed({ finishWidgetStart(start, false) }, 5_000)
        return start.result
    }

    private fun cancelWidgetStart() {
        val pending = widgetStart ?: return
        widgetStart = null
        pending.result.set(SessionResult(SessionResult.RESULT_SUCCESS))
    }

    private fun finishWidgetStart(start: WidgetStart, foreground: Boolean) {
        if (widgetStart !== start) return
        widgetStart = null
        val canStart = foreground && !start.result.isCancelled && logical.current === start.track && tagEditToken == null
        if (canStart && !player.playWhenReady) {
            WidgetControlsReceiver.perform(transport, WidgetControlsReceiver.PLAY_PAUSE)
            publishSoundState()
        }
        val result = if (canStart && player.playWhenReady) SessionResult.RESULT_SUCCESS else SessionError.ERROR_UNKNOWN
        start.result.set(SessionResult(result))
    }

    private fun widgetHandoff(): ListenableFuture<SessionResult> {
        if (!player.playWhenReady) return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        val completion = SettableFuture.create<SessionResult>()
        widgetHandoffs.add(completion)
        ContextCompat.getMainExecutor(this).execute {
            val foreground = isPlaybackOngoing
            handler.post {
                if (foreground || !player.playWhenReady) completeWidgetHandoffs(SessionResult.RESULT_SUCCESS)
            }
        }
        // A denied foreground start must finish the broadcast and report failure, never
        // leave a permanent controller binding. This is a deadline, not a readiness delay.
        handler.postDelayed({
            if (widgetHandoffs.remove(completion)) completion.set(SessionResult(SessionError.ERROR_UNKNOWN))
        }, 5_000)
        return completion
    }

    private fun completeWidgetHandoffs(result: Int) {
        val pending = widgetHandoffs.toList()
        widgetHandoffs.clear()
        pending.forEach { it.set(SessionResult(result)) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        handler.post {
            if (!::player.isInitialized || destroyed) return@post
            savePlayback()
            if (!player.playWhenReady || player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) stopSelf()
        }
    }

    override fun onDestroy() {
        DebugLog.event("Playback", "Service stopped")
        handler.post {
            destroyed = true
            widgetStart?.let { finishWidgetStart(it, false) }
            completeWidgetHandoffs(SessionError.ERROR_SESSION_DISCONNECTED)
            playbackRules.removeListener(rulesListener)
            handler.removeCallbacksAndMessages(null)
            if (::player.isInitialized) {
                sampleListening()
                listening.flush()
                persistQueue()
                savePlayback()
                publishWidget(playing = false)
                environment.close()
                metadataScope.cancel()
                session?.release()
                session = null
                queue.close()
                decks.toList().forEach(::releaseDeck)
                PlaybackClock.clear()
                PlaybackTelemetry.clear()
            }
            playbackThread.quitSafely()
        }
        super.onDestroy()
    }

    private fun createEngine() {
        listeningDiscontinuity = true
        attachDeck(createDeck())
    }

    // Local files need no connectivity observer. ExoPlayer requires a bitrate estimate
    // for track selection and rejects its internal NO_OP sentinel in the builder.
    private object LocalBandwidthMeter : BandwidthMeter {
        override fun getBitrateEstimate() = DefaultBandwidthMeter.DEFAULT_INITIAL_BITRATE_ESTIMATE
        override fun getTransferListener() = null
        override fun addEventListener(handler: Handler, eventListener: BandwidthMeter.EventListener) = Unit
        override fun removeEventListener(eventListener: BandwidthMeter.EventListener) = Unit
    }

    private fun createDeck(): Deck {
        val dsp = DspAudioProcessor(audio)
        val chain = LunaAudioProcessorChain(dsp, options.outputSampleRate, options.outputFloat,
            options.silenceThresholdDb, options.silenceMinMs, options.silencePaddingMs)
        chain.setDitherEnabled(audio.ditherEnabled)
        lateinit var deck: Deck
        val factory = LunaRenderersFactory(this, options, chain, handler,
            decoded = { format ->
                if (!deck.released) deck.path = deck.path.copy(decodedEncoding = pcmLabel(format.pcmEncoding))
            }, route = { device -> if (!deck.released && device != null) updateRoute(deck, device) })
        val engine = ExoPlayer.Builder(this, factory)
            .setUsePlatformDiagnostics(false)
            .setBandwidthMeter(LocalBandwidthMeter)
            .setMediaSourceFactory(DefaultMediaSourceFactory(localAudioDataSources(applicationContext), LocalAudioExtractors()))
            .setLooper(playbackThread.looper)
            .setReleaseTimeoutMs(500)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
            .setHandleAudioBecomingNoisy(false).setWakeMode(C.WAKE_MODE_LOCAL).build()
        deck = Deck(engine, dsp, chain, options, ++deckSequence)
        decks.add(deck)
        addEngineListeners(deck)
        return deck
    }

    private fun attachDeck(deck: Deck) {
        activeDeck = deck
        player = deck.engine
        queue = WindowedQueue(player, handler, logical, ::podcastResumePosition) { publishQueue() }
        transport = QueueTransport(player, queue,
            replace = { items, index, position ->
                replaceQueue(items.map { it.toTrack() }, index, position, play = player.playWhenReady)
            }, edit = ::applyQueueEdit, shuffleChanged = ::changeShuffle,
            beforePlay = {
                if (tagEditToken != null) true
                else if (!environment.requestPlayback()) true
                else if (requiresEngineReset(player.playerError)) { recoverEngine(resume = true); true }
                else {
                    gapResumeAt = 0; sleepAfterTrack = false; updateEndPolicy()
                    transportRamp = null
                    if (options.pauseFadeMs > 0 && !player.playWhenReady) {
                        activeDeck.gain = 0f; applyDeckVolumes(); rampVolume(1f, options.pauseFadeMs) {}
                    } else { activeDeck.gain = 1f; applyDeckVolumes() }
                    false
                }
            }, playbackBlocked = { tagEditToken != null }, repeatChanged = { cancelPrepared(); updateEndPolicy(); savePlayback() },
            advance = {
                val base = manualTarget ?: logical.index
                val next = logical.nextIndex(base, queue.repeatMode == Player.REPEAT_MODE_ALL)
                next?.let { selectTrack(it, player.playWhenReady) }
            },
            back = { restart ->
                if (restart && options.shouldRestartOnPrevious(player.currentPosition)) seekWithinTrack(0)
                else queue.previousIndex()?.let { selectTrack(it, player.playWhenReady) } ?: seekWithinTrack(0)
            }, seek = ::seekWithinTrack, pauseRequested = { requestPause() },
            volumeRequested = { value -> if (value.isFinite()) { userVolume = value.coerceIn(0f, 1f); applyDeckVolumes(); savePlayback() } },
            displayedVolume = { userVolume })
        updateEndPolicy()
        applyDeckVolumes()
    }

    private fun addEngineListeners(deck: Deck) {
        val engine = deck.engine
        engine.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                deck.path = deck.path.copy(decoder = decoderName)
            }
            override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                deck.path = deck.path.copy(sourceMime = format.sampleMimeType ?: "—", sourceRate = format.sampleRate,
                    sourceChannels = format.channelCount)
            }
            override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                val channels = Integer.bitCount(audioTrackConfig.channelConfig)
                val frameSize = runCatching { Util.getPcmFrameSize(audioTrackConfig.encoding, channels) }.getOrDefault(0)
                val frames = if (frameSize > 0) audioTrackConfig.bufferSize / frameSize else 0
                deck.path = deck.path.copy(outputRate = audioTrackConfig.sampleRate, outputChannels = channels,
                    outputEncoding = pcmLabel(audioTrackConfig.encoding), bufferBytes = audioTrackConfig.bufferSize,
                    bufferFrames = frames, bufferDurationMs = if (audioTrackConfig.sampleRate > 0) frames * 1000 / audioTrackConfig.sampleRate else 0)
            }
            override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                if (engine === this@PlaybackService.player || deck === tailDeck) {
                    audioUnderruns++
                    DebugLog.event("Playback", "Audio underrun; count=$audioUnderruns; bufferMs=$bufferSizeMs; elapsedMs=$elapsedSinceLastFeedMs")
                    publishSoundState()
                }
            }
        })
        engine.addListener(object : Player.Listener {
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (engine !== this@PlaybackService.player) return
                if (oldPosition.mediaItem != null && (oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId ||
                        reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)) {
                    val oldTrack = oldPosition.mediaItem?.toTrack()
                    checkpointPodcast(oldTrack, oldPosition.positionMs,
                        reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION || oldTrack != null && oldTrack.durationMs > 0 && oldPosition.positionMs >= oldTrack.durationMs - 50)
                }
                // Credit the played tail before a seek/transition, never the jumped distance.
                sampleListening(positionMs = oldPosition.positionMs, track = oldPosition.mediaItem?.toTrack())
                listeningDiscontinuity = true
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION || reason == Player.DISCONTINUITY_REASON_REMOVE ||
                    (reason == Player.DISCONTINUITY_REASON_SEEK && newPosition.positionMs == 0L && oldPosition.positionMs > 1_000L)) listeningNewVisit = true
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (engine !== this@PlaybackService.player) return
                DebugLog.event("Playback", "Track transition; reason=$reason")
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) listeningNewVisit = true
                if (loop?.trackId != mediaItem?.mediaId) loop = null
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) mediaItem?.toTrack()?.let { track ->
                    val resume = podcastResumePosition(track)
                    if (resume > 0) engine.seekTo(resume)
                }
                refreshReplayGain(deck, mediaItem?.toTrack())
                publishSoundState()
            }
            override fun onEvents(player: Player, events: Player.Events) {
                if (engine !== this@PlaybackService.player) return
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                    DebugLog.event("Playback", "State=${player.playbackState}; playing=${player.isPlaying}")
                }
                if (player.playerError != null) completeWidgetHandoffs(SessionError.ERROR_UNKNOWN)
                else if (!player.playWhenReady) completeWidgetHandoffs(SessionResult.RESULT_SUCCESS)
                queue.sync()
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) publishSoundState()
                publishClock()
                publishWidget()
                if (player.playbackState == Player.STATE_ENDED && tailDeck == null) environment.userPauseCompleted()
                if (player.playbackState == Player.STATE_READY) errorSkips = 0
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                    handler.removeCallbacks(updateClock)
                    handler.post(updateClock)
                }
                if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) savePlayback()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (engine !== this@PlaybackService.player || playWhenReady || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return
                if (options.stopAfterCurrent || sleepAfterTrack) {
                    environment.userPauseCompleted()
                    options = options.copy(stopAfterCurrent = false); sleepAfterTrack = false
                    updateEndPolicy(); saveAdvancedSettings(); publishSoundState()
                } else if (options.gapMs > 0) gapResumeAt = SystemClock.elapsedRealtime() + options.gapMs
            }
            override fun onPlayerError(error: PlaybackException) {
                if (engine !== this@PlaybackService.player) return
                val reset = requiresEngineReset(error)
                DebugLog.event("Playback", "Player error; code=${error.errorCode}; reset=$reset", error)
                if (!reset) {
                    if (options.skipOnError && errorSkips++ < 5) queue.nextIndex()?.let { next ->
                        val generation = queueGeneration
                        handler.post { if (!destroyed && engine === this@PlaybackService.player && generation == queueGeneration &&
                            tagEditToken == null && player.playWhenReady && environment.requestPlayback()) queue.select(next, play = true) }
                    }
                    return
                }
                val now = SystemClock.elapsedRealtime()
                if (lastRecoveryMs == Long.MIN_VALUE || now - lastRecoveryMs > 5_000) {
                    lastRecoveryMs = now
                    handler.post { if (!destroyed && engine === this@PlaybackService.player) recoverEngine(resume = engine.playWhenReady) }
                }
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                deck.path = deck.path.copy(audioSessionId = audioSessionId)
                if (engine === this@PlaybackService.player) publishSoundState()
            }
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                if (engine === this@PlaybackService.player) {
                    // Standard MediaSession controllers may bypass our coalesced UI command.
                    preparedDeck?.engine?.let { if (it.playbackParameters != playbackParameters) it.playbackParameters = playbackParameters }
                    tailDeck?.engine?.let { if (it.playbackParameters != playbackParameters) it.playbackParameters = playbackParameters }
                    parameterChanges++
                    publishSoundState()
                }
            }
            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) {
                if (engine === this@PlaybackService.player) {
                    preparedDeck?.engine?.skipSilenceEnabled = skipSilenceEnabled
                    tailDeck?.engine?.skipSilenceEnabled = skipSilenceEnabled
                    preferences.edit().putBoolean("skipSilence", skipSilenceEnabled).apply()
                    publishSoundState()
                }
            }
        })
    }

    private fun scheduleParameters(value: PlaybackParameters, token: String?) {
        if (!value.speed.isFinite() || !value.pitch.isFinite()) return
        parameterRequest = PlaybackParameters(value.speed.coerceIn(.25f, 3f), value.pitch.coerceIn(.5f, 2f))
        parameterRequestToken = token
        if (!parametersScheduled) {
            parametersScheduled = true
            handler.postDelayed(applyParameters, 100)
        }
    }

    private fun releaseDeck(deck: Deck) {
        if (deck.released) return
        runCatching { releaseDeckForEdit(deck) }.onFailure { DebugLog.event("Playback", "Could not release audio output", it) }
    }

    /** A successful tag lease must prove every decoder released; timeout is a failed lease. */
    private fun releaseDeckForEdit(deck: Deck) {
        if (deck.released) return
        var failure: PlaybackException? = null
        deck.engine.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failure = error }
        })
        deck.released = true; decks.remove(deck)
        try {
            deck.engine.release()
            failure?.let { throw it }
        } catch (error: Exception) {
            // A timed-out decoder may still hold a file. Do not grant a later write lease
            // merely because that decoder has disappeared from our active deck list.
            sourceReleaseFailure = error
            throw error
        }
    }

    private fun applyDeckVolumes() {
        decks.forEach { deck -> if (!deck.released) {
            val volume = (userVolume * duckGain * deck.gain).coerceIn(0f, 1f)
            if (deck.engine.volume != volume) deck.engine.volume = volume
        } }
    }

    private fun cancelPrepared() {
        preparedDeck?.let(::releaseDeck)
        preparedDeck = null; preparedIndex = null; preparedTrackId = null; manualTarget = null
    }

    private fun finishCrossfade() {
        tailDeck?.let { tail ->
            checkpointPodcast(tail.engine.currentMediaItem?.toTrack(), tail.engine.currentPosition,
                tail.engine.playbackState == Player.STATE_ENDED || tail.engine.duration > 0 && tail.engine.currentPosition >= tail.engine.duration - 50)
            releaseDeck(tail)
        }; tailDeck = null
        if (::activeDeck.isInitialized) activeDeck.gain = 1f
        fadeDuration = 0; applyDeckVolumes()
    }

    private fun cancelTransitions() {
        cancelPrepared(); finishCrossfade(); transportRamp = null; gapResumeAt = 0
    }

    private fun pauseImmediately() {
        cancelWidgetStart()
        // A pause while a source is held supersedes the saved pre-deletion play intent.
        if (tagEditToken != null) deletionResume = false
        cancelTransitions()
        if (::player.isInitialized) player.pause()
        savePlayback()
    }

    private fun requestPause(duration: Int = options.pauseFadeMs) {
        if (tagEditToken != null) deletionResume = false
        environment.userPaused()
        cancelPrepared(); finishCrossfade(); gapResumeAt = 0
        if (duration <= 0 || !player.isPlaying) { pauseImmediately(); environment.userPauseCompleted() }
        else rampVolume(0f, duration) {
            player.pause(); environment.userPauseCompleted(); activeDeck.gain = 1f; applyDeckVolumes(); savePlayback()
        }
    }

    private fun rampVolume(target: Float, milliseconds: Int, finish: () -> Unit) {
        transportRamp = VolumeRamp(SystemClock.elapsedRealtime(), milliseconds.toLong().coerceAtLeast(1), activeDeck.gain, target, finish)
    }

    private fun seekWithinTrack(position: Long) {
        if (tagEditToken != null) return
        cancelTransitions()
        val target = position.coerceIn(0L, player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        if (options.seekFadeMs > 0 && player.isPlaying) {
            rampVolume(0f, options.seekFadeMs) {
                player.seekTo(target)
                rampVolume(1f, options.seekFadeMs) {}
            }
        } else player.seekTo(target)
    }

    private fun selectTrack(index: Int, play: Boolean = true) {
        if (tagEditToken != null || index !in logical.tracks.indices) return
        loop = null; sleepAfterTrack = false; gapResumeAt = 0; transportRamp = null
        if (!play || !player.isPlaying || options.manualCrossfadeMs == 0 || index == logical.index) {
            cancelTransitions()
            if (play && !environment.requestPlayback()) return
            queue.select(index, play = play); savePlayback()
        } else {
            finishCrossfade()
            prepareDeck(index)
            manualTarget = index
            prepareDeadline = SystemClock.elapsedRealtime() + 8_000
        }
    }

    private fun prepareDeck(index: Int) {
        val track = logical.tracks.getOrNull(index) ?: return
        if (preparedIndex == index && preparedTrackId == track.id && preparedDeck != null) return
        cancelPrepared()
        val deck = createDeck()
        deck.gain = 0f
        deck.engine.volume = 0f
        deck.engine.playbackParameters = player.playbackParameters
        deck.engine.skipSilenceEnabled = player.skipSilenceEnabled
        deck.engine.setMediaItem(track.toMediaItem(), podcastResumePosition(track))
        preparedDeck = deck; preparedIndex = index; preparedTrackId = track.id
        refreshReplayGain(deck, track)
        deck.engine.prepare()
    }

    private fun beginCrossfade(milliseconds: Int) {
        val incoming = preparedDeck ?: return
        val index = preparedIndex ?: return
        if (incoming.engine.playbackState != Player.STATE_READY || logical.tracks.getOrNull(index)?.id != preparedTrackId) return
        if (!environment.requestPlayback()) { pauseImmediately(); return }
        sampleListening(); listening.flush(); checkpointPodcast()
        val outgoing = activeDeck
        val repeat = queue.repeatMode
        queue.close()
        // Only the tail of this source may play: it must never advance into another queued file.
        outgoing.engine.pauseAtEndOfMediaItems = true
        val nativeIndex = outgoing.engine.currentMediaItemIndex
        if (nativeIndex + 1 < outgoing.engine.mediaItemCount) outgoing.engine.removeMediaItems(nativeIndex + 1, outgoing.engine.mediaItemCount)
        preparedDeck = null; preparedIndex = null; preparedTrackId = null; manualTarget = null
        tailDeck = outgoing
        attachDeck(incoming)
        queue.repeatMode = repeat
        player.repeatMode = if (repeat == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        listeningDiscontinuity = true; listeningNewVisit = true
        queue.adopt(index)
        updateEndPolicy()
        session?.setPlayer(transport)
        advertisedRepeatMode = null; advertisedShuffle = null
        incoming.gain = 0f
        fadeStarted = SystemClock.elapsedRealtime()
        fadeDuration = milliseconds.toLong().coerceAtLeast(1)
        crossfades++
        player.play()
        applyDeckVolumes()
        publishSoundState(); savePlayback()
    }

    private fun autoFadeEligible(): Boolean {
        if (options.stopAfterCurrent || sleepAfterTrack || loop?.endMs != null || queue.repeatMode == Player.REPEAT_MODE_ONE) return false
        val next = queue.nextIndex()?.let { logical.tracks.getOrNull(it) } ?: return false
        val current = logical.current ?: return false
        return when (options.autoCrossfade) {
            AutoCrossfade.Off -> false
            AutoCrossfade.Always -> true
            AutoCrossfade.Shuffle -> logical.shuffle
            AutoCrossfade.AlbumBoundary -> current.album != next.album ||
                current.albumArtist.ifBlank { current.artist } != next.albumArtist.ifBlank { next.artist }
        }
    }

    private fun updateEndPolicy() {
        if (::queue.isInitialized) queue.stopAfterCurrent = options.stopAfterCurrent || sleepAfterTrack ||
            (options.gapMs > 0 && !autoFadeEligible())
    }

    private fun updateAutomation() {
        if (tagEditToken != null) return
        val now = SystemClock.elapsedRealtime()
        if (tailDeck?.engine?.isPlaying == true && player.isPlaying && lastAutomationAt > 0) overlapMs += (now - lastAutomationAt).coerceIn(0, 100)
        lastAutomationAt = now
        transportRamp?.let { ramp ->
            val fraction = ((now - ramp.start).toFloat() / ramp.duration).coerceIn(0f, 1f)
            activeDeck.gain = ramp.from + (ramp.to - ramp.from) * fraction
            applyDeckVolumes()
            if (fraction >= 1f) { transportRamp = null; ramp.finish() }
        }
        tailDeck?.let {
            val fraction = ((now - fadeStarted).toFloat() / fadeDuration.coerceAtLeast(1)).coerceIn(0f, 1f)
            val gains = crossfadeGains(fraction, options.fadeCurve)
            it.gain = gains.first; activeDeck.gain = gains.second
            applyDeckVolumes()
            if (fraction >= 1f || !player.playWhenReady) finishCrossfade()
        }
        if (gapResumeAt > 0 && now >= gapResumeAt) {
            gapResumeAt = 0
            val index = if (queue.repeatMode == Player.REPEAT_MODE_ONE) logical.index else queue.nextIndex()
            if (index == null) environment.userPauseCompleted()
            index?.let { queue.select(it, play = environment.requestPlayback()) }
        }
        loop?.takeIf { it.trackId == logical.current?.id }?.endMs?.let { end ->
            if (player.isPlaying && player.currentPosition >= end) player.seekTo(requireNotNull(loop).startMs)
        }
        val waiting = preparedDeck
        if (manualTarget != null) {
            if (waiting?.engine?.playbackState == Player.STATE_READY) beginCrossfade(options.manualCrossfadeMs)
            else if (waiting?.engine?.playerError != null || now > prepareDeadline) {
                val target = manualTarget
                cancelPrepared()
                target?.let { queue.select(it, play = environment.requestPlayback()) }
            }
            return
        }
        if (!player.isPlaying || tailDeck != null || transportRamp != null || !autoFadeEligible()) return
        val duration = player.duration.takeIf { it > 0 } ?: return
        val remaining = ((duration - player.currentPosition) / player.playbackParameters.speed).toLong()
        val fade = options.crossfadeMs.coerceAtMost((duration / player.playbackParameters.speed / 2).toInt()).coerceAtLeast(1)
        val next = queue.nextIndex() ?: return
        if (remaining <= maxOf(options.preloadSeconds * 1000L, fade + 2000L)) prepareDeck(next)
        if (remaining <= fade && preparedDeck?.engine?.playbackState == Player.STATE_READY) beginCrossfade(fade)
    }

    private fun rebuildOutput() {
        cancelTransitions()
        val old = activeDeck
        val position = player.currentPosition
        val playing = player.playWhenReady
        val parameters = player.playbackParameters
        val skip = player.skipSilenceEnabled
        val repeat = queue.repeatMode
        sampleListening(); queue.close()
        createEngine()
        player.playbackParameters = parameters; player.skipSilenceEnabled = skip
        queue.repeatMode = repeat
        player.repeatMode = if (repeat == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        session?.setPlayer(transport)
        advertisedRepeatMode = null; advertisedShuffle = null
        releaseDeck(old)
        queue.select(logical.index, position, playing)
    }

    private fun refreshReplayGain(deck: Deck, track: Track?) {
        if (track == null || deck.released) return
        deck.gainTrackId = track.id
        fun apply(tags: ReplayGainTags?) {
            val result = ReplayGainPolicy.resolve(tags, audio.replayGain, logical.shuffle)
            deck.dsp.setReplayGainDb(result.gainDb)
            deck.path = deck.path.copy(replayGainDb = result.gainDb,
                replayGainSource = result.source.name + if (result.clippingLimited) " · peak limited" else "")
        }
        apply(replayGain.cached(track))
        if (audio.replayGain.mode == ReplayGainMode.Off) return
        metadataScope.launch {
            val tags = replayGain.load(track)
            handler.post { if (!destroyed && !deck.released && deck.gainTrackId == track.id) apply(tags) }
        }
        if (deck === activeDeck) replayGain.prefetch((1..3).mapNotNull { logical.tracks.getOrNull(logical.index + it) })
    }

    private fun updateRoute(deck: Deck, device: AudioDeviceInfo) {
        deck.path = deck.path.copy(device = device.routeLabel(), deviceKey = device.routeKey(),
            deviceRates = device.sampleRates.toList(), deviceEncodings = device.encodings.map(::pcmLabel))
        if (deck === activeDeck && outputProfileKey != deck.path.deviceKey) {
            outputProfileKey = deck.path.deviceKey
            presets.profile(outputProfileKey)?.let { (savedAudio, savedOptions) ->
                audio = savedAudio
                val next = options.copy(outputFloat = savedOptions.outputFloat, outputSampleRate = savedOptions.outputSampleRate,
                    bufferMs = savedOptions.bufferMs, preferSoftwareDecoder = savedOptions.preferSoftwareDecoder,
                    duckBehavior = savedOptions.duckBehavior, duckVolume = savedOptions.duckVolume)
                val rebuild = options.outputDiffers(next)
                options = next
                applyAudioSettings()
                if (rebuild && tagEditToken == null) handler.post { if (!destroyed && tagEditToken == null) rebuildOutput() }
                saveAdvancedSettings(); publishSoundState()
            }
        }
    }

    private fun publishAudioPath() {
        if (!::activeDeck.isInitialized) return
        val m = activeDeck.dsp.latestMeters()
        fun linear(db: Float): Float = if (db <= -120f) 0f else 10.0.pow(db / 20.0).toFloat()
        PlaybackTelemetry.publish(activeDeck.path.copy(peakLeft = linear(m.peakLeftDbfs), peakRight = linear(m.peakRightDbfs),
            rmsLeft = linear(m.rmsLeftDbfs), rmsRight = linear(m.rmsRightDbfs), limiterReductionDb = m.limiterReductionDb,
            clippedSamples = m.clippedSamples, dspFrames = m.processedFrames, crossfades = crossfades,
            audibleDecks = decks.count { !it.released && it.engine.isPlaying && it.gain > 0f }, overlapMs = overlapMs,
            tailPositionMs = tailDeck?.engine?.currentPosition ?: -1,
            preloadedTrackId = preparedTrackId.takeIf { preparedDeck?.engine?.playbackState == Player.STATE_READY },
            transition = when { tailDeck != null -> "Crossfading"; gapResumeAt > 0 -> "Track gap"; manualTarget != null -> "Preparing transition"; else -> "Gapless" }))
    }

    private fun applyAudioSettings() {
        decks.toList().forEach { deck ->
            deck.dsp.updateSettings(audio); deck.chain.setDitherEnabled(audio.ditherEnabled)
            refreshReplayGain(deck, deck.engine.currentMediaItem?.toTrack())
        }
    }

    private fun saveAdvancedSettings() {
        preferences.edit().putString("advancedAudio", audio.serialize()).putString("playbackOptions", options.serialize()).apply()
    }

    internal fun recoverEngine(resume: Boolean = player.playWhenReady) {
        engineRecoveries++
        val old = player
        val position = old.currentPosition.coerceAtLeast(0)
        val repeat = queue.repeatMode
        val volume = userVolume
        if (old.playerError?.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            old.playerError?.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED) {
            options = options.copy(outputFloat = false, outputSampleRate = 0, bufferMs = 500)
            saveAdvancedSettings()
        }
        handler.removeCallbacks(applyParameters)
        parametersScheduled = false
        parameterRequest = null
        appliedParameterToken = parameterRequestToken ?: appliedParameterToken
        parameterRequestToken = null
        preferences.edit().putFloat("speed", 1f).putFloat("pitch", 1f)
            .putBoolean("skipSilence", false).apply()
        cancelTransitions()
        val oldDeck = activeDeck
        queue.close()
        createEngine()
        userVolume = volume; applyDeckVolumes()
        queue.repeatMode = repeat
        player.repeatMode = if (repeat == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        session?.setPlayer(transport)
        releaseDeck(oldDeck)
        queue.select(logical.index, position, resume)
        publishSoundState()
        savePlayback()
    }

    private fun changeShuffle(enabled: Boolean) {
        if (tagEditToken != null) return
        if (logical.shuffle == enabled) return
        cancelPrepared()
        logical.setShuffle(enabled)
        refreshReplayGain(activeDeck, logical.current)
        queue.refreshUpcoming()
        transport.notifyOrderChanged()
        persistQueue(); savePlayback()
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnectAsync(session: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.ConnectionResult> {
            // The deprecated onConnect superclass returns a compatibility sentinel in Media3 1.11;
            // copying its commands silently gives even our own UI no play/prepare/queue commands.
            val trusted = controller.uid == Process.myUid() || controller.isTrusted
            val playerCommands = if (trusted) MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                else MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_PLAYER_COMMANDS
            val commands = (if (trusted) MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                else MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_SESSION_COMMANDS).buildUpon()
            if (controller.uid == Process.myUid()) {
                commands.add(SessionCommand(PlaybackCommands.SOUND, Bundle.EMPTY))
                    .add(SessionCommand(PlaybackCommands.PARAMETERS, Bundle.EMPTY))
                    .add(SessionCommand(PlaybackCommands.SLEEP, Bundle.EMPTY))
                    .add(SessionCommand(PlaybackCommands.QUEUE, Bundle.EMPTY))
                    .add(SessionCommand(PlaybackCommands.ADVANCED, Bundle.EMPTY))
                    .add(SessionCommand(PlaybackCommands.WIDGET, Bundle.EMPTY))
            }
            return Futures.immediateFuture(MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                // Sending 12,000 timeline windows repeatedly is unnecessary for transport controls.
                // Current-item metadata remains available; the app observes the shared queue snapshot.
                .setAvailablePlayerCommands(playerCommands.buildUpon()
                    .remove(Player.COMMAND_GET_TIMELINE).build())
                .setAvailableSessionCommands(commands.build()).build())
        }

        override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> {
            if (controller.uid != Process.myUid()) return Futures.immediateFailedFuture(SecurityException())
            // Reject a mixed request as a unit. Dropping individual items can select the
            // wrong track when the controller supplies a start index.
            val local = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                val track = item.toTrack()
                if (!track.isLocalAudio) return Futures.immediateFailedFuture(IllegalArgumentException("Expected a local audio file."))
                local.add(track.toMediaItem())
            }
            return Futures.immediateFuture(local)
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            if (controller.uid != Process.myUid()) return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            val result = when (customCommand.customAction) {
                PlaybackCommands.WIDGET -> {
                    val track = logical.current ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                    val action = args.getString(PlaybackCommands.ACTION).orEmpty()
                    if (action == WidgetControlsReceiver.PLAY_PAUSE && Build.VERSION.SDK_INT >= 35 &&
                        options.audioFocus && !player.playWhenReady && tagEditToken == null) {
                        return startFromWidget(track)
                    }
                    if (WidgetControlsReceiver.perform(transport, action)) SessionResult.RESULT_SUCCESS
                    else SessionError.ERROR_BAD_VALUE
                }
                PlaybackCommands.ADVANCED -> applyAdvancedCommand(args)
                PlaybackCommands.QUEUE -> {
                    val token = args.getString(PlaybackCommands.QUEUE_TOKEN).orEmpty()
                    val edit = PlaybackQueue.take(token)
                        ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    runCatching { applyQueueEdit(edit) }.fold(
                        onSuccess = { SessionResult.RESULT_SUCCESS },
                        onFailure = { if (it is StaleQueueSnapshot) SessionError.ERROR_INVALID_STATE else SessionError.ERROR_BAD_VALUE })
                }
                PlaybackCommands.SLEEP -> {
                    val minutes = args.getInt(PlaybackCommands.SLEEP_MINUTES).coerceIn(0, 1440)
                    scheduleSleep(if (minutes == 0) null else System.currentTimeMillis() + minutes * 60_000L)
                    SessionResult.RESULT_SUCCESS
                }
                PlaybackCommands.SOUND -> {
                    if (args.getBoolean(PlaybackCommands.RESET_SOUND)) {
                        resetSound()
                        appliedParameterToken = args.getString(PlaybackCommands.PARAMETER_TOKEN)
                        args.getString(PlaybackCommands.ADVANCED_TOKEN)?.let { advancedToken = it }
                        SessionResult.RESULT_SUCCESS
                    } else applySoundCommand(args)
                }
                PlaybackCommands.PARAMETERS -> {
                    val speed = args.getFloat(PlaybackCommands.SPEED, Float.NaN)
                    val pitch = args.getFloat(PlaybackCommands.PITCH, Float.NaN)
                    if (!speed.isFinite() || !pitch.isFinite()) SessionError.ERROR_BAD_VALUE
                    else {
                        scheduleParameters(PlaybackParameters(speed.coerceIn(.25f, 3f), pitch.coerceIn(.5f, 2f)),
                            args.getString(PlaybackCommands.PARAMETER_TOKEN))
                        SessionResult.RESULT_SUCCESS
                    }
                }
                else -> SessionError.ERROR_NOT_SUPPORTED
            }
            publishSoundState()
            if (customCommand.customAction == PlaybackCommands.WIDGET && result == SessionResult.RESULT_SUCCESS)
                return widgetHandoff()
            return Futures.immediateFuture(SessionResult(result))
        }
    }

    private fun scheduleSleep(endTime: Long?, finishTrack: Boolean = false) {
        handler.removeCallbacks(sleepAction)
        val now = System.currentTimeMillis()
        sleepEndTimeMs = endTime?.takeIf { it > now }?.coerceAtMost(now + 86_400_000L)
        sleepAfterTrack = finishTrack
        updateEndPolicy()
        preferences.edit().putLong("sleepEndTimeMs", sleepEndTimeMs ?: 0).apply()
        sleepEndTimeMs?.let { handler.postDelayed(sleepAction, it - now) }
    }

    private fun resetSound() {
        handler.removeCallbacks(applyParameters)
        parametersScheduled = false; parameterRequest = null; parameterRequestToken = null
        if (requiresEngineReset(player.playerError)) recoverEngine()
        player.playbackParameters = PlaybackParameters.DEFAULT
        preparedDeck?.engine?.playbackParameters = PlaybackParameters.DEFAULT
        tailDeck?.engine?.playbackParameters = PlaybackParameters.DEFAULT
        userVolume = 1f; player.skipSilenceEnabled = false
        preparedDeck?.engine?.skipSilenceEnabled = false
        tailDeck?.engine?.skipSilenceEnabled = false
        audio = AdvancedAudioSettings()
        applyAudioSettings(); applyDeckVolumes(); saveAdvancedSettings()
        preferences.edit().putFloat("speed", 1f).putFloat("pitch", 1f).putFloat("volume", 1f)
            .putBoolean("skipSilence", false).apply()
        publishSoundState()
    }

    private fun applySoundCommand(args: Bundle): Int {
        if (args.containsKey(PlaybackCommands.SKIP_SILENCE)) {
            player.skipSilenceEnabled = args.getBoolean(PlaybackCommands.SKIP_SILENCE)
            preparedDeck?.engine?.skipSilenceEnabled = player.skipSilenceEnabled
            preferences.edit().putBoolean("skipSilence", player.skipSilenceEnabled).apply()
        }
        return SessionResult.RESULT_SUCCESS
    }

    private fun applyAdvancedCommand(args: Bundle): Int = runCatching {
        args.getString(PlaybackCommands.AUDIO)?.let {
            require(it.startsWith("dsp") && it.length <= 30_000)
            audio = AdvancedAudioSettings.deserialize(it)
            applyAudioSettings()
        }
        args.getString(PlaybackCommands.OPTIONS)?.let {
            require(it.length < 12_000)
            val next = PlaybackOptions.deserialize(it)
            if (next != options) {
                val rebuild = options.outputDiffers(next)
                options = next
                cancelTransitions(); updateEndPolicy(); environment.policyChanged()
                if (rebuild && tagEditToken == null) rebuildOutput()
            }
        }
        val value = args.getString(PlaybackCommands.VALUE).orEmpty()
        when (args.getString(PlaybackCommands.ACTION)) {
            "savePreset" -> presets.save(value, audio)
            "applyPreset" -> { audio = requireNotNull(presets.load(value)); applyAudioSettings() }
            "deletePreset" -> presets.delete(value)
            "bindOutput" -> { require(activeDeck.path.audioSessionId > 0 && ':' in activeDeck.path.deviceKey); presets.bind(activeDeck.path.deviceKey, audio, options) }
            "unbindOutput" -> presets.unbind(activeDeck.path.deviceKey)
            "loopA" -> { cancelPrepared(); finishCrossfade(); loop = LoopRegion(requireNotNull(logical.current).id, player.currentPosition) }
            "loopB" -> {
                val start = requireNotNull(loop).takeIf { it.trackId == logical.current?.id } ?: error("Set A first")
                require(player.currentPosition > start.startMs + 250) { "B must be after A" }
                loop = start.copy(endMs = player.currentPosition); updateEndPolicy()
            }
            "clearLoop" -> { loop = null; updateEndPolicy() }
            "addBookmark" -> presets.addBookmark(requireNotNull(logical.current).id, value, player.currentPosition)
            "deleteBookmark" -> presets.deleteBookmark(value)
            "playBookmark" -> {
                val bookmark = requireNotNull(presets.bookmark(value))
                require(bookmark.trackId == logical.current?.id)
                seekWithinTrack(bookmark.positionMs)
            }
        }
        args.getString(PlaybackCommands.ADVANCED_TOKEN)?.let { advancedToken = it }
        saveAdvancedSettings()
        SessionResult.RESULT_SUCCESS
    }.getOrElse {
        DebugLog.event("Playback", "Advanced setting rejected", it)
        SessionError.ERROR_BAD_VALUE
    }

    private fun publishSoundState() {
        if (!::player.isInitialized) return
        publishClock(); publishAudioPath(); updateNotificationButtons(); publishWidget()
        val extras = Bundle().apply {
            putBoolean("restoreComplete", restoreComplete)
            putString(PlaybackCommands.PARAMETER_TOKEN, appliedParameterToken)
            putString(PlaybackCommands.ADVANCED_TOKEN, advancedToken)
            putString(PlaybackCommands.AUDIO, audio.serialize())
            putString(PlaybackCommands.OPTIONS, options.serialize())
            putFloat(PlaybackCommands.SPEED, player.playbackParameters.speed)
            putFloat(PlaybackCommands.PITCH, player.playbackParameters.pitch)
            putInt("parameterChanges", parameterChanges); putInt("engineRecoveries", engineRecoveries); putInt("audioUnderruns", audioUnderruns)
            tagEditPositionMs?.let { putLong("tagEditPositionMs", it) }
            putLong("sleepEndTimeMs", sleepEndTimeMs ?: 0)
            putBoolean("sleepFinishingTrack", sleepAfterTrack)
            putBoolean("skipSilence", player.skipSilenceEnabled)
            putStringArrayList("presets", ArrayList(presets.names()))
            if (presets.hasProfile(activeDeck.path.deviceKey)) putString("outputProfile", activeDeck.path.device)
            loop?.let { putString("loopTrack", it.trackId); putLong("loopA", it.startMs); putLong("loopB", it.endMs ?: -1) }
            val bookmarks = JSONArray()
            logical.current?.let { track -> presets.bookmarks(track.id).forEach { bookmarks.put(it.json()) } }
            putString("bookmarks", bookmarks.toString())
        }
        session?.setSessionExtras(extras)
    }

    private fun restorePlayback() {
        logical.restoreShuffle(preferences.getBoolean("shuffle", false))
        queue.repeatMode = preferences.getInt("repeat", Player.REPEAT_MODE_OFF).coerceIn(0, 2)
        player.repeatMode = if (queue.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.playbackParameters = PlaybackParameters(preferences.getFloat("speed", 1f).coerceIn(.25f, 3f),
            preferences.getFloat("pitch", 1f).coerceIn(.5f, 2f))
        userVolume = preferences.getFloat("volume", 1f).coerceIn(0f, 1f); applyDeckVolumes()
        player.skipSilenceEnabled = preferences.getBoolean("skipSilence", false)
        val savedIndex = preferences.getInt("index", 0)
        val savedPosition = preferences.getLong("positionMs", 0).coerceAtLeast(0)
        PlaybackStorage.read(applicationContext, preferences, savedIndex) { restored ->
            handler.post {
                // A new user selection takes precedence over an in-flight restore.
                if (destroyed) return@post
                if (queueGeneration != 0L || (restored.tracks.isEmpty() && restored.restoreIndex == null)) {
                    restoreComplete = true; publishSoundState(); return@post
                }
                logical.replace(restored.tracks, restored.restoreIndex ?: savedIndex, restored.order, restored.explicitNext)
                logical.refreshExclusions()
                restoreComplete = true
                val restoredPosition = if (!restored.canResumePosition) 0L else
                    logical.current?.takeIf { playbackRules.state.value.enabled(it, PlaybackRuleFeature.Podcast) }
                        ?.let(::podcastResumePosition) ?: savedPosition
                if (tagEditToken != null) {
                    // A tag edit may connect while a large saved queue is still being read.
                    // Retain its position/order, but do not reopen a source during the write.
                    tagEditPositionMs = restoredPosition
                    publishQueue()
                    publishSoundState()
                } else queue.select(logical.index, restoredPosition, play = false)
                // Save the compacted order alongside the remapped index. Otherwise a restart
                // can apply that index to the old source positions a second time.
                if (restored.restoreIndex != null) {
                    persistQueue()
                    savePlayback()
                }
                transport.notifyOrderChanged()
                publishSoundState()
            }
        }
        sleepEndTimeMs = preferences.getLong("sleepEndTimeMs", 0).takeIf { it > System.currentTimeMillis() }
        sleepEndTimeMs?.let { handler.postDelayed(sleepAction, (it - System.currentTimeMillis()).coerceAtLeast(0)) }
    }

    private fun replaceQueue(tracks: List<Track>, index: Int, position: Long, play: Boolean) {
        require(tracks.isNotEmpty() && tracks.all(Track::isLocalAudio))
        check(tagEditToken == null) { "An audio source is being edited" }
        checkpointPodcast()
        cancelTransitions(); loop = null; sleepAfterTrack = false
        sampleListening()
        listeningDiscontinuity = true
        listeningNewVisit = true
        queueGeneration++
        if (requiresEngineReset(player.playerError)) recoverEngine(resume = false)
        val shuffled = logical.shuffle
        logical.restoreShuffle(false)
        logical.replace(tracks, index)
        // Only the selected track is materialized as a MediaItem before prepare/play.
        queue.select(logical.index, if (position > 0) position else podcastResumePosition(requireNotNull(logical.current)), play && environment.requestPlayback())
        if (shuffled) changeShuffle(true) else persistQueue()
        transport.notifyOrderChanged()
        savePlayback()
    }

    private fun capturePlayback(edit: PlaybackQueue.Edit.CapturePlayback) {
        check(restoreComplete)
        sampleListening()
        listening.flush()
        checkpointPodcast()
        // The immutable source and ordering references cross threads by token. Filtering
        // temporary tracks, resolving IDs and encoding the backup happen on the IO worker.
        val snapshot = QueueBackup(logical.source, logical.order, logical.explicitNext, logical.index,
            tagEditPositionMs ?: player.currentPosition.coerceAtLeast(0), logical.shuffle, queue.repeatMode,
            loop?.startMs, loop?.endMs)
        val parameters = parameterRequest ?: player.playbackParameters
        edit.result.complete(snapshot to TransportBackup(userVolume, parameters.speed, parameters.pitch,
            sleepEndTimeMs, sleepAfterTrack))
    }

    private fun restoreBackup(edit: PlaybackQueue.Edit.RestorePlayback) {
        check(restoreComplete)
        if (edit.queue == null && edit.transport == null) return
        check(tagEditToken == null)
        edit.queue?.let { saved ->
            // A temporary external play can leave no durable sources. Its backup carries
            // the mode choices, never an instruction to clear the listener's current queue.
            if (saved.source.isEmpty()) {
                if (logical.shuffle != saved.shuffle) changeShuffle(saved.shuffle)
                if (queue.repeatMode != saved.repeat) transport.repeatMode = saved.repeat
                return@let
            }
            require(saved.source.all { it.isLocalAudio && !it.isPlaybackOnly })
            requestPause(0)
            if (requiresEngineReset(player.playerError)) recoverEngine(resume = false)
            queueGeneration++
            listeningDiscontinuity = true
            listeningNewVisit = true
            queue.repeatMode = saved.repeat
            player.repeatMode = if (saved.repeat == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            logical.restoreShuffle(saved.shuffle)
            logical.replace(saved.source, saved.index, saved.order, saved.explicitNext)
            logical.refreshExclusions()
            loop = null
            queue.select(logical.index, saved.positionMs, play = false)
            saved.loopStart?.let { start -> logical.current?.let { loop = LoopRegion(it.id, start, saved.loopEnd) } }
            updateEndPolicy()
            transport.notifyOrderChanged()
            persistQueue()
        }
        edit.transport?.let { controls ->
            handler.removeCallbacks(applyParameters)
            parameterRequest = PlaybackParameters(controls.speed, controls.pitch)
            applyParameters.run()
            userVolume = controls.volume
            applyDeckVolumes()
            scheduleSleep(controls.sleepEndTimeMs, controls.sleepFinishingTrack)
        }
        savePlayback()
    }

    private fun applyQueueEdit(edit: PlaybackQueue.Edit) {
        val expectedQueue = when (edit) {
            is PlaybackQueue.Edit.Remove -> edit.expectedQueue
            is PlaybackQueue.Edit.Move -> edit.expectedQueue
            else -> null
        }
        // This executes on the playback thread before any queue, decoder or persistence work.
        // Checking only in the UI leaves a race with commands already waiting in this queue.
        // Use the published view: StateFlow can retain its previous equivalent snapshot after
        // identical adjacent duplicates swap without changing the current position.
        if (expectedQueue != null && expectedQueue !== PlaybackQueue.snapshot.value.tracks) throw StaleQueueSnapshot()
        when (edit) {
            is PlaybackQueue.Edit.CapturePlayback -> { capturePlayback(edit); return }
            is PlaybackQueue.Edit.RestorePlayback -> { restoreBackup(edit); return }
            is PlaybackQueue.Edit.BeginTagEdit -> { beginTagEdit(edit.token, edit.uri); return }
            is PlaybackQueue.Edit.CompleteTagEdit -> { completeTagEdit(edit.token, edit.updated); return }
            is PlaybackQueue.Edit.BeginDeletion -> {
                if (tagEditToken == edit.token) return // Reattach this journal-owned lease after activity recreation.
                check(tagEditToken == null) { "Another audio source operation is in progress" }
                deletionResume = player.playWhenReady
                beginTagEdit(edit.token, edit.uri, releaseAll = true)
                return
            }
            is PlaybackQueue.Edit.CompleteDeletion -> { completeDeletion(edit.token, edit.deletedUris); return }
            PlaybackQueue.Edit.TogglePlayback -> {
                // Session state and the shared logical queue reach the UI independently. Keep
                // this decision atomic with source release/reopen, without speculative client
                // prepare/play state or a stale empty timeline swallowing the first Play tap.
                if (tagEditToken == null) togglePlayback(transport)
                return
            }
            is PlaybackQueue.Edit.Play -> {
                replaceQueue(edit.tracks, edit.index, 0, play = true)
                return
            }
            else -> check(tagEditToken == null) { "An audio source is being edited" }
        }
        if (edit is PlaybackQueue.Edit.Add) require(edit.tracks.all(Track::isLocalAudio))
        queueGeneration++
        when (edit) {
            is PlaybackQueue.Edit.Add -> {
                cancelPrepared()
                val wasEmpty = logical.tracks.isEmpty()
                logical.add(edit.tracks, edit.next)
                if (wasEmpty) queue.select(0, play = false) else queue.refreshUpcoming()
            }
            is PlaybackQueue.Edit.Remove -> {
                checkpointPodcast()
                cancelTransitions()
                val removesCurrent = edit.index == logical.index
                logical.remove(edit.index)
                if (removesCurrent) queue.select(logical.index) else queue.refreshUpcoming()
            }
            is PlaybackQueue.Edit.Move -> { cancelPrepared(); logical.move(edit.from, edit.to); queue.refreshUpcoming() }
            is PlaybackQueue.Edit.Seek -> {
                val target = when {
                    edit.source == null -> edit.index
                    edit.source !== logical.source -> -1 // The displayed queue has since been replaced.
                    else -> logical.visibleIndex(edit.sourceIndex)
                }
                if (target in logical.tracks.indices) {
                    if (requiresEngineReset(player.playerError)) recoverEngine(resume = false)
                    selectTrack(target, play = true)
                    transport.notifyOrderChanged()
                    savePlayback()
                }
                return
            }
            PlaybackQueue.Edit.Clear -> { checkpointPodcast(); cancelTransitions(); loop = null; logical.replace(emptyList(), 0); queue.select(0, play = false) }
            is PlaybackQueue.Edit.CapturePlayback, is PlaybackQueue.Edit.RestorePlayback,
            is PlaybackQueue.Edit.BeginTagEdit, is PlaybackQueue.Edit.CompleteTagEdit,
            is PlaybackQueue.Edit.BeginDeletion, is PlaybackQueue.Edit.CompleteDeletion,
            is PlaybackQueue.Edit.Play, PlaybackQueue.Edit.TogglePlayback -> error("Handled above")
        }
        transport.notifyOrderChanged()
        persistQueue()
        savePlayback()
    }

    private fun beginTagEdit(token: String, uri: String, releaseAll: Boolean = false) {
        check(tagEditToken == null) { "Another audio source is already being edited" }
        check(sourceReleaseFailure == null) { "An audio decoder did not release its source; restart Luna Player before editing tags" }
        tagEditToken = token
        tagEditUri = uri
        // Both decks and the look-ahead decoder can hold this URI, including an outgoing
        // source that has already been removed from the logical queue.
        try {
            decks.filter { it !== activeDeck }.toList().forEach(::releaseDeckForEdit)
        } finally { cancelTransitions() }
        sampleListening()
        listening.flush()
        // A later queued item can enter the prepared window automatically. Protect the entire
        // queue for the write, including a source that is not currently decoded or prefetched.
        if (!releaseAll && logical.source.none { it.uri == uri }) return
        val old = player
        val parameters = old.playbackParameters
        val volume = userVolume
        val skipSilence = old.skipSilenceEnabled
        val repeat = queue.repeatMode
        tagEditPositionMs = old.currentPosition.coerceAtLeast(0)
        savePlayback()
        queue.close()
        cancelTransitions()
        val oldDeck = activeDeck
        createEngine()
        queue.repeatMode = repeat
        player.repeatMode = if (repeat == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.playbackParameters = parameters
        userVolume = volume; applyDeckVolumes()
        player.skipSilenceEnabled = skipSilence
        session?.setPlayer(transport)
        // stop()/clearMediaItems() are asynchronous. release() waits for the playback thread
        // and its content URI handles before the acknowledged command lets the writer proceed.
        try {
            releaseDeckForEdit(oldDeck)
            // ExoPlayer reports a renderer release timeout through its listener instead of
            // throwing. Acknowledging that timeout would let the writer replace an open file.
        }
        catch (error: Exception) {
            DebugLog.event("Playback", "Could not release source before tag write", error)
            throw error
        } finally { environment.userPauseCompleted(); publishSoundState() }
    }

    private fun completeTagEdit(token: String, updated: Track?) {
        if (token != tagEditToken) return
        tagEditUri?.let(replayGain::invalidate)
        val changed = updated?.takeIf { it.uri == tagEditUri }?.let(logical::refresh) ?: false
        val position = tagEditPositionMs
        tagEditToken = null
        tagEditUri = null
        tagEditPositionMs = null
        if (activeDeck.configuration.outputDiffers(options)) rebuildOutput()
        if (position != null) queue.select(logical.index, position, play = false)
        else if (changed) queue.refreshUpcoming()
        if (changed) persistQueue() else publishQueue()
        publishSoundState()
        savePlayback()
    }

    private fun completeDeletion(token: String, deletedUris: Set<String>) {
        if (token != tagEditToken) return
        val currentRemoved = logical.current?.uri in deletedUris
        val position = if (currentRemoved) 0L else tagEditPositionMs ?: 0L
        val resume = deletionResume
        // No source is decoded while the token is held, so every alias is removed before
        // the bounded native window can reopen. Cancellation uses the unchanged queue.
        val changed = logical.removeSources(deletedUris)
        deletedUris.forEach(replayGain::invalidate)
        if (changed) { queueGeneration++; loop = null; listeningNewVisit = currentRemoved }
        tagEditToken = null; tagEditUri = null; tagEditPositionMs = null; deletionResume = false
        if (activeDeck.configuration.outputDiffers(options)) rebuildOutput()
        queue.select(logical.index, position, play = resume && logical.current != null && environment.requestPlayback())
        transport.notifyOrderChanged()
        if (changed) persistQueue() else publishQueue()
        publishSoundState(); savePlayback()
    }

    private fun publishQueue() {
        if (logical.current == null) environment.userPauseCompleted()
        PlaybackQueue.publish(logical.tracks, logical.index, logical.shuffle, queue.repeatMode,
            logical.source, logical.order)
        publishClock()
        publishWidget()
        updateEndPolicy()
        updateNotificationButtons()
        if (::transport.isInitialized) transport.notifyCommandsChanged()
    }
    private fun persistQueue() {
        if (!restoreComplete && queueGeneration == 0L && logical.source.isEmpty()) return
        publishQueue()
        PlaybackStorage.write(applicationContext, preferences, logical.source, logical.order, logical.explicitNext)
    }

    private fun podcastResumePosition(track: Track): Long {
        if (track.isPlaybackOnly) return 0
        val state = playbackRules.state.value
        if (!state.enabled(track, PlaybackRuleFeature.Podcast)) return 0
        return (podcastPositions[track.uri] ?: state.resumePosition(track)).coerceIn(0L,
            (track.durationMs - 1).takeIf { it > 0 } ?: Long.MAX_VALUE)
    }

    private fun checkpointPodcast(track: Track? = player.currentMediaItem?.toTrack(),
        position: Long = tagEditPositionMs ?: player.currentPosition,
        complete: Boolean = player.playbackState == Player.STATE_ENDED || player.duration > 0 && position >= player.duration - 50) {
        if (track == null || track.isPlaybackOnly || !playbackRules.state.value.enabled(track, PlaybackRuleFeature.Podcast)) return
        podcastPositions[track.uri] = if (complete) 0 else position.coerceAtLeast(0)
        playbackRules.checkpoint(track, position, complete, podcastRevision)
    }

    private fun publishWidget(playing: Boolean = player.isPlaying) {
        if (!restoreComplete && queueGeneration == 0L && logical.current == null) return
        PlaybackWidgets.publish(this, logical.current, playing, logical.shuffle, queue.repeatMode)
    }

    private fun savePlayback() {
        checkpointPodcast()
        preferences.edit().putInt("index", logical.index)
            .putLong("positionMs", tagEditPositionMs ?: player.currentPosition.coerceAtLeast(0))
            .putBoolean("shuffle", logical.shuffle).putInt("repeat", queue.repeatMode)
            .putFloat("speed", player.playbackParameters.speed).putFloat("pitch", player.playbackParameters.pitch)
            .putFloat("volume", userVolume).apply()
    }

    private fun updateNotificationButtons() {
        val connectedSession = session ?: return
        if (advertisedRepeatMode == queue.repeatMode && advertisedShuffle == logical.shuffle) return
        advertisedRepeatMode = queue.repeatMode
        advertisedShuffle = logical.shuffle
        connectedSession.setMediaButtonPreferences(notificationButtons(queue.repeatMode, logical.shuffle))
    }

    private fun sampleListening(positionMs: Long = player.currentPosition, track: Track? = logical.current) {
        listening.sample(track?.takeUnless { it.isPlaybackOnly }?.id, track?.durationMs ?: 0, positionMs,
            player.isPlaying && tagEditToken == null && !destroyed, player.playbackParameters.speed,
            SystemClock.elapsedRealtime(), System.currentTimeMillis(), listeningDiscontinuity, listeningNewVisit)
        listeningDiscontinuity = false
        listeningNewVisit = false
    }

    private fun publishClock() {
        sampleListening()
        if (logical.current == null) PlaybackClock.clear()
        else PlaybackClock.publish(logical.source, logical.order?.get(logical.index) ?: logical.index,
            tagEditPositionMs ?: player.currentPosition)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun requiresEngineReset(error: PlaybackException?): Boolean = error != null &&
    (error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
        error.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK ||
        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED ||
        (error is ExoPlaybackException && error.type == ExoPlaybackException.TYPE_UNEXPECTED))
