package com.lunaplayer.app;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.InputStream;
import java.security.MessageDigest;

/** Separate test-APK recipient: uses only platform classes, never sends audio elsewhere. */
public class MusicShareCaptureActivity extends Activity {
    private LinearLayout content;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        setContentView(content);
        Intent intent = getIntent();
        Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        add("Action: " + intent.getAction());
        add("Type: " + intent.getType());
        add("Scheme: " + (stream == null ? "none" : stream.getScheme()));
        add("Clip matches: " + (intent.getClipData() != null && stream != null && stream.equals(intent.getClipData().getItemAt(0).getUri())));
        try {
            try (Cursor cursor = getContentResolver().query(stream, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) add("Filename: " + cursor.getString(0));
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (InputStream input = getContentResolver().openInputStream(stream)) {
                byte[] buffer = new byte[32768]; int count;
                while ((count = input.read(buffer)) != -1) { digest.update(buffer, 0, count); size += count; }
            }
            StringBuilder hex = new StringBuilder();
            for (byte value : digest.digest()) hex.append(String.format("%02x", value));
            add("Bytes: " + size); add("SHA-256: " + hex);
            // A music share gives permission to read, never to edit or delete the source.
            if (stream.getAuthority().endsWith(".files")) {
                int flags = getPackageManager().getApplicationInfo("com.lunaplayer.app", 0).uid;
                add("Different UID: " + (flags != android.os.Process.myUid()));
                try (android.os.ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(stream, "rw")) {
                    add("Write denied: false");
                } catch (SecurityException denied) { add("Write denied: true"); }
            }
        } catch (Exception failure) { add("Read failed: " + failure); }
        Button close = new Button(this); close.setAllCaps(false); close.setText("Close test music share");
        close.setOnClickListener(view -> finish()); content.addView(close);
    }
    private void add(String value) { TextView text = new TextView(this); text.setText(value); content.addView(text); }
}
