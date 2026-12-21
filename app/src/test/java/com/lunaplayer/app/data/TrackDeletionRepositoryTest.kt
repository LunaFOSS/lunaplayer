package com.lunaplayer.app.data

import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class TrackDeletionRepositoryTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private fun audio(file: File) = Track("delete-fixture", Uri.fromFile(file).toString(), "Disposable file", fileName = file.name)
    private fun fixture(): File = File.createTempFile("deletion-test-", ".wav", File(app.filesDir, "imports").apply { mkdirs() }).apply { writeBytes(byteArrayOf(4, 2, 1)) }

    @Test fun privateCopyDeletionIsVerifiedAndJournalSurvivesRepositoryRecreation() = runBlocking {
        val file = fixture()
        val original = File.createTempFile("original-outside-luna-", ".wav", app.cacheDir).apply { writeBytes(file.readBytes()) }
        val repo = TrackDeletionRepository(app)
        try {
            val target = repo.prepare(audio(file))
            repo.remember(target, "owned-token", awaitingSystemResult = true)
            val restored = requireNotNull(TrackDeletionRepository(app).pending())
            assertEquals(target, restored.target)
            assertEquals("owned-token", restored.guardToken)
            assertTrue(restored.awaitingSystemResult)
            assertEquals(DeleteStep.Deleted, repo.delete(target))
            assertFalse(file.exists())
            assertTrue(original.exists())
            assertEquals(SourcePresence.ABSENT, repo.probe(target))
            repo.forget()
            assertNull(repo.pending())
        } finally { file.delete(); original.delete(); repo.forget() }
    }

    @Test fun otherPrivateFilesAndDirectoryTraversalCannotBeDeleted() = runBlocking {
        val outside = File.createTempFile("keep-private-", ".wav", app.filesDir).apply { writeText("keep me") }
        val repo = TrackDeletionRepository(app)
        try {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.prepare(audio(outside)) } }
            val traversal = audio(outside).copy(uri = Uri.fromFile(File(app.filesDir, "imports/../${outside.name}")).toString())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.prepare(traversal) } }
            assertEquals("keep me", outside.readText())
        } finally { outside.delete() }
    }

    @Test fun privateDirectoryAliasIsAllowedButLeafSymlinksAreRejected() = runBlocking {
        val file = fixture()
        val rootAlias = File(app.cacheDir, "imports-alias-${System.nanoTime()}")
        val leafAlias = File(file.parentFile, "leaf-alias-${System.nanoTime()}.wav")
        val outside = File.createTempFile("outside-imports-", ".wav", app.cacheDir).apply { writeText("keep") }
        val outsideAlias = File(file.parentFile, "outside-alias-${System.nanoTime()}.wav")
        val repo = TrackDeletionRepository(app)
        try {
            Files.createSymbolicLink(rootAlias.toPath(), file.parentFile.toPath())
            Files.createSymbolicLink(leafAlias.toPath(), file.toPath())
            Files.createSymbolicLink(outsideAlias.toPath(), outside.toPath())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.prepare(audio(leafAlias)) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.prepare(audio(outsideAlias)) } }
            val target = repo.prepare(audio(File(rootAlias, file.name)))
            assertEquals(DeleteStep.Deleted, repo.delete(target))
            assertFalse(file.exists())
            assertEquals("keep", outside.readText())
        } finally {
            rootAlias.delete(); leafAlias.delete(); outsideAlias.delete(); file.delete(); outside.delete()
        }
    }

    @Test fun documentCapabilityFailureAndFalseSuccessKeepSourceBytes() = runBlocking {
        val file = fixture()
        val original = file.readBytes()
        val provider = register(file)
        val track = audio(file).copy(uri = DocumentsContract.buildDocumentUri(AUTHORITY, "fixture").toString())
        val repo = TrackDeletionRepository(app)
        try {
            provider.supported = false
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.prepare(track) } }
            assertEquals(0, provider.deletes)
            provider.supported = true
            val target = repo.prepare(track)
            provider.fail = true
            assertThrows(UnsupportedOperationException::class.java) { runBlocking { repo.delete(target) } }
            assertArrayEquals(original, file.readBytes())
            provider.fail = false; provider.lie = true
            assertThrows(IllegalStateException::class.java) { runBlocking { repo.delete(target) } }
            assertArrayEquals(original, file.readBytes())
            provider.lie = false
            assertEquals(DeleteStep.Deleted, repo.delete(target))
            assertFalse(file.exists())
        } finally { file.delete() }
    }

    @Test fun documentPermissionRequestDoesNotMutateAndWrongDocumentGrantIsRejected() = runBlocking {
        val file = fixture(); val original = file.readBytes()
        val provider = register(file).apply { deny = true }
        val track = audio(file).copy(uri = DocumentsContract.buildDocumentUri(AUTHORITY, "fixture").toString())
        val repo = TrackDeletionRepository(app)
        try {
            val target = repo.prepare(track)
            assertEquals(DeleteStep.DocumentGrant, repo.delete(target))
            assertEquals(0, provider.deletes)
            assertArrayEquals(original, file.readBytes())
            assertThrows(IllegalArgumentException::class.java) { runBlocking {
                repo.retainDocumentGrant(target, DocumentsContract.buildDocumentUri(AUTHORITY, "different"), 3)
            } }
            assertEquals(SourcePresence.PRESENT, repo.probe(target))
        } finally { file.delete() }
    }

    @Test fun aliasesUseUrisAndVolumesInsteadOfDuplicateIdsOrStaleDisplayPaths() {
        val external = Track("media:42", "content://media/external/audio/media/42", "One", folder = "/Music", fileName = "same.wav")
        val target = DeleteTarget(external, external.uri, DeleteSourceKind.MEDIA, DeletionIdentity.keys(external))
        assertTrue(target.matches(external.copy(id = "import:alias", uri = "content://com.android.providers.media.documents/document/audio%3A42")))
        assertFalse(target.matches(external.copy(uri = "content://media/internal/audio/media/42")))
        assertFalse(target.matches(external.copy(uri = "content://media/1234-ABCD/audio/media/42")))
        assertFalse(target.matches(external.copy(uri = "content://media/external/audio/media/43")))
        val file = Track("private", "file:///data/user/0/com.lunaplayer.app/files/imports/song.wav", "Song")
        val privateTarget = DeleteTarget(file, file.uri, DeleteSourceKind.PRIVATE_IMPORT, DeletionIdentity.keys(file))
        assertTrue(privateTarget.matches(file.copy(uri = "file:/data/user/0/com.lunaplayer.app/files/imports/song.wav", id = "alias")))
        assertFalse(privateTarget.matches(external.copy(folder = "/data/user/0/com.lunaplayer.app/files/imports", fileName = "song.wav")))
    }

    @Test fun deletingAliasesPrunesFavoritesPlaylistsAndImportsWithoutTouchingSurvivors() {
        val store = LibraryStore(app)
        val one = Track("one", "file:///first.wav", "First")
        val alias = one.copy(id = "alias")
        val other = Track("other", "file:///other.wav", "Other")
        store.importedTracks = listOf(one, alias, other)
        store.favorites = setOf(one.id, alias.id, other.id)
        val list = store.createPlaylist("Deletion fixture")
        store.addToPlaylist(list.id, listOf(one.id, alias.id, other.id))
        store.removeDeletedTracks(setOf(one.id), setOf(one.uri))
        assertEquals(listOf(other), store.importedTracks)
        assertEquals(setOf(other.id), store.favorites)
        assertEquals(listOf(other.id), store.playlists.single { it.id == list.id }.trackIds)
    }

    private fun register(file: File): DeleteFixtureProvider {
        val name = ComponentName(app.packageName, DeleteFixtureProvider::class.java.name)
        val info = ProviderInfo().apply {
            authority = AUTHORITY; packageName = app.packageName; this.name = name.className
            exported = true; grantUriPermissions = true; readPermission = "android.permission.MANAGE_DOCUMENTS"; writePermission = readPermission
        }
        shadowOf(app.packageManager).addOrUpdateProvider(info)
        shadowOf(app.packageManager).addIntentFilterForProvider(name, IntentFilter(DocumentsContract.PROVIDER_INTERFACE))
        return DeleteFixtureProvider(file).also {
            it.attachInfo(app, info)
            ShadowContentResolver.registerProviderInternal(AUTHORITY, it)
        }
    }
    private class DeleteFixtureProvider(private val file: File) : DocumentsProvider() {
        var supported = true; var fail = false; var lie = false; var deny = false; var deletes = 0
        override fun onCreate() = true
        override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))
        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
            if (!file.exists()) throw FileNotFoundException()
            val columns = projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_FLAGS)
            return MatrixCursor(columns).apply { addRow(columns.map { column -> when (column) {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> documentId
                DocumentsContract.Document.COLUMN_FLAGS -> if (supported) DocumentsContract.Document.FLAG_SUPPORTS_DELETE else 0
                else -> null
            } }) }
        }
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor = queryRoots(projection)
        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        override fun deleteDocument(documentId: String) {
            if (deny) throw SecurityException("Read-only fixture")
            deletes++
            if (fail) throw UnsupportedOperationException("Fixture refuses deletion")
            if (!lie) check(file.delete())
        }
    }
    companion object { private const val AUTHORITY = "luna.delete.fixture" }
}
