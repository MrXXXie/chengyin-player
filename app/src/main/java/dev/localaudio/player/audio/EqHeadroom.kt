package dev.localaudio.player.audio

import kotlin.math.*

/** |H|² for a bilinear RBJ section at t=(tan(w/2)/tan(w0/2))².
 * All denominators are strictly positive for finite positive Q and A.
 * Between the roots of N'D-ND', the response is monotone. The sum of
 * per-section maxima in each interval bounds the complete cascade there.
 * This bounds sinusoidal steady state; it is not a true-peak limiter.
 */
private class Section(val band: EqBand, fs: Int) {
    private val scale = tan(PI * band.freqHz / fs).let { it * it }
    private val a = 10.0.pow(band.gainDb.toDouble() / 40)
    private val q = band.q.coerceIn(.05f, 30f).toDouble()
    private val n: DoubleArray
    private val d: DoubleArray
    private val extrema: List<Pair<Double,Double>>
    init {
        val r = sqrt(a)
        when (band.type) {
            EqBandType.PEAKING -> { n=doubleArrayOf(1.0,a/q,1.0); d=doubleArrayOf(1.0,1/(a*q),1.0) }
            EqBandType.LOW_SHELF -> { n=doubleArrayOf(a*a,a*r/q,a); d=doubleArrayOf(1.0,r/q,a) }
            EqBandType.HIGH_SHELF -> { n=doubleArrayOf(a,a*r/q,a*a); d=doubleArrayOf(a,r/q,1.0) }
        }
        fun polynomial(p: DoubleArray) = doubleArrayOf(p[0]*p[0],p[1]*p[1]-2*p[0]*p[2],p[2]*p[2])
        val u=polynomial(n); val v=polynomial(d)
        val c=u[1]*v[0]-u[0]*v[1]; val b=2*(u[2]*v[0]-u[0]*v[2]); val k=u[2]*v[1]-u[1]*v[2]
        val disc=b*b-4*k*c
        val roots = if(k==0.0) listOf(-c/b) else if(disc>=0.0) {
            val h=-.5*(b+Math.copySign(sqrt(disc),b)); listOf(h/k,c/h)
        } else emptyList()
        extrema=roots.filter { it.isFinite() && it>0 }.map { (it*scale) to at(it*scale) }
    }
    fun at(warp: Double): Double {
        val t=warp/scale
        fun mag(p:DoubleArray):Double {
            if(t==Double.POSITIVE_INFINITY) return p[2]*p[2]
            val x=p[0]-p[2]*t
            return x*x+p[1]*p[1]*t
        }
        return 10*log10(mag(n)/mag(d))
    }
    fun maxDb(lo:Double,hi:Double,from:Double,to:Double):Double {
        var m=max(from,to)
        for((w,h) in extrema) if(w in lo..hi) m=max(m,h)
        return m
    }
}

internal fun EqBand.usable(fs:Int) = fs>0 && freqHz.isFinite() && freqHz in 10f..22000f && freqHz<fs*.49 &&
    gainDb.isFinite() && gainDb in -20f..20f && q.isFinite()

internal fun safeEqPreamp(requested: Float): Double =
    (requested.takeIf { it.isFinite() } ?: 0f).coerceIn(-24f, 12f).toDouble()

internal fun effectiveEqPreamp(bands:List<EqBand>, fs:Int, requested:Float, automatic:Boolean):Double {
    val manual=safeEqPreamp(requested)
    if(!automatic) return manual
    val sections=bands.filter { it.usable(fs) && it.gainDb!=0f }.map { Section(it,fs) }
    if(sections.isEmpty()) return min(0.0,manual)
    fun warp(f:Double) = if (f >= fs*.5) Double.POSITIVE_INFINITY else tan(PI*f/fs).let { it*it }
    var upper=0.0
    fun bound(flo:Double,fhi:Double,prev:DoubleArray,next:DoubleArray,depth:Int) {
        val lo=warp(flo); val hi=warp(fhi)
        var sum=0.0
        for(i in sections.indices) sum+=sections[i].maxDb(lo,hi,prev[i],next[i])
        if(sum<=upper) return
        // Only subdivide a contender. At maximum depth keep the bound, never a sample estimate.
        if(depth>0 && sum>max(prev.sum(),next.sum())+.04) {
            val mid=(flo+fhi)*.5; val wm=warp(mid)
            val center=DoubleArray(sections.size) { sections[it].at(wm) }
            bound(flo,mid,prev,center,depth-1); bound(mid,fhi,center,next,depth-1)
        } else upper=max(upper,sum)
    }
    var lo=0.0
    var prev=DoubleArray(sections.size) { sections[it].at(0.0) }
    var next=DoubleArray(sections.size)
    var f=min(1.0,fs*.5)
    val step=2.0.pow(1.0/24)
    while(true) {
        val hi=warp(f)
        for(i in sections.indices) next[i]=sections[i].at(hi)
        bound(lo,f,prev,next,8)
        if(f>=fs*.5) break
        val tmp=prev;prev=next;next=tmp;lo=f;f=min(f*step,fs*.5)
    }
    return min(manual,-upper-.1)
}
