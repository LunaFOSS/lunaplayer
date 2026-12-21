package com.lunaplayer.app.data

import android.Manifest
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryRepositoryTest {
    private val application: Application get() = ApplicationProvider.getApplicationContext()

    @Test fun revokedAudioPermissionCannotSilentlyReplaceLibraryWithEmptyScan() {
        shadowOf(application).denyPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        assertThrows(SecurityException::class.java) {
            runBlocking { LibraryRepository(application).scan() }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun decodedAlbumThumbnailsAreSharedAcrossTracksSizesAndRepositoryRestarts() = runBlocking {
        val provider = artworkProvider()
        val first = Track("media:1", "content://audio/1", "One", artworkUri = "content://luna.test.artwork/album/1")
        val second = first.copy(id = "media:2", uri = "content://audio/2", size = 1_000)
        val repository = LibraryRepository(application)
        val thumbnail = repository.thumbnail(first, 160)
        assertNotNull(thumbnail)
        assertTrue(thumbnail!!.width <= 192)
        assertSame(thumbnail, repository.thumbnail(second, 160))
        assertSame(thumbnail, repository.cachedThumbnail(second, 64, allowEmbedded = true))
        assertEquals(2, provider.opens.get()) // one bounds read and one sampled decode
        assertNotNull(LibraryRepository(application).thumbnail(second, 160))
        assertEquals(2, provider.opens.get()) // persisted thumbnail; no provider/tag read after restart
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun backgroundTrimReleasesCachedThumbnailsWithoutInvalidatingViewsOrDiskCache() = runBlocking {
        val provider = artworkProvider()
        val track = Track("media:1", "content://audio/1", "One", artworkUri = "content://luna.test.artwork/album/1")
        val repository = LibraryRepository(application)
        val visible = requireNotNull(repository.thumbnail(track))
        repository.observeMemoryPressure().use {
            application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNull(repository.cachedThumbnail(track))
            assertFalse(visible.isRecycled)
            assertNotNull(repository.thumbnail(track))
            assertEquals(2, provider.opens.get())
        }
        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertNotNull(repository.cachedThumbnail(track))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thumbnailReadsAreBoundedAndRowsWithoutAlbumArtDoNotOpenAudioFiles() = runBlocking {
        val provider = artworkProvider().apply { delayMs = 15 }
        val repository = LibraryRepository(application)
        assertNull(repository.thumbnail(Track("media:none", "content://luna.test.artwork/audio/1", "No art"), 160))
        assertEquals(0, provider.opens.get())
        (0 until 12).map { index -> async(Dispatchers.Default) {
            repository.thumbnail(Track("media:$index", "content://audio/$index", "Track",
                artworkUri = "content://luna.test.artwork/album/$index"), 160)
        } }.awaitAll().forEach { assertNotNull(it) }
        assertTrue("Artwork reads must stay within two concurrent workers", provider.maximum.get() <= 2)
    }

    private fun artworkProvider(): CountingArtworkProvider {
        File(application.cacheDir, "art-thumbnails-v1").deleteRecursively()
        val image = File(application.filesDir, "test-cover.png")
        Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
            image.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
            recycle()
        }
        return CountingArtworkProvider(image).also {
            it.attachInfo(application, ProviderInfo().apply { authority = "luna.test.artwork" })
            ShadowContentResolver.registerProviderInternal("luna.test.artwork", it)
        }
    }

    private class CountingArtworkProvider(private val file: File) : ContentProvider() {
        val opens = AtomicInteger()
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        var delayMs = 0L
        override fun onCreate() = true
        override fun getType(uri: Uri) = "image/png"
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            opens.incrementAndGet()
            maximum.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            try {
                if (delayMs > 0) Thread.sleep(delayMs)
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } finally { active.decrementAndGet() }
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }

}
