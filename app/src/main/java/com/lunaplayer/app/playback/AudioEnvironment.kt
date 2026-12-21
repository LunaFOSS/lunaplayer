package com.lunaplayer.app.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler

/** One focus owner for both crossfade decks. All policy callbacks run on the playback looper. */
internal class AudioEnvironment(
    private val context: Context,
    private val handler: Handler,
    private val options: () -> PlaybackOptions,
    private val isPlaying: () -> Boolean,
    private val pause: () -> Unit,
    private val resume: () -> Unit,
    private val duck: (Float) -> Unit,
    private val devicesChanged: () -> Unit,
) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var granted = false
    private var focusRequestActive = false
    private var resumePending = false
    private var userPausePending = false
    private var knownDevices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toSet()
    private var closed = false
    private var deviceResumeGeneration = 0L
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (!closed && focusRequestActive && options().audioFocus) when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                granted = true; duck(1f)
                val shouldResume = resumePending && !userPausePending && options().resumeAfterFocus
                resumePending = false
                if (shouldResume && !isPlaying()) resume()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                cancelDeviceResume()
                if (options().duckBehavior == DuckBehavior.LowerVolume) duck(options().duckVolume)
                else {
                    resumePending = resumePending || (isPlaying() && !userPausePending)
                    duck(1f); pause()
                    // The native pause cancels an in-flight user fade, so its completion callback
                    // will no longer release focus for us.
                    if (userPausePending) abandon()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                cancelDeviceResume()
                granted = false; resumePending = resumePending || (isPlaying() && !userPausePending); duck(1f); pause()
                if (userPausePending) abandon()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                cancelDeviceResume()
                focusRequestActive = false
                granted = false; resumePending = false; duck(1f); pause()
            }
        }
    }
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(focusListener, handler).build()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!closed && intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                cancelDeviceResume()
                userPausePending = true
                resumePending = false; duck(1f); pause(); abandon()
            }
        }
    }
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (closed) return
            val added = addedDevices.filter { it.isSink && it.id !in knownDevices }
            knownDevices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toSet()
            devicesChanged()
            val eligibleIds = added.filter(::canResumeForDevice).map { it.id }.toSet()
            if (eligibleIds.isNotEmpty()) {
                val generation = ++deviceResumeGeneration
                handler.postDelayed({
                    if (!closed && generation == deviceResumeGeneration && !isPlaying() &&
                        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                            it.id in eligibleIds && canResumeForDevice(it)
                        }) {
                        resumePending = false
                        resume()
                    }
                }, 600)
            }
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (closed) return
            cancelDeviceResume()
            knownDevices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.id }.toSet()
            devicesChanged()
        }
    }

    private fun canResumeForDevice(device: AudioDeviceInfo): Boolean = when (device.type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> options().resumeHeadset
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> options().resumeBluetooth
        else -> false
    }

    private fun cancelDeviceResume() { deviceResumeGeneration++ }

    init {
        androidx.core.content.ContextCompat.registerReceiver(context, noisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), null, handler,
            androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        manager.registerAudioDeviceCallback(deviceCallback, handler)
    }

    fun requestPlayback(): Boolean {
        if (closed) return false
        cancelDeviceResume()
        resumePending = false
        userPausePending = false
        if (!options().audioFocus) return true
        if (granted) return true
        granted = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        focusRequestActive = granted
        return granted
    }
    /** Cancel resume immediately, but retain focus while a user/sleep fade is still audible. */
    fun userPaused() {
        userPausePending = true
        resumePending = false
        cancelDeviceResume()
        if (!isPlaying()) abandon()
    }
    /** Call after the native user/sleep pause or terminal end, never for a transient focus pause. */
    fun userPauseCompleted() { userPausePending = true; abandon() }
    fun policyChanged() {
        cancelDeviceResume()
        if (!options().audioFocus) abandon()
        else if (isPlaying() && !userPausePending && !requestPlayback()) pause()
    }
    fun abandon() {
        cancelDeviceResume()
        val hadRequest = focusRequestActive
        focusRequestActive = false
        granted = false
        resumePending = false
        if (hadRequest) manager.abandonAudioFocusRequest(request)
        duck(1f)
    }
    fun close() {
        closed = true
        abandon()
        manager.unregisterAudioDeviceCallback(deviceCallback)
        runCatching { context.unregisterReceiver(noisy) }
    }
}

internal fun AudioDeviceInfo.routeKey(): String = "$type:${productName.toString().take(120)}"
internal fun AudioDeviceInfo.routeLabel(): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headphones"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth · $productName"
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB · $productName"
    AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI · $productName"
    else -> productName.toString().ifBlank { "Android output" }
}
