package dev.localaudio.player.audio

import androidx.media3.exoplayer.audio.AudioOutput
import java.nio.ByteBuffer
import kotlin.random.Random

/** JVM software tests: actual Media3 output adapter with only the hardware write replaced. */
fun main() {
    val r = Random(392001)
    var checked = 0
    fun verify(x: Boolean) { check(x); checked++ }
    for (direct in listOf(false, true)) for (channels in 1..2) {
        for (units in listOf(0, 1, 7, 3000)) {
            for (n in listOf(1, 17, 666, 68000)) {
                val size = n * channels * 2
                val bytes = ByteArray(size + 37).apply { r.nextBytes(this) }
                val buffer = (if (direct) ByteBuffer.allocateDirect(bytes.size) else ByteBuffer.allocate(bytes.size))
                    .apply { put(bytes); position(9); limit(9 + size) }
                var pos = 9
                var writes = 0
                val actual: AudioOutput = OboeAudioOutputProvider.OboeAudioOutput(7, 48000, channels, 0) { h, buf, off, len, timeout ->
                    verify(h == 7L && timeout == 0 && buf.isDirect && off >= 0 && off + len <= buf.limit())
                    val f = if (writes++ % 3 == 0) 0 else minOf(2017, len / (2 * channels))
                    for (i in 0 until f * 2 * channels) verify(buf.get(off+i) == bytes[pos+i])
                    pos += f * 2 * channels
                    f
                }
                while (buffer.hasRemaining()) {
                    val done = actual.write(buffer, units, 123456)
                    verify(buffer.position() == pos && done == !buffer.hasRemaining() && writes < 10000)
                }
                verify(pos == size + 9 && actual.write(buffer, units, 0))
            }
        }
    }
    for (ret in listOf(-885, -1, 3)) {
        val out: AudioOutput = OboeAudioOutputProvider.OboeAudioOutput(7, 48000, 2, 0) {_,_,_,_,_-> ret }
        val b = ByteBuffer.allocate(8)
        verify(runCatching { out.write(b, 1, 0) }.exceptionOrNull() is AudioOutput.WriteException)
        verify(b.position()==0)
    }
    val afterPrefix = ByteBuffer.allocate(16)
    var calls = 0
    val failing: AudioOutput = OboeAudioOutputProvider.OboeAudioOutput(7,48000,2,0) {_,_,_,_,_-> if (calls++ == 0) 1 else -899 }
    verify(!failing.write(afterPrefix, 1, 0) && afterPrefix.position() == 4)
    verify(runCatching { failing.write(afterPrefix, 1, 0) }.exceptionOrNull() is AudioOutput.WriteException && afterPrefix.position() == 4)
    val bad = ByteBuffer.allocate(7).apply { position(2) }
    val out: AudioOutput = OboeAudioOutputProvider.OboeAudioOutput(7, 48000, 2, 0) {_,_,_,_,_-> error("unaligned reached driver") }
    verify(runCatching { out.write(bad, 1, 0) }.exceptionOrNull() is AudioOutput.WriteException && bad.position()==2)
    for (rate in listOf(44100,48000,96000)) for (ch in listOf(1,2,4)) for (fmt in listOf(-1,0,1,2,3)) {
        for (route in listOf(-1,0,3,7,8)) for (sharing in listOf(-1,0,1)) {
            val ok = exactExclusive(48000,2,0,7,rate,ch,fmt,route,sharing)
            verify(ok == (rate==48000 && ch==2 && fmt==0 && route==7 && sharing==0))
            verify(exactExclusive(48000,2,0,-1,rate,ch,fmt,route,sharing) ==
                (rate==48000 && ch==2 && fmt==0 && route>0 && sharing==0))
        }
    }
    val grant = AttachedConsent()
    val stale = grant.ticket("/usb/reused")
    grant.revoke("/usb/reused")
    verify(!grant.grant(stale) && !grant.allows("/usb/reused"))
    val fresh = grant.ticket("/usb/reused")
    verify(grant.grant(fresh) && !grant.grant(fresh))
    // SDK state LOST may arrive after Android has already recycled the same path.
    val oldSession = grant.open("/usb/reused") { it }
    repeat(20) { // Same attachment, keep the same grant across track / seek / reopen.
        verify(grant.open("/usb/reused") { it } === oldSession)
        verify(grant.state.value === oldSession && grant.allows(oldSession))
    }
    grant.revoke("/unrelated/device")
    verify(grant.allows(oldSession))   // unrelated detach invalidates prompts, not valid sessions
    verify(grant.revoke(oldSession) && grant.state.value == null)
    verify(!grant.revoke(oldSession))
    verify(!grant.allows("/usb/reused") && !grant.allows(oldSession))
    verify(grant.grant(grant.ticket("/usb/reused")))
    val freshSession = grant.open("/usb/reused") { it }
    verify(freshSession !== oldSession && !grant.revoke(oldSession) && grant.allows(freshSession))
    verify(grant.state.value === freshSession)
    verify(grant.grant(grant.ticket("/usb/other")))
    val otherSession = grant.open("/usb/other") { it }
    verify(!grant.revoke(oldSession) && !grant.revoke(freshSession) && grant.state.value === otherSession)
    val pending = grant.ticket("/usb/other")
    verify(grant.revoke(otherSession) && !grant.grant(pending) && grant.state.value == null)
    grant.revokeAll()
    var current: String? = null
    val ids = listOf("/usb/a/1/2","/usb/b/1/2","/usb/a/4/5")
    repeat(5000) {
        val k = ids.random(r)
        when(r.nextInt(4)) {
            0 -> { verify(grant.grant(grant.ticket(k))); current=k }
            1 -> { grant.revoke(k); if (current == k) current=null }
            2 -> { grant.revokeAll(); current=null }
        }
        ids.forEach {
            var opens = 0
            val attempted = runCatching { grant.open(it) { ++opens } }.isSuccess
            verify(attempted == (current == it) && opens == if (attempted) 1 else 0)
        }
        verify(!AttachedConsent().allows(k))
    }
    println("PASS checks=$checked seed=392001; Media3 write entry, exclusivity gates, one-attachment permissions; no real device")
}
