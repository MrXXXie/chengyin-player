package dev.localaudio.player.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.localaudio.player.ui.theme.*
import kotlin.math.roundToInt

/** One continuous slider, not 27 tiny buttons. Offsets refer to actual lazy items, not grid rows. */
@Composable
internal fun IndexedPane(
    stops: List<LetterStop>,
    firstVisible: () -> Int,
    jump: (Int) -> Unit,
    topInset: androidx.compose.ui.unit.Dp = 0.dp,
    content: @Composable () -> Unit
) {
    if (stops.size < 2) {
        content()
        return
    }
    val move by rememberUpdatedState(jump)
    val first by rememberUpdatedState(firstVisible)
    var dragging by remember(stops) { mutableIntStateOf(-1) }
    val current by remember(stops) {
        derivedStateOf {
            val index = first()
            stops.indexOfLast { it.index <= index }.coerceAtLeast(0)
        }
    }
    val selected = if (dragging >= 0) dragging else current
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(end = 32.dp)) { content() }
        BoxWithConstraints(
            Modifier.align(Alignment.CenterEnd).width(32.dp).fillMaxHeight().padding(top = topInset + 4.dp, bottom = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            val height = minOf(maxHeight, (stops.size * 25).dp)
            val cell = height.value / stops.size
            val scale = LocalDensity.current.fontScale
            val stride = kotlin.math.ceil(14 * scale / cell.coerceAtLeast(1f)).toInt().coerceAtLeast(1)
            Column(
                Modifier.fillMaxWidth().height(height)
                    .clearAndSetSemantics {
                        contentDescription = "首字母快速定位"
                        stateDescription = stops[selected].letter
                        progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), 0f..stops.lastIndex.toFloat(), stops.size - 2)
                        setProgress { value ->
                            val stop = stops[value.roundToInt().coerceIn(stops.indices)]
                            move(stop.index)
                            true
                        }
                    }
                    .pointerInput(stops) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            fun seek(y: Float) {
                                val slot = (y * stops.size / size.height.coerceAtLeast(1)).toInt().coerceIn(stops.indices)
                                if (dragging != slot) {
                                    dragging = slot
                                    move(stops[slot].index)
                                }
                            }
                            try {
                                down.consume()
                                seek(down.position.y)
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    change.consume()
                                    seek(change.position.y)
                                }
                            } finally {
                                dragging = -1
                            }
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Sample labels at short heights. Every stop remains reachable by dragging.
                var i = 0
                while (i < stops.size) {
                    val count = minOf(stride, stops.size - i)
                    val start = i
                    val active = selected in start until (start + count)
                    Box(Modifier.weight(count.toFloat()).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val label = stops[if (active) selected else start].letter
                        Text(label, color = if (active) Amber else TextSecondary, fontWeight = FontWeight.Bold,
                            fontSize = 11.sp, lineHeight = 12.sp, maxLines = 1)
                    }
                    i += count
                }
            }
        }
        if (dragging in stops.indices) {
            Surface(Modifier.align(Alignment.CenterEnd).padding(end = 44.dp).size(60.dp),
                shape = CircleShape, color = Amber, contentColor = Obsidian) {
                Box(contentAlignment = Alignment.Center) {
                    Text(stops[dragging].letter, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
