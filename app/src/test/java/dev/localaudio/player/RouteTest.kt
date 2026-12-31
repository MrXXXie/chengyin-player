package dev.localaudio.player

import dev.localaudio.player.ui.routeKey
import dev.localaudio.player.ui.samePreset
import dev.localaudio.player.playback.MixerEffects
import dev.localaudio.player.playback.needsMixerRebuild
import org.junit.Test

class RouteTest {
    @Test fun switchingOutputsComparesAppliedGroupPolicyEvenAtTheSameRate() {
        val values = mutableMapOf("a:transition" to 2, "a:rg" to 1, "a:fallback" to -6)
        fun read(group: String) = MixerEffects.read(group) { values[it] ?: 0 }
        val active = read("a")
        check(active == MixerEffects(2, true, -6))
        values.clear() // pending edits must not rewrite the applied snapshot
        for (rate in listOf(0, 48000)) {
            check(needsMixerRebuild(rate, active, rate, read("b")))
            check(needsMixerRebuild(rate, active, rate, active.copy(transition = 0)))
            check(needsMixerRebuild(rate, active, rate, active.copy(replay = false)))
            check(needsMixerRebuild(rate, active, rate, active.copy(fallback = -9)))
            check(needsMixerRebuild(rate, active, 48000 - rate, active))
            check(!needsMixerRebuild(rate, active, rate, active))
        }
        values["b:fallback"] = -12
        check(!needsMixerRebuild(0, read("a"), 0, read("b")))
    }

    @Test fun identity() {
        val first = routeKey("USB DAC","123:456")
        check(first == routeKey("USB DAC","123:456"))
        check(first.key != routeKey("USB DAC","123:457").key)
        check(first.key != routeKey("蓝牙","123:456").key)
        check("123:456" !in first.key)
        check(routeKey("有线","").key == "有线")
    }

    @Test fun legacy() {
        check(samePreset("old:42","pr:42"))
        check(!samePreset("pq:42","pr:42"))
        check(!samePreset(null,"pr:42"))
        check(!samePreset("42","pr:42"))
    }
}
