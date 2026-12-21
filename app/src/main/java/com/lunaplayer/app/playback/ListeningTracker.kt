package com.lunaplayer.app.playback

import kotlin.math.min
import kotlin.math.roundToLong

/** Native clock accounting, independent of UI lifetime. Seeks and stalled clocks earn no credit.
 * A play requires 30 seconds or half the track of decoded progress; repeat starts a new visit.
 * Listening time measures wall time (speed changes therefore do not inflate it).
 */
internal class ListeningTracker(private val record: (String, Long, Long, Long) -> Unit) {
    private var id: String? = null
    private var position = 0L
    private var elapsed = 0L
    private var playing = false
    private var speed = 1f
    private var heard = 0L
    private var pendingTime = 0L
    private var counted = false

    fun sample(trackId: String?, durationMs: Long, positionMs: Long, isPlaying: Boolean,
               playbackSpeed: Float, elapsedMs: Long, wallMs: Long, discontinuity: Boolean = false,
               newVisit: Boolean = false) {
        if (id != trackId || newVisit) {
            flush()
            id = trackId
            heard = 0
            counted = false
            playing = false
        }
        val time = (elapsedMs - elapsed).coerceAtLeast(0)
        val progress = positionMs - position
        if (!discontinuity && playing && time > 0 && progress > 0 && progress <= time * speed + 250) {
            val heardNow = min(progress, (time * speed).roundToLong())
            heard += heardNow
            pendingTime += min(time, (heardNow / speed).roundToLong())
            val threshold = if (durationMs > 0) min(30_000L, (durationMs / 2).coerceAtLeast(1)) else 30_000L
            if (!counted && heard >= threshold && id != null) {
                record(requireNotNull(id), pendingTime, 1, wallMs)
                pendingTime = 0
                counted = true
            }
        }
        val nextSpeed = playbackSpeed.coerceIn(.25f, 3f)
        // AudioTrack reports its clock in bursts. Keep the previous advancing sample as the
        // anchor while positions are equal, otherwise every flat poll discards elapsed credit
        // and a four-second file can appear to have played for less than two seconds.
        if (discontinuity || !playing || !isPlaying || progress != 0L || nextSpeed != speed) {
            position = positionMs
            elapsed = elapsedMs
        }
        playing = isPlaying && trackId != null
        speed = nextSpeed
        if (!playing || pendingTime >= 5_000) flush()
    }

    fun flush() {
        if (pendingTime > 0) id?.let { record(it, pendingTime, 0, 0) }
        pendingTime = 0
    }
}
