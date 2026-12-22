package com.lunaplayer.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.util.JsonReader
import android.util.JsonWriter
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.AppearanceProfileCodec
import com.lunaplayer.app.data.AppearanceProfileStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.StringWriter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppearanceBackupTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val profiles get() = AppearanceProfileStore(File(context.filesDir, "appearance-profiles.json"))
    private val compact = WidgetAppearance.defaultFor(false).copy(controlsPlacement = WidgetControlsPlacement.BEFORE,
        controlsOrder = WidgetControl.entries.reversed(), showPrevious = false, iconColor = 0xff1280bb.toInt())
    private val artwork = WidgetAppearance.defaultFor(true).copy(artworkDim = 27, showMetadataPanel = true,
        title = WidgetTextStyle(sizeSp = 28, font = WidgetFont.CONDENSED, alignment = WidgetTextAlignment.CENTER))

    private fun bind(id: Int, artwork: Boolean) {
        val type = if (artwork) ArtworkPlayerWidget::class.java else CompactPlayerWidget::class.java
        shadowOf(AppWidgetManager.getInstance(context)).addBoundWidget(id, AppWidgetProviderInfo().apply {
            provider = ComponentName(context, type)
        })
    }

    private suspend fun export(vararg keys: String): String {
        val output = StringWriter()
        val snapshot = AppearanceBackup.capture(context)
        JsonWriter(output).use { snapshot.write(it, keys.toSet()) }
        return output.toString()
    }

    private fun read(text: String) = JsonReader(text.reader()).use(AppearanceBackup::read)

    @Test fun profilesMergeByIdWithoutChangingLocalLayoutsOrUnrelatedProfiles() = runBlocking {
        val settings = AppSettings(theme = "dark", waveformSeekbar = true)
        val saved = AppearanceProfileCodec.capture("Night", settings)
        profiles.save(saved)
        val backup = read(export("profiles"))
        assertEquals(listOf("profiles"), backup.summaries.map { it.id })
        assertTrue(backup.matches(AppearanceBackup.capture(context), "profiles"))
        profiles.save(saved.renamed("Renamed"))
        val local = AppearanceProfileCodec.capture("Day", AppSettings())
        profiles.save(local)
        bind(6, true)
        WidgetPreferences.save(context, 6, artwork)
        backup.restore(context, setOf("profiles"))
        assertTrue(backup.matches(AppearanceBackup.capture(context), "profiles"))
        assertEquals(listOf(saved.id, local.id), profiles.load().map { it.id })
        val restored = profiles.load().first()
        assertEquals("Night", restored.name)
        assertTrue(AppearanceProfileCodec.apply(restored, AppSettings(), restored.sections).waveformSeekbar)
        assertEquals(artwork, WidgetPreferences.read(context, 6, true))
    }

    @Test fun duplicateIdsAndConflictingNamesFailBeforeReplacingProfiles() = runBlocking {
        val profile = AppearanceProfileCodec.capture("Work", AppSettings())
        profiles.save(profile)
        val text = export("profiles")
        val backup = read(text)
        val duplicate = JSONObject(text)
        duplicate.getJSONArray("profiles").apply { put(get(0)) }
        assertThrows(IllegalArgumentException::class.java) { read(duplicate.toString()) }
        profiles.delete(profile.id)
        val local = AppearanceProfileCodec.capture("WORK", AppSettings())
        profiles.save(local)
        val current = AppearanceBackup.capture(context)
        assertThrows(IllegalArgumentException::class.java) { backup.validateMerge(current, setOf("profiles")) }
        backup.validateMerge(current, setOf("widgets"))
        assertEquals(local.id, profiles.load().single().id)
    }

    @Test fun layoutsWaitForNewLauncherIdsAndCancelledDraftsDoNotConsumeThem() = runBlocking {
        val second = compact.copy(opacity = 21)
        val layouts = WidgetLayouts(listOf(compact, second), listOf(artwork))
        WidgetPreferences.importLayouts(context, layouts)
        val backup = read(export("widgets"))
        assertEquals(listOf("widgets"), backup.summaries.map { it.id })
        context.getSharedPreferences("luna_widget_appearance", Context.MODE_PRIVATE).edit().clear().commit()
        backup.restore(context, setOf("widgets"))
        assertEquals(layouts, WidgetPreferences.layouts(context))

        // A launcher can cancel a configuration activity and retry with a different ID.
        assertEquals(2 to 1, WidgetPreferences.waitingCounts(context))
        assertEquals(compact, WidgetPreferences.draft(context, 111, false))
        assertEquals(compact, WidgetPreferences.draft(context, 221, false))
        assertEquals(layouts, WidgetPreferences.layouts(context))
        bind(222, false)
        assertTrue(WidgetPreferences.save(context, 222, compact, false))
        bind(333, true)
        WidgetPreferences.placed(context, intArrayOf(333), true)
        bind(444, false)
        WidgetPreferences.placed(context, intArrayOf(222, 444), false)
        assertEquals(0 to 0, WidgetPreferences.waitingCounts(context))
        assertEquals(artwork, WidgetPreferences.read(context, 333, true))
        assertEquals(second, WidgetPreferences.read(context, 444, false))
        assertEquals(layouts, WidgetPreferences.layouts(context))
        assertTrue(backup.matches(AppearanceBackup.capture(context), "widgets"))
    }

    @Test fun restoringToExistingWidgetsMatchesTypeAndPreservesExtraInstances() = runBlocking {
        val second = compact.copy(light = true)
        WidgetPreferences.importLayouts(context, WidgetLayouts(listOf(compact, second), listOf(artwork)))
        val backup = read(export("widgets"))
        context.getSharedPreferences("luna_widget_appearance", Context.MODE_PRIVATE).edit().clear().commit()
        bind(501, false)
        bind(204, true)
        bind(305, false)
        bind(605, true)
        val existing = artwork.copy(artworkDim = 63)
        WidgetPreferences.save(context, 605, existing)
        backup.restore(context, setOf("profiles"))
        assertEquals(WidgetAppearance.defaultFor(false), WidgetPreferences.read(context, 501, false))
        backup.restore(context, setOf("widgets"))
        assertEquals(compact, WidgetPreferences.read(context, 305, false))
        assertEquals(second, WidgetPreferences.read(context, 501, false))
        assertEquals(artwork, WidgetPreferences.read(context, 204, true))
        assertEquals(existing, WidgetPreferences.read(context, 605, true))
        assertTrue(backup.matches(AppearanceBackup.capture(context), "widgets"))
    }

    @Test fun malformedLayoutsCannotFallBackToDefaultsOrSmuggleUnknownFields() = runBlocking {
        WidgetPreferences.importLayouts(context, WidgetLayouts(listOf(compact), emptyList()))
        val text = export("widgets")
        for (key in listOf("opacity", "unknown")) {
            val root = JSONObject(text)
            root.getJSONObject("widgets").getJSONArray("compact").getJSONObject(0).put(key, 501)
            assertThrows(IllegalArgumentException::class.java) { read(root.toString()) }
        }
        assertThrows(IllegalArgumentException::class.java) { read("""{"widgets":{"compact":[],"compact":[],"artwork":[]}}""") }
        assertEquals(listOf(compact), WidgetPreferences.layouts(context).compact)
    }
}
