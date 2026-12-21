package com.lunaplayer.app.playback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class TransitionPolicyTest {
    @Test fun endpointsAndInvalidClockFractionsCannotLeakTheOldDeck() {
        for (curve in FadeCurve.entries) {
            assertEquals(1f to 0f, crossfadeGains(0f, curve))
            assertEquals(0f to 1f, crossfadeGains(1f, curve))
            assertEquals(1f to 0f, crossfadeGains(-.5f, curve))
            assertEquals(0f to 1f, crossfadeGains(1.5f, curve))
            assertEquals(1f to 0f, crossfadeGains(Float.NaN, curve))
            assertEquals(1f to 0f, crossfadeGains(Float.NEGATIVE_INFINITY, curve))
            assertEquals(0f to 1f, crossfadeGains(Float.POSITIVE_INFINITY, curve))
        }
    }

    @Test fun equalPowerMaintainsUnitEnergyAndMovesMonotonicallyBetweenDecks() {
        var previous = 1f to 0f
        for (step in 0..1000) {
            val current = crossfadeGains(step / 1000f, FadeCurve.EqualPower)
            assertEquals(1f, current.first * current.first + current.second * current.second, .000001f)
            assertTrue(current.first <= previous.first)
            assertTrue(current.second >= previous.second)
            previous = current
        }
        val middle = crossfadeGains(.5f, FadeCurve.EqualPower)
        assertEquals(sqrt(.5f), middle.first, .000001f)
        assertEquals(middle.first, middle.second, .000001f)
    }

    @Test fun linearCurveMaintainsUnityAmplitudeAndBothCurvesAreSymmetric() {
        for (step in 0..100) {
            val progress = step / 100f
            val linear = crossfadeGains(progress, FadeCurve.Linear)
            assertEquals(1f, linear.first + linear.second, .000001f)
            for (curve in FadeCurve.entries) {
                val forward = crossfadeGains(progress, curve)
                val backward = crossfadeGains(1f - progress, curve)
                assertEquals(forward.first, backward.second, .000001f)
                assertEquals(forward.second, backward.first, .000001f)
            }
        }
    }
}
