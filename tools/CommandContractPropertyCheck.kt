package dev.localaudio.player.playback

import java.math.BigDecimal
import java.util.Random

private fun assertEquals(expected:Any?, actual:Any?) = check(expected==actual) { "expected=$expected actual=$actual" }

fun main() {
    primitiveIntegerConversionAgreesWithExactDecimalOracle()
    gainValidatedBeforeRounding()
    timerTracesRejectStaleOwnersAndCallbacks()
    println("PASS 10 gain boundaries; 117649 bounded timer traces")
}

private fun primitiveIntegerConversionAgreesWithExactDecimalOracle() {
    val rng = Random(84267L)
    val edge = listOf<Number>(0, -0.0, 5, 9, 86400, 864000, Double.NaN, Float.NaN,
        Double.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Math.nextDown(0.0), Math.nextUp(5.0),
        -0.5f, 5.5, 4294967296L, Long.MAX_VALUE, Long.MIN_VALUE,
        Long.MAX_VALUE.toDouble(), Math.nextDown(Long.MAX_VALUE.toDouble()), BigDecimal.ONE)
    val ranges = listOf(0L..5, 0L..9, 0L..86400, 0L..864000, 0L..Long.MAX_VALUE, Long.MIN_VALUE..Long.MAX_VALUE)
    val inputs = edge + (1..4096).flatMap {
        listOf<Number>(Double.fromBits(rng.nextLong()), Float.fromBits(rng.nextInt()), rng.nextLong(), rng.nextInt(),
            rng.nextInt().toByte(), rng.nextInt().toShort())
    }
    for (x in inputs) {
        val exact = when(x) {
            is Byte, is Short, is Int, is Long -> x.toLong()
            is Float, is Double -> if (x.toDouble().isFinite()) try {
                BigDecimal(x.toDouble()).longValueExact()
            } catch (_: ArithmeticException) { null } else null
            else -> null
        }
        for (r in ranges) assertEquals(exact?.takeIf { it in r }, x.wholeBetween(r.first,r.last))
    }
    for (r in ranges) check(null.wholeBetween(r.first,r.last)==null)
    println("PASS numeric oracle: " + inputs.size + " inputs x " + ranges.size + " ranges")
}
private fun gainValidatedBeforeRounding() {
    val values = listOf(-12.0,12.0,0.0,Math.nextUp(12.0),Math.nextDown(-12.0),Double.NaN,
        Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,Math.nextDown(12.0),Math.nextUp(-12.0))
    for (x in values) assertEquals(if (x.isFinite() && x >= -12 && x <= 12) x.toFloat() else null, x.apiGain())
}
private fun timerTracesRejectStaleOwnersAndCallbacks() {
    // Seven events; two owner identities; repeated arm events exercise A -> A and A -> B -> A.
    val owners = listOf(Any(),Any())
    val traces = 117649 // 7^6
    for (n in 0 until traces) {
        val timer = CommandTimer(); val tickets = mutableListOf<CommandTimer.Ticket>()
        val releases = IntArray(6); val cancels = IntArray(6); var live = -1; var trace = n
        repeat(6) {
            val ev = trace % 7; trace /= 7
            when (ev) {
                0,1 -> {
                    val ticket = timer.begin(owners[ev])!!; live=tickets.size; val i=live; tickets+=ticket
                    ticket.cancelJob={cancels[i]++}; ticket.releaseEndGate={releases[i]++}
                }
                2,3 -> {
                    val owner=owners[ev-2]; timer.invalidate(owner)
                    if(live>=0 && tickets[live].owner===owner) live=-1
                }
                4 -> { timer.clear(); live=-1 }
                5,6 -> if(tickets.isNotEmpty()) {
                    val i=if(ev==5) 0 else tickets.lastIndex; timer.finish(tickets[i]); if(i==live)live=-1
                }
            }
            for ((i,t) in tickets.withIndex()) {
                for(o in owners) assertEquals(i==live && t.owner===o,timer.owns(t,o))
                check(!timer.owns(t,null))
                assertEquals(if(i==live)0 else 1,releases[i]); assertEquals(releases[i],cancels[i])
            }
        }
    }
}
