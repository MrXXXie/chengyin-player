package dev.localaudio.player.audio

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class EqBandType(val id: String, val label: String) {
    PEAKING("PK", "峰值"),
    LOW_SHELF("LSC", "低架"),
    HIGH_SHELF("HSC", "高架");

    companion object {
        fun fromId(id: String): EqBandType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: PEAKING
    }
}

data class EqBand(
    val type: EqBandType = EqBandType.PEAKING,
    val freqHz: Float,
    val gainDb: Float,
    val q: Float = 1.41f
)

data class DspPreset(
    val id: String,
    val name: String,
    val brand: String = "",
    val kind: String = "",
    val preampDb: Float = 0f,
    val bands: List<EqBand> = emptyList(),
    val note: String = ""
)

data class DspSnapshot(
    val enabled: Boolean = false,
    val mode: String = "graphic", // graphic | headphone
    val presetId: String = "graphic_flat",
    val label: String = "平直",
    val preampDb: Float = 0f,
    val graphicGains: List<Float> = List(GRAPHIC_FREQS.size) { 0f },
    val bands: List<EqBand> = emptyList()
) {
    val isFlat: Boolean
        get() = bands.isEmpty() || bands.all { abs(it.gainDb) < 0.05f }
}

val GRAPHIC_FREQS: List<Float> = listOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
val GRAPHIC_LABELS: List<String> = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

fun graphicBands(gains: List<Float>): List<EqBand> =
    GRAPHIC_FREQS.mapIndexed { i, f ->
        EqBand(EqBandType.PEAKING, f, (gains.getOrElse(i) { 0f }).coerceIn(-12f, 12f), 1.41f)
    }.filter { abs(it.gainDb) >= 0.05f }

/**
 * Persistent DSP settings shared by the UI and the USB DAC playback worker.
 * DSP is applied in-app before bytes reach usbdac; Android AudioEffects (system EQ/Dolby)
 * cannot attach to the exclusive UAC path, but our own PEQ can. Enabling it deliberately
 * gives up source bit-exactness; DSD/DoP always bypasses DSP to stay lossless.
 */
object DspStore {
    private const val PREFS = "audio_fx_prefs"
    private const val K_ENABLED = "enabled"
    private const val K_MODE = "mode"
    private const val K_PRESET = "preset_id"
    private const val K_LABEL = "label"
    private const val K_PREAMP = "preamp_db"
    private const val K_GRAPHIC = "graphic_gains"
    private const val K_BANDS = "headphone_bands"

