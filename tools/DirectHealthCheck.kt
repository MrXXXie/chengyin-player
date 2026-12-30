import dev.localaudio.player.audio.*

fun main() {
    val sample = DirectHealth(true, true, false, 7, 1, 96000.0, 0, 0, 0, 0, 42, 0, 0)
    check(sample.lockConfirmed && sample.transportClean && "96000" in sample.clockDetails)
    check(!sample.copy(stale=true).lockConfirmed)
    check(!sample.copy(active=false).lockConfirmed)
    check(!sample.copy(reports=0).lockConfirmed)
    check(!sample.copy(locked=false).lockConfirmed)
    check(!sample.copy(underruns=1).transportClean && !sample.copy(lostFrames=1).transportClean)
    check("Hz" !in sample.copy(rateHz=Double.NaN).clockDetails)
    check("ms" !in sample.copy(ageMs=null).clockDetails)
    var now = 0L
    var expires = 0L
    var releases = 0
    var acquisitions = 0
    val lease = DirectLease({ now < expires }, { expires=now+it; acquisitions++ }, { expires=0; releases++ })
    for (tick in 0..1920) {
        now = tick * DirectLease.CHECK_MS
        if (tick > 0) check(expires > now)
        lease.maintain(now)
    }
    check(acquisitions == 481 && releases == 0)
    expires = 0
    lease.maintain(now+1)
    check(acquisitions == 482)
    lease.end()
    lease.end()
    check(releases == 1 && expires == 0L)
    check(runCatching { DirectLease({false},{},{}).maintain(0) }.isFailure)
    println("Driver snapshot checks and 8h simulated wake lease renewal, loss, cleanup and failure passed")
}
