package dev.localaudio.player.playback

import dev.localaudio.player.audio.SystemOutputGate
import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import kotlin.random.Random

fun main() = runBlocking {
    val rng = Random(171)
    val gate = SystemOutputGate()
    val history = mutableListOf<SystemOutputGate.Stamp>()
    val fences = mutableListOf<Any>()
    var live: Any? = null; var usb = false
    var n = 0
    repeat(20_000) {
        when (rng.nextInt(5)) {
            0, 1 -> { usb = rng.nextBoolean(); gate.selectUsb(usb) }
            2 -> { live = gate.beginRetirement(); fences.add(live) }
            3 -> fences.takeIf { it.isNotEmpty() }?.let {
                val f = if (rng.nextBoolean()) it.last() else it.random(rng)
                gate.endRetirement(f); if (f === live) live = null
            }
        }
        val stamp = gate.ticket()
        check((stamp != null) == (!usb && live == null))
        if (stamp != null && history.lastOrNull() !== stamp) history.add(stamp)
        for (t in listOf(history.lastOrNull(), history.firstOrNull(), history.randomOrNull(rng), null)) {
            check(gate.admits(t) == (stamp != null && stamp === t)); n++
        }
    }
    val x = SystemOutputGate(); val first = x.ticket()
    val entered = CountDownLatch(1); val release = CountDownLatch(1)
    val hold = launch(Dispatchers.Default) { x.probe(first) { entered.countDown(); release.await() } }
    withContext(Dispatchers.IO) { check(entered.await(4, java.util.concurrent.TimeUnit.SECONDS)) }
    val simultaneous = async(Dispatchers.Default) { x.probe<Int>(first) { error("queued probe admitted after USB selection") } }
    x.selectUsb(true)
    val wait = async(start=CoroutineStart.UNDISPATCHED) { x.awaitProbeClose() }
    check(!wait.isCompleted); check(x.probe<Int>(first) { error("late probe opened") } == null)
    release.countDown(); hold.join(); withTimeout(3_000) { wait.await(); check(simultaneous.await() == null) }
    val f = x.beginRetirement(); x.selectUsb(false); check(x.ticket() == null)
    x.endRetirement(f); check(!x.admits(first)); check(x.admits(x.ticket()))
    println("PASS reference-model operations=20000 ticketAssertions=$n; stale-drain/probe ABA, in-flight close fence")
}
