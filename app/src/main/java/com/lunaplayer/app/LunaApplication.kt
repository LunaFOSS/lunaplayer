package com.lunaplayer.app

import android.app.Application
import android.content.Context
import android.os.Build
import android.webkit.WebView
import androidx.media3.common.util.Log as MediaLog
import androidx.media3.common.util.UnstableApi
import com.lunaplayer.app.debug.DebugLog
import java.util.logging.Level
import java.util.logging.Logger

class LunaApplication : Application() {
    // JUL holds weak references. Jaudiotagger 3.0.1's ASF reader uses the second spelling.
    private val tagLoggers = listOf(Logger.getLogger("org.jaudiotagger"), Logger.getLogger("org.jaudiotabgger.audio"))

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Run before Android installs dependency content providers.
        if (Build.VERSION.SDK_INT >= 28) WebView.disableWebView()
    }

    // Media3 still requests a session ID when platform diagnostics are disabled.
    override fun getSystemService(name: String): Any? =
        if (Build.VERSION.SDK_INT >= 31 && name == MEDIA_METRICS_SERVICE) null else super.getSystemService(name)

    @androidx.annotation.OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        MediaLog.setLogLevel(MediaLog.LOG_LEVEL_OFF)
        tagLoggers.forEach { it.level = Level.OFF }
        DebugLog.install(this)
    }
}
