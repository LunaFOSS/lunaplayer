package com.lunaplayer.app

import android.content.Context
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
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

/** 112 catalog records and 113 queue occurrences reference two generated PCM files. */
@RunWith(AndroidJUnit4::class)
class TrackLetterRailRuntimeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val model get() = ViewModelProvider(compose.activity)[LunaViewModel::class.java]
    private val symbols = listOf('#') + ('A'..'Z') + '*'
    private lateinit var tracks: List<Track>
    private lateinit var savedOrder: List<Track>
    private val fixture = object : ExternalResource() {
        override fun before() {
            resetTestLibrary()
            val audio = AudioFixtures.tracks(context)
            tracks = List(112) { index ->
                val symbol = symbols[(index * 9 + 7) % symbols.size]
                val prefix = when (symbol) { '#' -> "! Number"; '*' -> "東京"; else -> symbol.toString() }
                audio[index % audio.size].copy(id = "letter:$index",
                    title = "$prefix ${if (index < 56) "Match" else "Other"} ${index.toString().padStart(3, '0')}",
                    album = "Rail album", artist = "Rail artist", discNumber = index / 56 + 1,
                    trackNumber = index % 56 + 1, fileName = "rail-$index.wav")
            }
            savedOrder = tracks.drop(17) + tracks.take(17)
            LibraryStore(context).apply {
                settings = AppSettings()
                saveImportedTracks(tracks)
                playlists = listOf(Playlist("letter-playlist", "Letter playlist", savedOrder.map { it.id }))
            }
        }
        override fun after() {
            context.stopService(Intent(context, PlaybackService::class.java))
            instrumentation.waitForIdleSync()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(fixture).around(compose)

    @Test fun savedPlaylistAndDiscOrderUseLettersWithoutReorderingAndSharePreferences() {
        awaitLibrary()
        nav("Playlists")
        await(hasText("Letter playlist", substring = false))
        compose.onNodeWithText("Letter playlist", substring = false).performClick()
        await(optionsFor(savedOrder.first()))
        compose.onNode(optionsFor(savedOrder[1])).assertIsDisplayed()
        assertAllLetters()
        for (symbol in listOf('A', '#', '*')) {
            tapLetter(symbol)
            await(optionsFor(savedOrder.first { bucket(it) == symbol }))
        }

        val inset = 8f * context.resources.displayMetrics.density
        rail().performTouchInput { down(letterPoint('B', width.toFloat(), height.toFloat(), inset)) }
        await(optionsFor(savedOrder.first { bucket(it) == 'B' }))
        rail().performTouchInput { moveTo(letterPoint('M', width.toFloat(), height.toFloat(), inset), delayMillis = 150) }
        await(optionsFor(savedOrder.first { bucket(it) == 'M' }))
        compose.onNodeWithTag("Scrollbar letter popup").assertIsDisplayed()
        rail().performTouchInput { up() }
        awaitPopupGone()
        assertEquals(savedOrder.map { it.id }, model.library.value.playlists.single().trackIds)
        assertTrue(model.player.state.value.queue.isEmpty())

        compose.runOnUiThread {
            val settings = model.library.value.settings
            model.settings(settings.copy(libraryViews = settings.libraryViews + ("Playlists:tracks" to "grid")))
        }
        compose.waitUntil(10_000) { model.library.value.settings.libraryViews["Playlists:tracks"] == "grid" }
        assertAllLetters()
        tapLetter('Q')
        await(optionsFor(savedOrder.first { bucket(it) == 'Q' }))
        assertEquals(savedOrder.map { it.id }, LibraryStore(context).playlists.single().trackIds)

        nav("Library")
        compose.onNode(hasText("Albums", substring = false) and hasClickAction()).performClick()
        await(hasText("Rail album", substring = false))
        compose.onNodeWithText("Rail album", substring = false).performClick()
        await(optionsFor(tracks.first()))
        compose.onNode(optionsFor(tracks[1])).assertIsDisplayed()
        assertAllLetters()
        tapLetter('Z')
        await(optionsFor(tracks.first { bucket(it) == 'Z' }))
        assertEquals(tracks.map { it.id }, model.library.value.catalog.groups("Albums").single().tracks.map { it.id })

        setRailPreferences(letters = false, haptics = false)
        await(hasContentDescription("Scrollbar", substring = false))
        rail().assertDoesNotExist()
        compose.activityRule.scenario.recreate()
        await(hasContentDescription("Scrollbar", substring = false))
        assertFalse(model.library.value.settings.appearance.scrollLetters)
        assertFalse(LibraryStore(context).settings.appearance.scrollHaptics)
        setRailPreferences(letters = true, haptics = false)
        assertAllLetters()
        tapLetter('*')
        await(optionsFor(tracks.first { bucket(it) == '*' }))
        assertFalse(model.library.value.settings.appearance.scrollHaptics)
        assertTrue(model.player.state.value.queue.isEmpty())
        android.util.Log.i("LunaRuntimeAcceptance", "track letters: default saved playlist order, playlist grid and album disc order expose #/A-Z/*; physical taps and held B-M drag reach first matching rows; popup disappears after release; playlist/disc sequences unchanged; shared letters/haptics preferences survive recreation; 112 catalog records reference two PCM files, physical vibration not measured")
    }

    @Test fun queueLettersUseVisibleOccurrencesThroughShuffleAndFilteringWithoutChangingPlayback() {
        awaitLibrary()
        compose.waitUntil(10_000) { model.player.state.value.connected }
        val queued = savedOrder + savedOrder[17]
        compose.runOnUiThread { model.player.play(queued, 3) }
        compose.waitUntil(15_000) { model.player.state.value.let { it.index == 3 && it.isPlaying && it.positionMs > 250 } }
        compose.runOnUiThread { model.player.togglePlayPause() }
        compose.waitUntil(5_000) { !model.player.state.value.isPlaying && !model.player.state.value.playWhenReady }
        val baseline = model.player.state.value
        try {
            nav("Player")
            compose.onNodeWithContentDescription("Open queue").performClick()
            assertAllLetters()
            for (symbol in listOf('M', '#', '*')) {
                tapLetter(symbol)
                await(hasTestTag("Queue track ${queued.indexOfFirst { bucket(it) == symbol }}"))
            }
            assertEquals(queued.map { it.id }, model.player.state.value.queue.map { it.id })
            assertEquals(3, model.player.state.value.index)
            assertFalse(model.player.state.value.isPlaying)

            compose.runOnUiThread { model.player.setShuffle(true) }
            compose.waitUntil(10_000) { model.player.state.value.shuffle }
            val shuffled = model.player.state.value.queue
            assertAllLetters()
            tapLetter('Z')
            await(hasTestTag("Queue track ${shuffled.indexOfFirst { bucket(it) == 'Z' }}"))
            assertEquals(shuffled.map { it.id }, model.player.state.value.queue.map { it.id })
            assertEquals(baseline.currentTrack?.id, model.player.state.value.currentTrack?.id)

            compose.onNodeWithContentDescription("Search queue").performClick()
            compose.onNodeWithTag("Queue search").performTextInput("Match")
            compose.onNodeWithTag("Queue search").performImeAction()
            val filtered = shuffled.withIndex().filter { it.value.title.contains("Match") }
            await(hasText("${filtered.size} matches in ${queued.size} tracks", substring = false))
            assertAllLetters()
            for (symbol in listOf('A', 'M', '*')) {
                tapLetter(symbol)
                val target = filtered.first { bucket(it.value) == symbol }
                await(hasTestTag("Queue track ${target.index}"))
                compose.onNodeWithTag("Queue track ${target.index}").assertTextContains(target.value.title)
            }
            assertEquals(shuffled.map { it.id }, model.player.state.value.queue.map { it.id })
            assertEquals(queued.map { it.id }, model.player.state.value.queueSource.map { it.id })
            assertEquals(baseline.currentTrack?.id, model.player.state.value.currentTrack?.id)
            assertFalse(model.player.state.value.isPlaying)
            setRailPreferences(letters = false, haptics = false)
            await(hasContentDescription("Scrollbar", substring = false))
            rail().assertDoesNotExist()
            setRailPreferences(letters = true, haptics = true)
            assertAllLetters()

            val pausedPosition = model.player.state.value.positionMs
            compose.runOnUiThread { model.player.togglePlayPause() }
            compose.waitUntil(10_000) { model.player.state.value.let { it.isPlaying && it.positionMs > pausedPosition + 250 } }
            assertEquals(baseline.currentTrack?.id, model.player.state.value.currentTrack?.id)
            assertEquals(shuffled.map { it.id }, model.player.state.value.queue.map { it.id })
            assertEquals(baseline.engineRecoveries, model.player.state.value.engineRecoveries)
            assertEquals(baseline.audioUnderruns, model.player.state.value.audioUnderruns)
            assertNull(model.player.state.value.error)
            android.util.Log.i("LunaRuntimeAcceptance", "queue letters: physical letter taps navigate original/shuffled queue and filtered row positions, including a duplicate occurrence; full queue/source order and paused selection remain intact; shared letters toggle switches to proportional rail; same generated PCM source resumes native decoding without underruns/recovery; 113 occurrences reference two audio files")
        } finally { compose.runOnUiThread { model.player.clearQueue() } }
    }

    private fun bucket(track: Track): Char = when (val first = track.title.first()) { '!' -> '#'; '東' -> '*'; else -> first }
    private fun optionsFor(track: Track) = hasContentDescription("Options for ${track.title}", substring = false)
    private fun rail() = compose.onNodeWithContentDescription("Alphabet scrollbar", substring = false)
    private fun assertAllLetters() {
        await(hasContentDescription("Alphabet scrollbar", substring = false))
        assertEquals(symbols.map { "Jump to $it" }, rail().fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label })
    }
    private fun tapLetter(symbol: Char) {
        val inset = 8f * context.resources.displayMetrics.density
        rail().performTouchInput { click(letterPoint(symbol, width.toFloat(), height.toFloat(), inset)) }
        compose.waitForIdle()
    }
    private fun letterPoint(symbol: Char, width: Float, height: Float, inset: Float) =
        Offset(width * .7f, inset + (height - inset * 2) * (symbols.indexOf(symbol) + .5f) / symbols.size)
    private fun awaitPopupGone() = compose.waitUntil(2_000) {
        compose.onAllNodesWithTag("Scrollbar letter popup").fetchSemanticsNodes().isEmpty()
    }
    private fun setRailPreferences(letters: Boolean, haptics: Boolean) {
        compose.runOnUiThread {
            val settings = model.library.value.settings
            model.settings(settings.copy(appearance = settings.appearance.copy(scrollLetters = letters, scrollHaptics = haptics)))
        }
        compose.waitUntil(10_000) {
            model.library.value.settings.appearance.let { it.scrollLetters == letters && it.scrollHaptics == haptics } &&
                LibraryStore(context).settings.appearance.let { it.scrollLetters == letters && it.scrollHaptics == haptics }
        }
    }
    private fun nav(label: String) = compose.onNode(hasContentDescription(label, substring = false) and hasClickAction()).performClick()
    private fun awaitLibrary() = compose.waitUntil(15_000) {
        model.library.value.let { it.ready && it.settingsLoaded && it.tracks.size == tracks.size }
    }
    private fun await(matcher: SemanticsMatcher) {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(matcher).assertIsDisplayed()
    }
}
