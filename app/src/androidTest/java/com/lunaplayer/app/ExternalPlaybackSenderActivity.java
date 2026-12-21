package com.lunaplayer.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;

/** Gives the release app a real, read-only URI grant from the separate test APK. */
public final class ExternalPlaybackSenderActivity extends Activity {
    private boolean sent;

    @Override protected void onPostResume() {
        super.onPostResume();
        if (sent) return;
        sent = true;
        final String recipient = "com.lunaplayer.app";
        final Uri audio = getIntent().getData();
        if (audio == null || !"com.lunaplayer.app.test.external-audio".equals(audio.getAuthority())) {
            throw new IllegalArgumentException("Expected test audio from the private fixture provider");
        }
        if (getIntent().getBooleanExtra("grantForPicker", false)) {
            grantUriPermission(recipient, audio, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            Intent play = new Intent(Intent.ACTION_VIEW).setDataAndType(audio, "audio/wav")
                .setPackage(recipient).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            play.setClipData(ClipData.newRawUri("Test audio", audio));
            startActivity(play);
        }
        finish();
    }

    public static final class AudioProvider extends PlaybackFixtureProvider { }
}
