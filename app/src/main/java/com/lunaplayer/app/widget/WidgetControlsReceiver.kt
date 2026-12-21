package com.lunaplayer.app.widget

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.lunaplayer.app.debug.DebugLog
import com.lunaplayer.app.playback.PlaybackService
import com.lunaplayer.app.playback.PlaybackCommands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Explicit immutable widget intents control the service without opening an activity. */
@androidx.annotation.OptIn(UnstableApi::class)
class WidgetControlsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action?.takeIf { it in ACTIONS } ?: return
        val pending = goAsync()
        val app = context.applicationContext
        scope.launch {
            var future: ListenableFuture<MediaController>? = null
            try {
                withTimeout(7_000) {
                    // Share the connection, but apply toggles against the service's current
                    // state. A controller's optimistic state can be replaced by old events.
                    future = acquireController(app)
                    val controller = requireNotNull(future).await(app)
                    // A cold session connects before a potentially large saved queue is restored.
                    while (controller.currentMediaItem == null && !controller.sessionExtras.getBoolean("restoreComplete")) delay(40)
                    // Extras can announce restore completion before the controller receives
                    // current-item metadata. Only the service decides whether a track exists.
                    val result = controller.sendCustomCommand(
                        SessionCommand(PlaybackCommands.WIDGET, Bundle.EMPTY),
                        Bundle().apply { putString(PlaybackCommands.ACTION, action) }).await(app)
                    when (result.resultCode) {
                        SessionResult.RESULT_SUCCESS -> Unit
                        SessionError.ERROR_INVALID_STATE -> Toast.makeText(app,
                            "Open Luna Player and choose a track.", Toast.LENGTH_SHORT).show()
                        else -> error("Widget command rejected: ${result.resultCode}")
                    }
                }
            } catch (failure: Exception) {
                DebugLog.event("Widgets", "Widget control failed", failure)
                Toast.makeText(app, "Could not control playback. Open Luna Player.", Toast.LENGTH_SHORT).show()
            } finally {
                try { future?.let(::releaseController) }
                finally { pending.finish() }
            }
        }
    }

    private suspend fun <T> ListenableFuture<T>.await(context: Context): T = suspendCancellableCoroutine { continuation ->
        addListener({
            if (continuation.isActive) try { continuation.resume(get()) }
            catch (failure: Exception) { continuation.resumeWithException(failure) }
        }, ContextCompat.getMainExecutor(context))
        // In-flight broadcasts share this future; the last user owns its release.
    }

    companion object {
        const val PLAY_PAUSE = "com.lunaplayer.widget.PLAY_PAUSE"
        const val PREVIOUS = "com.lunaplayer.widget.PREVIOUS"
        const val NEXT = "com.lunaplayer.widget.NEXT"
        const val SHUFFLE = "com.lunaplayer.widget.SHUFFLE"
        const val REPEAT = "com.lunaplayer.widget.REPEAT"
        private val ACTIONS = setOf(PLAY_PAUSE, PREVIOUS, NEXT, SHUFFLE, REPEAT)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var sharedController: ListenableFuture<MediaController>? = null
        private var controllerUsers = 0

        // Accessed only from the main-dispatcher receiver coroutines. No permanent binding.
        private fun acquireController(context: Context): ListenableFuture<MediaController> {
            val future = sharedController ?: MediaController.Builder(context,
                SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync().also { sharedController = it }
            controllerUsers++
            return future
        }

        private fun releaseController(future: ListenableFuture<MediaController>) {
            if (future !== sharedController) return
            if (--controllerUsers == 0) {
                sharedController = null
                MediaController.releaseFuture(future)
            }
        }

        internal fun pendingIntent(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(context, 0,
            Intent(context, WidgetControlsReceiver::class.java).setAction(action).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        internal fun perform(player: Player, action: String): Boolean {
            when (action) {
                PLAY_PAUSE -> if (player.playWhenReady) player.pause() else {
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                    player.play()
                }
                PREVIOUS -> player.seekToPrevious()
                NEXT -> player.seekToNext()
                SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                REPEAT -> player.repeatMode = when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                else -> return false
            }
            return true
        }
    }
}
