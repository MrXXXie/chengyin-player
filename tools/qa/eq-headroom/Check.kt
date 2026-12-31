package dev.localaudio.player.audio

import android.content.Context
import kotlin.math.*
import kotlin.random.Random
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** Synthetic PCM only. Verifies the production DSP, not physical USB output. */
fun main() {
    val random = Random(0x5eed601)
    var checks = 0
    fun expect(ok: Boolean, label: String) { check(ok) { label }; checks++ }
    val fs = 48000
    // A nominal -max(positive gain) estimate misses overlapping boost.
    val bands = listOf(EqBand(freqHz=150f,gainDb=6f,q=1.0f),
        EqBand(freqHz=150f,gainDb=6f,q=1.0f))
    val tone = FloatArray(96000) { (.89 * sin(2 * PI * 150 * it / fs)).toFloat() }
    fun checkTone(auto: Boolean): Triple<Long, Double, Long> {
        val pcm = tone.copyOf()
        val p = PeqProcessor(fs, 1, bands, -6f, auto)
        p.process(pcm, pcm.size, 1)
        return Triple(p.peakClipped,p.effectivePreampDb,pcmCrc(pcm))
    }
    val before = checkTone(false)
    val after = checkTone(true)
    expect(before.first > 0 && after.first == 0L, "overlapping-boost clipping")
    expect(before.second == -6.0 && after.second < -12.0, "automatic headroom")
    expect(before.third != after.third && after.third != pcmCrc(tone), "active DSP changes PCM")
    val flat = tone.copyOf()
    PeqProcessor(fs, 1, bands.map { it.copy(gainDb=0f) }, 0f, true).process(flat, flat.size, 1)
    expect(flat.contentEquals(tone) && pcmCrc(flat)==pcmCrc(tone), "flat automatic preserves PCM wire CRC")
    val bad=EqBand(freqHz=Float.NaN,gainDb=3f,q=Float.POSITIVE_INFINITY)
    val invalid=PeqProcessor(fs,1,listOf(bad),Float.NaN,true)
    expect(invalid.activeBands==0 && invalid.effectivePreampDb==0.0, "reject nonfinite coefficients")
    val contaminated=floatArrayOf(.1f, Float.NaN, Float.POSITIVE_INFINITY, .1f,.2f)
    val peq=PeqProcessor(fs,1,bands,0f,true)
    peq.process(contaminated,contaminated.size,1)
    expect(contaminated.all{it.isFinite()} && contaminated.last()!=0f,"contaminated sample quarantine")
    expect(graphicBands(listOf(Float.NaN,Float.POSITIVE_INFINITY)).isEmpty(),"nonfinite graphic")
    repeat(64) {
        val ch=1+random.nextInt(4)
        val stride=ch+random.nextInt(5)
        val frames=1+random.nextInt(30)
        val raw=FloatArray(stride*frames){random.nextFloat()*.9f-.45f}
        val ref=raw.clone()
        val gain=-6f
        PeqProcessor(fs,ch,emptyList(),gain).process(raw,frames,stride)
        expect(raw.indices.all{ if(it%stride<ch) abs(raw[it]-ref[it]*10.0.pow(gain/20.0))<1e-6
            else raw[it].toRawBits()==ref[it].toRawBits() },"interleaved stride")
    }
    var swept=0
    val rates = listOf(8000,22050,44100,48000,88200,96000,192000,384000)
    repeat(64) { idx ->
        val rate=rates[idx%rates.size]
        val filters=List(1+random.nextInt(32)){EqBand(
            EqBandType.entries.random(random),
            (20*exp(random.nextDouble()*ln(min(20000.0,rate*.485)/20))).toFloat(),
            random.nextDouble(-20.0,20.0).toFloat(),
            exp(random.nextDouble(ln(.1),ln(20.0))).toFloat())}
        for(b in filters) biquadCoeffs(b,rate)?.let { k ->
            expect(listOf(k.b0,k.b1,k.b2,k.a1,k.a2).all{it.isFinite()} &&
                1+k.a1+k.a2>0 && 1-k.a1+k.a2>0 && abs(k.a2)<1,"stable polynomial")
        }
        val requested=random.nextDouble(-8.0,3.0).toFloat()
        expect(effectiveEqPreamp(filters,rate,requested,false)==requested.toDouble(),"manual preserves gain")
        val bound=effectiveEqPreamp(filters,rate,requested,true)
        expect(bound.isFinite() && bound<=requested, "finite conservative headroom")
        val fsweep=(0..1024).map {20.0*(rate*.5/20).pow(it/1024.0)} +
            filters.map{it.freqHz.toDouble()} + listOf(0.0,rate*.5) + List(16){random.nextDouble(0.0,rate*.5)}
        fsweep.forEach { freq ->
            val v=eqResponseDb(freq,filters,rate).toDouble()
            expect(v.isFinite() && v+bound<=1e-4, "steady-state bound $rate $freq $v $bound")
            swept++
        }
    }
    val testBands=listOf(EqBand(freqHz=1200f,gainDb=9f,q=.9f))
    val impulse=FloatArray(1024).apply { this[0]=.1f }
    PeqProcessor(fs,1,testBands,0f,true).process(impulse,impulse.size,1)
    val signs=FloatArray(impulse.size){sign(impulse[impulse.lastIndex-it])}
    val transient=PeqProcessor(fs,1,testBands,0f,true)
    transient.process(signs,signs.size,1)
    expect(transient.peakClipped>0,"known transient counterexample (steady-state bound is not a limiter)")
    // Adapter supplied by the host runner; persistence checks refer to actual DspStore.
    val ctx=Context()
    val prefs=ctx.getSharedPreferences("audio_fx_prefs",0)
    prefs.edit().putString("mode","headphone").putString("preset_id","pr:old")
        .putBoolean("enabled",true).putFloat("preamp_db",-4f)
        .putString("headphone_bands","PK,150.0,6.0,1.0;PK,NaN,6.0,1.0").apply()
    DspStore.init(ctx)
    expect(DspStore.state.value.let{ !it.autoHeadroom && it.preampDb == -4f && it.bands.size==1 },"legacy preamp and safe load")
    for(id in listOf("pr:synthetic","pa:legacy","pq:explicit","user:custom")) {
        val automatic=id.startsWith("pr:") || id.startsWith("pa:")
        DspStore.applyPreset(DspPreset(id,"fixture",preampDb=-6f,bands=bands+bad))
        expect(DspStore.state.value.let { it.autoHeadroom==automatic && it.bands.size==2 && it.preampDb==-6f } &&
            prefs.getBoolean("auto_headroom",!automatic)==automatic,"preset selection and persistence")
        DspStore.setPreamp(Float.NaN)
        expect(DspStore.state.value.autoHeadroom==automatic,"nonfinite preamp preserves mode")
        DspStore.setPreamp(-8f)
        expect(DspStore.state.value.let{ !it.autoHeadroom && it.preampDb==-8f } &&
            !prefs.getBoolean("auto_headroom",true),"manual switch disables protection")
        DspStore.setAutoHeadroom(true)
        expect(DspStore.state.value.let{ it.autoHeadroom && it.preampDb==-8f },"auto switch preserves requested preamp")
    }
    DspStore.resetFlat()
    expect(!DspStore.state.value.enabled && !DspStore.state.value.autoHeadroom && DspStore.state.value.isFlat,"flat reset")
    println("PASS EqHeadroomCheck: $checks assertions, $swept swept frequencies")
    println("PCM before=$before after=$after bypassCRC=" + pcmCrc(flat) + "; transient counterexample=" + transient.peakClipped)
}

private fun pcmCrc(pcm:FloatArray):Long {
    val wire=ByteBuffer.allocate(pcm.size*4)
    pcm.forEach { writeWireFloat(wire,it,24,4) }
    return CRC32().apply { update(wire.array()) }.value
}
