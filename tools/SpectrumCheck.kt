import dev.localaudio.player.audio.SpectrumAnalyzer
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.abs

fun main() {
    for (rate in listOf(44100, 48000, 96000, 192000, 384000, 768000)) {
        fun peak(left: Float, right: Float, bin: Int): Pair<Int, Float> {
            val fft = SpectrumAnalyzer(rate)
            repeat(1024) {
                val wave = sin(2 * PI * it * bin / 1024).toFloat()
                fft.pushSample(left * wave, right * wave)
            }
            repeat(5) { fft.compute() }
            val v = fft.compute()
            check(v.all { it.isFinite() && it in 0f..1f })
            repeat(1024) { fft.pushSample(0f) }
            repeat(30) { fft.compute() }
            check(fft.compute().max() < .001f)
            return v.indices.maxBy { v[it] } to v.max()
        }
        val left = peak(.001f, 0f, 3)
        val right = peak(0f, .001f, 3)
        val inverse = peak(.001f, -.001f, 3)
        val quiet = peak(.0004f, .0004f, 3)
        check(abs(left.second - right.second) < .0001f && left.first == right.first)
        check(inverse.second > .65f && quiet.second > .85f)
        check(peak(0f, 0f, 3).second == 0f)
        check(peak(.000001f, .000001f, 3).second == 0f)
        check(peak(.5f, .5f, 16).first > left.first)
        println("$rate Hz: right-only=" + right.second + " opposite=" + inverse.second + " quiet=" + quiet.second)
    }
}
