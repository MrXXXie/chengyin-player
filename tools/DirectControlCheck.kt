import dev.localaudio.player.audio.*

fun main() {
    val pressure = WritePressure()
    repeat(2) { pressure.blocked(); check(pressure.retryMs == 1L) }
    pressure.blocked()
    check(pressure.retryMs == 2L && pressure.peakZeros == 3)
    pressure.paced(708000000L)
    check(pressure.accepted(712192000L) == 4192000L)
    check(pressure.retryMs == 1L && pressure.peakZeros == 3)
    check(pressure.accepted(25000000L) == 25000000L)
    pressure.paced(800000000L)
    check(pressure.accepted(0L) == 0L && pressure.maxUnpacedNs == 25000000L)
    check(pressure.accepted(31000000L) == 31000000L)
    for (rate in listOf(44100, 48000, 96000, 192000)) {
        DirectControl.validateDecoder(rate, 2, rate, 2)
        check(runCatching { DirectControl.validateDecoder(rate, 2, rate / 2, 2) }.isFailure)
        check(runCatching { DirectControl.validateDecoder(rate, 2, rate, 1) }.isFailure)
    }
    check(runCatching { DirectControl.validateDecoder(0, 0, 0, 0) }.isFailure)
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
    check(DirectControl.detached("dacA", "dacA", "1_2", "1_2"))
    check(!DirectControl.detached("dacA", "dacA", "1_2", "1_3"))
    check(DirectControl.detached("dacA", "dacA", "", "1_3"))
    check(DirectControl.resumePosition(7, 8, 321, 400) == 0L)
    check(DirectControl.resumePosition(7, 7, 400, 400) == 0L)
    check(DirectControl.resumePosition(7, 7, 321, 400) == 321L)
    check(DirectControl.frameAt(321, 96000) == 30816L)
    check(DirectControl.frameAt(1500, 2822400/8) == 529200L)
    check(DirectControl.volumeLimit(-50.0) == null)
    check(DirectControl.volumeLimit(-8.0) == null)
    check(DirectControl.volumeLimit(Double.NaN) == null)
    check(DirectControl.volumeLimit(0.0) == -8.0)
    val writes = mutableListOf<Double>()
    var polls = 0
    check(DirectControl.confirmVolume({ -40.0 }, writes::add, { false }) { error("no wait") })
    check(writes.isEmpty())
    check(DirectControl.confirmVolume({ if (polls < 3) 0.0 else -9.0 }, writes::add, { false }) { polls++ })
    check(polls == 3 && writes == listOf(-8.0))
    for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
        check(runCatching { DirectControl.confirmVolume({ invalid }, writes::add, { false }) {} }.isFailure)
    }
    check(writes.size == 1)
    polls = 0
    check(runCatching { DirectControl.confirmVolume({ -7.5 }, writes::add, { false }) { polls++ } }.isFailure)
    check(polls == 25 && writes.size == 2)
    var cancelled = false
    check(!DirectControl.confirmVolume({ 0.0 }, writes::add, { cancelled }) { cancelled = true })
    check(!DirectControl.confirmVolume({ error("cancelled before open") }, writes::add, { true }))
    check(writes.size == 3)
    println("Hardware volume read-back, lower gain, missing value, rounding and cancellation passed")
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

    val stats = DirectHealth(true,true,false,10,1,96000.0,0,0,0,0,300,0,0,acceptedBytes=4096,playedCount=512,progressSamples=1)
    val stream = UsbDirectState(enabled=true, active=true, outputRate=96000, outputBits=24,
        outputChannels=2, lossless=true, health=stats, bitPerfect="Verified", focusHeld=true)
    check(stream.streamReady && stream.driverVerified && stream.focusLabel=="已获焦点")
    check(stream.serviceKey == stream.copy(positionMs=210L).serviceKey)
    check(stream.serviceKey != stream.copy(positionMs=210L, seekRevision=1L).serviceKey)
    check(stream.serviceKey != stream.copy(durationMs=10_000L).serviceKey)
    check(!stream.copy(outputRate=0).streamReady)
    check(!stream.copy(isError=true).driverVerified && !stream.copy(active=false).driverVerified)
    check(!stream.copy(health=null).driverVerified)
    check(!stream.copy(health=stats.copy(acceptedBytes=0)).driverVerified)
    check(!stream.copy(health=stats.copy(progressSamples=0)).driverVerified)
    check(!stream.copy(health=stats.copy(timeouts=1)).driverVerified)
    check(!stream.copy(health=stats.copy(errors=1)).driverVerified)
    check(!stream.copy(paused=true).driverVerified)
    check(!stream.copy(focusHeld=false).driverVerified)
    check(!stream.copy(focusRequest=4).driverVerified)
    check(stream.transportLabel == "96000 Hz · 24 bit · 2 ch PCM")
    check(stream.copy(active=false).transportLabel.isEmpty())
    check(DirectSourceFormat(2822400, 2, 1, dsd=true).label == "2822400 Hz · 2 ch · DSD 1 bit")
    check(DirectSourceFormat(192000, 2, 32, floating=true).label.contains("浮点"))
    check(!stream.copy(health=stats.copy(stale=true)).driverVerified)
    check(!stream.copy(health=stats.copy(locked=false)).driverVerified)
    check(!stream.copy(health=stats.copy(lostFrames=1)).driverVerified)
    check(!stream.copy(health=stats.copy(underruns=1)).driverVerified)
    check("旁路" in stream.copy(dsd=true).processingLabel)
    for (unknown in listOf("", "unknown")) {
        val pending = stream.copy(dsd=true, dsdTransport=unknown)
        check(!pending.streamReady && !pending.driverVerified && pending.transportLabel.isEmpty())
        check("DoP" !in pending.processingLabel && "直通" !in pending.processingLabel)
    }
    for (kind in listOf("DoP", "Native DSD")) {
        val dsd = stream.copy(dsd=true, dsdTransport=kind)
        check(dsd.streamReady && kind in dsd.transportLabel && kind in dsd.processingLabel)
    }
    check("非源码位精确" in stream.copy(dsp=true).processingLabel)
    check(stream.copy(focusRequest=9).focusLabel=="等待焦点")
    check(stream.copy(paused=true).focusLabel=="未占用")
    println("Signal path readiness, stale/missing feedback, transport error, DSP and DoP labels passed")
}
