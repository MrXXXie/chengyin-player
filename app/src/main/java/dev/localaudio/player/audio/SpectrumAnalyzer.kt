package dev.localaudio.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.max

/** Real-time spectrum bands computed by our own FFT from the decoded PCM that goes to the USB DAC. */
object SpectrumStore {
    const val BAND_COUNT = 28

    private val _bands = MutableStateFlow(List(BAND_COUNT) { 0f })
    val bands: StateFlow<List<Float>> = _bands.asStateFlow()

    data class Levels(val peak: Float, val rms: Float, val frames: Int, val centerFrame: Long, val lagMs: Long,
        val window: StereoWindow? = null)
    private val _levels = MutableStateFlow<Levels?>(null)
    val levels = _levels.asStateFlow()
    private val generation = java.util.concurrent.atomic.AtomicLong()
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor {
        Thread(it, "Spectrum").apply { isDaemon=true; priority=Thread.MIN_PRIORITY }
    }

    /** Single producer, bounded snapshots. Dispatch only when the DAC consumes the frame. */
    class Meter(private val rate:Int): Runnable {
        private class Block {
            val data = FloatArray(2048)
            var center = 0L
            var count = 0
        }
        private val ring = Array(64) { Block() }
        private var head = 0
        private var count = 0
        private var last = -rate.toLong()
        private val busy = java.util.concurrent.atomic.AtomicBoolean()
        private var analyzer = SpectrumAnalyzer(rate)
        private var analyzerEpoch = generation.get()
        private var ringEpoch = analyzerEpoch
        private var center = 0L
        @Volatile private var latestPlayed = 0L
        private var scheduledNs = 0L

        private fun invalidateOldBlocks() {
            val current = generation.get()
            if (ringEpoch == current) return
            ringEpoch = current
            head = 0
            count = 0
            last = -rate.toLong()
        }
        private val data = FloatArray(2048)
        private var frames = 0
        private var epoch = 0L

        fun begin(n:Int, start:Long): Boolean {
            invalidateOldBlocks()
            if (n !in 1..1024 || start < 0) return false
            if (_bands.subscriptionCount.value==0 && _levels.subscriptionCount.value==0) return false
            if (start-last < rate/40) return false
            last=start
            ring[head].center=start+n/2
            ring[head].count=n
            return true
        }

        fun write(i:Int,l:Float,r:Float) {
            ring[head].data[2*i]=l
            ring[head].data[2*i+1]=r
        }

        fun submit() {
            head=(head+1)%ring.size
            count=min(count+1,ring.size)
        }

        fun advance(played:Long) {
            invalidateOldBlocks()
            latestPlayed = played
            if (busy.get()) return
            var due: Block? = null
            while (count>0) {
                val block=ring[(head+ring.size-count)%ring.size]
                if (block.center>played) break
                due=block
                count--
            }
            if (due==null || played-due.center>rate/10 || !busy.compareAndSet(false,true)) return
            epoch=ringEpoch
            scheduledNs=System.nanoTime()
            center=due.center
            frames=due.count
            due.data.copyInto(data,endIndex=frames*2)
            executor.execute(this)
        }

        override fun run() {
            try {
                if (generation.get() != epoch) return
                if (analyzerEpoch != epoch) {
                    analyzer = SpectrumAnalyzer(rate)
                    analyzerEpoch = epoch
                }
                var peak=0f
                var sum=0.0
                analyzer.beginWindow()
                for(i in 0 until frames) {
                    val l=data[2*i]
                    val r=data[2*i+1]
                    analyzer.pushSample(l,r)
                    peak=max(peak,max(kotlin.math.abs(l),kotlin.math.abs(r)))
                    sum+=l*l+r*r
                }
                val result=analyzer.compute()
                val behind = latestPlayed - center
                if (behind !in 0L..(rate/10L) || System.nanoTime()-scheduledNs > 100_000_000L) return
                val levels=Levels(peak,kotlin.math.sqrt(sum/(2*frames)).toFloat(),frames,center,behind*1000L/rate,analyzer.snapshot(frames))
                synchronized(generation) {
                    if(generation.get()==epoch) {
                        _levels.value=levels
                        update(result)
                    }
                }
            } finally { busy.set(false) }
        }
    }

    private fun update(values: FloatArray) {
        _bands.value = values.toList()
    }

