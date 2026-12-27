import dev.localaudio.player.audio.*

fun main() {
    val control = DirectControl()
    check(!control.consume(0))
    val first = control.request()
    val second = control.request()
    check(!control.consume(first))
    check(control.consume(second) && !control.consume(second))
    repeat(1000) {
        val pending = control.request()
        control.cancel()
        check(!control.consume(pending))
    }
    check(!DirectControl.detached("", ""))
    check(!DirectControl.detached("dacA", "dacB"))
    check(DirectControl.detached("dacA", "dacA"))
    check(DirectControl.resumePosition(7, 8, 321, 400) == 0L)
    check(DirectControl.resumePosition(7, 7, 400, 400) == 0L)
    check(DirectControl.resumePosition(7, 7, 321, 400) == 321L)
    check(DirectControl.frameAt(321, 96000) == 30816L)
    check(DirectControl.frameAt(1500, 2822400/8) == 529200L)
    check(DirectControl.volumeLimit(-50.0) == null)
    check(DirectControl.volumeLimit(-8.0) == null)
    check(DirectControl.volumeLimit(Double.NaN) == null)
    check(DirectControl.volumeLimit(0.0) == -8.0)
    println("Stale/cancelled focus grants, selected DAC detach, recovery frame and hardware volume cap passed")

    val progress = WriteProgress()
    progress.record(0,0,6,0)
    progress.record(0,0,6,4999)
    check(runCatching { progress.record(0,0,6,5000) }.isFailure)
    progress.reset()
    progress.record(0,0,6,50001)
    progress.record(6,6,6,50002)
    progress.record(0,0,6,90000)
    for ((n,delta) in listOf(6 to 0, -6 to -6, 3 to 3, 0 to 6)) {
        check(runCatching { progress.record(n,delta,6,90001) }.isFailure)
    }
    println("Zero progress timeout, pause reset, partial, negative and inconsistent writes passed")

    val stats = DirectHealth(true,true,false,10,1,96000.0,0,0,0,0,300,0,0)
    val stream = UsbDirectState(enabled=true, active=true, outputRate=96000, outputBits=24,
        outputChannels=2, lossless=true, health=stats, bitPerfect="Verified", focusHeld=true)
    check(stream.streamReady && stream.driverVerified && stream.focusLabel=="已获焦点")
    check(!stream.copy(outputRate=0).streamReady)
    check(!stream.copy(isError=true).driverVerified && !stream.copy(active=false).driverVerified)
    check(!stream.copy(health=null).driverVerified)
    check(!stream.copy(health=stats.copy(stale=true)).driverVerified)
    check(!stream.copy(health=stats.copy(locked=false)).driverVerified)
    check(!stream.copy(health=stats.copy(lostFrames=1)).driverVerified)
    check(!stream.copy(health=stats.copy(underruns=1)).driverVerified)
    check("旁路" in stream.copy(dsd=true).processingLabel)
    check("非源码位精确" in stream.copy(dsp=true).processingLabel)
    check(stream.copy(focusRequest=9).focusLabel=="等待焦点")
    check(stream.copy(paused=true).focusLabel=="未占用")
    println("Signal path readiness, stale/missing feedback, transport error, DSP and DoP labels passed")
}
