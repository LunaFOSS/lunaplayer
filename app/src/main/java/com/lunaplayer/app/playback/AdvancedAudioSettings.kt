package com.lunaplayer.app.playback

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.UUID

enum class DspFilterType { Peak, LowShelf, HighShelf, LowPass, HighPass, Notch }
enum class DspChannel { Both, Left, Right }

data class ParametricBand(
    val id: String = UUID.randomUUID().toString(),
    val type: DspFilterType = DspFilterType.Peak,
    val frequencyHz: Float = 1000f,
    val gainDb: Float = 0f,
    val q: Float = .70710677f,
    val channel: DspChannel = DspChannel.Both,
    val enabled: Boolean = true,
) {
    fun sanitized() = copy(id = id.take(80), frequencyHz = frequencyHz.finite(1000f, 5f, 40_000f),
        gainDb = gainDb.finite(0f, -24f, 24f), q = q.finite(.70710677f, .1f, 18f))
}

/** Independent of Android, immutable, and safe to save or send across the session boundary. */
data class AdvancedAudioSettings(
    /** Master DSP bypass; ReplayGain and transport fades remain independent. */
    val enabled: Boolean = true,
    val preampDb: Float = 0f,
    val graphicEnabled: Boolean = false,
    val graphicBandCount: Int = 10,
    val graphicGainsDb: List<Float> = List(10) { 0f },
    val parametricEnabled: Boolean = false,
    val parametricBands: List<ParametricBand> = emptyList(),
    val toneEnabled: Boolean = false,
    val bassDb: Float = 0f,
    val bassFrequencyHz: Float = 100f,
    val bassQ: Float = .70710677f,
    val trebleDb: Float = 0f,
    val trebleFrequencyHz: Float = 10_000f,
    val trebleQ: Float = .70710677f,
    /** Negative attenuates right, positive attenuates left; center is unchanged. */
    val balance: Float = 0f,
    /** Mid/side width: 0 mono, 1 unchanged, 2 double the side component. */
    val stereoWidth: Float = 1f,
    val mono: Boolean = false,
    val swapChannels: Boolean = false,
    /** Linked sample-peak protection, not an oversampled true-peak limiter. */
    val limiterEnabled: Boolean = true,
    val limiterCeilingDb: Float = 0f,
    val limiterReleaseMs: Float = 80f,
    /** TPDF noise before PCM16 quantization, only when processing changes the samples. */
    val ditherEnabled: Boolean = false,
    val replayGain: ReplayGainSettings = ReplayGainSettings(),
    val graphicFirstFrequencyHz: Float = 31.5f,
    val graphicLastFrequencyHz: Float = 16_000f,
    val graphicQ: Float = 1.414f,
) {
    fun sanitized(): AdvancedAudioSettings {
        val count = graphicBandCount.coerceIn(5, 32)
        val ids = HashSet<String>()
        return copy(preampDb = preampDb.finite(0f, -60f, 24f), graphicBandCount = count,
            graphicGainsDb = List(count) { graphicGainsDb.getOrElse(it) { 0f }.finite(0f, -24f, 24f) },
            parametricBands = parametricBands.take(MAX_PARAMETRIC_BANDS).mapIndexed { index, original ->
                val band = original.sanitized()
                val id = band.id.takeIf { it.isNotBlank() && ids.add(it) } ?: "band-$index".let { base ->
                    var candidate = base
                    while (!ids.add(candidate)) candidate += "_"
                    candidate
                }
                band.copy(id = id)
            }, bassDb = bassDb.finite(0f, -18f, 18f), bassFrequencyHz = bassFrequencyHz.finite(100f, 20f, 1000f),
            bassQ = bassQ.finite(.70710677f, .1f, 4f), trebleDb = trebleDb.finite(0f, -18f, 18f),
            trebleFrequencyHz = trebleFrequencyHz.finite(10_000f, 1000f, 20_000f), trebleQ = trebleQ.finite(.70710677f, .1f, 4f),
            balance = balance.finite(0f, -1f, 1f), stereoWidth = stereoWidth.finite(1f, 0f, 2f),
            limiterCeilingDb = limiterCeilingDb.finite(0f, -12f, 0f), limiterReleaseMs = limiterReleaseMs.finite(80f, 10f, 1000f),
            replayGain = replayGain.copy(preampDb = replayGain.preampDb.finite(0f, -24f, 24f),
                noTagsPreampDb = replayGain.noTagsPreampDb.finite(0f, -24f, 24f)),
            graphicFirstFrequencyHz = graphicFirstFrequencyHz.finite(31.5f, 5f, 200f),
            graphicLastFrequencyHz = graphicLastFrequencyHz.finite(16_000f, 14_000f, 20_000f),
            graphicQ = graphicQ.finite(1.414f, .1f, 18f))
    }

    fun graphicFrequencies(): List<Float> {
        val count = graphicBandCount.coerceIn(5, 32)
        val first = graphicFirstFrequencyHz.finite(31.5f, 5f, 200f)
        val last = graphicLastFrequencyHz.finite(16_000f, 14_000f, 20_000f)
        val standard = graphicFrequencies(count)
        if (first == standard.first() && last == standard.last()) return standard
        return logarithmicFrequencies(count, first, last)
    }

    /** Preserves existing frequency gains by nearest center when switching graphic layouts. */
    fun withGraphicBandCount(count: Int): AdvancedAudioSettings {
        val safe = sanitized()
        val centers = graphicFrequencies(count)
        val old = safe.graphicFrequencies()
        val ratio = (centers.last() / centers.first()).toDouble().let { Math.pow(it, 1.0 / (centers.size - 1)) }
        return safe.copy(graphicBandCount = centers.size, graphicFirstFrequencyHz = centers.first(), graphicLastFrequencyHz = centers.last(),
            graphicQ = (kotlin.math.sqrt(ratio) / (ratio - 1)).toFloat(), graphicGainsDb = centers.map { frequency ->
            val nearest = old.indices.minBy { kotlin.math.abs(kotlin.math.ln((frequency / old[it]).toDouble())) }
            safe.graphicGainsDb[nearest]
        })
    }

    /** Versioned bounded binary payload encoded for SharedPreferences/Bundle string transport. */
    fun serialize(): String {
        val value = sanitized()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out -> with(value) {
            out.writeInt(VERSION)
            out.writeBoolean(enabled); out.writeFloat(preampDb)
            out.writeBoolean(graphicEnabled); out.writeInt(graphicBandCount)
            graphicGainsDb.forEach(out::writeFloat)
            out.writeBoolean(parametricEnabled); out.writeInt(parametricBands.size)
            parametricBands.forEach { band ->
                out.writeUTF(band.id); out.writeUTF(band.type.name); out.writeFloat(band.frequencyHz)
                out.writeFloat(band.gainDb); out.writeFloat(band.q); out.writeUTF(band.channel.name); out.writeBoolean(band.enabled)
            }
            out.writeBoolean(toneEnabled)
            listOf(bassDb, bassFrequencyHz, bassQ, trebleDb, trebleFrequencyHz, trebleQ, balance, stereoWidth).forEach(out::writeFloat)
            out.writeBoolean(mono); out.writeBoolean(swapChannels); out.writeBoolean(limiterEnabled)
            out.writeFloat(limiterCeilingDb); out.writeFloat(limiterReleaseMs); out.writeBoolean(ditherEnabled)
            out.writeUTF(replayGain.mode.name); out.writeFloat(replayGain.preampDb)
            out.writeFloat(replayGain.noTagsPreampDb); out.writeBoolean(replayGain.preventClipping)
            out.writeFloat(graphicFirstFrequencyHz); out.writeFloat(graphicLastFrequencyHz); out.writeFloat(graphicQ)
        } }
        return PREFIX + Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    companion object {
        const val MAX_PARAMETRIC_BANDS = 32
        private const val VERSION = 2
        private const val PREFIX = "dsp$VERSION:"

        fun deserialize(encoded: String?): AdvancedAudioSettings = runCatching {
            require(encoded != null && encoded.startsWith(PREFIX) && encoded.length <= 20_000)
            val bytes = Base64.getDecoder().decode(encoded.substring(PREFIX.length))
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                require(input.readInt() == VERSION)
                val enabled = input.readBoolean(); val preamp = input.readFloat()
                val graphicEnabled = input.readBoolean(); val count = input.readInt()
                require(count in 5..32)
                val gains = List(count) { input.readFloat() }
                val parametricEnabled = input.readBoolean(); val bands = input.readInt()
                require(bands in 0..MAX_PARAMETRIC_BANDS)
                val parametric = List(bands) { ParametricBand(input.readUTF(), DspFilterType.valueOf(input.readUTF()),
                    input.readFloat(), input.readFloat(), input.readFloat(), DspChannel.valueOf(input.readUTF()), input.readBoolean()) }
                val settings = AdvancedAudioSettings(
                    enabled = enabled, preampDb = preamp,
                    graphicEnabled = graphicEnabled, graphicBandCount = count, graphicGainsDb = gains,
                    parametricEnabled = parametricEnabled, parametricBands = parametric,
                    toneEnabled = input.readBoolean(),
                    bassDb = input.readFloat(), bassFrequencyHz = input.readFloat(), bassQ = input.readFloat(),
                    trebleDb = input.readFloat(), trebleFrequencyHz = input.readFloat(), trebleQ = input.readFloat(),
                    balance = input.readFloat(), stereoWidth = input.readFloat(),
                    mono = input.readBoolean(), swapChannels = input.readBoolean(),
                    limiterEnabled = input.readBoolean(), limiterCeilingDb = input.readFloat(),
                    limiterReleaseMs = input.readFloat(), ditherEnabled = input.readBoolean(),
                    replayGain = ReplayGainSettings(ReplayGainMode.valueOf(input.readUTF()), input.readFloat(),
                        input.readFloat(), input.readBoolean()),
                    graphicFirstFrequencyHz = input.readFloat(), graphicLastFrequencyHz = input.readFloat(),
                    graphicQ = input.readFloat(),
                )
                require(input.available() == 0)
                settings.sanitized()
            }
        }.getOrElse { AdvancedAudioSettings() }

        fun graphicFrequencies(count: Int): List<Float> = when (count) {
            15 -> listOf(25f, 40f, 63f, 100f, 160f, 250f, 400f, 630f, 1000f, 1600f, 2500f, 4000f, 6300f, 10_000f, 16_000f)
            31 -> listOf(20f, 25f, 31.5f, 40f, 50f, 63f, 80f, 100f, 125f, 160f, 200f, 250f, 315f, 400f,
                500f, 630f, 800f, 1000f, 1250f, 1600f, 2000f, 2500f, 3150f, 4000f, 5000f, 6300f,
                8000f, 10_000f, 12_500f, 16_000f, 20_000f)
            10 -> listOf(31.5f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16_000f)
            else -> logarithmicFrequencies(count.coerceIn(5, 32), 31.5f, 16_000f)
        }

        private fun logarithmicFrequencies(count: Int, first: Float, last: Float): List<Float> = List(count) { index ->
            (first * Math.pow((last / first).toDouble(), index.toDouble() / (count - 1))).toFloat()
        }.toMutableList().apply { this[0] = first; this[lastIndex] = last }
    }
}

internal fun Float.finite(fallback: Float, low: Float, high: Float): Float =
    if (isFinite()) coerceIn(low, high) else fallback
