package com.lunaplayer.app.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LabeledIntent
import android.content.pm.ResolveInfo
import androidx.test.core.app.ApplicationProvider
import com.lunaplayer.app.data.Track
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrackSearchTest {
    private val song = Track("search", "content://private/audio", "SAKURAスキップ / live?", artist = "Pastel*Palettes & friends")

    @Test fun chooserIncludesNamedYouTubeResultsWithoutSharingTheMusicFile() {
        for (fallback in listOf(false, true)) {
            val chooser = trackSearchChooser(song, browserFallback = fallback)
            @Suppress("DEPRECATION")
            val youtube = chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS)!!.single() as LabeledIntent
            assertEquals("YouTube", youtube.nonLocalizedLabel)
            assertEquals(Intent.ACTION_VIEW, youtube.action)
            assertEquals("https", youtube.data!!.scheme)
            assertEquals("www.youtube.com", youtube.data!!.host)
            assertEquals("/results", youtube.data!!.path)
            assertEquals("${song.artist} ${song.title}", youtube.data!!.getQueryParameter("search_query"))
            assertNull(youtube.clipData)
            assertFalse(youtube.hasExtra(Intent.EXTRA_STREAM))
        }
    }

    @Test fun youtubeUsesItsInstalledUrlHandlerAndFallsBackToTheWebsiteWhenAbsent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNull(youtubeSearchTarget(context, song).`package`)
        val appIntent = youtubeSearchTarget(null, song).setPackage("com.google.android.youtube")
        val info = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.google.android.youtube"
                name = "com.google.android.youtube.UrlActivity"
                exported = true
                applicationInfo = ApplicationInfo().apply { packageName = "com.google.android.youtube" }
            }
        }
        shadowOf(context.packageManager).addResolveInfoForIntent(appIntent, info)
        val selected = youtubeSearchTarget(context, song)
        assertEquals("com.google.android.youtube", selected.`package`)
        assertEquals(appIntent.data, selected.data)
    }
}
