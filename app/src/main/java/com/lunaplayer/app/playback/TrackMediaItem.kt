package com.lunaplayer.app.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.data.withDisplayMetadata
import org.json.JSONObject

/** Queue-file persistence runs on the playback storage executor. */
internal fun Track.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("uri", uri); put("title", title); put("artist", artist)
    put("album", album); put("albumArtist", albumArtist); put("durationMs", durationMs)
    put("trackNumber", trackNumber); put("discNumber", discNumber); put("year", year)
    put("genre", genre); put("composer", composer); put("mimeType", mimeType)
    put("fileName", fileName); put("folder", folder); put("size", size)
    put("dateAdded", dateAdded); put("artworkUri", artworkUri); put("artworkRevision", artworkRevision)
}

internal fun trackFromJson(json: JSONObject): Track = Track(
    id = json.getString("id"), uri = json.getString("uri"), title = json.getString("title"),
    artist = json.optString("artist", "Unknown artist"), album = json.optString("album", "Unknown album"),
    albumArtist = json.optString("albumArtist"), durationMs = json.optLong("durationMs"),
    trackNumber = json.optInt("trackNumber"), discNumber = json.optInt("discNumber"),
    year = json.optInt("year"), genre = json.optString("genre"), composer = json.optString("composer"),
    mimeType = json.optString("mimeType"), fileName = json.optString("fileName"),
    folder = json.optString("folder"), size = json.optLong("size"), dateAdded = json.optLong("dateAdded"),
    artworkRevision = json.optLong("artworkRevision"), artworkUri = json.optString("artworkUri").takeIf { it.isNotBlank() && it != "null" },
).withDisplayMetadata()

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Track.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setUri(uri)
    .setTag(this)
    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(uri)).build())
    .setMimeType(mimeType.takeIf { it.isNotBlank() })
    .setMediaMetadata(MediaMetadata.Builder()
        .setTitle(title).setArtist(artist).setAlbumTitle(album).setAlbumArtist(albumArtist)
        .setGenre(genre).setComposer(composer)
        .setTrackNumber(trackNumber.takeIf { it > 0 }).setDiscNumber(discNumber.takeIf { it > 0 })
        .setReleaseYear(year.takeIf { it > 0 }).setDurationMs(durationMs.takeIf { it > 0 })
        .setArtworkUri(artworkUri?.let(Uri::parse))
        .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setExtras(Bundle().apply {
            putString("uri", uri); putString("mimeType", mimeType); putString("fileName", fileName)
            putString("folder", folder); putLong("size", size); putLong("dateAdded", dateAdded); putLong("artworkRevision", artworkRevision)
        }).build())
    .build()

@androidx.annotation.OptIn(UnstableApi::class)
internal fun MediaItem.toTrack(): Track {
    (localConfiguration?.tag as? Track)?.let { return it }
    mediaMetadata.extras?.getString("lunaTrack")?.let { encoded ->
        runCatching { trackFromJson(JSONObject(encoded)) }.getOrNull()?.let { return it }
    }
    val extras = mediaMetadata.extras
    return Track(id = mediaId, uri = (localConfiguration?.uri ?: requestMetadata.mediaUri)?.toString()
        ?: extras?.getString("uri").orEmpty(),
        title = mediaMetadata.title?.toString() ?: "Unknown track",
        artist = mediaMetadata.artist?.toString() ?: "Unknown artist",
        album = mediaMetadata.albumTitle?.toString() ?: "Unknown album",
        albumArtist = mediaMetadata.albumArtist?.toString().orEmpty(),
        durationMs = mediaMetadata.durationMs ?: 0,
        trackNumber = mediaMetadata.trackNumber ?: 0, discNumber = mediaMetadata.discNumber ?: 0,
        year = mediaMetadata.releaseYear ?: 0, genre = mediaMetadata.genre?.toString().orEmpty(),
        composer = mediaMetadata.composer?.toString().orEmpty(),
        mimeType = extras?.getString("mimeType").orEmpty(), fileName = extras?.getString("fileName").orEmpty(),
        folder = extras?.getString("folder").orEmpty(), size = extras?.getLong("size") ?: 0,
        dateAdded = extras?.getLong("dateAdded") ?: 0, artworkRevision = extras?.getLong("artworkRevision") ?: 0,
        artworkUri = mediaMetadata.artworkUri?.toString()).withDisplayMetadata()
}
