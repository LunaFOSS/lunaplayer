package com.lunaplayer.app.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionError
import com.google.common.util.concurrent.ListenableFuture
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.debug.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import org.json.JSONArray
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** UI-facing controller. The service owns playback, including while the activity is gone. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerConnection internal constructor(context: Context, private val sessionToken: SessionToken) {
    constructor(context: Context) : this(context, SessionToken(context.applicationContext,
        ComponentName(context.applicationContext, PlaybackService::class.java)))
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = mutableState.asStateFlow()
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var released = false
    private val pending = ArrayDeque<(MediaController) -> Unit>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queueTokens = mutableSetOf<String>()
    private var loadingToken: String? = null
    private var commandError: String? = null
    private var selection: PlaybackQueue.Edit.Play? = null
    private data class ParameterRequest(val token: String, val parameters: PlaybackParameters)
    private var pendingParameters: ParameterRequest? = null
    private var requestedParameters: ParameterRequest? = null
    private var pendingVolume: Float? = null
    private data class AdvancedRequest(val token: String, val audio: AdvancedAudioSettings? = null, val options: PlaybackOptions? = null)
    private var requestedAdvanced: AdvancedRequest? = null
    private var pendingAdvanced: AdvancedRequest? = null
    private var pendingSkipSilence: Boolean? = null
    private var controlsScheduled = false
    private val flushControls = Runnable {
        controlsScheduled = false
        pendingParameters?.let { request ->
            custom(PlaybackCommands.PARAMETERS, Bundle().apply {
                putString(PlaybackCommands.PARAMETER_TOKEN, request.token)
                putFloat(PlaybackCommands.SPEED, request.parameters.speed)
                putFloat(PlaybackCommands.PITCH, request.parameters.pitch)
            }) {
                if (commandError != null && requestedParameters?.token == request.token) requestedParameters = null
            }
        }
        pendingParameters = null
        pendingVolume?.let { volume -> command { it.volume = volume } }
        pendingVolume = null
        pendingAdvanced?.let { request ->
            custom(PlaybackCommands.ADVANCED, Bundle().apply {
                putString(PlaybackCommands.ADVANCED_TOKEN, request.token)
                request.audio?.let { putString(PlaybackCommands.AUDIO, it.serialize()) }
                request.options?.let { putString(PlaybackCommands.OPTIONS, it.serialize()) }
            }) {
                if (commandError != null && requestedAdvanced?.token == request.token) requestedAdvanced = null
            }
        }
        pendingAdvanced = null
        pendingSkipSilence?.let { enabled ->
            pendingSkipSilence = null
            custom(PlaybackCommands.SOUND, Bundle().apply { putBoolean(PlaybackCommands.SKIP_SILENCE, enabled) })
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish()
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                // A poll during buffering uses the idle interval. Restart promptly when audio
                // begins so that stale one-second delay cannot carry into active playback.
                handler.removeCallbacks(progress)
                handler.post(progress)
            }
        }
    }

    private val progress = object : Runnable {
        override fun run() {
            controller?.let { player ->
                mutableState.value = mutableState.value.copy(
                    positionMs = if (loadingToken != null) 0 else displayedPosition(player),
                    durationMs = if (loadingToken != null) mutableState.value.currentTrack?.durationMs ?: 0
                        else validDuration(player.duration, mutableState.value.currentTrack),
                )
                handler.postDelayed(this, if (player.isPlaying) 250L else 1000L)
            }
        }
    }

    init {
        scope.launch { PlaybackQueue.snapshot.collect { publish() } }
        scope.launch { PlaybackTelemetry.audioPath.collect { path -> mutableState.value = mutableState.value.copy(audioPath = path) } }
        scope.launch { PlaybackClock.sample.collect {
            controller?.let { player ->
                if (loadingToken == null) mutableState.value = mutableState.value.copy(positionMs = displayedPosition(player))
            }
        } }
        connect()
    }

    fun connect() = onMain {
        if (released || controller != null || controllerFuture != null) return@onMain
        DebugLog.event("Controller", "Connecting to playback service")
        val future = MediaController.Builder(appContext, sessionToken)
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) { publish() }
                override fun onDisconnected(controller: MediaController) {
                    DebugLog.event("Controller", "Playback service disconnected")
                    this@PlayerConnection.controller = null
                    controllerFuture = null
                    pending.clear()
                    queueTokens.forEach(PlaybackQueue::discard)
                    queueTokens.clear()
                    loadingToken = null
                    selection = null
                    pendingParameters = null
                    requestedParameters = null
                    requestedAdvanced = null; pendingAdvanced = null
                    handler.removeCallbacks(progress)
                    mutableState.value = mutableState.value.copy(connected = false, isPlaying = false, isLoading = false, playWhenReady = false,
                        error = "Playback service disconnected. Tap play to reconnect.", retryablePlaybackError = true)
                }
            }).buildAsync()
        controllerFuture = future
        future.addListener({
            if (!released) {
                runCatching { future.get() }.onSuccess { connected ->
                    DebugLog.event("Controller", "Playback service connected")
                    controller = connected
                    connected.addListener(playerListener)
                    while (pending.isNotEmpty()) execute(connected, pending.removeFirst())
                    publish()
                    handler.removeCallbacks(progress)
                    handler.post(progress)
                }.onFailure { failure ->
                    DebugLog.event("Controller", "Connection failed", failure)
                    controllerFuture = null
                    pending.clear()
                    queueTokens.forEach(PlaybackQueue::discard)
                    queueTokens.clear()
                    loadingToken = null
                    selection = null
                    pendingParameters = null
                    requestedParameters = null
                    requestedAdvanced = null; pendingAdvanced = null
                    mutableState.value = mutableState.value.copy(connected = false, isPlaying = false, isLoading = false, playWhenReady = false,
                        error = "Could not connect to playback: ${failure.cause?.message ?: failure.message}", retryablePlaybackError = true)
                }
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    fun release() = onMain {
        DebugLog.event("Controller", "Controller released")
        released = true
        pending.clear()
        queueTokens.forEach(PlaybackQueue::discard)
        queueTokens.clear()
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        controller?.removeListener(playerListener)
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        controller = null
    }

    fun play(tracks: List<Track>, index: Int = 0) {
        if (tracks.isEmpty()) return
        queueEdit(PlaybackQueue.Edit.Play(tracks, index.coerceIn(tracks.indices)))
    }

    // The controller can still describe the released/empty player after a tag edit has already
    // reopened its replacement. Decide Play/Pause against the service's current native player.
    fun togglePlayPause() = queueEdit(PlaybackQueue.Edit.TogglePlayback)

    fun next() = command { it.seekToNextMediaItem() }
    fun previous() = command { it.seekToPrevious() }
    // A committed back swipe has already chosen its destination before animating.
    fun previousTrack() = command { it.seekToPreviousMediaItem() }
    fun seekTo(ms: Long) = command { player ->
        val duration = player.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: Long.MAX_VALUE
        player.seekTo(ms.coerceIn(0, duration))
    }
    fun seekBy(ms: Long) = seekTo((state.value.positionMs + ms).coerceAtLeast(0))
    fun setShuffle(enabled: Boolean) = command { it.shuffleModeEnabled = enabled }
    fun cycleRepeat() = command {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun addNext(track: Track) = queueEdit(PlaybackQueue.Edit.Add(listOf(track), next = true))
    fun enqueue(tracks: List<Track>) = queueEdit(PlaybackQueue.Edit.Add(tracks))
    fun remove(index: Int, displayedState: PlaybackState = state.value) =
        queueEdit(PlaybackQueue.Edit.Remove(index, displayedState.queue))
    fun move(from: Int, to: Int, displayedState: PlaybackState = state.value) =
        queueEdit(PlaybackQueue.Edit.Move(from, to, displayedState.queue))
    fun clearQueue() = queueEdit(PlaybackQueue.Edit.Clear)
    fun playQueueIndex(index: Int, displayedState: PlaybackState = state.value) = onMain {
        queueEdit(PlaybackQueue.Edit.Seek(index, displayedState.queueSource,
            displayedState.queueOrder?.getOrNull(index) ?: index))
    }
    fun setSpeed(value: Float) = onMain {
        if (!value.isFinite()) return@onMain
        val speed = value.coerceIn(.25f, 3f)
        requestParameters(PlaybackParameters(speed, requestedParameters?.parameters?.pitch ?: mutableState.value.pitch))
        mutableState.value = mutableState.value.copy(speed = speed)
        scheduleControls()
    }
    fun setPitch(value: Float) = onMain {
        if (!value.isFinite()) return@onMain
        val pitch = value.coerceIn(.5f, 2f)
        requestParameters(PlaybackParameters(requestedParameters?.parameters?.speed ?: mutableState.value.speed, pitch))
        mutableState.value = mutableState.value.copy(pitch = pitch)
        scheduleControls()
    }
    private fun requestParameters(parameters: PlaybackParameters) {
        val request = ParameterRequest(UUID.randomUUID().toString(), parameters)
        pendingParameters = request
        requestedParameters = request
    }
    fun setVolume(value: Float) = onMain {
        if (!value.isFinite()) return@onMain
        pendingVolume = value.coerceIn(0f, 1f)
        mutableState.value = mutableState.value.copy(volume = requireNotNull(pendingVolume))
        scheduleControls()
    }
    private fun scheduleControls() {
        if (!controlsScheduled) {
            controlsScheduled = true
            handler.postDelayed(flushControls, 60)
        }
    }
    fun setSkipSilence(enabled: Boolean) = onMain {
        pendingSkipSilence = enabled
        scheduleControls()
    }

    fun resetSound() = onMain {
        val pendingOptions = pendingAdvanced?.options
        val heldOptions = requestedAdvanced?.options
        handler.removeCallbacks(flushControls)
        controlsScheduled = false
        pendingParameters = null; pendingVolume = null; pendingSkipSilence = null
        requestedAdvanced = null; pendingAdvanced = null
        val request = ParameterRequest(UUID.randomUUID().toString(), PlaybackParameters.DEFAULT)
        requestedParameters = request
        requestedAdvanced = AdvancedRequest(request.token, AdvancedAudioSettings(), heldOptions)
        mutableState.value = mutableState.value.copy(speed = 1f, pitch = 1f, volume = 1f,
            skipSilence = false, audio = AdvancedAudioSettings())
        custom(PlaybackCommands.SOUND, Bundle().apply {
            putBoolean(PlaybackCommands.RESET_SOUND, true)
            putString(PlaybackCommands.PARAMETER_TOKEN, request.token)
            putString(PlaybackCommands.ADVANCED_TOKEN, request.token)
        }) {
            if (commandError != null && requestedParameters?.token == request.token) requestedParameters = null
            if (commandError != null && requestedAdvanced?.token == request.token) requestedAdvanced = null
        }
        // Sound reset must not discard an output setting whose coalesced send is still pending.
        pendingOptions?.let { requestAdvanced(options = it) }
    }
    fun setSleepTimer(minutes: Int) = custom(PlaybackCommands.SLEEP, Bundle().apply {
        putInt(PlaybackCommands.SLEEP_MINUTES, minutes.coerceIn(0, 1440))
    })
    fun cancelSleepTimer() = setSleepTimer(0)

    fun setAdvancedAudio(value: AdvancedAudioSettings) = onMain {
        requestAdvanced(audio = value.sanitized())
    }
    fun setPlaybackOptions(value: PlaybackOptions) = onMain {
        requestAdvanced(options = value.sanitized())
    }
    private fun requestAdvanced(audio: AdvancedAudioSettings? = null, options: PlaybackOptions? = null) {
        val token = UUID.randomUUID().toString()
        // Send only fields actually edited. An options gesture must not resend stale DSP
        // from before a preset action (or a DSP gesture undo a service-side playback policy).
        pendingAdvanced = AdvancedRequest(token, audio ?: pendingAdvanced?.audio, options ?: pendingAdvanced?.options)
        requestedAdvanced = AdvancedRequest(token, audio ?: requestedAdvanced?.audio, options ?: requestedAdvanced?.options)
        mutableState.value = state.value.copy(audio = audio ?: state.value.audio, options = options ?: state.value.options)
        scheduleControls()
    }
    private fun advancedAction(action: String, value: String = "") = onMain {
        // Preserve command order when a user saves a preset immediately after a slider release.
        if (pendingAdvanced != null) { handler.removeCallbacks(flushControls); flushControls.run() }
        custom(PlaybackCommands.ADVANCED, Bundle().apply {
            putString(PlaybackCommands.ACTION, action); putString(PlaybackCommands.VALUE, value)
        })
    }
    fun saveAudioPreset(name: String) = advancedAction("savePreset", name)
    fun applyAudioPreset(name: String) = advancedAction("applyPreset", name)
    fun deleteAudioPreset(name: String) = advancedAction("deletePreset", name)
    fun bindOutputPreset(name: String?) = advancedAction(if (name == null) "unbindOutput" else "bindOutput")
    fun setLoopA() = advancedAction("loopA")
    fun setLoopB() = advancedAction("loopB")
    fun clearLoop() = advancedAction("clearLoop")
    fun addBookmark(name: String) = advancedAction("addBookmark", name)
    fun playBookmark(id: String) = advancedAction("playBookmark", id)
    fun deleteBookmark(id: String) = advancedAction("deleteBookmark", id)

    /** Completes only after any decoder holding this source has released its file descriptor. */
    suspend fun prepareForTagEdit(track: Track): String {
        val token = UUID.randomUUID().toString()
        try {
            acknowledgedEdit(PlaybackQueue.Edit.BeginTagEdit(token, track.uri))
            return token
        } catch (failure: Exception) {
            // Cancellation can arrive after the service acquired the source but before its
            // acknowledgement reached this coroutine. Only our own lease may be released.
            withContext(NonCancellable) {
                runCatching { acknowledgedEdit(PlaybackQueue.Edit.CompleteTagEdit(token, null)) }
            }
            throw failure
        }
    }

    /** Call in finally, including canceled/failed writes. Reopens a released source paused. */
    suspend fun completeTagEdit(token: String, updated: Track?) =
        acknowledgedEdit(PlaybackQueue.Edit.CompleteTagEdit(token, updated))

    /** Deletion releases every decoder, including URI aliases and look-ahead sources. */
    suspend fun prepareForDeletion(track: Track, token: String = UUID.randomUUID().toString()): String {
        try {
            acknowledgedEdit(PlaybackQueue.Edit.BeginDeletion(token, track.uri))
            return token
        } catch (failure: Exception) {
            withContext(NonCancellable) { runCatching { completeDeletion(token, emptySet()) } }
            throw failure
        }
    }

    suspend fun completeDeletion(token: String, deletedUris: Set<String>) =
        acknowledgedEdit(PlaybackQueue.Edit.CompleteDeletion(token, deletedUris))

    internal suspend fun capturePlayback(): Pair<QueueBackup<Track>, TransportBackup> {
        val capture = PlaybackQueue.Edit.CapturePlayback()
        acknowledgedEdit(capture)
        return capture.result.await()
    }

    internal suspend fun restorePlayback(queue: QueueBackup<Track>?, transport: TransportBackup?) =
        acknowledgedEdit(PlaybackQueue.Edit.RestorePlayback(queue, transport))

    private suspend fun acknowledgedEdit(edit: PlaybackQueue.Edit) = withContext(Dispatchers.Main.immediate) {
        val backup = edit is PlaybackQueue.Edit.CapturePlayback || edit is PlaybackQueue.Edit.RestorePlayback
        if (backup && controlsScheduled) {
            handler.removeCallbacks(flushControls)
            flushControls.run()
        }
        withTimeout(10_000) {
            // A short-lived controller allows cleanup to finish even if the activity's normal
            // controller is released while a document-provider write is being canceled.
            val future = MediaController.Builder(appContext, sessionToken).buildAsync()
            val token = PlaybackQueue.offer(edit)
            try {
                val connected = await(future)
                if (backup || edit is PlaybackQueue.Edit.BeginDeletion || edit is PlaybackQueue.Edit.CompleteDeletion) {
                    // Session connection precedes the saved-queue read. Never capture or
                    // change an incomplete queue while that snapshot is in flight.
                    while (!connected.sessionExtras.getBoolean("restoreComplete", false)) kotlinx.coroutines.delay(10)
                }
                val result = await(connected.sendCustomCommand(SessionCommand(PlaybackCommands.QUEUE, Bundle.EMPTY),
                    Bundle().apply { putString(PlaybackCommands.QUEUE_TOKEN, token) }))
                check(result.resultCode == SessionResult.RESULT_SUCCESS) {
                    if (backup) "Could not transfer playback while the queue is busy."
                    else "Could not safely release or refresh the audio source."
                }
            } finally {
                PlaybackQueue.discard(token)
                MediaController.releaseFuture(future)
            }
        }
    }

    private suspend fun <T> await(future: ListenableFuture<T>): T = suspendCancellableCoroutine { continuation ->
        future.addListener({
            runCatching { future.get() }.fold(continuation::resume, continuation::resumeWithException)
        }, ContextCompat.getMainExecutor(appContext))
        continuation.invokeOnCancellation { future.cancel(false) }
    }

    private fun queueEdit(edit: PlaybackQueue.Edit) = onMain {
        if (released) return@onMain
        val token = PlaybackQueue.offer(edit)
        queueTokens.add(token)
        commandError = null
        if (edit is PlaybackQueue.Edit.Play) {
            loadingToken = token
            selection = edit
            mutableState.value = mutableState.value.copy(currentTrack = edit.tracks[edit.index],
                queue = edit.tracks, index = edit.index, isLoading = true, error = null, playWhenReady = true, retryablePlaybackError = false,
                queueSource = edit.tracks, queueOrder = null,
                positionMs = 0, durationMs = edit.tracks[edit.index].durationMs, isPlaying = false, shuffle = false)
        }
        custom(PlaybackCommands.QUEUE, Bundle().apply { putString(PlaybackCommands.QUEUE_TOKEN, token) }) {
            PlaybackQueue.discard(token)
            queueTokens.remove(token)
            if (loadingToken == token) { loadingToken = null; selection = null }
            publish()
        }
    }

    private fun custom(action: String, arguments: Bundle, completed: () -> Unit = {}) = command { player ->
        val future = player.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), arguments)
        future.addListener({
            runCatching { future.get() }.onSuccess { result ->
                if (result.resultCode != SessionResult.RESULT_SUCCESS) {
                    DebugLog.event("Controller", "Command rejected; action=$action; code=${result.resultCode}")
                    commandError = when {
                        action == PlaybackCommands.QUEUE && result.resultCode == SessionError.ERROR_INVALID_STATE ->
                            "The queue changed. Try that action again."
                        action == PlaybackCommands.QUEUE -> "Could not update the playback queue. Try selecting the track again."
                        else -> "This playback setting is unavailable."
                    }
                } else commandError = null
            }.onFailure { failure ->
                DebugLog.event("Controller", "Command failed; action=$action", failure)
                commandError = failure.message ?: "Playback action failed."
            }
            completed()
            publish()
        }, ContextCompat.getMainExecutor(appContext))
    }

    private fun command(block: (MediaController) -> Unit) = onMain {
        if (released) return@onMain
        val current = controller
        if (current == null) { pending.addLast(block); connect() }
        else { execute(current, block); publish() }
    }

    private fun execute(player: MediaController, block: (MediaController) -> Unit) {
        runCatching { block(player) }.onFailure { failure ->
            DebugLog.event("Controller", "Playback action failed", failure)
            commandError = failure.message ?: "Playback action failed."
            queueTokens.forEach(PlaybackQueue::discard)
            queueTokens.clear()
            loadingToken = null
            selection = null
            mutableState.value = mutableState.value.copy(isLoading = false, error = commandError, retryablePlaybackError = false)
        }
    }

    private fun publish() {
        val player = controller ?: return
        val snapshot = PlaybackQueue.snapshot.value
        val tracks = selection?.tracks ?: snapshot.tracks
        val index = selection?.index ?: snapshot.index
        val current = tracks.getOrNull(index)
        val extras = player.sessionExtras
        // A command can be accepted before its native audio update runs. Retain the latest
        // requested pair until the service acknowledges that exact request, not an older value.
        if (requestedParameters?.token == extras.getString(PlaybackCommands.PARAMETER_TOKEN)) requestedParameters = null
        if (requestedAdvanced?.token == extras.getString(PlaybackCommands.ADVANCED_TOKEN)) requestedAdvanced = null
        val advancedAudio = requestedAdvanced?.audio ?: AdvancedAudioSettings.deserialize(extras.getString(PlaybackCommands.AUDIO))
        val playbackOptions = requestedAdvanced?.options ?: PlaybackOptions.deserialize(extras.getString(PlaybackCommands.OPTIONS))
        val parameters = requestedParameters?.parameters ?: PlaybackParameters(
            extras.getFloat(PlaybackCommands.SPEED, player.playbackParameters.speed),
            extras.getFloat(PlaybackCommands.PITCH, player.playbackParameters.pitch))
        mutableState.value = PlaybackState(
            currentTrack = current, queue = tracks, index = index,
            isLoading = current != null && (loadingToken != null || player.playbackState == Player.STATE_BUFFERING),
            queueSource = selection?.tracks ?: snapshot.source, queueOrder = if (selection == null) snapshot.order else null,
            isPlaying = loadingToken == null && player.isPlaying,
            playWhenReady = selection != null || (player.playWhenReady &&
                player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED),
            positionMs = if (loadingToken != null) 0 else displayedPosition(player),
            durationMs = if (loadingToken != null) current?.durationMs ?: 0 else validDuration(player.duration, current),
            shuffle = selection == null && snapshot.shuffle,
            repeatMode = snapshot.repeatMode, speed = parameters.speed,
            pitch = parameters.pitch, volume = pendingVolume ?: player.volume,
            sleepEndTimeMs = extras.getLong("sleepEndTimeMs").takeIf { it > 0 },
            sleepFinishingTrack = extras.getBoolean("sleepFinishingTrack"),
            error = commandError ?: player.playerError?.let {
                "${it.errorCodeName}: ${it.message ?: "Unable to play this file."}"
            },
            retryablePlaybackError = commandError == null && player.playerError != null,
            connected = true, skipSilence = extras.getBoolean("skipSilence"),
            parameterChanges = extras.getInt("parameterChanges"), engineRecoveries = extras.getInt("engineRecoveries"),
            audioUnderruns = extras.getInt("audioUnderruns"),
            audio = advancedAudio, options = playbackOptions, audioPath = PlaybackTelemetry.audioPath.value,
            loop = extras.getString("loopTrack")?.let { LoopRegion(it, extras.getLong("loopA"), extras.getLong("loopB", -1).takeIf { b -> b >= 0 }) },
            bookmarks = runCatching {
                val values = JSONArray(extras.getString("bookmarks", "[]"))
                List(values.length().coerceAtMost(2_000)) { i -> values.getJSONObject(i).let {
                    PlaybackBookmark(it.getString("id"), it.getString("track"), it.getString("title"), it.getLong("position"))
                } }
            }.getOrDefault(emptyList()),
            presets = extras.getStringArrayList("presets") ?: emptyList(), outputProfile = extras.getString("outputProfile"),
        )
    }

    private fun validDuration(duration: Long, track: Track?): Long =
        if (duration == C.TIME_UNSET || duration < 0) track?.durationMs?.coerceAtLeast(0) ?: 0 else duration

    private fun displayedPosition(player: MediaController): Long {
        val queue = PlaybackQueue.snapshot.value
        val native = PlaybackClock.sample.value
        if (native != null && native.source === queue.source &&
            native.sourceIndex == (queue.order?.getOrNull(queue.index) ?: queue.index)) return native.positionMs
        return player.sessionExtras.getLong("tagEditPositionMs", player.currentPosition).coerceAtLeast(0)
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }
}

/** An idle player may retain playWhenReady after an error; Play should retry immediately. */
internal fun togglePlayback(player: Player) {
    if (player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE) {
        player.pause()
    } else if (player.mediaItemCount > 0) {
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }
}
