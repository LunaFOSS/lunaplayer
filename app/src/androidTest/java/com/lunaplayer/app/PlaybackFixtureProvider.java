package com.lunaplayer.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Standalone test-APK provider, using only Android/Java runtime dependencies. */
public class PlaybackFixtureProvider extends ContentProvider {
    private static volatile boolean slowArtworkOpen;
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "audio/wav"; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        cursor.addRow(new Object[] {uri.getLastPathSegment(), 44L + 48000 * 24 * 4});
        return cursor;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if ("playback-feedback-slow.wav".equals(uri.getLastPathSegment())) {
            // Slow storage for real decoder/UI cancellation coverage; never shipped in the app.
            try { Thread.sleep(6000); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        if ("widget-slow-artwork.wav".equals(uri.getLastPathSegment())) {
            slowArtworkOpen = true;
            try { Thread.sleep(2500); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { slowArtworkOpen = false; }
        }
        return ParcelFileDescriptor.open(fixture(), ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public android.os.Bundle call(String method, String arg, android.os.Bundle extras) {
        android.os.Bundle result = new android.os.Bundle();
        if ("widgetArtworkOpen".equals(method)) result.putBoolean("open", slowArtworkOpen);
        return result;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }

    private synchronized File fixture() throws FileNotFoundException {
        File file = new File(getContext().getCacheDir(), "playback-runtime-48000-stereo.wav");
        if (!file.exists()) {
            int sampleRate = 48000;
            int samples = sampleRate * 24;
            ByteBuffer bytes = ByteBuffer.allocate(44 + samples * 4).order(ByteOrder.LITTLE_ENDIAN);
            bytes.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + samples * 4)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1)
                .putShort((short) 2).putInt(sampleRate).putInt(sampleRate * 4).putShort((short) 4)
                .putShort((short) 16).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(samples * 4);
            for (int i = 0; i < samples; i++) {
                bytes.putShort((short) (Math.sin(2 * Math.PI * 440 * i / sampleRate) * 2000));
                bytes.putShort((short) (Math.sin(2 * Math.PI * 660 * i / sampleRate) * 2000));
            }
            try (FileOutputStream output = new FileOutputStream(file)) { output.write(bytes.array()); }
            catch (IOException error) { throw new FileNotFoundException(error.getMessage()); }
        }
        return file;
    }
}
