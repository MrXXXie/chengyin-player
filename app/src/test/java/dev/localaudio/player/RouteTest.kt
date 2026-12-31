package dev.localaudio.player

import dev.localaudio.player.ui.routeKey
import dev.localaudio.player.ui.samePreset
import org.junit.Test

class RouteTest {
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
