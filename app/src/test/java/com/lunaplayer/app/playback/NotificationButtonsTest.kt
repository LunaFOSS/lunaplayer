package com.lunaplayer.app.playback

import android.content.Context
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35])
class NotificationButtonsTest {
    @Test fun repeatHasFirstOverflowPriorityAndEachStateAdvertisesItsNextNativeAction() {
        val modes = listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL, Player.REPEAT_MODE_ONE)
        val icons = listOf(CommandButton.ICON_REPEAT_OFF, CommandButton.ICON_REPEAT_ALL, CommandButton.ICON_REPEAT_ONE)
        modes.forEachIndexed { index, mode ->
            val buttons = notificationButtons(mode, shuffle = false)
            assertEquals(Player.COMMAND_SET_REPEAT_MODE, buttons[0].playerCommand)
            assertEquals(icons[index], buttons[0].icon)
            assertEquals(modes[(index + 1) % modes.size], buttons[0].parameter)
            assertEquals(Player.COMMAND_SET_SHUFFLE_MODE, buttons[1].playerCommand)
            assertEquals(true, buttons[1].parameter)
            buttons.forEach {
                assertTrue(it.canExecuteAction())
                assertArrayEquals(intArrayOf(CommandButton.SLOT_OVERFLOW), it.slots.toArray())
            }
        }
        assertEquals(CommandButton.ICON_SHUFFLE_ON, notificationButtons(Player.REPEAT_MODE_OFF, true)[1].icon)
        assertEquals(false, notificationButtons(Player.REPEAT_MODE_OFF, true)[1].parameter)
    }

    @Test fun defaultLegacyProviderRetainsTransportAndConvertsBothNativeModesToNotificationActions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val native = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState() = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAllCommands().build()).build()
            override fun handleRelease() = com.google.common.util.concurrent.Futures.immediateVoidFuture()
        }
        val session = MediaSession.Builder(context, native).build()
        try {
            val provider = object : DefaultMediaNotificationProvider(context) {
                fun buttons(): List<CommandButton> = getMediaButtons(session, native.availableCommands,
                    ImmutableList.copyOf(notificationButtons(Player.REPEAT_MODE_ALL, true)), true)
            }
            val buttons = provider.buttons()
            assertEquals(5, buttons.size)
            assertEquals(listOf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM), buttons.take(3).map { it.playerCommand })
            assertEquals(listOf("Repeat all", "Shuffle on"), buttons.drop(3).map { it.displayName.toString() })
            assertNotNull("Media3 supplies a legacy-compatible repeat action", buttons[3].sessionCommand)
            assertNotNull("Media3 supplies a legacy-compatible shuffle action", buttons[4].sessionCommand)
            assertNotEquals(buttons[3].sessionCommand, buttons[4].sessionCommand)
        } finally { session.release(); native.release() }
    }
}
