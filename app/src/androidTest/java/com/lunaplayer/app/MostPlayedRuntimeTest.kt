package com.lunaplayer.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryPresentation
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.ListeningHistory
import com.lunaplayer.app.data.Track
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MostPlayedRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private lateinit var first: Track
    private lateinit var second: Track

    private val prepareLibrary = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            val tracks = AudioFixtures.tracks(context)
            val run = System.nanoTime()
            first = tracks[0].copy(id = "plays:$run:1", title = "Morning song")
            second = tracks[1].copy(id = "plays:$run:2", title = "Evening song")
            LibraryStore(context).apply {
                settings = AppSettings(libraryPresentation = mapOf("Playlists:tracks" to LibraryPresentation(titlesOnly = true)))
                saveImportedTracks(listOf(first, second))
            }
            record(first, 1)
            record(second, 5)
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(prepareLibrary).around(compose)

    @Test fun mostPlayedShowsEachCountAndRefreshesItAcrossLayouts() {
        compose.waitUntil(15_000) { model.library.value.ready }
        compose.onNode(hasText("Playlists") and hasClickAction()).performClick()
        await(hasText("Most played"))
        compose.onNodeWithText("Most played").performClick()
        await(hasText(first.title) and hasText("1 play"))
        compose.onNode(hasText(second.title) and hasText("5 plays")).assertIsDisplayed()

        compose.runOnUiThread {
            model.settings(model.library.value.settings.copy(libraryViews = mapOf("Playlists:tracks" to "grid")))
        }
        record(first, 7)
        await(hasText(first.title) and hasText("8 plays"))
        compose.onNode(hasText(second.title) and hasText("5 plays")).assertIsDisplayed()
        compose.onNodeWithText("1 play").assertDoesNotExist()

        compose.onNodeWithContentDescription("Back to Playlists").performClick()
        await(hasText("Recently played"))
        compose.onNodeWithText("Recently played").performClick()
        await(hasText(first.title))
        compose.onNodeWithText("8 plays").assertDoesNotExist()
        compose.onNodeWithText("5 plays").assertDoesNotExist()
        android.util.Log.i("LunaRuntimeAcceptance", "Most played: per-song counts shown for title-only list and grid; history updates refresh the count and other listening lists keep their normal labels")
    }

    private fun record(track: Track, plays: Long) = runBlocking {
        val history = ListeningHistory.get(context)
        history.record(track.id, listenedMs = track.durationMs * plays, plays = plays, playedAt = System.currentTimeMillis())
        history.awaitWrites()
    }

    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(matcher).assertIsDisplayed()
    }
}