    private lateinit var prefs: SharedPreferences
    private val _state = MutableStateFlow(DspSnapshot())
    val state: StateFlow<DspSnapshot> = _state.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        load()
    }

    private fun ensureInit() {
        if (!::prefs.isInitialized) {
            _state.value = DspSnapshot()
        }
    }

    private fun load() {
        if (!::prefs.isInitialized) return
        val mode = prefs.getString(K_MODE, "graphic") ?: "graphic"
        val gains = prefs.getString(K_GRAPHIC, "")
            ?.split(',')
            ?.mapNotNull { it.trim().toFloatOrNull() }
            ?.takeIf { it.size == GRAPHIC_FREQS.size }
            ?: List(GRAPHIC_FREQS.size) { 0f }
        val bands = parseBands(prefs.getString(K_BANDS, ""))
        _state.value = DspSnapshot(
            enabled = prefs.getBoolean(K_ENABLED, false),
            mode = mode,
            presetId = prefs.getString(K_PRESET, "graphic_flat") ?: "graphic_flat",
            label = prefs.getString(K_LABEL, "平直") ?: "平直",
            preampDb = prefs.getFloat(K_PREAMP, 0f),
            graphicGains = gains,
            bands = bands
        )
    }

    private fun persist(s: DspSnapshot) {
        if (!::prefs.isInitialized) return
        prefs.edit()
            .putBoolean(K_ENABLED, s.enabled)
            .putString(K_MODE, s.mode)
            .putString(K_PRESET, s.presetId)
            .putString(K_LABEL, s.label)
            .putFloat(K_PREAMP, s.preampDb)
            .putString(K_GRAPHIC, s.graphicGains.joinToString(",") { "%.2f".format(java.util.Locale.US, it) })
            .putString(K_BANDS, encodeBands(s.bands))
            .apply()
    }

    private fun update(transform: (DspSnapshot) -> DspSnapshot) {
        ensureInit()
        val next = transform(_state.value)
        _state.value = next
        persist(next)
    }

    private fun encodeBands(bands: List<EqBand>): String =
        bands.joinToString(";") { b ->
            "${b.type.id},${"%.2f".format(java.util.Locale.US, b.freqHz)},${"%.2f".format(java.util.Locale.US, b.gainDb)},${"%.2f".format(java.util.Locale.US, b.q)}"
        }

    private fun parseBands(raw: String?): List<EqBand> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(';').mapNotNull { part ->
            val p = part.split(',')
            if (p.size < 4) return@mapNotNull null
            val freq = p[1].toFloatOrNull() ?: return@mapNotNull null
            val gain = p[2].toFloatOrNull() ?: return@mapNotNull null
            val q = p[3].toFloatOrNull() ?: 1.41f
            EqBand(EqBandType.fromId(p[0]), freq, gain, q)
        }
    }

    fun setEnabled(enabled: Boolean) = update { it.copy(enabled = enabled) }

    fun setPreamp(preampDb: Float) = update { it.copy(preampDb = preampDb.coerceIn(-24f, 12f)) }

    /** Select custom 10-band graphic EQ. Gains are dB in [-12, 12]. */
    fun applyGraphic(gains: List<Float>, preampDb: Float, enabled: Boolean = true, label: String = "自定义 10 段") {
        val g = List(GRAPHIC_FREQS.size) { i -> (gains.getOrElse(i) { 0f }).coerceIn(-12f, 12f) }
        update {
            it.copy(
                enabled = enabled,
                mode = "graphic",
                presetId = "graphic_custom",
                label = label,
                preampDb = preampDb.coerceIn(-24f, 12f),
                graphicGains = g,
                bands = graphicBands(g)
            )
        }
    }

    fun resetFlat() = update {
        it.copy(
            enabled = false,
            mode = "graphic",
            presetId = "graphic_flat",
            label = "平直",
            preampDb = 0f,
            graphicGains = List(GRAPHIC_FREQS.size) { 0f },
            bands = emptyList()
        )
    }

    /** Apply a headphone-library AutoEq/PEQ preset (type + freq + gain + Q bands). */
    fun applyPreset(preset: DspPreset, enabled: Boolean = true) = update {
        it.copy(
            enabled = enabled,
            mode = "headphone",
            presetId = preset.id,
            label = preset.name,
            preampDb = preset.preampDb.coerceIn(-24f, 12f),
            bands = preset.bands.map { b ->
                b.copy(freqHz = b.freqHz.coerceIn(10f, 22000f), gainDb = b.gainDb.coerceIn(-18f, 18f), q = b.q.coerceIn(0.1f, 20f))
            }
        )
    }

    fun updateHeadphoneBandGain(index: Int, gainDb: Float) = update { s ->
        if (s.mode != "headphone" || index !in s.bands.indices) return@update s
        val bands = s.bands.toMutableList()
        bands[index] = bands[index].copy(gainDb = gainDb.coerceIn(-18f, 18f))
        s.copy(bands = bands)
    }
}