    fun reset() = synchronized(generation) {
        generation.incrementAndGet()
        _levels.value=null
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
 * 1024-point radix-2 FFT spectrum analyser. Pure Kotlin, run on the display analysis worker.
 * Pack stereo into one complex FFT. Display-only range tracking never changes the PCM.
 */
class SpectrumAnalyzer(
    private val sampleRate: Int,
    private val bandCount: Int = SpectrumStore.BAND_COUNT
) {
    private val fftSize = 1024
    private val left = FloatArray(fftSize)
    private val right = FloatArray(fftSize)
    private val powerDb = FloatArray(bandCount)
    private var ceilingDb = -70f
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
            // Reserve at least one bin per bar, even at 192 kHz.
            val upper = ((maxHz / binHz).toInt() + 1).coerceIn(bandCount + 1, fftSize / 2)
            val lo = if (b == 0) 1 else bandEnd[b - 1]
            val logEdge = (minHz * (maxHz / minHz).pow((b + 1).toDouble() / bandCount) / binHz).toInt()
            bandStart[b] = lo
            bandEnd[b] = if (b == bandCount - 1) upper
                else logEdge.coerceIn(lo + 1, upper - (bandCount - b - 1))
        }
    }

    private val edgesHz = IntArray(bandCount+1) { i ->
        val bin=if(i==bandCount) bandEnd.last() else bandStart[i]
        ((bin-.5)*sampleRate/fftSize).toInt()
    }
    private var peakHz:Float?=null
    // Input windows can be separated by gaps. Never splice unrelated samples in an FFT.
    private var rawPeakL=0f
    private var rawPeakR=0f
    private var powerL=0.0
    private var powerR=0.0
    private var cross=0.0

    internal fun beginWindow() {
        rawPeakL=0f
        rawPeakR=0f
        powerL=0.0
        powerR=0.0
        cross=0.0
        writePos=0
        left.fill(0f)
        right.fill(0f)
    }

    internal fun snapshot(frames:Int, mono:Boolean=false):StereoWindow {
        val n=frames.coerceIn(1,fftSize)
        val count=min(n,384)
        val xy=FloatArray(count*2)
        for(i in 0 until count) {
            xy[2*i]=left[i]
            xy[2*i+1]=right[i]
        }
        val corr=if(mono || min(powerL,powerR)<1e-12) null else
            (cross/kotlin.math.sqrt(powerL*powerR)).toFloat().coerceIn(-1f,1f)
        return StereoWindow(sampleRate,mono,xy,rawPeakL,rawPeakR,kotlin.math.sqrt(powerL/n).toFloat(),
            kotlin.math.sqrt(powerR/n).toFloat(),corr,if(n==fftSize) peakHz else null,edgesHz)
    }

    fun pushSample(l: Float, r: Float = l) {
        // Preserve over-range float levels in meters, clamp only the display samples.
        val a=if(l.isFinite()) l else 0f
        val b=if(r.isFinite()) r else 0f
        rawPeakL=max(rawPeakL,kotlin.math.abs(a))
        rawPeakR=max(rawPeakR,kotlin.math.abs(b))
        powerL+=a.toDouble()*a
        powerR+=b.toDouble()*b
        cross+=a.toDouble()*b
        left[writePos] = if (l.isFinite()) l.coerceIn(-1f, 1f) else 0f
        right[writePos] = if (r.isFinite()) r.coerceIn(-1f, 1f) else 0f
        writePos = (writePos + 1) % fftSize
    }

    fun compute(): FloatArray {
        if (sampleRate <= 0) return FloatArray(bandCount)
        for (i in 0 until fftSize) {
            val index = (writePos + i) % fftSize
            re[i] = left[index] * window[i]
            im[i] = right[index] * window[i]
        }
        fft(re, im)
        val gain = (fftSize - 1) / 4f // Hann window coherent gain for a real sinusoid
        var peak = -120f
        var peakBin=0
        var best=0f
        for (b in 0 until bandCount) {
            var strongest = 0f
            for (k in bandStart[b] until bandEnd[b]) {
                val m = fftSize - k
                // Mirror-pair power avoids cancellation for out-of-phase channels.
                val energy = re[k]*re[k] + im[k]*im[k] + re[m]*re[m] + im[m]*im[m]
                strongest = max(strongest, energy)
                if(energy>best) { best=energy; peakBin=k }
            }
            val db = 10f * log10(max(1e-12f, strongest / (4f * gain * gain)))
            powerDb[b] = db
            peak = max(peak, db)
        }
        peakHz=if(peakBin>0 && peak > -96f) peakBin.toFloat()*sampleRate/fftSize else null
        ceilingDb = max(peak + 3f, ceilingDb - 0.45f).coerceIn(-70f, 0f)
        val floor = max(-96f, ceilingDb - 62f)
        for (b in 0 until bandCount) {
            val level = ((powerDb[b] - floor) / (ceilingDb - floor)).coerceIn(0f, 1f)
            val speed = if (level > smoothed[b]) 0.78f else 0.24f
            smoothed[b] += speed * (level * (1.5f - .5f * level) - smoothed[b])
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

/** Snapshot from the analysis worker. Arrays are published once and never modified. */
data class StereoWindow(val rate:Int,val mono:Boolean,val xy:FloatArray,
    val leftPeak:Float,val rightPeak:Float,val leftRms:Float,val rightRms:Float,
    val correlation:Float?,val peakHz:Float?,val edgesHz:IntArray)
