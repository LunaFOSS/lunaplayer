package com.lunaplayer.app.data

import com.lunaplayer.app.playback.AdvancedAudioSettings
import com.lunaplayer.app.playback.AudioPresetCodec
import com.lunaplayer.app.playback.ParametricBand
import com.lunaplayer.app.playback.PlaybackOptions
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
        true,
    )
    private val target = PlayerSettings(AppSettings(), AdvancedAudioSettings(), PlaybackOptions(), false)

    @Test fun allPortableSettingsRoundTripWithoutPathsOrSessionState() {
        val ids = SettingsTransfer.rows(original).map { it.id }.toSet()
        val text = SettingsTransfer.export(original, ids, "test")
        assertFalse(text.contains("private/music"))
        assertFalse(text.contains("stopAfterCurrent"))
        val file = SettingsTransfer.read(text.byteInputStream())
        val rows = SettingsTransfer.rows(target, file)
        val changed = rows.filter { it.changed }.map { it.id }.toSet()
        assertTrue("app.theme" in changed)
        assertFalse("app.keepScreenOn" in changed)
        val result = SettingsTransfer.apply(target, file, changed)
        assertEquals(original.copy(app = original.app.copy(scanRules = ScanRules()),
            options = original.options.copy(stopAfterCurrent = false)), result)
    }

    @Test fun filteringAtBothEndsPreservesAllUnselectedSettings() {
        val text = SettingsTransfer.export(original, setOf("appearance.uiScale", "app.theme", "audio.preampDb"), "test")
        val file = SettingsTransfer.read(text.byteInputStream())
        val chosen = setOf("appearance.uiScale", "audio.preampDb")
        val result = SettingsTransfer.apply(target, file, chosen)
        assertEquals(target.app.copy(appearance = AppearancePreferences(uiScale = 1.15f)), result.app)
        assertEquals(target.audio.copy(preampDb = -2.5f), result.audio)
        assertEquals(chosen + "app.theme", SettingsTransfer.rows(target, file).map { it.id }.toSet())
    }

    @Test fun audioPresetsCanBeReviewedWithoutReplacingUnrelatedSettings() {
        val json = SettingsTransfer.audioPreset(AudioPresetCodec.exportJson(original.audio))
        assertTrue(SettingsTransfer.rows(target, json).all { it.group == "Sound" })
        val restored = SettingsTransfer.read(SettingsTransfer.encode(json).byteInputStream())
        assertEquals(target.copy(audio = original.audio), SettingsTransfer.apply(target, restored, restored.values.keys))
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
        invalid("playback.stopAfterCurrent", true)
        invalid("view.Tracks", "cards")
    }

    @Test fun invalidAndForeignDocumentsAreRejectedBeforeReview() {
        val text = SettingsTransfer.export(original, setOf("app.theme"), "test")
        for (file in listOf(text.replace("lunaplayer.settings", "lunachime"), text.replace("dark", "unknown"),
            text + "{}", "[".repeat(256), " ".repeat(140000))) {
            assertThrows(IllegalArgumentException::class.java) {
                SettingsTransfer.rows(target, SettingsTransfer.read(file.byteInputStream()))
            }
        }
    }
}
