import dev.localaudio.player.data.ImportPolicy
import dev.localaudio.player.playback.PlayMode
import dev.localaudio.player.playback.TrackQueue

// Standalone JVM checks. Compile with TrackQueue.kt, no Android runtime or audio files needed.
fun main() {
    val before = TrackQueue(listOf(1,2,3)).select(1).changeMode(PlayMode.SHUFFLE).step(true)!!
    val restored = TrackQueue(before.items,before.selected,before.mode,before.previousItems(),before.remainingItems())
    check(restored.step(false)?.selected==1 && before.step(true)==restored.step(true))
    val range = ImportPolicy(1024,1048576)
    check(range.accepts(1024) && range.accepts(1048576))
    check(!range.accepts(1023) && !range.accepts(1048577) && !range.accepts(-1))
    check(ImportPolicy().accepts(-1) && ImportPolicy().accepts(0))
    check(ImportPolicy.bytes("1.5",2,0)==1610612736L)
    check(runCatching { ImportPolicy(2,1) }.isFailure)
    check(ImportPolicy.mime("x.DsF","")=="audio/x-dsf")
    check(ImportPolicy.mime("x.FLAC","")=="audio/flac")
    check(ImportPolicy.mime("y.txt","text/plain")==null)
    val empty = TrackQueue<Int>()
    check(!empty.canStep(true) && empty.step(false) == null)
    val q = TrackQueue((1..8).toList()).select(1)
    check(q.step(false) == null && q.select(8).step(true, automatic = true) == null)
    check(empty.append(listOf(4,4)).selected==4)
    check(q.append(listOf(1,2,9,9)).items == (1..9).toList())
    for(mode in PlayMode.entries) {
        val scheduled=q.select(5).changeMode(mode).nextUp(2)
        check(scheduled.selected==5 && scheduled.step(true,true)?.selected==2)
        check(scheduled.items.distinct().size==8 && scheduled.items.indexOf(2)==scheduled.items.indexOf(5)+1)
        check(scheduled.nextUp(5)==scheduled && scheduled.nextUp(999)==scheduled)
    }
    val loop = q.changeMode(PlayMode.ALL)
    check(loop.step(false)?.selected == 8 && loop.select(8).step(true, true)?.selected == 1)
    val single = q.changeMode(PlayMode.ONE)
    check(single.step(true, true) == single && single.step(true)?.selected == 2)
    check(q.move(0, 6).selected == 1 && q.move(0, 6).step(true)?.selected == 8)
    check(q.move(-1, 20) == q && q.remove(1).selected == 2)
    check(q.select(8).remove(8).selected == 7)
    for (mode in PlayMode.entries) {
        val one = TrackQueue(listOf(1)).select(1).changeMode(mode)
        check(one.remove(1) == empty.changeMode(mode))
        check((one.step(true, true) != null) == (mode != PlayMode.ORDER))
    }
    repeat(100) {
        var shuffled = q.changeMode(PlayMode.SHUFFLE)
        check(!shuffled.canStep(false))
        val first = shuffled
        val order = mutableListOf(shuffled.selected)
        repeat(7) {
            shuffled = checkNotNull(shuffled.step(true, automatic = true))
            order.add(shuffled.selected)
        }
        check(order.toSet() == q.items.toSet())
        check(shuffled.step(true)?.selected != shuffled.selected)
        for (previous in order.dropLast(1).asReversed()) {
            shuffled = checkNotNull(shuffled.step(false))
            check(shuffled.selected == previous)
        }
        check(shuffled == first)
        val removed = shuffled.step(true)!!.selected!!
        shuffled = shuffled.remove(removed).remove(1)
        repeat(30) {
            check(shuffled.selected in shuffled.items)
            check(removed !in shuffled.items && 1 !in shuffled.items)
            shuffled = checkNotNull(shuffled.step(true))
        }
    }
    println("Queue checks passed: 4 modes, edit boundaries and 100 shuffle/history runs")
}
