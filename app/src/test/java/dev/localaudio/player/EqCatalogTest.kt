package dev.localaudio.player

import dev.localaudio.player.audio.*
import dev.localaudio.player.data.EqCatalog
import java.io.File
import org.junit.Test

class EqCatalogTest {
    @Test fun optionalCatalogAvailability() {
        val names = EqCatalog.files.map { "$it.tsv.gz.bin" }
        check(!EqCatalog.available(listOf("NOTICE.txt", "LICENSE.txt")))
        check(!EqCatalog.available(names.take(1)))
        check(EqCatalog.available(names))
    }

    @Test fun fullCatalog() {
        val dir = File("src/main/assets/eq")
        val names = dir.list().orEmpty().asList()
        org.junit.Assume.assumeTrue("Optional datasets absent", EqCatalog.files.any { "$it.tsv.gz.bin" in names })
        check(EqCatalog.available(names))
        val ids = hashSetOf<String>()
        for ((i, file) in EqCatalog.files.withIndex()) {
            var graphic = 0
            var parametric = 0
            EqCatalog.read(File("src/main/assets/eq/$file.tsv.gz.bin").inputStream(), i == 0, { _,_,_,_ -> true }) { p ->
                check(ids.add(p.id) && p.name.isNotBlank() && p.preampDb.isFinite())
                check(p.bands.all { it.gainDb in -20f..20f && it.q > 0 && it.freqHz in 20f..20000f })
                if (p.bands.size == 32) {
                    graphic++
                    check(p.bands.all { it.type == EqBandType.PEAKING })
                } else {
                    parametric++
                    check(p.bands[0].type == EqBandType.LOW_SHELF && p.bands[5].type == EqBandType.HIGH_SHELF)
                }
                true
            }
            check(graphic == listOf(0,10331)[i] && parametric == listOf(8850,10328)[i])
        }
    }
    @Test fun independentPreamp() {
        check(!DspSnapshot(preampDb = -6f).isFlat)
        for (rate in listOf(44100,48000,96000,192000)) {
            val pcm = floatArrayOf(0.5f,-0.5f)
            PeqProcessor(rate,2,emptyList(),-6f).process(pcm,1,2)
            check(pcm[0] in 0.2505f..0.2507f && pcm[1] == -pcm[0])
            val flat = pcm.copyOf()
            PeqProcessor(rate,2,emptyList(),0f).process(flat,1,2)
            check(flat.contentEquals(pcm))
        }
    }
    @Test fun coefficients() {
        val band = EqBand(EqBandType.PEAKING, 1000f, 6f, 1f)
        for (rate in listOf(44100,48000,96000,192000)) {
            check(kotlin.math.abs(eqResponseDb(1000.0,listOf(band),rate,-3f)-3f)<0.01f)
        }
    }
}
