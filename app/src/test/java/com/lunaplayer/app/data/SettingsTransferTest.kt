package com.lunaplayer.app.data

import com.lunaplayer.app.playback.AdvancedAudioSettings
import com.lunaplayer.app.playback.AudioPresetCodec
import com.lunaplayer.app.playback.ParametricBand
import com.lunaplayer.app.playback.PlaybackOptions
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTransferTest {
    private val original = PlayerSettings(
        AppSettings(theme = "dark", scanRules = ScanRules(includedFolders = listOf("/private/music")),
            appearance = AppearancePreferences(uiScale = 1.15f, textScale = 1.2f, accent = "mint",
                landscapePlayer = PlayerAppearance(titleAlignment = "start", artworkScale = .73f)),
            minimumDurationSeconds = 20, libraryViews = mapOf("Tracks" to "grid"),
            libraryPresentation = mapOf("Tracks" to LibraryPresentation(sort = "album", tapAction = LibraryTapAction.ENQUEUE))),
        AdvancedAudioSettings(preampDb = -2.5f, graphicBandCount = 5, graphicGainsDb = listOf(0f, .5f, -2f, 4f, 1f),
            parametricBands = listOf(ParametricBand("example", q = .872f))),
        PlaybackOptions(stopAfterCurrent = true, previousRestartMs = 5500, resumeBluetooth = true),
        skipSilence = true, recordingLog = true,
    )
    private val target = PlayerSettings(AppSettings(), AdvancedAudioSettings(), PlaybackOptions(), false)

    private fun preferenceFile(selected: Set<String>): String {
        val values = SettingsTransfer.rows(original).filter { it.id in selected }.associate { it.id to it.current }
        return JSONObject().put("format", SettingsTransfer.FORMAT).put("version", 1)
            .put("app", "test").put("values", JSONObject(values)).toString()
    }

    @Test fun allSettingsIncludeScanningLoggingAndPlaybackPolicy() {
        val ids = SettingsTransfer.rows(original).map { it.id }.toSet()
        val text = preferenceFile(ids)
        val file = BackupDocument.read(text.byteInputStream()).settings
        val rows = SettingsTransfer.rows(target, file)
        val changed = rows.filter { it.changed }.map { it.id }.toSet()
        assertTrue("app.theme" in changed)
        assertFalse("app.keepScreenOn" in changed)
        val result = SettingsTransfer.apply(target, file, changed)
        assertEquals(original, result)
    }

    @Test fun filteringAtBothEndsPreservesAllUnselectedSettings() {
        val text = preferenceFile(setOf("appearance.uiScale", "app.theme", "audio.preampDb"))
        val file = BackupDocument.read(text.byteInputStream()).settings
        val chosen = setOf("appearance.uiScale", "audio.preampDb")
        val result = SettingsTransfer.apply(target, file, chosen)
        assertEquals(target.app.copy(appearance = AppearancePreferences(uiScale = 1.15f)), result.app)
        assertEquals(target.audio.copy(preampDb = -2.5f), result.audio)
        assertEquals(chosen + "app.theme", SettingsTransfer.rows(target, file).map { it.id }.toSet())
    }

    @Test fun audioPresetsCanBeReviewedWithoutReplacingUnrelatedSettings() {
        val json = SettingsTransfer.audioPreset(AudioPresetCodec.exportJson(original.audio))
        assertTrue(SettingsTransfer.rows(target, json).all { it.group == "Sound" })
        assertEquals(target.copy(audio = original.audio), SettingsTransfer.apply(target, json, json.values.keys))
        val custom = target.copy(audio = target.audio.copy(balance = .5f, limiterCeilingDb = -1f))
        val apo = SettingsTransfer.audioPreset("Preamp: -2.5 dB")
        assertFalse("audio.balance" in apo.values)
        assertEquals(custom.copy(audio = custom.audio.copy(preampDb = -2.5f)), SettingsTransfer.apply(custom, apo, apo.values.keys))
    }

    @Test fun unsupportedKeysAndInvalidTypesAreRejectedBeforeReview() {
        fun invalid(key: String, value: Any) = assertThrows(IllegalArgumentException::class.java) {
            SettingsTransfer.rows(target, PlayerSettingsFile("", mapOf(key to value)))
        }
        invalid("audio.preampDb", 71)
        invalid("appearance.uiScale", 100)
        invalid("app.keepScreenOn", "false")
        invalid("app.scanRules", "folder")
        invalid("playback.stopAfterCurrent", "true")
        invalid("scan.blockedPatterns", org.json.JSONArray().put("[invalid"))
        invalid("view.Tracks", "cards")
    }

    @Test fun invalidAndForeignDocumentsAreRejectedBeforeReview() {
        val text = preferenceFile(setOf("app.theme"))
        for (file in listOf(text.replace("lunaplayer.settings", "lunachime"), text.replace("dark", "unknown"),
            text + "{}", "[".repeat(256), " ".repeat(140000))) {
            assertThrows(IllegalArgumentException::class.java) {
                SettingsTransfer.rows(target, BackupDocument.read(file.byteInputStream()).settings)
            }
        }
    }
}
