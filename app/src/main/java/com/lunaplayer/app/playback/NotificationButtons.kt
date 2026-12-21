package com.lunaplayer.app.playback

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton

/** Overflow keeps the standard previous/play/next slots; repeat has first extra-button priority. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun notificationButtons(repeatMode: Int, shuffle: Boolean): List<CommandButton> {
    val repeatIcon = when (repeatMode) {
        Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL
        Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE
        else -> CommandButton.ICON_REPEAT_OFF
    }
    val repeatLabel = when (repeatMode) {
        Player.REPEAT_MODE_ALL -> "Repeat all"
        Player.REPEAT_MODE_ONE -> "Repeat one"
        else -> "Repeat off"
    }
    val nextRepeat = when (repeatMode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    }
    return listOf(
        CommandButton.Builder(repeatIcon)
            .setDisplayName(repeatLabel)
            .setPlayerCommand(Player.COMMAND_SET_REPEAT_MODE, nextRepeat)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build(),
        CommandButton.Builder(if (shuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF)
            .setDisplayName(if (shuffle) "Shuffle on" else "Shuffle off")
            .setPlayerCommand(Player.COMMAND_SET_SHUFFLE_MODE, !shuffle)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build(),
    )
}
