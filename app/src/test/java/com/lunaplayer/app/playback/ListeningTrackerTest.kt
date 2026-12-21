package com.lunaplayer.app.playback

import org.junit.Assert.*
import org.junit.Test

class ListeningTrackerTest {
    private data class Credit(val id: String, val time: Long, val plays: Long, val at: Long)
    private val credits = ArrayList<Credit>()
    private val tracker = ListeningTracker { id, time, plays, at -> credits.add(Credit(id, time, plays, at)) }
    private fun sample(time: Long, position: Long = time, playing: Boolean = true, id: String? = "a",
                       duration: Long = 120_000, speed: Float = 1f, seek: Boolean = false, visit: Boolean = false) =
        tracker.sample(id, duration, position, playing, speed, time, 1_000_000 + time, seek, visit)

    @Test fun countsOnceAfterThirtySecondsAndFlushesListeningTime() {
        for (time in 0L..65_000L step 100L) sample(time)
        sample(65_000, playing = false)
        assertEquals(1L, credits.sumOf { it.plays })
        assertEquals(65_000L, credits.sumOf { it.time })
        assertEquals(1_030_000L, credits.single { it.plays > 0 }.at)
    }

    @Test fun burstyNativeClockRetainsElapsedCreditBetweenAdvancingSamples() {
        for (time in 0L..4_000L step 50L) sample(time, (time / 250) * 250, duration = 4_000)
        sample(4_000, playing = false, duration = 4_000)
        assertEquals(1L, credits.sumOf { it.plays })
        assertEquals(4_000L, credits.sumOf { it.time })
    }

    @Test fun pausesStallsAndSeekJumpsDoNotCountAsListening() {
        for (time in 0L..10_000L step 100L) sample(time)
        sample(10_000, playing = false)
        sample(40_000, 10_000, playing = true)
        sample(41_000, 110_000, seek = true)
        for (time in 42_000L..60_000L step 1_000L) sample(time, 110_000)
        sample(61_000, 111_000, playing = false)
        assertEquals(0L, credits.sumOf { it.plays })
        assertEquals(11_000L, credits.sumOf { it.time })
    }

    @Test fun shortTracksCountAtHalfDurationAndRepeatCountsAgain() {
        for (time in 0L..2_000L step 100L) sample(time, duration = 4_000)
        sample(2_100, 0, duration = 4_000, seek = true, visit = true)
        for (time in 2_200L..4_100L step 100L) sample(time, time - 2_100, duration = 4_000)
        assertEquals(2L, credits.sumOf { it.plays })
    }

    @Test fun playbackSpeedUsesDecodedProgressForCountAndWallTimeForListening() {
        for (time in 0L..15_000L step 100L) sample(time, time * 2, speed = 2f)
        assertEquals(1L, credits.sumOf { it.plays })
        assertEquals(15_000L, credits.sumOf { it.time })
    }

    @Test fun newTrackAndExplicitNewVisitResetCreditWithoutInflatingSkippedTracks() {
        for (time in 0L..20_000L step 100L) sample(time)
        sample(20_100, 0, id = "b", seek = true)
        for (time in 20_200L..40_100L step 100L) sample(time, time - 20_100, id = "b")
        sample(40_200, 0, id = "b", seek = true, visit = true)
        for (time in 40_300L..70_200L step 100L) sample(time, time - 40_200, id = "b")
        tracker.flush()
        assertEquals(0L, credits.filter { it.id == "a" }.sumOf { it.plays })
        assertEquals(1L, credits.filter { it.id == "b" }.sumOf { it.plays })
        assertEquals(70_000L, credits.sumOf { it.time })
    }
}
