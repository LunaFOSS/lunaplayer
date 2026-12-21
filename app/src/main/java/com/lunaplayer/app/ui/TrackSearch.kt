package com.lunaplayer.app.ui

import android.app.SearchManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.LabeledIntent
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.R

/** Let Android list installed apps that implement its standard web-search contract. */
internal fun launchTrackSearch(context: Context, track: Track) {
    val search = trackSearchTarget(track, browserFallback = false)
    val hasSearchHandler = context.packageManager.resolveActivity(search, PackageManager.MATCH_DEFAULT_ONLY) != null
    val youtubeTarget = youtubeSearchTarget(context, track)
    try {
        context.startActivity(trackSearchChooser(track, browserFallback = !hasSearchHandler,
            youtubeTarget = youtubeTarget))
    } catch (_: ActivityNotFoundException) {
        try { context.startActivity(trackSearchChooser(track, browserFallback = true,
            youtubeTarget = youtubeTarget)) }
        catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No app can open this search", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun trackSearchChooser(track: Track, browserFallback: Boolean = false,
    youtubeTarget: Intent = youtubeSearchTarget(null, track)): Intent =
    Intent.createChooser(trackSearchTarget(track, browserFallback), "Search").apply {
        // YouTube need not advertise WEB_SEARCH to appear. This explicit additional choice
        // opens its public results URL, preferring its app when that URL is supported.
        putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(LabeledIntent(youtubeTarget,
            "com.lunaplayer.app", "YouTube", R.drawable.ic_search_video)))
        if (Build.VERSION.SDK_INT >= 29) putExtra(Intent.EXTRA_AUTO_LAUNCH_SINGLE_CHOICE, false)
    }

internal fun youtubeSearchTarget(context: Context?, track: Track): Intent {
    val result = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results")
        .buildUpon().appendQueryParameter("search_query", trackSearchQuery(track)).build())
    if (context != null) {
        val app = Intent(result).setPackage("com.google.android.youtube")
        if (context.packageManager.resolveActivity(app, PackageManager.MATCH_DEFAULT_ONLY) != null) return app
    }
    return result
}

private fun trackSearchQuery(track: Track) =
    listOf(track.artist.takeUnless { it.isBlank() || it == "Unknown artist" }, track.title)
        .filterNotNull().joinToString(" ")

private fun trackSearchTarget(track: Track, browserFallback: Boolean): Intent {
    val query = trackSearchQuery(track)
    return if (browserFallback) Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search")
        .buildUpon().appendQueryParameter("q", query).build())
    else Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query)
}
