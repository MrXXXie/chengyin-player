import dev.localaudio.player.ui.PlayheadModel
import dev.localaudio.player.ui.PlayerModule
import dev.localaudio.player.ui.PlayerModules
import dev.localaudio.player.ui.SeekScale
import dev.localaudio.player.ui.accessibleFraction
import dev.localaudio.player.ui.currentSeekOwner
import dev.localaudio.player.ui.SignalSize

/** Pure host properties; no fixtures, audio, external dependencies or machine-specific paths. */
fun main() {
    var assertions = 0
    fun expect(v: Boolean) { check(v); assertions++ }
    for (length in listOf(0L,1L,250L,6000L,52L*60*1000)) {
        val clock = PlayheadModel(length)
        clock.observe(0L,true,0)
        for (t in 0L..700L step 7) expect(clock.shown(t)==0L)
        var last = 0L
        for (tick in 1L..30L) {
            val t = tick*240
            val actual = t.coerceAtMost(length)
            clock.observe(actual,true,t)
            for (frame in 0L..228L step 12) {
                val shown=clock.shown(t+frame)
                expect(shown in last..length)
                expect(shown-actual in 0L..300L)
                last=shown
            }
        }
        val frozen=clock.shown(25000)
        expect(!clock.animating(25001))
        expect(clock.shown(999999)==frozen)
        clock.observe(length/3,false,1000000)
        expect(clock.shown(1001000)==length/3)
        val target=length/2
        clock.requested(target,1001000)
        clock.observe(length/3,false,1001200)
        expect(clock.shown(1001749)==target)
        expect(clock.shown(1001750)==length/3)
        clock.requested(length*2+4,1002000)
        expect(clock.shown(1002001)==length)
        clock.observe(length,false,1002080)
        expect(clock.shown(1002081)==length)
        clock.requested(-54,1002100)
        expect(clock.shown(1002101)==0L)
    }
    // Irregular ticks and a backward seek, buffering, then fresh advancing readbacks.
    val q=PlayheadModel(10000)
    q.observe(4000,true,0); q.observe(4250,true,250)
    expect(q.shown(349)==4349L)
    q.observe(4330,true,350)
    expect(q.shown(350)==4350L)
    q.observe(1000,true,450)
    expect(q.shown(500)==1000L)
    q.observe(1000,false,600)
    expect(!q.animating(601) && q.shown(720)==1000L)
    q.observe(1000,true,750)
    expect(q.shown(800)==1000L)
    q.observe(1100,true,850)
    expect(q.shown(900)==1150L)
    val modules=PlayerModule.values()
    for (style in 0..4) {
        for(m in modules) for(enabled in listOf(false,true)) {
            for(bits in listOf(0,PlayerModules.defaults,32767,0b101101100101101)) {
                val result=PlayerModules.set(bits,style,m,enabled)
                for (other in 0..4) for(n in modules) expect(
                    PlayerModules.on(result,other,n)==if(other==style && n==m) enabled else PlayerModules.on(bits,other,n))
                expect(result==PlayerModules.set(result,style,m,enabled))
            }
        }
        expect(PlayerModules.on(PlayerModules.defaults,style,PlayerModule.IMMERSIVE_LYRICS)==(style==4))
        expect(PlayerModules.on(PlayerModules.defaults,style,PlayerModule.ANALYSIS)==(style>=3))
        expect(!PlayerModules.on(PlayerModules.defaults,style,PlayerModule.WAVE_PREVIEW))
    }
    expect(SignalSize.from("unknown")==SignalSize.STANDARD && SignalSize.from(null)==SignalSize.STANDARD)
    SignalSize.values().forEach { expect(SignalSize.from(it.name)==it) }
    for (width in listOf(8f,24f,300f,1080f)) {
        val scale=SeekScale(width,8f)
        for (len in listOf(1L,240L,1500L,52L*60*1000)) {
            expect(scale.fraction(scale.x(0.0))==0.0)
            expect(scale.fraction(scale.x(1.0))==1.0)
            expect(accessibleFraction(len,len)==1f && accessibleFraction(0,len)==0f)
            for (i in 0..1000) {
                val f=i/1000.0
                expect(kotlin.math.abs((scale.fraction(scale.x(f))*len).toLong()-(f*len).toLong())<=1L)
            }
        }
    }
    expect(accessibleFraction(100,200)>.4f)
    val oldRail=PlayheadModel(5000L)
    val sameTrackNextOccurrence=PlayheadModel(5000L)
    expect(currentSeekOwner(oldRail,oldRail,true))
    expect(!currentSeekOwner(oldRail,oldRail,false))
    expect(!currentSeekOwner(oldRail,sameTrackNextOccurrence,true))
    expect(currentSeekOwner(sameTrackNextOccurrence,sameTrackNextOccurrence,true))
    println("PASS PlayerUiContract: $assertions assertions")
}
