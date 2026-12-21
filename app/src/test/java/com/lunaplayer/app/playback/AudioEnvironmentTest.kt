package com.lunaplayer.app.playback

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class AudioEnvironmentTest {
    @Test fun duckingKeepsPlaybackRunningAndRestoresGainWithoutRestarting() {
        Fixture(PlaybackOptions(duckVolume = .17f)).use { f ->
            f.start()
            f.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            assertTrue(f.playing)
            assertEquals(listOf(.17f), f.gains)
            assertEquals(0, f.pauses)
            f.focus(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals(1f, f.gains.last(), 0f)
            assertEquals(0, f.resumes)
        }
    }

    @Test fun repeatedTransientLossRetainsOneResumeIntent() {
        Fixture(PlaybackOptions(duckBehavior = DuckBehavior.Pause)).use { f ->
            f.start()
            f.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            assertFalse(f.playing)
            f.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            f.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            f.focus(AudioManager.AUDIOFOCUS_GAIN)
            assertTrue("Policy pauses must not erase the original playing intent", f.playing)
            assertEquals(1, f.resumes)
            f.focus(AudioManager.AUDIOFOCUS_GAIN)
            assertEquals(1, f.resumes)
            assertNotSame("Transient focus loss must retain the request needed for automatic resume",
                f.managerShadow.lastAudioFocusRequest.audioFocusRequest, f.managerShadow.lastAbandonedAudioFocusRequest)
        }
    }

    @Test fun userFadeRetainsFocusUntilPauseCompletesThenNextPlayRequestsAgain() {
        Fixture().use { f ->
            f.start()
            val originalRequest = f.managerShadow.lastAudioFocusRequest
            f.environment.userPaused()
            assertNotSame(originalRequest.audioFocusRequest, f.managerShadow.lastAbandonedAudioFocusRequest)
            f.playing = false // The service has now completed the fade and paused its native deck.
            f.environment.userPauseCompleted()
            assertSame(originalRequest.audioFocusRequest, f.managerShadow.lastAbandonedAudioFocusRequest)
            f.focus(AudioManager.AUDIOFOCUS_GAIN) // A queued callback from the abandoned request.
            assertFalse(f.playing)
            assertEquals(0, f.resumes)
            assertTrue(f.environment.requestPlayback())
            assertNotSame("A stale gain must not suppress the next Android focus request",
                originalRequest, f.managerShadow.lastAudioFocusRequest)
        }
    }

    @Test fun transientInterruptionDuringUserFadeCannotRecreateResumeIntent() {
        for (loss in listOf(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)) {
            Fixture(PlaybackOptions(duckBehavior = DuckBehavior.Pause)).use { f ->
                f.start()
                f.environment.userPaused()
                f.focus(loss)
                assertFalse(f.playing)
                // The focus pause cancels the fade; no userPauseCompleted callback follows.
                assertSame(f.managerShadow.lastAudioFocusRequest.audioFocusRequest,
                    f.managerShadow.lastAbandonedAudioFocusRequest)
                f.focus(AudioManager.AUDIOFOCUS_GAIN)
                assertEquals(0, f.resumes)
                assertFalse(f.playing)
            }
        }
    }

    @Test fun explicitPauseWhileInterruptedAndNoisyPauseBothReleaseAndroidFocus() {
        for (noisy in listOf(false, true)) {
            Fixture().use { f ->
                f.start()
                if (noisy) f.noisy() else {
                    f.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                    f.environment.userPaused()
                }
                assertFalse(f.playing)
                assertSame(f.managerShadow.lastAudioFocusRequest.audioFocusRequest,
                    f.managerShadow.lastAbandonedAudioFocusRequest)
                f.focus(AudioManager.AUDIOFOCUS_GAIN)
                assertEquals(0, f.resumes)
            }
        }
    }

    @Test fun explicitPauseNoisyAndPermanentLossCancelFocusResume() {
        for (cancel in listOf("user", "noisy", "permanent", "preference")) {
            Fixture().use { f ->
                f.start()
                f.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                when (cancel) {
                    "user" -> f.environment.userPaused()
                    "noisy" -> f.noisy()
                    "permanent" -> f.focus(AudioManager.AUDIOFOCUS_LOSS)
                    "preference" -> f.options = f.options.copy(resumeAfterFocus = false)
                }
                f.focus(AudioManager.AUDIOFOCUS_GAIN)
                assertFalse("$cancel must cancel automatic focus resume", f.playing)
                assertEquals(0, f.resumes)
            }
        }
    }

    @Test fun focusLossWhileAlreadyPausedNeverCreatesResumeIntent() {
        Fixture().use { f ->
            assertTrue(f.environment.requestPlayback())
            f.focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            f.focus(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse(f.playing)
            assertEquals(0, f.resumes)
        }
    }

    @Test fun deniedFocusCanBeRetriedWithoutStartingPlaybackAndDisabledFocusDoesNotRequest() {
        Fixture().use { f ->
            f.managerShadow.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            assertFalse(f.environment.requestPlayback())
            assertFalse(f.playing)
            f.managerShadow.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            assertTrue(f.environment.requestPlayback())
            assertEquals(0, f.resumes)
            f.options = f.options.copy(audioFocus = false)
            f.environment.policyChanged()
            val previous = f.managerShadow.lastAudioFocusRequest
            f.managerShadow.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            assertTrue(f.environment.requestPlayback())
            assertSame(previous, f.managerShadow.lastAudioFocusRequest)
        }
    }

    @Test fun initialDeviceEnumerationDoesNotResumeButANewEligibleConnectionDoes() {
        val initial = outputDevice(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, 11)
        Fixture(PlaybackOptions(resumeHeadset = true), listOf(initial)).use { f ->
            f.advance(1000)
            assertEquals(0, f.resumes)
            assertFalse(f.playing)
            val added = outputDevice(AudioDeviceInfo.TYPE_USB_HEADSET, 12)
            f.managerShadow.addOutputDevice(added, true)
            f.advance(599)
            assertEquals(0, f.resumes)
            f.advance(1)
            assertEquals(1, f.resumes)
            assertTrue(f.playing)
        }
    }

    @Test fun delayedHeadsetResumeIsCanceledByUserPauseNoisyRemovalOrPolicyChange() {
        for (cancel in listOf("user", "noisy", "removed", "preference")) {
            Fixture(PlaybackOptions(resumeHeadset = true)).use { f ->
                val added = outputDevice(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, 21)
                f.managerShadow.addOutputDevice(added, true)
                f.advance(300)
                when (cancel) {
                    "user" -> f.environment.userPaused()
                    "noisy" -> f.noisy()
                    "removed" -> f.managerShadow.removeOutputDevice(added, true)
                    "preference" -> {
                        f.options = f.options.copy(resumeHeadset = false)
                        f.environment.policyChanged()
                    }
                }
                f.advance(600)
                assertEquals("$cancel must invalidate the delayed device resume", 0, f.resumes)
                assertFalse(f.playing)
            }
        }
    }

    @Test fun bluetoothAndHeadsetPoliciesAreIndependentAndClosingCancelsQueuedResume() {
        Fixture(PlaybackOptions(resumeHeadset = true, resumeBluetooth = false)).use { f ->
            f.managerShadow.addOutputDevice(outputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 31), true)
            f.advance(1000)
            assertEquals(0, f.resumes)
            f.managerShadow.addOutputDevice(outputDevice(AudioDeviceInfo.TYPE_WIRED_HEADSET, 32), true)
            f.advance(100)
            f.close()
            f.advance(1000)
            assertEquals(0, f.resumes)
        }
    }

    private class Fixture(
        var options: PlaybackOptions = PlaybackOptions(),
        initialDevices: List<AudioDeviceInfo> = emptyList(),
    ) : AutoCloseable {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val manager = context.getSystemService(AudioManager::class.java)
        val managerShadow = shadowOf(manager)
        var playing = false
        var pauses = 0
        var resumes = 0
        val gains = mutableListOf<Float>()
        private var closed = false
        init {
            managerShadow.setOutputDevices(initialDevices)
            managerShadow.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        }
        val environment = AudioEnvironment(context, Handler(Looper.getMainLooper()), { options }, { playing },
            { pauses++; playing = false }, { resumes++; playing = true }, gains::add, {})

        fun start() { assertTrue(environment.requestPlayback()); playing = true; gains.clear() }
        fun focus(change: Int) { managerShadow.lastAudioFocusRequest.listener.onAudioFocusChange(change) }
        fun advance(ms: Long) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
        fun noisy() { context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); advance(0) }
        override fun close() { if (!closed) { closed = true; environment.close() } }
    }

    private fun outputDevice(type: Int, id: Int): AudioDeviceInfo {
        val device = AudioDeviceInfoBuilder.newBuilder().setType(type).build()
        // Robolectric's builder gives every port id 0; distinct physical connections need ids.
        val port = ReflectionHelpers.getField<Any>(device, "mPort")
        val handle = ReflectionHelpers.getField<Any>(port, "mHandle")
        ReflectionHelpers.setField(handle, "mId", id)
        ReflectionHelpers.setField(port, "mRole", 2) // AudioPort.ROLE_SINK, hidden Android API.
        assertTrue(device.isSink)
        return device
    }
}
