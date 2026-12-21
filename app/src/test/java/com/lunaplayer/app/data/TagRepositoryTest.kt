package com.lunaplayer.app.data

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagRepositoryTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    @Before fun cleanRecovery() { File(app.filesDir, "tag-recovery").deleteRecursively() }

    @Test fun savedFileIsRereadAndRecoveryCopyIsRemovedOnlyAfterVerification() = runBlocking {
        val file = fixture()
        val track = track(file)
        val repository = TagRepository(app)
        val baseline = repository.read(track)
        val stream = AudioTags.audioFingerprint(file)
        val updated = repository.save(track, baseline, editTitle(baseline))
        assertEquals("Updated title", updated.title)
        assertEquals(stream, AudioTags.audioFingerprint(file))
        assertFalse(repository.hasRecovery(track))
        assertEquals(listOf("Updated title"), repository.read(updated).fields.single { it.key == "TIT2" }.values)
    }

    @Test fun staleSnapshotCannotOverwriteAFileChangedByAnotherEditor() = runBlocking {
        val file = fixture(); val track = track(file); val repository = TagRepository(app)
        val before = repository.read(track)
        file.appendBytes(byteArrayOf(10, 20, 30))
        val actual = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.save(track, before, editTitle(before)) } }
        assertArrayEquals(actual, file.readBytes())
        assertFalse(repository.hasRecovery(track))
    }

    @Test fun writeGrantIsRequestedBeforeAnyModification() = runBlocking {
        val file = fixture(); val original = file.readBytes()
        val provider = register(file).apply { denyWrites = true }
        val track = track(file).copy(uri = "content://luna.tags.test/audio")
        val repository = TagRepository(app); val baseline = repository.read(track)
        val failure = assertThrows(TagWritePermissionRequired::class.java) { runBlocking { repository.save(track, baseline, editTitle(baseline)) } }
        assertTrue(failure.documentGrant)
        assertEquals(0, provider.writes)
        assertArrayEquals(original, file.readBytes())
    }

    @Test @Config(sdk = [28]) fun legacyMediaStoreUsesRuntimeStorageConsentBeforeWriting() = runBlocking {
        val file = fixture(); val original = file.readBytes()
        val provider = FixtureProvider(file, app.cacheDir).apply { denyWrites = true }
        provider.attachInfo(app, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        val repository = TagRepository(app)
        val baseline = repository.read(track(file))
        val media = track(file).copy(uri = "content://media/external/audio/media/42")
        val failure = assertThrows(TagWritePermissionRequired::class.java) { runBlocking { repository.save(media, baseline, editTitle(baseline)) } }
        assertTrue(failure.legacyWritePermission)
        assertFalse(failure.documentGrant)
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun failedProviderVerificationRollsBackTheOriginalBytes() = runBlocking {
        val file = fixture(); val original = file.readBytes()
        val provider = register(file).apply { returnWrongVerification = true }
        val track = track(file).copy(uri = "content://luna.tags.test/audio")
        val repository = TagRepository(app); val baseline = repository.read(track)
        assertThrows(IllegalStateException::class.java) { runBlocking { repository.save(track, baseline, editTitle(baseline)) } }
        assertTrue(provider.writes >= 3)
        assertArrayEquals(original, file.readBytes())
        assertFalse(repository.hasRecovery(track))
    }

    @Test fun interruptedWriteCanRestoreFromTheDurableOriginal() = runBlocking {
        val file = fixture(); val track = track(file); val original = file.readBytes()
        val directory = File(app.filesDir, "tag-recovery/interrupted").apply { mkdirs() }
        file.copyTo(File(directory, "original.mp3"))
        File(directory, "recovery.json").writeText(JSONObject().put("uri", track.uri).put("file", "original.mp3").toString())
        file.writeBytes(byteArrayOf(1, 2, 3))
        val repository = TagRepository(app)
        assertTrue(repository.hasRecovery(track))
        val restored = repository.restoreOriginal(track)
        assertEquals("Original title", restored.title)
        assertArrayEquals(original, file.readBytes())
        assertFalse(repository.hasRecovery(track))
    }

    private fun editTitle(snapshot: AudioTagSnapshot) = snapshot.fields.map { if (it.key == "TIT2") it.copy(values = listOf("Updated title")) else it }
    private fun fixture() = File.createTempFile("tag-repo-", ".mp3", app.cacheDir).also { file ->
        requireNotNull(javaClass.getResourceAsStream("/tag-fixtures/tone.mp3")).use { source -> file.outputStream().use { source.copyTo(it) } }
    }
    private fun track(file: File) = Track("test", file.toURI().toString(), "Original title", fileName = file.name, mimeType = "audio/mpeg", size = file.length())
    private fun register(file: File) = FixtureProvider(file, app.cacheDir).also {
        it.attachInfo(app, ProviderInfo().apply { authority = "luna.tags.test" })
        ShadowContentResolver.registerProviderInternal("luna.tags.test", it)
    }

    private class FixtureProvider(private val file: File, directory: File) : ContentProvider() {
        var denyWrites = false
        var returnWrongVerification = false
        var writes = 0
        private val wrong = File(directory, "wrong-provider-read").apply { writeBytes(byteArrayOf(3, 2, 1)) }
        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/mpeg"
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (mode.contains('w')) {
                if (denyWrites) throw SecurityException("Read-only grant")
                writes++
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
            }
            return ParcelFileDescriptor.open(if (returnWrongVerification && writes == 2) wrong else file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }
}
