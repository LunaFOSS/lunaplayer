package com.lunaplayer.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.Playlist
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

/** UI continuity with 180 synthetic catalog rows referencing two generated audio files. */
@RunWith(AndroidJUnit4::class)
class LibrarySearchRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var tracks: List<Track>
    private val freshLibrary = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            val audio = AudioFixtures.tracks(context)
            tracks = List(180) { index -> audio[index % audio.size].copy(id = "search:$index",
                title = "Track ${index.toString().padStart(3, '0')}", fileName = "track-$index.wav") }
            LibraryStore(context).apply {
                settings = AppSettings()
                saveImportedTracks(tracks)
                playlists = listOf(Playlist("search-playlist", "Evening playlist", listOf(tracks[90].id, tracks[91].id)))
            }
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(freshLibrary).around(compose)

    @Test fun oneSearchTapOpensKeyboardAndAcceptsKeysWithoutTouchingTheEditor() {
        awaitLibrary()
        val automation = instrumentation.uiAutomation
        val originalFlags = automation.serviceInfo.flags
        val originalHardwareIme = Settings.Secure.getString(context.contentResolver, "show_ime_with_hard_keyboard")
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
        try {
            Settings.Secure.putString(context.contentResolver, "show_ime_with_hard_keyboard", "1")
            automation.dropShellPermissionIdentity()
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            fun keyboardVisible() = automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            fun readyToType() {
                compose.waitUntil(5_000) { keyboardVisible() }
                compose.onNodeWithTag("Library search").assertIsFocused()
            }
            for ((page, text) in listOf("Library" to "Track 000", "Playlists" to "Evening")) {
                if (page == "Playlists") compose.onNode(hasContentDescription(page) and hasClickAction()).performClick()
                compose.onNodeWithContentDescription("Search library").performTouchInput { click(center) }
                readyToType()
                // Key events target the currently focused editor. Test text-input helpers can
                // focus the field themselves and would conceal the reported second-tap bug.
                instrumentation.sendStringSync(text)
                compose.onNodeWithTag("Library search").assertTextContains(text)
                compose.onNodeWithTag("Library search").performImeAction()
                compose.waitUntil(5_000) { !keyboardVisible() }
                compose.onNodeWithTag("Library search").assertIsNotFocused()

                compose.onNodeWithContentDescription("Clear search").performTouchInput { click(center) }
                readyToType()
                instrumentation.sendStringSync("missing")
                compose.onNodeWithTag("Library search").assertTextContains("missing")
                compose.onNodeWithContentDescription("Clear search").performTouchInput { click(center) }
                compose.onNodeWithContentDescription("Close search").performTouchInput { click(center) }
                compose.onNodeWithTag("Library search").assertDoesNotExist()
                compose.waitUntil(5_000) { !keyboardVisible() }
                compose.onNodeWithContentDescription("Search library").performTouchInput { click(center) }
                readyToType()
                compose.onNodeWithContentDescription("Close search").performTouchInput { click(center) }
                compose.waitUntil(5_000) { !keyboardVisible() }
            }
            android.util.Log.i("LunaRuntimeAcceptance", "Library and Playlists: one physical search tap focused the editor and opened actual IME; injected key events entered text without a field tap; Search hid IME, Clear refocused/reopened it, empty Close and fresh reopen passed")
        } finally {
            automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
            Settings.Secure.putString(context.contentResolver, "show_ime_with_hard_keyboard", originalHardwareIme)
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun playlistNameDiscoveryAndMemberSearchHaveDistinctScopes() {
        awaitLibrary()
        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        await(hasText("Evening playlist"))
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNodeWithTag("Library search").performTextInput("Evening")
        compose.onNodeWithTag("Library search").performImeAction()
        await(hasText("Evening playlist", substring = false))
        compose.onNodeWithText("Evening playlist", substring = false).performClick()
        await(hasContentDescription("Options for Track 090"))
        compose.onNodeWithContentDescription("Options for Track 091").assertIsDisplayed()
        compose.onNodeWithTag("Library search").assertDoesNotExist()

        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNodeWithTag("Library search").performTextInput("Evening")
        compose.onNodeWithTag("Library search").performImeAction()
        await(hasText("No matches", substring = false))
        compose.onNodeWithText("Evening playlist", substring = false).assertIsDisplayed()
        compose.onNodeWithContentDescription("Play all").assertIsNotEnabled()
        compose.onNodeWithText("Clear search", substring = false).performClick()
        await(hasContentDescription("Options for Track 090"))
        compose.onNodeWithTag("Library search").performTextInput("091   artist")
        compose.onNodeWithTag("Library search").performImeAction()
        await(hasContentDescription("Options for Track 091"))
        compose.onNodeWithContentDescription("Options for Track 090").assertDoesNotExist()
    }

    @Test fun listAndGridReturnToTheirPositionAfterSearchAndFavoriteFiltering() {
        awaitLibrary()
        for (layout in listOf("list", "grid")) {
            compose.runOnUiThread { model.settings(model.library.value.settings.copy(libraryViews = mapOf("Tracks" to layout))) }
            compose.waitUntil(10_000) { model.library.value.settings.libraryViews["Tracks"] == layout }
            list().performScrollToIndex(90)
            compose.onNodeWithContentDescription("Options for Track 090").assertIsDisplayed()
            compose.onNodeWithContentDescription("Search library").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Track 000")
            compose.onNode(hasSetTextAction()).performImeAction()
            await(hasContentDescription("Options for Track 000"))
            compose.onNodeWithContentDescription("Options for Track 090").assertDoesNotExist()
            compose.onNodeWithContentDescription("Clear search").performClick()
            await(hasContentDescription("Options for Track 090"))
            compose.onNodeWithContentDescription("Options for Track 090").assertIsDisplayed()
            compose.onNodeWithContentDescription("Close search").performClick()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithContentDescription("Show favorites", substring = false).performClick()
            await(hasText("No favorite tracks"))
            compose.onNodeWithContentDescription("Play all").assertIsNotEnabled()
            compose.onNodeWithText("Show all tracks", substring = false).performClick()
            await(hasContentDescription("Options for Track 090"))
            compose.onNodeWithContentDescription("Options for Track 090").assertIsDisplayed()
        }
    }

    @Test fun rapidSearchAndEmptyPlaylistResultsRetainScopeAcrossRecreation() {
        awaitLibrary()
        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        await(hasText("Evening playlist"))
        compose.onNodeWithText("Evening playlist").performClick()
        await(hasContentDescription("Options for Track 090"))
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Track 090")
        compose.onNode(hasSetTextAction()).performTextReplacement("Unmatched title")
        compose.onNode(hasSetTextAction()).performImeAction()
        await(hasText("No matches", substring = false))
        compose.onNodeWithText("Evening playlist", substring = false).assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to Playlists").assertIsDisplayed()
        compose.onNodeWithContentDescription("Rename playlist").assertIsDisplayed()
        compose.onNodeWithContentDescription("Play all").assertIsNotEnabled()

        compose.activityRule.scenario.recreate()
        await(hasText("No matches", substring = false))
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNodeWithText("Evening playlist", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Clear search", substring = false).performClick()
        await(hasContentDescription("Options for Track 090"))
        compose.onNodeWithContentDescription("Options for Track 091").assertIsDisplayed()
        compose.onNodeWithContentDescription("Options for Track 000").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNodeWithContentDescription("Back to Playlists").performClick()
        await(hasText("New playlist"))
        compose.onNodeWithText("Evening playlist").assertIsDisplayed()
        assertEquals(180, model.library.value.tracks.size)
    }

    @Test fun creatingAndRenamingPlaylistsKeepTheirDraftAcrossActivityRecreation() {
        awaitLibrary()
        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        await(hasText("Evening playlist"))
        compose.onNodeWithText("New playlist", substring = false).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("  A new evening mix  ")
        compose.activityRule.scenario.recreate()
        await(hasSetTextAction())
        compose.onNode(hasSetTextAction()).assertTextContains("  A new evening mix  ").performImeAction()
        await(hasText("A new evening mix", substring = false))
        compose.onNodeWithText("A new evening mix", substring = false).performClick()
        await(hasContentDescription("Rename playlist"))
        compose.onNodeWithContentDescription("Rename playlist").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("  A renamed evening mix  ")
        compose.activityRule.scenario.recreate()
        await(hasSetTextAction())
        compose.onNode(hasSetTextAction()).assertTextContains("  A renamed evening mix  ").performImeAction()
        await(hasText("A renamed evening mix", substring = false))
        compose.waitUntil(10_000) { model.library.value.playlists.any { it.name == "A renamed evening mix" } }
        assertEquals(2, model.library.value.playlists.size)
        assertTrue(model.library.value.playlists.any { it.name == "Evening playlist" })
        assertTrue(model.library.value.playlists.none { it.name == "A new evening mix" })
    }

    /** Exercise the actual Dialog/IME window; Robolectric cannot settle its focused-rect layout. */
    @Test fun playlistNameValidationAndRestoredDraftCommitOnlyOnceOnRepeatedDone() {
        awaitLibrary()
        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        await(hasText("Evening playlist"))
        compose.onNodeWithText("New playlist", substring = false).performClick()
        compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("   ")
        compose.onNodeWithText("Save", substring = false).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performImeAction()
        assertEquals(1, model.library.value.playlists.size)
        compose.onNode(hasSetTextAction()).performTextReplacement("a".repeat(121))
        compose.onNodeWithText("Use 120 characters or fewer").assertIsDisplayed()
        compose.onNodeWithText("Save", substring = false).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performImeAction()
        assertEquals(1, model.library.value.playlists.size)

        compose.onNode(hasSetTextAction()).performTextReplacement("  Evening music  ")
        compose.activityRule.scenario.recreate()
        await(hasSetTextAction())
        compose.onNode(hasSetTextAction()).assertTextContains("  Evening music  ").assertIsFocused()
        val done = requireNotNull(compose.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsActions.OnImeAction].action)
        // Dispatch two IME callbacks before the dialog's removal is recomposed, as with a rapid
        // repeat Done key. The submitted guard must reject the second callback synchronously.
        compose.runOnUiThread { done(); done() }
        compose.waitUntil(10_000) { model.library.value.playlists.any { it.name == "Evening music" } }
        await(hasText("Evening music", substring = false))
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        assertEquals(2, model.library.value.playlists.size)
        assertEquals(1, model.library.value.playlists.count { it.name == "Evening music" })
        assertTrue(model.library.value.playlists.none { it.name == "  Evening music  " })
    }

    @Test fun browsedArtistKeepsSearchAndFavoritesAfterRecreationButNewDestinationStartsUnfiltered() {
        awaitLibrary()
        compose.runOnUiThread { model.favorite(tracks.first()) }
        compose.waitUntil(10_000) { tracks.first().id in model.library.value.favorites }
        compose.onNodeWithContentDescription("Options for Track 000").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action artist"))
        compose.onNodeWithTag("Track action artist").performClick()
        await(hasContentDescription("Back to library"))
        compose.onNodeWithText("Artists", substring = false).assertIsSelected()
        compose.onNodeWithContentDescription("Search library").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Track 000")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNodeWithContentDescription("Show favorites", substring = false).performClick()
        await(hasText("1 favorite track", substring = true))
        compose.onNodeWithTag("Favorites filter").assertIsDisplayed()

        compose.activityRule.scenario.recreate()
        await(hasContentDescription("Back to library"))
        compose.onNode(hasSetTextAction()).assertTextContains("Track 000").performImeAction()
        compose.onNodeWithTag("Favorites filter").assertIsDisplayed()
        compose.onNodeWithText("Artists", substring = false).assertIsSelected()
        await(hasText("1 favorite track", substring = true))
        compose.onNodeWithContentDescription("Options for Track 000").assertIsDisplayed()
        compose.onNodeWithContentDescription("Options for Track 002").assertDoesNotExist()

        // A genuinely different Browse request still clears the previous destination's filters.
        compose.onNodeWithContentDescription("Options for Track 000").performClick()
        compose.onNodeWithTag("Track actions content").performScrollToNode(hasTestTag("Track action album"))
        compose.onNodeWithTag("Track action album").performClick()
        await(hasContentDescription("Options for Track 002"))
        compose.onNodeWithText("Albums", substring = false).assertIsSelected()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithTag("Favorites filter").assertDoesNotExist()
    }

    private fun awaitLibrary() {
        compose.waitUntil(20_000) { model.library.value.let { it.ready && it.settingsLoaded && it.tracks.size == 180 } }
        await(hasContentDescription("Options for Track 000"))
    }
    private fun list() = compose.onNode(hasScrollToIndexAction())
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }
}
