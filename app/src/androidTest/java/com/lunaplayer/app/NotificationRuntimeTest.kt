package com.lunaplayer.app

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.media.session.MediaSession as PlatformSession
import android.media.session.MediaController as PlatformController
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.lunaplayer.app.data.Track
import com.lunaplayer.app.playback.PlaybackService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** Real notification intents, platform custom actions and native audio while the activity is gone. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class NotificationRuntimeTest {
    @get:Rule val appearance: TestRule = DefaultAppearanceRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    @Test fun repeatShuffleAndNotificationLaunchWorkWithoutAnOpenPlayerActivity() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var reopened: MainActivity? = null
        var controller: MediaController? = null
        lateinit var future: ListenableFuture<MediaController>
        try {
            main {
                future = MediaController.Builder(context,
                    SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
            }
            val remote = future.get(15, TimeUnit.SECONDS)
            controller = remote
            lateinit var model: LunaViewModel
            scenario.onActivity { model = ViewModelProvider(it)[LunaViewModel::class.java] }
            await("UI controller") { model.player.state.value.connected }
            val tracks = List(3) { index -> Track("notification:$index",
                "content://com.lunaplayer.app.test.playback/notification$index.wav", "Notification fixture $index",
                artist = "Instrumentation", durationMs = 24_000, mimeType = "audio/wav", fileName = "notification$index.wav") }
            main {
                remote.repeatMode = Player.REPEAT_MODE_OFF
                remote.shuffleModeEnabled = false
                model.player.resetSound()
                model.player.play(tracks, 1)
            }
            await("real decoded audio") { main { remote.isPlaying && remote.currentPosition >= 200 } }
            await("five notification controls") {
                notification()?.actions?.map { it.title.toString() }?.let {
                    it.size == 5 && it.takeLast(2) == listOf("Repeat off", "Shuffle off")
                } == true
            }
            val contentIntent = requireNotNull(notification()?.contentIntent)
            @Suppress("DEPRECATION")
            val platformToken = requireNotNull(notification()?.extras?.getParcelable<PlatformSession.Token>(Notification.EXTRA_MEDIA_SESSION))
            val platform = PlatformController(context, platformToken)
            scenario.close()

            // This is the provider's actual PendingIntent path, used before Android13.
            notificationAction("Repeat off").actionIntent.send()
            awaitMode(remote, Player.REPEAT_MODE_ALL, "Repeat all", CommandButton.ICON_REPEAT_ALL)
            assertEquals(Player.REPEAT_MODE_ALL, context.getSharedPreferences("luna_playback", 0).getInt("repeat", -1))
            // Android13+ SystemUI reads these actual platform-session custom actions instead.
            platformAction(platform, "Repeat all")
            awaitMode(remote, Player.REPEAT_MODE_ONE, "Repeat one", CommandButton.ICON_REPEAT_ONE)
            platformAction(platform, "Repeat one")
            awaitMode(remote, Player.REPEAT_MODE_OFF, "Repeat off", CommandButton.ICON_REPEAT_OFF)
            notificationAction("Shuffle off").actionIntent.send()
            await("shuffle enabled outside activity") {
                main { remote.shuffleModeEnabled && remote.mediaButtonPreferences.any { it.icon == CommandButton.ICON_SHUFFLE_ON } }
            }
            platformAction(platform, "Shuffle on")
            await("shuffle disabled outside activity") {
                main { !remote.shuffleModeEnabled && remote.mediaButtonPreferences.any { it.icon == CommandButton.ICON_SHUFFLE_OFF } }
            }
            platform.transportControls.skipToNext()
            await("next remains available") { main { remote.currentMediaItem?.mediaId == tracks[2].id && remote.isPlaying } }
            platform.transportControls.skipToPrevious()
            await("previous remains available") { main { remote.currentMediaItem?.mediaId == tracks[1].id && remote.isPlaying } }
            platform.transportControls.pause()
            await("pause remains available") { main { !remote.isPlaying } }
            platform.transportControls.play()
            await("resume remains available") { main { remote.isPlaying } }

            // Sending the same PendingIntent as SystemUI verifies cold activity routing. Shell
            // permission models a user notification tap while this test has no foreground activity.
            val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
            try {
                sendNotificationTap(contentIntent)
                reopened = instrumentation.waitForMonitorWithTimeout(monitor, 10_000) as? MainActivity
                assertNotNull("Notification must launch MainActivity when it has been closed", reopened)
            } finally { instrumentation.removeMonitor(monitor) }
            assertEquals(MainActivity.ACTION_OPEN_PLAYER, main { reopened!!.intent.action })
            await("cold notification tap opens Player") { navigationSelected("Player") && findNode("Player options") != null }
            click("Settings")
            await("warm activity navigated away") { navigationSelected("Settings") && findNode("Player options") == null }
            sendNotificationTap(contentIntent)
            await("warm notification tap opens Player") { navigationSelected("Player") && findNode("Player options") != null }
            click("Library")
            await("warm activity opens Library") { navigationSelected("Library") && findNode("Player options") == null }
            sendNotificationTap(contentIntent)
            await("notification tap from Library opens Player") { navigationSelected("Player") && findNode("Player options") != null }
            click("Settings")
            await("settings before recreation") { navigationSelected("Settings") && findNode("Player options") == null }
            val recreation = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
            try {
                main { reopened!!.recreate() }
                reopened = instrumentation.waitForMonitorWithTimeout(recreation, 10_000) as? MainActivity
                assertNotNull("Activity recreation must finish", reopened)
            } finally { instrumentation.removeMonitor(recreation) }
            await("recreated Settings remains selected") { navigationSelected("Settings") && findNode("Player options") == null }
            sendNotificationTap(contentIntent)
            await("notification tap after recreation opens Player") { navigationSelected("Player") && findNode("Player options") != null }
            click("Open queue")
            awaitNode("Queue")
            sendNotificationTap(contentIntent)
            await("notification tap dismisses queue overlay") {
                findNode("Queue") == null && navigationSelected("Player") && findNode("Player options") != null
            }
        } finally {
            main { controller?.release(); reopened?.finish() }
            scenario.close()
            context.stopService(Intent(context, PlaybackService::class.java))
        }
    }

    private fun awaitMode(controller: MediaController, mode: Int, title: String, icon: Int) {
        await(title) {
            main { controller.repeatMode == mode && controller.mediaButtonPreferences.firstOrNull()?.icon == icon } &&
                notification()?.actions?.any { it.title.toString() == title } == true
        }
    }
    private fun platformAction(controller: PlatformController, title: String) {
        await("platform action $title") { controller.playbackState?.customActions?.any { it.name.toString() == title } == true }
        val action = controller.playbackState!!.customActions.first { it.name.toString() == title }
        controller.transportControls.sendCustomAction(action, action.extras)
    }
    private fun notification(): Notification? = context.getSystemService(NotificationManager::class.java)
        .activeNotifications.firstOrNull { it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) }?.notification
    private fun notificationAction(title: String): Notification.Action {
        await("notification action $title") { notification()?.actions?.any { it.title.toString() == title } == true }
        return notification()!!.actions.first { it.title.toString() == title }
    }
    private fun sendNotificationTap(intent: PendingIntent) {
        automation.adoptShellPermissionIdentity("android.permission.START_ACTIVITIES_FROM_BACKGROUND")
        try {
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= 34) options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            intent.send(context, 0, null, null, null, null, options.toBundle())
        } finally { automation.dropShellPermissionIdentity() }
    }
    private fun <T> main(action: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(action) }
        return requireNotNull(value).getOrThrow()
    }
    private fun await(label: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting for $label")
    }
    private fun findNode(text: String, predicate: (AccessibilityNodeInfo) -> Boolean = { true }): AccessibilityNodeInfo? {
        // Compose exposes virtual children through createAccessibilityNodeInfo, but its node
        // provider does not implement the framework's findAccessibilityNodeInfosByText query.
        // Walk the same actual tree that accessibility services consume instead.
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        automation.rootInActiveWindow?.let(pending::addLast)
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            // Rapid page fades can leave cached virtual children from the previous destination.
            // Refresh each node before trusting visibility, selection or its parent click action.
            if (!node.refresh()) continue
            if (node.isVisibleToUser && (node.text?.toString() == text || node.contentDescription?.toString() == text) && predicate(node)) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
        }
        return null
    }
    private fun awaitNode(text: String): AccessibilityNodeInfo {
        var result: AccessibilityNodeInfo? = null
        await(text) { findNode(text).also { result = it } != null }
        return requireNotNull(result)
    }
    private fun navigationSelected(text: String): Boolean = findNode(text) { node ->
        var target: AccessibilityNodeInfo? = node
        var selected = false
        while (target != null && target.refresh()) {
            if (target.isSelected) { selected = true; break }
            target = target.parent
        }
        selected
    } != null

    private fun click(text: String) {
        await("clickable $text") {
            var target = findNode(text)
            while (target != null && target.refresh() && !target.isClickable) target = target.parent
            // Reacquire on the next attempt if recomposition replaced the virtual target.
            target?.takeIf { it.refresh() && it.isVisibleToUser && it.isEnabled && it.isClickable }
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }
}
