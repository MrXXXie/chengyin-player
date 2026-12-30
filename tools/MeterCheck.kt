import dev.localaudio.player.audio.SpectrumStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.sin

/** Synthetic played-frame clock only. No USB, display or analog latency is inferred. */
fun main() = runBlocking {
    val observer = launch(start=CoroutineStart.UNDISPATCHED) { SpectrumStore.bands.collect {} }
    try {
        for (rate in listOf(44100,48000,96000,192000,384000,768000)) {
            SpectrumStore.reset()
            val meter = SpectrumStore.Meter(rate)
            val frames = 1024
            val step = ((rate / 40 + frames - 1) / frames) * frames
            fun enqueue(start:Int, hz:Int) {
                check(meter.begin(frames,start.toLong()))
                repeat(frames) { i ->
                    val sample = (.002 * sin(2 * PI * hz * i / rate)).toFloat()
                    meter.write(i, sample, sample)
                }
                meter.submit()
            }
            enqueue(0,440)
            enqueue(step,1760)
            enqueue(step*2,0)
            meter.advance(511)
            delay(30)
            check(SpectrumStore.levels.value == null)
            meter.advance(512)
            withTimeout(2000) { SpectrumStore.bands.first { it.max() > 0f } }
            val low = SpectrumStore.bands.value.indices.maxBy { SpectrumStore.bands.value[it] }
            delay(10)
            meter.advance(step+512L)
            withTimeout(2000) { SpectrumStore.bands.first { bands -> bands.indices.maxBy { bands[it] } > low } }
            delay(10)
            meter.advance(2L*step+512)
            withTimeout(2000) { SpectrumStore.levels.first { it?.peak == 0f } }
            SpectrumStore.reset()
            enqueue(step*3,440)
            meter.advance(3L*step+512+rate/10+1)
            delay(25)
            check(SpectrumStore.levels.value == null)
            enqueue(step*4,440)
            SpectrumStore.reset()
            meter.advance(4L*step+512)
            delay(30)
            check(SpectrumStore.levels.value == null)
            enqueue(0,1760)
            meter.advance(512L+rate/20)
            val level = withTimeout(2000) { SpectrumStore.levels.first { it != null } }!!
            check(level.centerFrame == 512L && level.lagMs == 50L)
            check(!meter.begin(1025, 0))
            check(!meter.begin(0, 0))
            println("$rate Hz: epoch reset and 50 ms delay,  center gate, 440 -> 1760 Hz, silence, stale block rejection passed")
        }
    } finally { observer.cancelAndJoin() }
}
