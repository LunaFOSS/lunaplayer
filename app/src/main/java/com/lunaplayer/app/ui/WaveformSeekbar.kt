package com.lunaplayer.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lunaplayer.app.data.Waveform
import com.lunaplayer.app.data.waveformDisplayLevels
import androidx.compose.foundation.clickable

/** The slider stays usable while measured bins progressively replace the quiet baseline. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WaveformSeekbar(
    value: Float, onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit,
    duration: Float, waveform: Waveform?, modifier: Modifier = Modifier, controlHeight: Dp = 48.dp,
    waveformLoading: Boolean = false, waveformError: String? = null, onWaveformRetry: () -> Unit = {},
) {
    if (waveform == null && !waveformLoading && waveformError == null) {
        val thumbColor = MaterialTheme.colorScheme.primary
        Slider(value, onValueChange, modifier.height(controlHeight.coerceAtLeast(48.dp)), valueRange = 0f..duration,
            onValueChangeFinished = onValueChangeFinished,
            thumb = { Box(Modifier.size(12.dp).background(thumbColor, CircleShape)) },
            track = { sliderState ->
                SliderDefaults.Track(sliderState, Modifier.height(4.dp), drawStopIndicator = null,
                    thumbTrackGapSize = 0.dp)
            })
        return
    }
    val played = MaterialTheme.colorScheme.primary
    val remaining = MaterialTheme.colorScheme.onSurface.copy(alpha = .64f)
    val pending = MaterialTheme.colorScheme.onSurface.copy(alpha = .18f)
    val levels = remember(waveform) { waveform?.let(::waveformDisplayLevels) ?: emptyList() }
    val status = when {
        waveformError != null -> "Retry waveform"
        waveformLoading -> "Analyzing audio${waveform?.let { " ${(it.measuredBins * 100 / it.peaks.size).coerceIn(0, 99)}%" } ?: ""}"
        else -> null
    }
    Box(Modifier.fillMaxWidth().height(controlHeight)) {
        Slider(value, onValueChange, modifier.height(controlHeight).semantics {
            if (status != null) stateDescription = waveformError ?: status
            if (waveformError != null) customActions = listOf(CustomAccessibilityAction("Retry waveform") { onWaveformRetry(); true })
        }, valueRange = 0f..duration,
            onValueChangeFinished = onValueChangeFinished,
            track = {
                Canvas(Modifier.fillMaxWidth().height((controlHeight - 8.dp).coerceAtLeast(40.dp)).testTag("waveform-seeker")) {
                    val count = minOf(levels.size.takeIf { it > 0 } ?: 384, (size.width / 2.dp.toPx()).toInt().coerceAtLeast(1))
                    val step = size.width / count
                    val progress = (value / duration).coerceIn(0f, 1f)
                    for (bar in 0 until count) {
                        val start = bar * levels.size / count
                        val end = ((bar + 1) * levels.size / count).coerceAtLeast(start + 1)
                        val measured = waveform != null && start < waveform.measuredBins
                        var level = 0f
                        if (measured) {
                            var samples = 0
                            for (sample in start until minOf(end, waveform!!.measuredBins)) { level += levels[sample]; samples++ }
                            if (samples > 0) level /= samples
                        }
                        val half = maxOf(.7.dp.toPx(), level * size.height / 2)
                        val x = (bar + .5f) * step
                        val color = if (!measured) pending else if (x / size.width <= progress) played else remaining
                        drawLine(color, Offset(x, size.height / 2 - half), Offset(x, size.height / 2 + half),
                            strokeWidth = maxOf(1f, step * .62f), cap = StrokeCap.Round)
                    }
                }
            })
        if (status != null) Text(status,
            modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp)
                .then(if (waveformError != null) Modifier.clickable(onClick = onWaveformRetry) else Modifier),
            style = MaterialTheme.typography.labelSmall,
            color = if (waveformError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
