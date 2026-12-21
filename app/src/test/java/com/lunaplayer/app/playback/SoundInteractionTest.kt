package com.lunaplayer.app.playback

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.lunaplayer.app.ui.SoundSlider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class SoundInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tempoDragPreviewsLocallyAndCommitsOnceDespiteStaleRemoteUpdates() {
        var remoteValue by mutableFloatStateOf(1f)
        val committed = mutableListOf<Float>()
        compose.setContent {
            MaterialTheme {
                SoundSlider(title = "Playback speed", subtitle = "Tempo", value = remoteValue,
                    range = .5f..2f, valueLabel = { it.toString() }, startLabel = "Slow", endLabel = "Fast",
                    enabled = true, onChange = { committed.add(it); remoteValue = it }, commitOnRelease = true)
            }
        }
        val slider = compose.onNodeWithContentDescription("Playback speed")
        slider.performTouchInput {
            down(center)
            moveTo(Offset(width * .85f, centerY), delayMillis = 100)
        }
        compose.runOnIdle { assertTrue("Dragging must not reconfigure the audio processor", committed.isEmpty()) }
        val preview = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        compose.runOnIdle { remoteValue = .7f }
        assertEquals("An older acknowledgement must not move the thumb under the finger", preview,
            slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, .001f)
        slider.performTouchInput {
            moveTo(Offset(width * .65f, centerY), delayMillis = 100)
            up()
        }
        compose.runOnIdle {
            assertEquals(1, committed.size)
            assertTrue(committed.single() > 1.3f)
        }
    }
}
