package com.lunaplayer.app.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException

/** Playback, metadata probing and waveform extraction share the same two local loaders. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun localAudioDataSources(context: Context): DataSource.Factory =
    DataSource.Factory { LocalAudioDataSource(context) }

@androidx.annotation.OptIn(UnstableApi::class)
private class LocalAudioDataSource(context: Context) : DataSource {
    private val content = ContentDataSource(context)
    private val file = FileDataSource()
    private var active: DataSource? = null

    override fun addTransferListener(listener: TransferListener) {
        content.addTransferListener(listener)
        file.addTransferListener(listener)
    }

    override fun open(dataSpec: DataSpec): Long {
        check(active == null)
        val source = when (dataSpec.uri.scheme) {
            ContentResolver.SCHEME_CONTENT -> content
            ContentResolver.SCHEME_FILE -> file
            else -> throw IOException("Expected a local audio file.")
        }
        // Media3 calls close even for a failed open. Retain the delegate until then.
        active = source
        return source.open(dataSpec)
    }

    override fun getUri(): Uri? = active?.uri

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(active).read(buffer, offset, length)

    override fun close() {
        val source = active
        active = null
        source?.close()
    }
}