private data class BiquadCoeffs(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

private fun biquadCoeffs(band: EqBand, sampleRate: Int): BiquadCoeffs? {
    val fs = sampleRate.toDouble()
    if (fs <= 0 || band.freqHz <= 0f || band.freqHz >= fs * 0.49) return null
    val w0 = 2.0 * PI * band.freqHz / fs
    val cw = cos(w0)
    val sw = sin(w0)
    val gain = band.gainDb.toDouble()
    val A = 10.0.pow(gain / 40.0)
    val q = band.q.coerceIn(0.05f, 30f).toDouble()
    val alpha = sw / (2.0 * q)
    return when (band.type) {
        EqBandType.PEAKING -> {
            val a0 = 1.0 + alpha / A
            BiquadCoeffs(
                ((1.0 + alpha * A) / a0), (-2.0 * cw / a0), ((1.0 - alpha * A) / a0),
                 (-2.0 * cw / a0), ((1.0 - alpha / A) / a0)
            )
        }
        EqBandType.LOW_SHELF -> {
            val sqrtA2alpha = 2.0 * sqrt(A) * alpha
            val a0 = (A + 1.0) + (A - 1.0) * cw + sqrtA2alpha
            BiquadCoeffs(
                (A * ((A + 1.0) - (A - 1.0) * cw + sqrtA2alpha)) / a0,
                (2.0 * A * ((A - 1.0) - (A + 1.0) * cw)) / a0,
                (A * ((A + 1.0) - (A - 1.0) * cw - sqrtA2alpha)) / a0,
                (-2.0 * ((A - 1.0) + (A + 1.0) * cw)) / a0,
                ((A + 1.0) + (A - 1.0) * cw - sqrtA2alpha) / a0
            )
        }
        EqBandType.HIGH_SHELF -> {
            val sqrtA2alpha = 2.0 * sqrt(A) * alpha
            val a0 = (A + 1.0) - (A - 1.0) * cw + sqrtA2alpha
            BiquadCoeffs(
                (A * ((A + 1.0) + (A - 1.0) * cw + sqrtA2alpha)) / a0,
                (-2.0 * A * ((A - 1.0) + (A + 1.0) * cw)) / a0,
                (A * ((A + 1.0) + (A - 1.0) * cw - sqrtA2alpha)) / a0,
                (2.0 * ((A - 1.0) - (A + 1.0) * cw)) / a0,
                ((A + 1.0) - (A - 1.0) * cw - sqrtA2alpha) / a0
            )
        }
    }
}

/**
 * Parametric biquad PEQ DSP (RBJ Audio EQ Cookbook) applied to interleaved float PCM.
 * Zero allocations per audio block; double precision for filter state.
 */
class PeqProcessor(
    sampleRate: Int,
    val channels: Int,
    bands: List<EqBand>,
    preampDb: Float
) {
    private val coeffs: Array<BiquadCoeffs> = bands.mapNotNull { biquadCoeffs(it, sampleRate) }.toTypedArray()
    private val z1 = Array(channels) { DoubleArray(coeffs.size) }
    private val z2 = Array(channels) { DoubleArray(coeffs.size) }
    private val preamp = 10.0.pow(preampDb.coerceIn(-24f, 12f) / 20.0)
    var peakClipped: Long = 0L
        private set

    val activeBands: Int get() = coeffs.size

    /** Processes interleaved float samples in-place (frames * channels). */
    fun process(samples: FloatArray, frames: Int, channels: Int) {
        val ch = channels.coerceAtMost(this.channels)
        if (coeffs.isEmpty()) return
        for (f in 0 until frames) {
            val base = f * ch
            for (c in 0 until ch) {
                var x = samples[base + c].toDouble() * preamp
                val s1 = z1[c]
                val s2 = z2[c]
                for (b in coeffs.indices) {
                    val co = coeffs[b]
                    val y = co.b0 * x + s1[b]
                    s1[b] = co.b1 * x - co.a1 * y + s2[b]
                    s2[b] = co.b2 * x - co.a2 * y
                    x = y
                }
                if (x > 1.0 || x < -1.0) peakClipped++
                samples[base + c] = x.coerceIn(-1.0, 1.0).toFloat()
            }
        }
    }

    /** Reset filter history (called on seek / new stream). */
    fun reset() {
        for (c in z1.indices) {
            java.util.Arrays.fill(z1[c], 0.0)
            java.util.Arrays.fill(z2[c], 0.0)
        }
        peakClipped = 0L
    }

    /** Magnitude response in dB at [freqHz] (for drawing the EQ curve in UI). */
    fun responseDb(freqHz: Double, bands: List<EqBand>, sampleRate: Int, preampDb: Float): Double {
        var mag = 10.0.pow(preampDb / 20.0)
        val w = 2.0 * PI * freqHz / sampleRate
        val cw = cos(w) * 2.0
        val cw2 = cos(2.0 * w) * 2.0
        val sw = sin(w)
        val sw2 = sin(2.0 * w)
        for (b in bands) {
            val co = biquadCoeffs(b, sampleRate) ?: continue
            val nr = co.b0 + co.b1 * cos(-w) + co.b2 * cos(-2.0 * w)
            val ni = co.b1 * sin(-w) + co.b2 * sin(-2.0 * w)
            val dr = 1.0 + co.a1 * cos(-w) + co.a2 * cos(-2.0 * w)
            val di = co.a1 * sin(-w) + co.a2 * sin(-2.0 * w)
            val num = sqrt(nr * nr + ni * ni)
            val den = sqrt(dr * dr + di * di).coerceAtLeast(1e-12)
            mag *= num / den
        }
        return 20.0 * kotlin.math.log10(mag.coerceAtLeast(1e-9))
    }
}

/** Magnitude response in dB for a preset at a given sample rate (UI curve drawing helper). */
fun eqResponseDb(freqHz: Double, bands: List<EqBand>, sampleRate: Int = 48000, preampDb: Float = 0f): Float {
    val w = 2.0 * PI * freqHz / sampleRate
    var mag = 10.0.pow(preampDb.toDouble() / 20.0)
    for (b in bands) {
        val co = biquadCoeffs(b, sampleRate) ?: continue
        val nr = co.b0 + co.b1 * cos(-w) + co.b2 * cos(-2.0 * w)
        val ni = co.b1 * sin(-w) + co.b2 * sin(-2.0 * w)
        val dr = 1.0 + co.a1 * cos(-w) + co.a2 * cos(-2.0 * w)
        val di = co.a1 * sin(-w) + co.a2 * sin(-2.0 * w)
        val num = sqrt(nr * nr + ni * ni)
        val den = sqrt(dr * dr + di * di).coerceAtLeast(1e-12)
        mag *= num / den
    }
    return (20.0 * kotlin.math.log10(mag.coerceAtLeast(1e-9))).toFloat()
}

/** Quantize a filtered float sample into a little-endian integer PCM wire slot (pad-byte first). */
fun writeWireFloat(out: java.nio.ByteBuffer, value: Float, validBits: Int, subslotBytes: Int) {
    val bytes = (validBits + 7) / 8
    val pad = subslotBytes - bytes
    if (pad < 0) throw IllegalStateException("wire slot ${subslotBytes}B < validBits=$validBits")
    val fullScale = when (validBits) {
        16 -> 32768.0
        24 -> 8388608.0
        else -> 2147483648.0
    }
    val minV = when (validBits) {
        16 -> -32768L
        24 -> -8388608L
        else -> Int.MIN_VALUE.toLong()
    }
    val maxV = when (validBits) {
        16 -> 32767L
        24 -> 8388607L
        else -> Int.MAX_VALUE.toLong()
    }
    val scaled = value.coerceIn(-1f, 1f).toDouble() * fullScale
    val v = if (scaled.isNaN()) 0L else scaled.roundToInt().toLong().coerceIn(minV, maxV)
    for (i in 0 until pad) out.put(0)
    for (i in 0 until bytes) out.put(((v shr (8 * i)) and 0xFF).toByte())
}
