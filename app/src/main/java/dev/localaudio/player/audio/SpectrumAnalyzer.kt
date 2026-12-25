package dev.localaudio.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Real-time spectrum bands computed by our own FFT from the decoded PCM that goes to the USB DAC. */
object SpectrumStore {
    const val BAND_COUNT = 28

    private val _bands = MutableStateFlow(List(BAND_COUNT) { 0f })
    val bands: StateFlow<List<Float>> = _bands.asStateFlow()

    fun update(values: FloatArray) {
        _bands.value = values.toList()
    }

    fun reset() {
        val cur = _bands.value
        var any = false
        for (v in cur) {
            if (v != 0f) {
                any = true
                break
            }
        }
        if (any) _bands.value = List(BAND_COUNT) { 0f }
    }
}

/**
 * 1024-point radix-2 FFT spectrum analyser. Pure Kotlin, run on the UAC playback thread.
 * Log-spaced bands 40 Hz .. min(16 kHz, sr*0.45), magnitudes mapped from -60..0 dB to 0..1.
 */
class SpectrumAnalyzer(
    private val sampleRate: Int,
    private val bandCount: Int = SpectrumStore.BAND_COUNT
) {
    private val fftSize = 1024
    private val ring = FloatArray(fftSize)
    private var writePos = 0
    private val window = FloatArray(fftSize) { i ->
        0.5f - 0.5f * cos(2.0 * PI * i / (fftSize - 1)).toFloat()
    }
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)
    private val smoothed = FloatArray(bandCount)
    private val bandStart = IntArray(bandCount)
    private val bandEnd = IntArray(bandCount)

    init {
        val minHz = 40.0
        val maxHz = min(16000.0, sampleRate * 0.45).coerceAtLeast(minHz * 2.0)
        val binHz = sampleRate.toDouble() / fftSize
        for (b in 0 until bandCount) {
            val f0 = minHz * (maxHz / minHz).pow(b.toDouble() / bandCount)
            val f1 = minHz * (maxHz / minHz).pow((b + 1).toDouble() / bandCount)
            val s = (f0 / binHz).toInt().coerceIn(1, fftSize / 2 - 1)
            val e = (f1 / binHz).toInt().coerceIn(s + 1, fftSize / 2)
            bandStart[b] = s
            bandEnd[b] = e
        }
    }

    fun pushSample(sample: Float) {
        ring[writePos] = sample
        writePos = (writePos + 1) % fftSize
    }

    fun compute(): FloatArray {
        if (sampleRate <= 0) return FloatArray(bandCount)
        for (i in 0 until fftSize) {
            re[i] = ring[(writePos + i) % fftSize] * window[i]
            im[i] = 0f
        }
        fft(re, im)
        for (b in 0 until bandCount) {
            val from = bandStart[b]
            val to = bandEnd[b]
            var sum = 0f
            for (k in from until to) {
                sum += re[k] * re[k] + im[k] * im[k]
            }
            val mag = sqrt(sum / (to - from).coerceAtLeast(1))
            val db = 20f * log10((mag + 1e-9).toDouble()).toFloat()
            val norm = ((db + 58f) / 58f).coerceIn(0f, 1f)
            // fast attack, slower release
            smoothed[b] = if (norm > smoothed[b]) {
                smoothed[b] * 0.35f + norm * 0.65f
            } else {
                smoothed[b] * 0.80f + norm * 0.20f
            }
        }
        return smoothed.copyOf()
    }

    private fun fft(real: FloatArray, imag: FloatArray) {
        val n = fftSize
        // bit reversal
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wRe = cos(ang).toFloat()
            val wIm = kotlin.math.sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var curRe = 1f
                var curIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = real[i + k]
                    val uIm = imag[i + k]
                    val vRe = real[i + k + half] * curRe - imag[i + k + half] * curIm
                    val vIm = real[i + k + half] * curIm + imag[i + k + half] * curRe
                    real[i + k] = uRe + vRe
                    imag[i + k] = uIm + vIm
                    real[i + k + half] = uRe - vRe
                    imag[i + k + half] = uIm - vIm
                    val nr = curRe * wRe - curIm * wIm
                    val ni = curRe * wIm + curIm * wRe
                    curRe = nr
                    curIm = ni
                }
                i += len
            }
            len = len shl 1
        }
    }
}
