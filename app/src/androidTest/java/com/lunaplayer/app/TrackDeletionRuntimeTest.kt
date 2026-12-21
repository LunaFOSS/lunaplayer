package com.lunaplayer.app

import android.app.ActivityManager
import android.content.Intent
import android.content.ComponentName
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.util.concurrent.TimeUnit
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.*
import com.lunaplayer.app.playback.PlaybackService
import com.lunaplayer.app.playback.PlayerConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Deletes only uniquely named generated fixtures. Real Android decoding and provider consent. */
@RunWith(AndroidJUnit4::class)
class TrackDeletionRuntimeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    @Test fun libraryMoreMenuWarnsIrreversibleAndCancelPreservesFileAndReferences() {
        Fixture().use { fixture ->
            val vm = fixture.vm
            clickDescription("Options for ${fixture.first.title}")
            scrollToTrackAction("Delete from device")
            clickText("Delete from device")
            await("delete warning") { findText("Delete FROM DEVICE?") != null }
            assertNotNull(findText("IRREVERSIBLE"))
            clickText("Cancel")
            await("confirmation canceled") { vm.deletions.state.value == null }
            assertTrue(fixture.firstFile.exists())
            assertArrayEquals(fixture.firstBytes, fixture.firstFile.readBytes())
            assertReferencesKept(fixture)
            assertTrue(vm.player.state.value.queueSource.isEmpty())
        }
    }

    @Test fun cancelingSourceGuardResumesNativeClockThenDeletingCurrentRemovesEveryAlias() {
        Fixture().use { fixture ->
            val vm = fixture.vm
            main { vm.player.play(fixture.tracks, 0) }
            await("native fixture playback") { vm.player.state.value.isPlaying && vm.player.state.value.positionMs > 650 }
            val before = vm.player.state.value
            val guard = runBlocking { vm.player.prepareForDeletion(fixture.first) }.also { fixture.testGuard = it }
            await("decoder released") { !vm.player.state.value.isPlaying }
            val held = vm.player.state.value.positionMs
            runBlocking { vm.player.completeDeletion("unrelated-token", emptySet()) }
            SystemClock.sleep(300)
            assertFalse("Only the owner can release the deletion lease", vm.player.state.value.isPlaying)
            assertEquals("Native position stays held", held, vm.player.state.value.positionMs)
            assertReferencesKept(fixture)
            runBlocking { vm.player.completeDeletion(guard, emptySet()) }
            await("canceled guard resumes native clock") { vm.player.state.value.isPlaying && vm.player.state.value.positionMs > before.positionMs + 300 }
            assertTrue(fixture.firstFile.exists())
            assertEquals(fixture.tracks.map { it.id }, vm.player.state.value.queueSource.map { it.id })

            val pausedGuard = runBlocking { vm.player.prepareForDeletion(fixture.first) }.also { fixture.testGuard = it }
            await("second decoder guard held") { !vm.player.state.value.isPlaying }
            val pausedPosition = vm.player.state.value.positionMs
            // An actual media-session Pause is allowed while decoding is suspended.
            // Android protects its headphone-disconnect broadcast from app senders.
            lateinit var pauseFuture: com.google.common.util.concurrent.ListenableFuture<MediaController>
            main { pauseFuture = MediaController.Builder(context, SessionToken(context,
                ComponentName(context, PlaybackService::class.java))).buildAsync() }
            val pauseController = pauseFuture.get(5, TimeUnit.SECONDS)
            try { main { pauseController.pause() }; SystemClock.sleep(200) }
            finally { main { pauseController.release() } }
            runBlocking { vm.player.completeDeletion(pausedGuard, emptySet()) }
            SystemClock.sleep(350)
            assertFalse("Headphone disconnect during deletion must preserve the new pause intent", vm.player.state.value.isPlaying)
            assertEquals("Canceled deletion stays at the held native position", pausedPosition, vm.player.state.value.positionMs)
            assertTrue(fixture.firstFile.exists())
            assertReferencesKept(fixture)
            main { vm.player.togglePlayPause() }
            await("explicit play after guarded pause advances native clock") {
                vm.player.state.value.isPlaying && vm.player.state.value.positionMs > pausedPosition + 200
            }

            val recoveries = vm.player.state.value.engineRecoveries
            main { vm.deletions.request(fixture.first) }
            clickText("Delete from device")
            await("file and aliases deleted", diagnostics = {
                "file=${fixture.firstFile.exists()}, path=${fixture.firstFile.path}, canonical=${fixture.firstFile.canonicalPath}, " +
                    "confirmation=${vm.deletions.state.value}, message=${vm.library.value.message}, " +
                    "catalog=${vm.library.value.tracks.map { it.id to it.uri }}, " +
                    "queue=${vm.player.state.value.queueSource.map { it.id to it.uri }}, " +
                    "error=${vm.player.state.value.error}, journal=${runBlocking { TrackDeletionRepository(context).pending() }}"
            }) {
                !fixture.firstFile.exists() && vm.deletions.state.value == null &&
                    vm.library.value.tracks.none { it.uri == fixture.first.uri } &&
                    vm.player.state.value.queueSource.none { it.uri == fixture.first.uri }
            }
            assertEquals(listOf(fixture.other.id), vm.player.state.value.queueSource.map { it.id })
            assertTrue(fixture.otherFile.exists())
            assertFalse(fixture.first.id in vm.library.value.favorites)
            assertFalse(fixture.alias.id in vm.library.value.favorites)
            assertTrue(fixture.other.id in vm.library.value.favorites)
            assertEquals(listOf(fixture.other.id), vm.library.value.playlists.single { it.id == fixture.playlist.id }.trackIds)
            await("survivor decodes") { vm.player.state.value.isPlaying && vm.player.state.value.currentTrack?.id == fixture.other.id && vm.player.state.value.positionMs > 350 }
            val position = vm.player.state.value.positionMs
            await("survivor clock advances") { vm.player.state.value.positionMs > position + 300 }
            assertEquals("Deletion does not trigger hidden engine recovery", recoveries, vm.player.state.value.engineRecoveries)
            assertNull(vm.player.state.value.error)
            assertNull(runBlocking { TrackDeletionRepository(context).pending() })
            Log.i("LunaRuntimeAcceptance", "delete source: token cancellation resumed native clock; wrong token ignored; intervening media Pause stayed paused until explicit Play; current source + URI alias removed; survivor decoded, recoveries=$recoveries, underruns=${vm.player.state.value.audioUnderruns}")
        }
    }

    @Test @SdkSuppress(minSdkVersion = 30)
    fun androidMediaStoreConsentCancelKeepsFileAndApprovalDeletesOnlyFixture() {
        val audio = AudioFixtures.tracks(context).first()
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "luna-delete-test-${System.nanoTime()}.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/LunaDeletionTests")
        }))
        try {
            resolver.openOutputStream(uri)!!.use { output -> resolver.openInputStream(Uri.parse(audio.uri))!!.use { it.copyTo(output) } }
            val track = audio.copy(id = "media:${ContentUris.parseId(uri)}", uri = uri.toString(), title = "Android deletion fixture")
            Fixture(extra = track).use { fixture ->
                val vm = fixture.vm
                main { vm.player.play(listOf(track, fixture.other), 0) }
                await("media fixture decoding") { vm.player.state.value.isPlaying && vm.player.state.value.positionMs > 500 }
                main { vm.deletions.request(track) }
                clickText("Delete from device")
                await("Android consent launched") { vm.deletions.state.value?.prompt?.launched == true }
                await("native consent cancel button") { systemButton(false) != null }
                val pending = requireNotNull(runBlocking { TrackDeletionRepository(context).pending() })
                assertTrue("Pending platform mutation is durable", pending.awaitingSystemResult)
                requireNotNull(systemButton(false)).performAction(AccessibilityNodeInfo.ACTION_CLICK)
                await("Android cancellation returned") { vm.deletions.state.value == null }
                assertTrue("Canceled source still exists", exists(uri))
                assertTrue(vm.library.value.tracks.any { it.uri == uri.toString() })
                val resumed = vm.player.state.value.positionMs
                await("native playback resumes after permission cancellation") { vm.player.state.value.isPlaying && vm.player.state.value.positionMs > resumed + 250 }
                main { vm.deletions.request(track) }
                clickText("Delete from device")
                await("Android delete approval button") { systemButton(true) != null }
                requireNotNull(systemButton(true)).performAction(AccessibilityNodeInfo.ACTION_CLICK)
                await("Android deleted fixture and Luna cleaned references") {
                    !exists(uri) && vm.deletions.state.value == null && vm.library.value.tracks.none { it.uri == uri.toString() } &&
                        vm.player.state.value.queueSource.none { it.uri == uri.toString() }
                }
                assertTrue(fixture.otherFile.exists())
                assertEquals(fixture.other.id, vm.player.state.value.currentTrack?.id)
                Log.i("LunaRuntimeAcceptance", "MediaStore createDeleteRequest: native cancel retained fixture and resumed decoding; native approval permanently removed only disposable fixture and queue references")
            }
        } finally { runCatching { resolver.delete(uri, null, null) } }
    }

    @Test fun coldServiceRestoresPendingDeletionGuardBeforeAnyActivityOrPlayback() {
        val generated = AudioFixtures.tracks(context).first()
        val file = File.createTempFile("delete-cold-service-", ".wav", File(context.filesDir, "imports").apply { mkdirs() })
        File(Uri.parse(generated.uri).path!!).copyTo(file, overwrite = true)
        val track = generated.copy(id = "import:delete-cold-service", uri = Uri.fromFile(file).toString())
        val repository = TrackDeletionRepository(context)
        lateinit var player: PlayerConnection
        var token: String? = null
        var foreground: ActivityScenario<MainActivity>? = null
        try {
            // Android 15 requires foreground eligibility for a fresh audio-focus request.
            foreground = ActivityScenario.launch(MainActivity::class.java)
            main { player = PlayerConnection(context) }
            await("initial deletion controller") { player.state.value.connected }
            main { player.play(listOf(track), 0) }
            await("cold deletion source decoding") { player.state.value.isPlaying && player.state.value.positionMs > 450 }
            val target = runBlocking { repository.prepare(track) }
            token = runBlocking { player.prepareForDeletion(track) }
            foreground.close()
            foreground = null
            runBlocking { repository.remember(target, requireNotNull(token), awaitingSystemResult = true) }
            main { player.release() }
            context.stopService(Intent(context, PlaybackService::class.java))
            await("old guarded service destroyed") { context.getSystemService(ActivityManager::class.java).getRunningServices(100)
                .none { it.service.className == PlaybackService::class.java.name } }
            main { player = PlayerConnection(context) }
            await("cold service restored guarded queue") { player.state.value.connected && player.state.value.queueSource.any { it.id == track.id } }
            assertFalse(player.state.value.isPlaying)
            val held = player.state.value.positionMs
            main { player.togglePlayPause() }
            SystemClock.sleep(400)
            assertFalse("External play must stay blocked without a LunaViewModel", player.state.value.isPlaying)
            assertEquals(held, player.state.value.positionMs)
            assertTrue(file.exists())
            assertTrue(requireNotNull(runBlocking { repository.pending() }).awaitingSystemResult)
            runBlocking {
                repository.remember(target, requireNotNull(token), awaitingSystemResult = false)
                player.completeDeletion(requireNotNull(token), emptySet())
                repository.forget()
            }
            foreground = ActivityScenario.launch(MainActivity::class.java)
            main { player.togglePlayPause() }
            await("resolved cold guard allows native playback") { player.state.value.isPlaying && player.state.value.positionMs > held + 200 }
            Log.i("LunaRuntimeAcceptance", "pending deletion journal guarded cold service before any Activity/VM; external Play blocked until journal-owned resolution")
        } finally {
            runCatching { runBlocking { token?.let { player.completeDeletion(it, emptySet()) }; repository.forget() } }
            main { player.clearQueue(); player.release() }
            foreground?.close()
            context.stopService(Intent(context, PlaybackService::class.java))
            file.delete()
        }
    }

    private fun assertReferencesKept(fixture: Fixture) {
        val state = fixture.vm.library.value
        assertTrue(state.tracks.any { it.uri == fixture.first.uri })
        assertTrue(fixture.first.id in state.favorites)
        assertTrue(fixture.alias.id in state.favorites)
        assertEquals(fixture.tracks.map { it.id }, state.playlists.single { it.id == fixture.playlist.id }.trackIds)
    }

    private inner class Fixture(extra: Track? = null) : AutoCloseable {
        private val store = LibraryStore(context)
        private val oldImports = store.importedTracks
        private val oldCatalog = if (store.hasCachedCatalog) store.cachedTracks else emptyList()
        private val oldFavorites = store.favorites
        private val oldPlaylists = store.playlists
        private val oldSettings = store.settings
        private val generated: List<Track> = AudioFixtures.tracks(context)
        val firstFile: File = File.createTempFile("delete-native-first-", ".wav", File(context.filesDir, "imports").apply { mkdirs() })
        val otherFile: File = File.createTempFile("delete-native-other-", ".wav", firstFile.parentFile)
        val first: Track = generated[0].copy(id = "import:delete-native-first", uri = Uri.fromFile(firstFile).toString(), title = "Deletion fixture A", fileName = firstFile.name)
        val alias: Track = first.copy(id = "import:delete-native-alias")
        val other: Track = generated[1].copy(id = "import:delete-native-other", uri = Uri.fromFile(otherFile).toString(), title = "Deletion fixture B", fileName = otherFile.name)
        val tracks: List<Track> = listOf(first, alias, other)
        val firstBytes: ByteArray
        val playlist: Playlist
        private val scenario: ActivityScenario<MainActivity>
        lateinit var vm: LunaViewModel
        var testGuard: String? = null
        init {
            File(Uri.parse(generated[0].uri).path!!).copyTo(firstFile, overwrite = true)
            File(Uri.parse(generated[1].uri).path!!).copyTo(otherFile, overwrite = true)
            firstBytes = firstFile.readBytes()
            store.importedTracks = tracks
            store.cachedTracks = tracks + listOfNotNull(extra)
            store.settings = AppSettings()
            store.favorites = tracks.map { it.id }.toSet()
            store.playlists = emptyList()
            playlist = store.createPlaylist("Deletion runtime fixture")
            store.addToPlaylist(playlist.id, tracks.map { it.id })
            scenario = ActivityScenario.launch(MainActivity::class.java)
            scenario.onActivity { vm = ViewModelProvider(it)[LunaViewModel::class.java] }
            await("deletion fixture catalog") { vm.library.value.ready && vm.library.value.tracks.any { it.id == first.id } && vm.player.state.value.connected }
            main { vm.player.clearQueue(); vm.player.resetSound(); vm.player.setShuffle(false) }
            await("fixture empty queue") { vm.player.state.value.queueSource.isEmpty() }
        }
        override fun close() {
            runCatching { runBlocking {
                testGuard?.let { vm.player.completeDeletion(it, emptySet()) }
                TrackDeletionRepository(context).pending()?.let { vm.player.completeDeletion(it.guardToken, setOf(first.uri, other.uri)) }
                TrackDeletionRepository(context).forget()
            } }
            main { vm.player.clearQueue() }
            scenario.close()
            firstFile.delete(); otherFile.delete()
            store.importedTracks = oldImports; store.cachedTracks = oldCatalog
            store.favorites = oldFavorites; store.playlists = oldPlaylists; store.settings = oldSettings
        }
    }

    private fun exists(uri: Uri): Boolean = context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)
    private fun await(label: String, diagnostics: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) { if (condition()) return; SystemClock.sleep(50) }
        assertTrue("Timed out: $label. ${diagnostics()}", condition())
    }
    private fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun walk(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (predicate(node)) return node
            for (index in 0 until node.childCount) walk(node.getChild(index))?.let { return it }
            return null
        }
        return walk(automation.rootInActiveWindow)
    }
    private fun findText(text: String) = find { it.text?.toString() == text }
    private fun scrollToTrackAction(text: String) {
        // ACTION_CLICK returns before the modal's separate window has entered Android's
        // accessibility tree. The old Library window can have no scrollable content.
        await("track options accessibility window") {
            find { it.contentDescription?.toString() == "Close track options" && it.isVisibleToUser } != null
        }
        fun forwardScroller() = find { node ->
            // Select the LazyColumn collection, not the sheet or the adjustable scrollbar.
            node.collectionInfo != null && node.refresh() && node.isVisibleToUser && node.isScrollable &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
        }
        fun visibleTarget(): AccessibilityNodeInfo? {
            val node = findText(text) ?: return null
            // Android can update a lazy collection while retaining its children's old bounds.
            // refresh() requests the node from the accessibility provider, bypassing that cache.
            return node.takeIf { it.refresh() && it.text?.toString() == text && it.isVisibleToUser }
        }
        fun scrollingDiagnostics(): String {
            val nodes = mutableListOf<String>()
            fun walk(node: AccessibilityNodeInfo?) {
                if (node == null) return
                if (node.isScrollable || node.collectionInfo != null || node.text != null || node.contentDescription != null) {
                    val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                    val collection = node.collectionInfo
                    nodes += "class=${node.className}, text=${node.text}, description=${node.contentDescription}, visible=${node.isVisibleToUser}, " +
                        "collection=${collection?.rowCount}x${collection?.columnCount}, bounds=$bounds, " +
                        "actions=${node.actionList.map { it.id }}, children=${node.childCount}"
                }
                for (index in 0 until node.childCount) walk(node.getChild(index))
            }
            walk(automation.rootInActiveWindow)
            return nodes.joinToString("; ")
        }
        // The accessibility tree can retain the previous scroll position during Compose's
        // animated scroll. Wait for its events to settle and reacquire both target and list.
        automation.waitForIdle(200, 5_000)
        if (visibleTarget() != null) return
        var acceptedScrolls = 0
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            automation.waitForIdle(200, 5_000)
            if (visibleTarget() != null) {
                assertTrue("A hidden track action is reached through accepted Android accessibility scrolling", acceptedScrolls > 0)
                Log.i("LunaRuntimeAcceptance", "Track action visible after $acceptedScrolls accepted accessibility scrolls: $text")
                return
            }
            val scroller = forwardScroller()
            if (scroller != null) {
                val accepted = scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                if (accepted) acceptedScrolls++
                Log.i("LunaRuntimeAcceptance", "Track action accessibility scroll accepted=$accepted: ${scrollingDiagnostics()}")
            }
            SystemClock.sleep(80)
        }
        error("Track action not found: $text; acceptedScrolls=$acceptedScrolls; ${scrollingDiagnostics()}")
    }
    private fun clickText(text: String) { await(text) { findText(text) != null }; click(requireNotNull(findText(text))) }
    private fun clickDescription(description: String) {
        await(description) { find { it.contentDescription?.toString() == description } != null }
        click(requireNotNull(find { it.contentDescription?.toString() == description }))
    }
    private fun click(node: AccessibilityNodeInfo) {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        assertTrue("Clickable ${node.text ?: node.contentDescription}", target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }
    private fun systemButton(approve: Boolean): AccessibilityNodeInfo? = find {
        val label = it.text?.toString().orEmpty()
        it.packageName?.toString() != context.packageName && it.isClickable &&
            if (approve) label.equals("Delete", true) || label.equals("Allow", true)
            else label.equals("Cancel", true) || label.equals("Don't allow", true) || label.equals("Deny", true)
    }
}
