package com.lunaplayer.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    private val model: LunaViewModel by viewModels()
    private var playerLaunchRequest by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        playerLaunchRequest = savedInstanceState?.getInt(PLAYER_LAUNCH_REQUEST) ?: 0
        enableEdgeToEdge()
        if (savedInstanceState == null) openIntent(intent)
        setContent { LunaApp(model, playerLaunchRequest) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(PLAYER_LAUNCH_REQUEST, playerLaunchRequest)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openIntent(intent)
    }

    private fun openIntent(intent: Intent?) {
        if (intent?.action == ACTION_OPEN_PLAYER) playerLaunchRequest++
        if (intent?.action == Intent.ACTION_VIEW) intent.data?.let(model::playExternal)
    }

    companion object {
        const val ACTION_OPEN_PLAYER = "com.lunaplayer.app.OPEN_PLAYER"
        private const val PLAYER_LAUNCH_REQUEST = "player_launch_request"
    }
}
