package com.lunaplayer.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lunaplayer.app.data.AppSettings
import com.lunaplayer.app.data.LibraryStore
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Run on the isolated acceptance device. Uses generated PCM in the separate test APK. */
@RunWith(AndroidJUnit4::class)
class ExternalPlaybackRuntimeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val importsDirectory get() = File(context.filesDir, "imports")

    @Test fun externalOpenPlaysOnceWithoutImportAndExplicitPickerCanAddTheFile() {
        resetTestLibrary()

        val folder = UUID.randomUUID().toString()
        val unknown = Uri.parse("content://com.lunaplayer.app.test.external-audio/$folder/unlisted.wav")
        val knownUri = Uri.parse("content://com.lunaplayer.app.test.external-audio/$folder/saved.wav")
        val saved = Track("import:external-playback-saved", knownUri.toString(), "Saved song", artist = "Saved artist",
            fileName = "saved.wav", mimeType = "audio/wav", durationMs = 24_000)
        LibraryStore(context).apply {
            settings = AppSettings()
            importedTracks = listOf(saved)
            cachedTracks = listOf(saved)
        }
        val initialImports = importFileNames()
        val initialGrants = persistedReadGrants()
        assertEquals("The provider requires the sender's grant", PackageManager.PERMISSION_DENIED, readPermission(unknown))
        assertEquals(PackageManager.PERMISSION_DENIED, readPermission(knownUri))

        var launched: MainActivity? = null
        var playerModel: LunaViewModel? = null
        try {
            val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
            val activity = try {
                sendFromOtherApp(unknown)
                requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 15_000) as? MainActivity) {
                    "External ACTION_VIEW did not open MainActivity"
                }
            } finally { instrumentation.removeMonitor(monitor) }
            launched = activity
            lateinit var model: LunaViewModel
            instrumentation.runOnMainSync { model = ViewModelProvider(activity)[LunaViewModel::class.java] }
            playerModel = model

            await("initial catalog on cold external launch") { model.library.value.ready }
            awaitAudio(model, "unlisted source") { track -> track.id.startsWith("external:") && track.uri == unknown.toString() }
            assertEquals(PackageManager.PERMISSION_GRANTED, readPermission(unknown))
            assertUnchanged(model, saved, initialImports, initialGrants)

            sendFromOtherApp(knownUri)
            awaitAudio(model, "existing library identity on warm external launch") { track ->
                track.id == saved.id && track.title == saved.title && track.uri == knownUri.toString()
            }
            assertEquals(PackageManager.PERMISSION_GRANTED, readPermission(knownUri))
            assertUnchanged(model, saved, initialImports, initialGrants)

            // Deliver a document-picker result from the in-app button. The provider's grant is
            // temporary, so the normal explicit import path should save its own readable copy.
            sendFromOtherApp(unknown, grantForPicker = true)
            click("Settings")
            click("Library & scanning")
            val documents = IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
                addDataType("*/*")
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            val picker = instrumentation.addMonitor(documents,
                Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(unknown)), true)
            try {
                click("Open audio files")
                await("explicit import result persisted") {
                    model.library.value.totalCount == 2 && model.library.value.message?.startsWith("Added 1 track") == true
                }
                assertEquals(1, picker.hits)
            } finally { instrumentation.removeMonitor(picker) }
            val imports = LibraryStore(context).importedTracks
            assertEquals(2, imports.size)
            assertTrue(saved in imports)
            assertEquals("unlisted.wav", imports.single { it.id != saved.id }.fileName)
            assertEquals(initialImports.size + 1, importFileNames().size)
            assertEquals("Adding a file must not replace the playing song", saved.id, model.player.state.value.currentTrack?.id)
            Log.i("LunaRuntimeAcceptance", "Cross-app playback: cold unlisted and warm saved WAV decoded with sender URI grants; " +
                "catalog, import files and persisted grants held steady and no add notice appeared. " +
                "The in-app picker added one track and one private copy while playback continued.")
        } finally {
            val model = playerModel
            if (model != null) {
                instrumentation.runOnMainSync { model.player.clearQueue() }
                await("test queue cleanup") { model.player.state.value.queueSource.isEmpty() }
            }
            instrumentation.runOnMainSync { launched?.finish() }
            context.stopService(Intent(context, PlaybackService::class.java))
            importsDirectory.listFiles()?.filter { it.name !in initialImports }?.forEach { it.delete() }
        }
    }

    private fun assertUnchanged(model: LunaViewModel, saved: Track, files: Set<String>, grants: Set<Uri>) {
        val library = model.library.value
        assertEquals(listOf(saved), library.tracks)
        assertEquals(1, library.totalCount)
        assertNull(library.message)
        assertEquals("No transient Added message was emitted", 0L, library.messageId)
        val disk = LibraryStore(context)
        assertEquals(listOf(saved), disk.importedTracks)
        assertEquals(listOf(saved), disk.cachedTracks)
        assertEquals(files, importFileNames())
        assertEquals(grants, persistedReadGrants())
    }

    private fun awaitAudio(model: LunaViewModel, description: String, trackMatches: (Track) -> Boolean) {
        await("real 48 kHz PCM output for $description") {
            model.player.state.value.let { state ->
                state.currentTrack?.let(trackMatches) == true && state.isPlaying && state.positionMs >= 300 &&
                    state.audioPath.sourceRate == 48_000 && state.audioPath.dspFrames > 0 && state.error == null
            }
        }
        val position = model.player.state.value.positionMs
        await("advancing native audio clock for $description") {
            model.player.state.value.let { state ->
                state.currentTrack?.let(trackMatches) == true && state.isPlaying && state.positionMs > position + 150
            }
        }
    }

    private fun sendFromOtherApp(uri: Uri, grantForPicker: Boolean = false) {
        val sender = Intent().setClassName(instrumentation.context.packageName, ExternalPlaybackSenderActivity::class.java.name)
            .setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("grantForPicker", grantForPicker)
        val automation = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= 29) automation.adoptShellPermissionIdentity("android.permission.START_ACTIVITIES_FROM_BACKGROUND")
        try { context.startActivity(sender) } finally { if (Build.VERSION.SDK_INT >= 29) automation.dropShellPermissionIdentity() }
    }

    private fun readPermission(uri: Uri): Int = context.checkUriPermission(
        uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
    )

    private fun importFileNames() = importsDirectory.list()?.toSet().orEmpty()
    private fun persistedReadGrants() = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()

    private fun click(label: String) {
        await("clickable $label in Luna Player") {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            if (root.packageName?.toString() != context.packageName) return@await false
            val pending = ArrayDeque(listOf(root))
            while (pending.isNotEmpty()) {
                val node = pending.removeFirst()
                if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) {
                    var target: AccessibilityNodeInfo? = node
                    while (target != null && target.refresh() && !target.isClickable) target = target.parent
                    if (target?.takeIf { it.refresh() && it.isVisibleToUser && it.isEnabled && it.isClickable }
                            ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return@await true
                }
                for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
            }
            false
        }
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do { if (condition()) return; SystemClock.sleep(50) } while (SystemClock.elapsedRealtime() < deadline)
        fail("Timed out waiting for $description")
    }
}
