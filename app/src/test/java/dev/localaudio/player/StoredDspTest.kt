package dev.localaudio.player

import dev.localaudio.player.audio.DspStore
import org.junit.Test

class StoredDspTest {
    private val valid = mapOf<String, Any>(
        "enabled" to true, "mode" to "headphone", "preset_id" to "local-user",
        "label" to "工作台", "auto_headroom" to true, "preamp_db" to -6.25f,
        "graphic_gains" to "1,0,0,0,0,0,0,0,0,0", "headphone_bands" to "PK,1000,3,0.9;LSC,50,-2,0.7"
    )

    @Test fun storedPresetAndLegacyDefaults() {
        val s = DspStore.snapshotFromPreferences(valid)
        check(s.enabled && s.autoHeadroom && s.preampDb == -6.25f && s.bands.size == 2)
        check(s.graphicGains.first() == 1f && s.label == "工作台")
        check(!DspStore.snapshotFromPreferences(valid - "auto_headroom").autoHeadroom)
        check(!DspStore.snapshotFromPreferences(emptyMap<String, Any>()).enabled)
    }

    @Test fun malformedFieldsCannotEnableProcessingAcrossLoads() {
        val mutations = listOf(
            "enabled" to "false", "enabled" to 1, "mode" to 1, "mode" to "???",
            "preset_id" to false, "label" to false, "auto_headroom" to "true",
            "preamp_db" to "2", "preamp_db" to 12.1f, "preamp_db" to Float.NaN,
            "preamp_db" to Float.POSITIVE_INFINITY, "graphic_gains" to true,
            "graphic_gains" to "1,0", "graphic_gains" to "NaN,0,0,0,0,0,0,0,0,0",
            "graphic_gains" to "15,0,0,0,0,0,0,0,0,0", "headphone_bands" to 1,
            "headphone_bands" to "ZZ,50,2,1", "headphone_bands" to "PK,NaN,2,1",
            "headphone_bands" to "PK,50,Infinity,1", "headphone_bands" to "PK,50,2,-1",
            "headphone_bands" to "PK,50,2,1,extra", "headphone_bands" to ";",
            "headphone_bands" to ";".repeat(70000)
        )
        for ((key, bad) in mutations) {
            val input = (valid + (key to bad)).toMutableMap()
            val before = input.toMap()
            repeat(2) {
                val s = DspStore.snapshotFromPreferences(input)
                check(!s.enabled && input == before) { "invalid setting enabled DSP or rewrote store: $key" }
                if (key != "label") check(s.label == "工作台")
                if (key != "preamp_db") check(s.preampDb == -6.25f)
                if (key != "headphone_bands") check(s.bands.size == 2)
            }
        }
    }

    @Test fun isolatedCorruptionPreservesOtherEditableBands() {
        val s = DspStore.snapshotFromPreferences(valid +
            ("headphone_bands" to "PK,1000,3,0.9;ZZ,50,-2,0.7;HSC,8000,1,1.2"))
        check(!s.enabled && s.bands.map { it.freqHz } == listOf(1000f, 8000f))
    }
}
