package com.lunaplayer.app.playback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioOptionsPersistenceTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun clear() { context.getSharedPreferences("luna_audio_presets", Context.MODE_PRIVATE).edit().clear().commit() }

    @Test fun savedOutputAndTransportPoliciesSurviveRecreationWithoutClobberingDsp() {
        val dsp = AdvancedAudioSettings(preampDb = -5f, graphicEnabled = true, bassDb = 3f,
            parametricEnabled = true, parametricBands = listOf(ParametricBand(id = "voice", frequencyHz = 2800f, gainDb = -4f)))
        val options = PlaybackOptions(autoCrossfade = AutoCrossfade.AlbumBoundary, crossfadeMs = 4200,
            manualCrossfadeMs = 500, gapMs = 200, seekJumpSeconds = 30, resumeBluetooth = true,
            duckBehavior = DuckBehavior.Pause, outputFloat = false, outputSampleRate = 96_000,
            bufferMs = 120, silenceThresholdDb = -65f, silenceMinMs = 400, silencePaddingMs = 75)
        val original = AudioPresetStore(context)
        original.bind("22:USB DAC", dsp, options)
        original.bind("8:Bluetooth headphones", AdvancedAudioSettings(preampDb = -2f), PlaybackOptions())
        original.save(" Studio ", dsp)
        val restored = AudioPresetStore(context)
        assertEquals(dsp.sanitized() to options.sanitized(), restored.profile("22:USB DAC"))
        assertEquals(dsp.sanitized(), restored.load("Studio"))
        restored.unbind("22:USB DAC")
        assertNull(restored.profile("22:USB DAC"))
        assertNotNull(restored.profile("8:Bluetooth headphones"))
        assertNotNull(restored.load("Studio"))
    }

    @Test fun invalidFieldsDoNotResetUnrelatedPlaybackChoices() {
        val parsed = PlaybackOptions.deserialize("""{"autoCrossfade":"Shuffle","crossfadeMs":3200,"duckBehavior":"invalid","outputSampleRate":44100}""")
        assertEquals(AutoCrossfade.Shuffle, parsed.autoCrossfade)
        assertEquals(3200, parsed.crossfadeMs)
        assertEquals(44_100, parsed.outputSampleRate)
        assertEquals(DuckBehavior.LowerVolume, parsed.duckBehavior)
        assertTrue(parsed.outputFloat)
        assertEquals(PlaybackOptions().silenceMinMs, parsed.silenceMinMs)
        assertEquals(parsed, PlaybackOptions.deserialize(parsed.serialize()))
        assertEquals(PlaybackOptions(), PlaybackOptions.deserialize("[broken"))
        assertEquals(PlaybackOptions(), PlaybackOptions.deserialize(null))
    }

    @Test fun unsafePersistedValuesCannotReachBufferAllocationOrInvalidSilenceWindows() {
        val corrupted = JSONObject().put("crossfadeMs", Int.MAX_VALUE).put("bufferMs", Int.MIN_VALUE)
            .put("previousRestartMs", Int.MAX_VALUE)
            .put("outputSampleRate", 12345).put("duckVolume", "NaN").put("silenceThresholdDb", "Infinity")
            .put("silenceMinMs", 50).put("silencePaddingMs", 200).toString()
        val options = PlaybackOptions.deserialize(corrupted)
        assertEquals(15_000, options.crossfadeMs)
        assertEquals(30_000, options.previousRestartMs)
        assertEquals(60, options.bufferMs)
        assertEquals(0, options.outputSampleRate)
        assertEquals(.2f, options.duckVolume, 0f)
        assertEquals(-50f, options.silenceThresholdDb, 0f)
        assertTrue("Stored padding must match the achievable silence window", options.silencePaddingMs * 2 <= options.silenceMinMs)
        assertEquals(options, PlaybackOptions.deserialize(options.serialize()))
    }

    @Test fun previousRestartPolicyDefaultsOnAndKeepsExactThresholdBoundary() {
        val options = PlaybackOptions()
        assertTrue(options.previousRestartsTrack)
        assertFalse(options.shouldRestartOnPrevious(-1))
        assertFalse(options.shouldRestartOnPrevious(2_999))
        assertFalse(options.shouldRestartOnPrevious(3_000))
        assertTrue(options.shouldRestartOnPrevious(3_001))
        val changed = options.copy(previousRestartMs = 7_500)
        assertFalse(changed.shouldRestartOnPrevious(7_500))
        assertTrue(changed.shouldRestartOnPrevious(7_501))
        assertFalse(changed.copy(previousRestartsTrack = false).shouldRestartOnPrevious(Long.MAX_VALUE))
        assertFalse(options.outputDiffers(changed.copy(previousRestartsTrack = false)))
    }

    @Test fun previousRestartSwitchKeepsThresholdAcrossSerializationAndOutputProfiles() {
        val options = PlaybackOptions(previousRestartsTrack = false, previousRestartMs = 12_500)
        assertEquals(options, PlaybackOptions.deserialize(options.serialize()))
        val store = AudioPresetStore(context)
        store.bind("22:USB DAC", AdvancedAudioSettings(), options)
        val restored = requireNotNull(AudioPresetStore(context).profile("22:USB DAC")).second
        assertFalse(restored.previousRestartsTrack)
        assertEquals(12_500, restored.previousRestartMs)
        assertTrue(restored.copy(previousRestartsTrack = true).shouldRestartOnPrevious(12_501))
    }

    @Test fun outputRebuildDecisionSeparatesLivePolicyChangesFromPcmConfiguration() {
        val original = PlaybackOptions()
        assertFalse(original.outputDiffers(original.copy(autoCrossfade = AutoCrossfade.Always,
            crossfadeMs = 9000, duckVolume = .1f, seekJumpSeconds = 30)))
        for (changed in listOf(original.copy(outputSampleRate = 96_000), original.copy(outputFloat = false),
            original.copy(bufferMs = 90), original.copy(silenceThresholdDb = -70f),
            original.copy(silenceMinMs = 500), original.copy(silencePaddingMs = 50),
            original.copy(preferSoftwareDecoder = true))) assertTrue(original.outputDiffers(changed))
    }

    @Test fun fullPresetStoreStillAllowsUpdatingExistingNamesAndDeletingOnlyThatPreset() {
        val preferences = context.getSharedPreferences("luna_audio_presets", Context.MODE_PRIVATE)
        val initial = AdvancedAudioSettings().serialize()
        preferences.edit().apply { repeat(128) { putString("preset:Preset $it", initial) } }.commit()
        val store = AudioPresetStore(context)
        val changed = AdvancedAudioSettings(preampDb = -8f)
        store.save("Preset 2", changed)
        assertEquals(changed.sanitized(), AudioPresetStore(context).load("Preset 2"))
        assertThrows(IllegalArgumentException::class.java) { store.save("One too many", changed) }
        assertThrows(IllegalArgumentException::class.java) { store.save("  ", changed) }
        store.delete("Preset 2")
        store.save("New space", changed)
        assertEquals(128, store.names().size)
        assertNull(store.load("Preset 2"))
        assertNotNull(store.load("Preset 20"))
    }

    @Test fun bookmarkIdentityTrackIsolationAndSortSurviveStoreRecreation() {
        val store = AudioPresetStore(context)
        store.addBookmark("track:A", " Late solo ", 60_000)
        store.addBookmark("track:B", "Same title", 10_000)
        store.addBookmark("track:A", "Opening", -1)
        val restored = AudioPresetStore(context)
        val first = restored.bookmarks("track:A")
        assertEquals(listOf(0L, 60_000L), first.map { it.positionMs })
        assertEquals("Late solo", first.last().title)
        assertEquals(2, first.map { it.id }.distinct().size)
        assertEquals(first.last(), restored.bookmark(first.last().id))
        restored.deleteBookmark(first.first().id)
        assertEquals(listOf(first.last()), AudioPresetStore(context).bookmarks("track:A"))
        assertEquals(1, restored.bookmarks("track:B").size)
    }

    @Test fun damagedProfileAndBookmarkRecordsDoNotPreventLoadingHealthyPresets() {
        val preferences = context.getSharedPreferences("luna_audio_presets", Context.MODE_PRIVATE)
        val store = AudioPresetStore(context)
        store.save("Healthy", AdvancedAudioSettings(preampDb = -3f))
        preferences.edit().putString("route:broken", "not JSON").putString("bookmarks", "{broken").commit()
        assertNull(store.profile("broken"))
        assertEquals(emptyList<PlaybackBookmark>(), store.bookmarks("track:A"))
        assertEquals(-3f, requireNotNull(store.load("Healthy")).preampDb, 0f)
    }
}
