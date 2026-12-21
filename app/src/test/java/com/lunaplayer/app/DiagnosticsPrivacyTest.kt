package com.lunaplayer.app

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.media3.common.util.Log as MediaLog
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.MediaMetricsListener
import org.jaudiotagger.audio.AudioFileIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.logging.Level

@RunWith(RobolectricTestRunner::class)
@Config(application = LunaApplication::class, sdk = [35])
@androidx.annotation.OptIn(UnstableApi::class)
class DiagnosticsPrivacyTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun internetPermissionBackupAndDiagnosticsAreDisabled() {
        val pm = app.packageManager
        val permissions = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertFalse(Manifest.permission.INTERNET in permissions)
        assertFalse(Manifest.permission.ACCESS_NETWORK_STATE in permissions)
        val info = pm.getApplicationInfo(app.packageName, PackageManager.GET_META_DATA)
        assertEquals(0, info.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertTrue(info.metaData.getBoolean("android.webkit.WebView.MetricsOptOut"))
        val startup = requireNotNull(pm.resolveContentProvider("${app.packageName}.androidx-startup", PackageManager.GET_META_DATA))
        assertFalse(startup.exported)
        assertFalse(startup.metaData.containsKey("androidx.emoji2.text.EmojiCompatInitializer"))
    }

    @Test fun playbackCannotStartAPlatformMetricsSession() {
        shadowOf(app).setSystemService(Context.MEDIA_METRICS_SERVICE, Any())
        assertNull(MediaMetricsListener.create(app.applicationContext))
    }

    @Test fun dependencyErrorsStayOutOfAndroidLogs() {
        MediaLog.e("DecoderTest", "content://private/song.mp3")
        assertTrue(ShadowLog.getLogsForTag("DecoderTest").isEmpty())
        assertFalse(AudioFileIO.logger.isLoggable(Level.SEVERE))
    }
}
