package com.lunaplayer.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrackSharingTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var provider: FileProvider
    private lateinit var providerInfo: ProviderInfo

    @Before fun attachProviderForThisApplicationDirectory() {
        val authority = "${context.packageName}.files"
        providerInfo = requireNotNull(context.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA))
        // Robolectric creates a different filesDir for every method while AndroidX keeps
        // its static authority -> root cache. Real provider attachment clears that cache;
        // reproduce its lifecycle here instead of weakening the production path policy.
        provider = FileProvider().also {
            it.attachInfo(context, providerInfo)
            ShadowContentResolver.registerProviderInternal(authority, it)
        }
    }

    @After fun clearProviderDirectoryCache() {
        // Also leave no stale temporary-directory root for other Robolectric test classes.
        if (::provider.isInitialized) provider.attachInfo(context, providerInfo)
    }

    @Test fun importedFileUsesOriginalNameAndReadOnlyContentGrantWithoutCopyingAudio() = runBlocking {
        val directory = File(context.filesDir, "imports/share-test").apply { mkdirs() }
        val file = File(directory, "internal-hash.flac").apply { writeBytes(byteArrayOf(102, 76, 97, 67, 0, 1, 2)) }
        try {
            val chooser = trackShareChooser(context, Track("import:share", Uri.fromFile(file).toString(), "A title",
                fileName = "SAKURAスキップ.flac", mimeType = "audio/flac"))
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION") val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            @Suppress("DEPRECATION") val stream = requireNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertEquals("content", stream.scheme)
            assertEquals("${context.packageName}.files", stream.authority)
            assertEquals("audio/flac", send.type)
            assertEquals(stream, send.clipData!!.getItemAt(0).uri)
            assertEquals(stream, chooser.clipData!!.getItemAt(0).uri)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags)
            assertFalse(chooser.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
            assertArrayEquals(file.readBytes(), context.contentResolver.openInputStream(stream)!!.use { it.readBytes() })
            context.contentResolver.query(stream, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use {
                assertTrue(it.moveToFirst()); assertEquals("SAKURAスキップ.flac", it.getString(0))
            }
            assertEquals("No duplicate audio should be staged", listOf(file.name), directory.list()!!.toList())
        } finally { file.delete(); directory.delete() }
    }

    @Test fun sharingCannotExposeOtherPrivateFilesOrEscapeTheImportsRoot() = runBlocking {
        val secret = File(context.filesDir, "private-settings.json").apply { writeText("private") }
        try {
            val forged = Track("import:forged", "file://${context.filesDir}/imports/../${secret.name}", "Not audio")
            val error = runCatching { trackShareChooser(context, forged) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertTrue(runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", secret) }.isFailure)
        } finally { secret.delete() }
    }

    @Test fun missingFilesAndNonFileAudioSourcesReportFailure() = runBlocking {
        for (uri in listOf("file://${context.filesDir}/imports/missing.mp3", "https://example.com/audio.mp3")) {
            assertTrue(runCatching { trackShareChooser(context, Track("missing", uri, "Missing")) }.isFailure)
        }
    }

    @Test fun namesAndMimeFallbackPreserveRealAudioFormats() {
        val track = Track("name", "content://example/audio", "Title", fileName = "folder/SAKURA\nスキップ.FLAC")
        assertEquals("SAKURAスキップ.FLAC", trackShareDisplayName(track))
        assertEquals("audio/flac", trackShareMimeType(track, "application/octet-stream"))
        assertEquals("audio/ogg", trackShareMimeType(track, "audio/ogg"))
        assertEquals("audio/*", trackShareMimeType(track.copy(fileName = "unknown", mimeType = ""), null))
    }
}
