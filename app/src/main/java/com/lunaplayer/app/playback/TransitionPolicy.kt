package com.lunaplayer.app.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Outgoing/incoming linear amplitudes. The native decks retain their own clocks and DSP gains. */
internal fun crossfadeGains(fraction: Float, curve: FadeCurve): Pair<Float, Float> {
    val progress = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
    // Exact endpoints prevent a rounded residual from keeping an old deck audible.
    if (progress <= 0f) return 1f to 0f
    if (progress >= 1f) return 0f to 1f
    return when (curve) {
        FadeCurve.Linear -> (1f - progress) to progress
        FadeCurve.EqualPower -> cos(progress * PI / 2).toFloat() to sin(progress * PI / 2).toFloat()
    }
}
