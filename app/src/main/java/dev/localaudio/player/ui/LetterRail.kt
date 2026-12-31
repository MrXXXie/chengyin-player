package dev.localaudio.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
    selection: MutableState<String?> = rememberSaveable(stops) { mutableStateOf(null) },
    content: @Composable () -> Unit
) {
    if (stops.size < 2) {
        content()
        return
    }
    val move by rememberUpdatedState(jump)
    val first by rememberUpdatedState(firstVisible)
    var requested by selection
    var dragging by remember(stops) { mutableStateOf(false) }
    // A short final group cannot scroll to the top. Neither layout nor the jump
    // itself is an instruction to replace the user's choice with the top row.
    val followList = remember(selection) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) requested = null
                return Offset.Zero
            }
        }
    }
    val selected by remember(stops, selection) {
        derivedStateOf {
            val pinned = requested?.let { label -> stops.indexOfFirst { it.letter == label } } ?: -1
            if (pinned >= 0) pinned else {
                val index = first()
                stops.indexOfLast { it.index <= index }.coerceAtLeast(0)
            }
        }
    }
    fun choose(slot: Int) {
        requested = stops[slot].letter
        move(stops[slot].index)
    }
    val railWidth = 48.dp
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(end = railWidth).nestedScroll(followList)) { content() }
        BoxWithConstraints(
            Modifier.align(Alignment.CenterEnd).width(railWidth).fillMaxHeight()
                .padding(top = topInset + 4.dp, bottom = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            val minCell = with(LocalDensity.current) { 14.sp.toDp() } + 2.dp
            val height = letterTrackHeightDp(stops.size, maxHeight.value, minCell.value).dp
            val capacity = (height / minCell).toInt()
            val scale = remember(stops.size, capacity) { LetterScale(stops.size, capacity) }
            if (scale.rowFor(selected) < 0 && !dragging) {
                // Three labels cannot fit vertically. Show the selection between the ends.
                Text(stops[selected].letter, color = Amber, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.CenterStart).clearAndSetSemantics { })
            }
            // Only the pill is narrow: taps anywhere in the separate 48dp lane still work.
            Spacer(Modifier.width(minOf(railWidth, minCell + 6.dp)).height(height)
                .background(SelectedTint, CircleShape))
            Column(
                Modifier.fillMaxWidth().height(height)
                    .clearAndSetSemantics {
                        contentDescription = "首字母快速定位"
                        stateDescription = stops[selected].letter
                        progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), 0f..stops.lastIndex.toFloat(), stops.size - 2)
                        setProgress { value ->
                            if (!value.isFinite()) return@setProgress false
                            choose(value.roundToInt().coerceIn(stops.indices))
                            true
                        }
                    }
                    .pointerInput(stops, scale) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            try {
                                down.consume()
                                dragging = true
                                val start = down.position.y
                                val anchor = scale.tapAt(start, size.height, selected)
                                val slop = viewConfiguration.touchSlop
                                choose(anchor)
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    // The last coordinate can be delivered only on UP.
                                    val slot = scale.dragAt(change.position.y, size.height, start, anchor, slop)
                                    if (requested != stops[slot].letter) choose(slot)
                                    if (!change.pressed) break
                                }
                            } finally {
                                dragging = false
                            }
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                repeat(scale.rows) { row ->
                    val slot = scale.labelAt(row, selected)
                    val active = slot == selected
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(stops[slot].letter, color = if (active) Amber else TextSecondary,
                            modifier = if (active) Modifier.background(Amber.copy(alpha = .16f), CircleShape)
                                .padding(horizontal = 6.dp) else Modifier,
                            fontWeight = FontWeight.Bold, fontSize = 11.sp, lineHeight = 12.sp, maxLines = 1)
                    }
                }
            }
        }
        if (dragging) {
            Surface(Modifier.align(Alignment.CenterEnd).padding(end = railWidth + 4.dp)
                .size(60.dp).clearAndSetSemantics { },
                shape = CircleShape, color = Amber, contentColor = OnAccent) {
                Box(contentAlignment = Alignment.Center) {
                    Text(stops[selected].letter, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
