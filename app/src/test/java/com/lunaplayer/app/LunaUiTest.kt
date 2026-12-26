package com.lunaplayer.app

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.data.LibraryMetadataField
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.LibraryTapAction
import com.lunaplayer.app.data.libraryView
import com.lunaplayer.app.data.libraryPresentationFor
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Native-rendered activity checks. Playback/decoder validation remains a device test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LunaUiTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var playback: ServiceController<PlaybackService>
    private val cleanPreferences = object : ExternalResource() {
        override fun before() {
            // AndroidX caches this factory across Robolectric's fresh Applications.
            ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").apply {
                isAccessible = true
                set(null, null)
            }
            context.filesDir.listFiles()?.filter { it.name.startsWith("library-") || it.name.startsWith("playback-queue") }
                ?.forEach { it.delete() }
            check(context.getSharedPreferences("luna_library_v1", Context.MODE_PRIVATE).edit().clear().commit())
            LibraryStore(context).saveImportedTracks(AudioFixtures.tracks(context))
            check(context.getSharedPreferences("luna_playback", Context.MODE_PRIVATE).edit().clear().commit())
            // Robolectric requires an explicit binder for an Android service connection.
            playback = Robolectric.buildService(PlaybackService::class.java).create()
            val binder = playback.get().onBind(Intent("androidx.media3.session.MediaSessionService"))
            shadowOf(context as Application).setComponentNameAndServiceForBindService(
                ComponentName(context, PlaybackService::class.java), binder,
            )
        }

        override fun after() { if (::playback.isInitialized) playback.destroy() }
    }

    @get:Rule
    val rules: TestRule = RuleChain.outerRule(cleanPreferences).around(compose)

    @Test
    fun libraryCanBeBrowsedByAlbumAndSearchedAcrossTags() {
        awaitLibrary()

        compose.onNodeWithText("Albums").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Test album").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Test album").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("First track").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("First track").assertIsDisplayed()
        compose.onNodeWithText("Second track").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to Albums").performClick()
        compose.onNodeWithText("Tracks").assertIsDisplayed().performClick().assertIsSelected()

        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("COMPOSER second")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("First track").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Second track").assertIsDisplayed()
        compose.onNodeWithText("First track").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("First track").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("First track").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()

        compose.onNodeWithText("Sound").performClick()

    }

    @Test
    fun addingAndRemovingTracksUpdatesAnExistingPlaylist() {
        awaitLibrary()
        // Seed the named collection; native Robolectric cannot idle the dialog's text cursor.
        // The on-device smoke test covers naming a new playlist through the dialog.
        compose.runOnUiThread {
            ViewModelProvider(compose.activity)[LunaViewModel::class.java].createPlaylist("Night shift")
        }
        compose.onNodeWithContentDescription("Options for First track").performClick()
        compose.onNodeWithText("Add to playlist").performClick()
        compose.onNodeWithText("Night shift").performClick()

        compose.onNodeWithContentDescription("Options for Second track").performClick()
        compose.onNodeWithText("Add to playlist").performClick()
        compose.onNodeWithText("Night shift").performClick()
        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Night shift").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Night shift").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("First track").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("First track").assertIsDisplayed()
        compose.onNodeWithText("Second track").assertIsDisplayed()
        compose.onNodeWithText("2 tracks · 1:00").assertExists()
        selectLibraryView("List")
        selectLibraryView("Compact list")

        compose.onNodeWithContentDescription("Options for Second track").performClick()
        compose.onNodeWithText("Remove from playlist").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Second track").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("First track").assertIsDisplayed()
        val saved = LibraryStore(context).playlists.single()
        assertEquals("Night shift", saved.name)
        assertEquals(listOf("test:0"), saved.trackIds)
        compose.waitUntil(15_000) { LibraryStore(context).settings.libraryViews["Playlists:tracks"] == "compact" }
    }

    @Test
    fun appearanceControlsAndSettingsScreenSurviveActivityRecreation() {
        compose.onNode(hasText("Settings") and hasClickAction()).performClick()
        compose.onNodeWithText("Appearance").performClick()
        compose.onNodeWithText("Interface").performScrollTo().performClick()
        compose.onNodeWithText("Light").performClick().assertIsSelected()
        compose.onNodeWithText("Compact rows").assertDoesNotExist()
        compose.onNodeWithTag("Appearance settings").performScrollToIndex(2)
        compose.onNodeWithText("Keep screen awake").performClick().assertIsOn()

        compose.activityRule.scenario.recreate()
        // The currently selected screen is saved too; no navigation should be required.
        compose.onNodeWithText("Keep screen awake").performScrollTo().assertIsOn()
        compose.waitUntil(15_000) { LibraryStore(context).settings.keepScreenOn }
        val saved = LibraryStore(context).settings
        assertEquals("light", saved.theme)
        assertTrue(saved.keepScreenOn)
        compose.onNodeWithTag("Appearance settings").performScrollToIndex(0)
        compose.onNodeWithText("Light").assertIsSelected()
    }

    @Test
    fun compactListChangesRowDensityIndependentlyForTracksGroupsAndGroupContents() {
        awaitLibrary()
        val track = compose.onNode(hasText("First track") and hasClickAction())
        val compactTrackHeight = track.fetchSemanticsNode().boundsInRoot.height
        selectLibraryView("List")
        assertTrue(track.fetchSemanticsNode().boundsInRoot.height > compactTrackHeight)

        compose.onNodeWithText("Albums").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Test album").fetchSemanticsNodes().isNotEmpty() }
        selectLibraryView("List")
        val album = compose.onNode(hasText("Test album") and hasClickAction())
        val normalGroupHeight = album.fetchSemanticsNode().boundsInRoot.height
        selectLibraryView("Compact list")
        assertTrue(album.fetchSemanticsNode().boundsInRoot.height < normalGroupHeight)
        album.performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("First track").fetchSemanticsNodes().isNotEmpty() }
        val compactAlbumTrackHeight = track.fetchSemanticsNode().boundsInRoot.height
        selectLibraryView("Detailed list")
        assertTrue(track.fetchSemanticsNode().boundsInRoot.height > compactAlbumTrackHeight)

        compose.onNodeWithContentDescription("Back to Albums").performClick()
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithText("Compact list").assertIsSelected()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Tracks").assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithText("List").assertIsSelected()
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(15_000) {
            val settings = LibraryStore(context).settings
            settings.libraryView("Tracks") == "list" && settings.libraryView("Albums") == "compact" &&
                settings.libraryView("Albums:tracks") == "detailed"
        }
        compose.activityRule.scenario.recreate()
        awaitLibrary()
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithText("List").assertIsSelected()
    }

    @Test
    fun contextualOptionsChangeRealRowsAndSurviveNavigationAndRecreation() {
        awaitLibrary()
        val vm = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
        val originalCatalog = vm.library.value.catalog
        val originalHeight = compose.onNode(hasText("First track") and hasClickAction()).fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithText("Show artwork").performClick().assertIsOff()
        compose.onNodeWithText("Custom fields").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithContentDescription("Remove Album field").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Remove Year field").performScrollTo().performClick()
        compose.onNodeWithTag("Add metadata DISC_TRACK").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Move Disc / track number earlier").performScrollTo().performClick()
        compose.onNodeWithText("Show audio format").performScrollTo().performClick().assertIsOff()
        compose.onNodeWithText("Title").performScrollTo().performClick()
        compose.onNodeWithText("Descending").performScrollTo().performClick()
        compose.onNodeWithText("Add to queue").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("1.1 · Test artist").assertIsDisplayed()
        compose.onAllNodesWithText("Test artist · Test album").assertCountEquals(0)
        val first = compose.onNode(hasText("First track") and hasClickAction())
        val second = compose.onNode(hasText("Second track") and hasClickAction())
        compose.waitUntil(15_000) { second.fetchSemanticsNode().boundsInRoot.top < first.fetchSemanticsNode().boundsInRoot.top }
        assertTrue(first.fetchSemanticsNode().boundsInRoot.height < originalHeight)
        org.junit.Assert.assertSame("Presentation changes must not rebuild the catalog", originalCatalog, vm.library.value.catalog)

        // Verify UI dispatch here; service queue acknowledgement is covered on a real Android host.
        first.performClick()
        compose.onNodeWithText("Added to queue").assertIsDisplayed()
        compose.onNodeWithContentDescription("List options").assertIsDisplayed()

        compose.onNodeWithText("Albums").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Test album").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithText("Grid").assertIsSelected()
        compose.onNodeWithText("Show artwork").assertIsOn()
        compose.onNodeWithText("Custom fields").assertDoesNotExist()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Tracks").assertIsDisplayed().performClick().assertIsSelected()
        compose.waitUntil(15_000) {
            val saved = LibraryStore(context).settings.libraryPresentationFor("Tracks")
            !saved.showArtwork && !saved.showFormat &&
                saved.metadataFields == listOf(LibraryMetadataField.DISC_TRACK, LibraryMetadataField.ARTIST) &&
                saved.sort == "title" && saved.descending == true && saved.tapAction == LibraryTapAction.ENQUEUE
        }
        compose.activityRule.scenario.recreate()
        awaitLibrary()
        compose.onNodeWithText("1.1 · Test artist").assertIsDisplayed()
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithText("Show artwork").assertIsOff()
        compose.onNodeWithText("Descending").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Add to queue").performScrollTo().assertIsSelected()
        compose.onNodeWithText("Reset this view").performScrollTo().performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onAllNodesWithText("Test artist · Test album").assertCountEquals(2)
        compose.waitUntil(15_000) { "Tracks" !in LibraryStore(context).settings.libraryPresentation }
    }

    private fun selectLibraryView(label: String) {
        compose.onNodeWithContentDescription("List options").performClick()
        compose.onNodeWithText(label).performClick()
        compose.onNodeWithText("Done").performClick()
    }

    private fun awaitLibrary() {
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodesWithContentDescription("Options for First track").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, LibraryStore(context).importedTracks.size)
    }
}
