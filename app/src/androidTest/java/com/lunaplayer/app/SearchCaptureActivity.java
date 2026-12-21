package com.lunaplayer.app;

import android.app.Activity;
import android.app.SearchManager;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Installed only in the test APK; displays the received intent without a web request.
 * This activity runs in the test package's own process, so it uses platform Java APIs
 * only: the test APK does not bundle the production APK's Kotlin/AndroidX dependencies.
 */
public class SearchCaptureActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent request = getIntent();
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 96, 48, 48);
        String[] lines = {
            "Query: " + request.getStringExtra(SearchManager.QUERY),
            "Action: " + request.getAction(),
            "Data: " + (request.getData() == null ? "none" : request.getData().toString()),
            "Stream: " + (request.hasExtra(Intent.EXTRA_STREAM) ? "present" : "none"),
            "Clip: " + (request.getClipData() == null ? "none" : "present")
        };
        for (String line : lines) {
            TextView text = new TextView(this);
            text.setText(line);
            text.setTextSize(18f);
            layout.addView(text);
        }
        Button close = new Button(this);
        close.setAllCaps(false);
        close.setText("Close test search");
        close.setOnClickListener(view -> finish());
        layout.addView(close);
        setContentView(layout);
    }
}
