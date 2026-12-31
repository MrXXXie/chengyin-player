package dev.localaudio.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs

// The pointer belongs to the list, so recycling the handle cannot end a long drag.
// Only the displayed index mapping changes before release. No queue writes per frame.
@Stable
internal class LiftOrder(private val list: LazyListState) {
    var from by mutableIntStateOf(-1)
        private set
    var to by mutableIntStateOf(-1)
        private set
    private var key: Any? = null
    private var finger by mutableFloatStateOf(0f)
    private var grab = 0f
    private var half = 0f
    private var landingKey by mutableStateOf<Any?>(null)
    private val landing = Animatable(0f)
    private var releaseOffset = 0f

    // Freeze one mapping for keys and content, including recycled rows during a drop.
    class Mapping(private val from: Int, private val to: Int) {
        operator fun invoke(slot: Int): Int = when {
            from < 0 -> slot
            slot == to -> from
            from < to && slot >= from && slot < to -> slot + 1
            from > to && slot <= from && slot > to -> slot - 1
            else -> slot
        }
    }

    fun mapping() = Mapping(from, to)

    private fun update(y: Float) {
        val info = list.layoutInfo
        finger = y.coerceIn(0f, info.viewportEndOffset.coerceAtLeast(0).toFloat())
        val center = finger - grab + half
        val visible = info.visibleItemsInfo
        if (visible.isEmpty()) return
        val hit = visible.firstOrNull { center < it.offset + it.size } ?: visible.last()
        if (hit.index == to) return
        val middle = hit.offset + hit.size * .5f
        if ((hit.index > to && center >= middle) || (hit.index < to && center <= middle))
            to = hit.index
    }

    private fun shift(): Float {
        val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0f
        return finger - grab - row.offset
    }

    @Composable
    fun row(id: Any, reduced: Boolean): Modifier {
        val lifted = from >= 0 && key == id
        val settling = !reduced && landingKey == id
        if (!lifted && !settling) return Modifier
        return Modifier.zIndex(1f).graphicsLayer {
            translationY = if (lifted) shift() else landing.value
            if (!reduced && lifted) {
                scaleX = 1.015f
                scaleY = 1.025f
                shadowElevation = 7.dp.toPx()
                shape = RoundedCornerShape(12.dp)
            }
        }
    }

    @Composable
    fun gestures(enabled: Boolean, reduced: Boolean, onLift: () -> Unit = {},
                 commit: (Any, Int, Int) -> Unit): Modifier {
        val drop by rememberUpdatedState(commit)
        val start by rememberUpdatedState(onLift)
        val density = androidx.compose.ui.platform.LocalDensity.current
        val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
        val active = from
        LaunchedEffect(active, density) {
            if (active < 0) return@LaunchedEffect
            val band = with(density) { 64.dp.toPx() }
            var last = withFrameNanos { it }
            while (from == active) {
                val now = withFrameNanos { it }
                val seconds = (now - last).coerceIn(0L, 32_000_000L) / 1_000_000_000f
                last = now
                val height = list.layoutInfo.viewportEndOffset.toFloat()
                val edge = minOf(band, height / 3f)
                if (edge <= 0f) continue
                val proximity = when {
                    finger < edge -> (finger - edge) / edge
                    finger > height - edge -> (finger - height + edge) / edge
                    else -> 0f
                }
                if (proximity != 0f && list.scrollBy(proximity * abs(proximity) * band * 13f * seconds) != 0f)
                    update(finger)
            }
        }
        LaunchedEffect(landingKey, reduced) {
            if (landingKey != null) {
                if (!reduced) {
                    landing.snapTo(releaseOffset)
                    landing.animateTo(0f, spring(dampingRatio = .86f, stiffness = 630f))
                }
                landingKey = null
            }
        }
        if (!enabled) return Modifier
        return Modifier.pointerInput(this, rtl, density) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val x = if (rtl) size.width - down.position.x else down.position.x
                if (x !in 0f..48.dp.toPx()) return@awaitEachGesture
                val initial = list.layoutInfo.visibleItemsInfo.firstOrNull {
                    down.position.y >= it.offset && down.position.y < it.offset + minOf(it.size, 76.dp.roundToPx())
                } ?: return@awaitEachGesture
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val point = event.changes.singleOrNull() ?: break
                        if (point.id != down.id || point.isConsumed) break
                        if (!point.pressed) {
                            if (from >= 0) {
                                point.consume()
                                if (from != to) drop(initial.key, from, to)
                                releaseOffset = shift().coerceIn(-half, half)
                                landingKey = initial.key
                            }
                            break
                        }
                        if (from < 0) {
                            val delta = point.position - down.position
                            if (abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)) break
                            if (abs(delta.y) <= viewConfiguration.touchSlop) continue
                            landingKey = null
                            key = initial.key
                            grab = down.position.y - initial.offset
                            half = initial.size * .5f
                            from = initial.index
                            to = from
                            start()
                        }
                        point.consume()
                        update(point.position.y)
                    }
                } finally {
                    key = null
                    from = -1
                    to = -1
                }
            }
        }
    }
}
