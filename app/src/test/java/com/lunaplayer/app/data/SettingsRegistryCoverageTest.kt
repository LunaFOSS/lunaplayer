package com.lunaplayer.app.data

import com.lunaplayer.app.playback.AdvancedAudioSettings
import com.lunaplayer.app.playback.ParametricBand
import com.lunaplayer.app.playback.PlaybackOptions
import com.lunaplayer.app.playback.ReplayGainSettings
import com.lunaplayer.app.widget.WidgetAppearance
import com.lunaplayer.app.widget.WidgetTextStyle
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsRegistryCoverageTest {
    private val presentation = LibraryPresentation(
        showAlbum = false, showTrackNumber = true, sort = "title", descending = true,
        metadataFields = listOf(LibraryMetadataField.ALBUM), showDuration = false,
    )
    private val source = PlayerSettings(
        AppSettings(libraryPresentation = libraryViewKeys.associateWith { presentation }),
        AdvancedAudioSettings(parametricBands = listOf(ParametricBand())),
        PlaybackOptions(), skipSilence = false,
    )

    private fun covers(model: Class<*>, keys: Collection<String>) {
        val fields = model.declaredFields.filterNot { it.isSynthetic || Modifier.isStatic(it.modifiers) }.map { it.name }
        assertEquals("Give each ${model.simpleName} preference a place in settings transfer.", emptySet<String>(), fields.toSet() - keys.toSet())
    }

    @Test fun everyConfigurableFieldHasASelectableSettingOrTravelsWithItsGroup() {
        val rows = SettingsTransfer.rows(source)
        val fields = rows.associate { it.id to it.current }
        assertEquals("Duplicate setting ID", rows.size, fields.size)
        fun keys(prefix: String) = fields.keys.filter { it.startsWith("$prefix.") }.map { it.substringAfter('.') }
        fun grouped(id: String) = (fields.getValue(id) as JSONObject).keys().asSequence().toList()
        covers(PlayerSettings::class.java, listOf("app", "audio", "options", "skipSilence", "recordingLog"))
        assertTrue(fields.keys.containsAll(listOf("logs.recording", "app.skipSilence")))
        covers(AppSettings::class.java, keys("app") + listOf("scanRules", "libraryViews", "libraryPresentation", "appearance"))
        covers(ScanRules::class.java, keys("scan"))
        covers(AppearancePreferences::class.java, keys("appearance") + listOf("player", "navigation"))
        covers(PlayerAppearance::class.java, keys("player") + grouped("player.actions"))
        covers(NavigationAppearance::class.java, keys("navigation") + grouped("navigation.destinations"))
        covers(PlaybackOptions::class.java, keys("playback") + grouped("playback.silence"))
        covers(AdvancedAudioSettings::class.java, keys("audio") + grouped("audio.graphic"))
        covers(ReplayGainSettings::class.java, grouped("audio.replayGain"))
        val band = (fields.getValue("audio.parametricBands") as JSONArray).getJSONObject(0)
        covers(ParametricBand::class.java, band.keys().asSequence().toList())
        assertEquals(libraryViewKeys, keys("view").toSet())
        for (key in libraryViewKeys) covers(LibraryPresentation::class.java, grouped("presentation.$key"))
    }

    @Test fun bothWidgetTextStylesAndAllLayoutPreferencesArePortable() {
        val text = WidgetTextStyle(color = 0x111111)
        val widget = WidgetAppearance(backgroundColor = 0, iconColor = 0, buttonColor = 0, metadataPanelColor = 0,
            metadata = text, title = text)
        val value = JSONObject(widget.serialize())
        covers(WidgetAppearance::class.java, value.keys().asSequence().toList())
        for (key in listOf("title", "metadata")) {
            covers(WidgetTextStyle::class.java, value.getJSONObject(key).keys().asSequence().toList())
        }
    }
}
