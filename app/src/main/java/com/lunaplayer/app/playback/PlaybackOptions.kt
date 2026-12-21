package com.lunaplayer.app.playback

import org.json.JSONObject

enum class AutoCrossfade { Off, Always, Shuffle, AlbumBoundary }
enum class FadeCurve { Linear, EqualPower }
enum class DuckBehavior { LowerVolume, Pause }

/** Persisted playback policy. Changing output configuration explicitly rebuilds the output. */
data class PlaybackOptions(
    val autoCrossfade: AutoCrossfade = AutoCrossfade.Off,
    val crossfadeMs: Int = 5_000,
    val manualCrossfadeMs: Int = 0,
    val fadeCurve: FadeCurve = FadeCurve.EqualPower,
    val pauseFadeMs: Int = 0,
    val seekFadeMs: Int = 0,
    val gapMs: Int = 0,
    val preloadSeconds: Int = 15,
    val seekJumpSeconds: Int = 10,
    val previousRestartMs: Int = 3_000,
    val previousRestartsTrack: Boolean = true,
    val stopAfterCurrent: Boolean = false,
    val sleepFinishTrack: Boolean = false,
    val sleepFadeMs: Int = 3_000,
    val skipOnError: Boolean = false,
    val audioFocus: Boolean = true,
    val duckBehavior: DuckBehavior = DuckBehavior.LowerVolume,
    val duckVolume: Float = .2f,
    val resumeAfterFocus: Boolean = true,
    val resumeHeadset: Boolean = false,
    val resumeBluetooth: Boolean = false,
    val outputFloat: Boolean = true,
    val outputSampleRate: Int = 0,
    val bufferMs: Int = 250,
    val preferSoftwareDecoder: Boolean = false,
    val silenceThresholdDb: Float = -50f,
    val silenceMinMs: Int = 200,
    val silencePaddingMs: Int = 30,
) {
    fun sanitized() = copy(
        crossfadeMs = crossfadeMs.coerceIn(250, 15_000), manualCrossfadeMs = manualCrossfadeMs.coerceIn(0, 10_000),
        pauseFadeMs = pauseFadeMs.coerceIn(0, 3_000), seekFadeMs = seekFadeMs.coerceIn(0, 500),
        gapMs = gapMs.coerceIn(0, 10_000), preloadSeconds = preloadSeconds.coerceIn(3, 60),
        seekJumpSeconds = seekJumpSeconds.coerceIn(1, 120),
        previousRestartMs = previousRestartMs.coerceIn(1_000, 30_000),
        sleepFadeMs = sleepFadeMs.coerceIn(0, 30_000), duckVolume = if (duckVolume.isFinite()) duckVolume.coerceIn(0f, 1f) else .2f,
        outputSampleRate = outputSampleRate.takeIf { it in sampleRates } ?: 0, bufferMs = bufferMs.coerceIn(60, 1_000),
        silenceThresholdDb = if (silenceThresholdDb.isFinite()) silenceThresholdDb.coerceIn(-90f, -20f) else -50f,
        silenceMinMs = silenceMinMs.coerceIn(50, 2_000),
        silencePaddingMs = silencePaddingMs.coerceIn(0, minOf(200, silenceMinMs.coerceIn(50, 2_000) / 2)),
    )
    fun shouldRestartOnPrevious(positionMs: Long): Boolean = previousRestartsTrack &&
        positionMs > previousRestartMs.coerceIn(1_000, 30_000)

    fun serialize(): String = JSONObject().apply {
        val s = sanitized()
        put("version", 2); put("autoCrossfade", s.autoCrossfade.name); put("crossfadeMs", s.crossfadeMs)
        put("manualCrossfadeMs", s.manualCrossfadeMs); put("fadeCurve", s.fadeCurve.name)
        put("pauseFadeMs", s.pauseFadeMs); put("seekFadeMs", s.seekFadeMs); put("gapMs", s.gapMs)
        put("preloadSeconds", s.preloadSeconds); put("seekJumpSeconds", s.seekJumpSeconds); put("previousRestartMs", s.previousRestartMs)
        put("previousRestartsTrack", s.previousRestartsTrack)
        put("stopAfterCurrent", s.stopAfterCurrent); put("sleepFinishTrack", s.sleepFinishTrack); put("sleepFadeMs", s.sleepFadeMs)
        put("skipOnError", s.skipOnError); put("audioFocus", s.audioFocus); put("duckBehavior", s.duckBehavior.name)
        put("duckVolume", s.duckVolume); put("resumeAfterFocus", s.resumeAfterFocus); put("resumeHeadset", s.resumeHeadset)
        put("resumeBluetooth", s.resumeBluetooth); put("outputFloat", s.outputFloat); put("outputSampleRate", s.outputSampleRate)
        put("bufferMs", s.bufferMs); put("preferSoftwareDecoder", s.preferSoftwareDecoder)
        put("silenceThresholdDb", s.silenceThresholdDb); put("silenceMinMs", s.silenceMinMs); put("silencePaddingMs", s.silencePaddingMs)
    }.toString()

    fun outputDiffers(other: PlaybackOptions) = outputFloat != other.outputFloat || outputSampleRate != other.outputSampleRate ||
        bufferMs != other.bufferMs || preferSoftwareDecoder != other.preferSoftwareDecoder ||
        silenceThresholdDb != other.silenceThresholdDb || silenceMinMs != other.silenceMinMs || silencePaddingMs != other.silencePaddingMs

    companion object {
        val sampleRates = listOf(0, 44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
        fun deserialize(text: String?): PlaybackOptions = runCatching {
            val j = JSONObject(text ?: "{}"); val d = PlaybackOptions()
            d.copy(
                autoCrossfade = enumValue(j.optString("autoCrossfade"), d.autoCrossfade), crossfadeMs = j.optInt("crossfadeMs", d.crossfadeMs),
                manualCrossfadeMs = j.optInt("manualCrossfadeMs", d.manualCrossfadeMs), fadeCurve = enumValue(j.optString("fadeCurve"), d.fadeCurve),
                pauseFadeMs = j.optInt("pauseFadeMs", d.pauseFadeMs), seekFadeMs = j.optInt("seekFadeMs", d.seekFadeMs), gapMs = j.optInt("gapMs", d.gapMs),
                preloadSeconds = j.optInt("preloadSeconds", d.preloadSeconds), seekJumpSeconds = j.optInt("seekJumpSeconds", d.seekJumpSeconds),
                previousRestartMs = j.optInt("previousRestartMs", d.previousRestartMs),
                previousRestartsTrack = j.optBoolean("previousRestartsTrack", d.previousRestartsTrack),
                stopAfterCurrent = j.optBoolean("stopAfterCurrent", d.stopAfterCurrent),
                sleepFinishTrack = j.optBoolean("sleepFinishTrack", d.sleepFinishTrack), sleepFadeMs = j.optInt("sleepFadeMs", d.sleepFadeMs),
                skipOnError = j.optBoolean("skipOnError", d.skipOnError), audioFocus = j.optBoolean("audioFocus", d.audioFocus),
                duckBehavior = enumValue(j.optString("duckBehavior"), d.duckBehavior), duckVolume = j.optDouble("duckVolume", d.duckVolume.toDouble()).toFloat(),
                resumeAfterFocus = j.optBoolean("resumeAfterFocus", d.resumeAfterFocus), resumeHeadset = j.optBoolean("resumeHeadset", d.resumeHeadset),
                resumeBluetooth = j.optBoolean("resumeBluetooth", d.resumeBluetooth), outputFloat = j.optBoolean("outputFloat", d.outputFloat),
                outputSampleRate = j.optInt("outputSampleRate", d.outputSampleRate), bufferMs = j.optInt("bufferMs", d.bufferMs),
                preferSoftwareDecoder = j.optBoolean("preferSoftwareDecoder", d.preferSoftwareDecoder),
                silenceThresholdDb = j.optDouble("silenceThresholdDb", d.silenceThresholdDb.toDouble()).toFloat(),
                silenceMinMs = j.optInt("silenceMinMs", d.silenceMinMs), silencePaddingMs = j.optInt("silencePaddingMs", d.silencePaddingMs),
            ).sanitized()
        }.getOrDefault(PlaybackOptions())
        private inline fun <reified E : Enum<E>> enumValue(value: String, fallback: E): E = enumValues<E>().firstOrNull { it.name == value } ?: fallback
    }
}

data class LoopRegion(val trackId: String = "", val startMs: Long = 0, val endMs: Long? = null)
data class PlaybackBookmark(val id: String, val trackId: String, val title: String, val positionMs: Long)

/** Reported software path and Android route capabilities are intentionally distinct. */
data class AudioPathState(
    val decoder: String = "—",
    val sourceMime: String = "—",
    val sourceRate: Int = 0,
    val sourceChannels: Int = 0,
    val decodedEncoding: String = "—",
    val outputRate: Int = 0,
    val outputChannels: Int = 0,
    val outputEncoding: String = "—",
    val bufferBytes: Int = 0,
    val bufferFrames: Int = 0,
    val bufferDurationMs: Int = 0,
    val audioSessionId: Int = 0,
    val device: String = "Android default output",
    val deviceKey: String = "speaker",
    val deviceRates: List<Int> = emptyList(),
    val deviceEncodings: List<String> = emptyList(),
    val replayGainDb: Float = 0f,
    val replayGainSource: String = "Off",
    val transition: String = "Gapless",
    val peakLeft: Float = 0f,
    val peakRight: Float = 0f,
    val rmsLeft: Float = 0f,
    val rmsRight: Float = 0f,
    val limiterReductionDb: Float = 0f,
    val clippedSamples: Long = 0,
    val dspFrames: Long = 0,
    val crossfades: Int = 0,
    val audibleDecks: Int = 0,
    val overlapMs: Long = 0,
    val tailPositionMs: Long = -1,
    val preloadedTrackId: String? = null,
)
