package dev.localaudio.player.ui

import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.abs

/** One rail for system/USB and all skins; the audio boundary is the caller's single seek callback. */
@Composable
internal fun PlayerSeekRail(id: Long, uri: Uri?, position: Long, duration: Long, playing: Boolean,
    canSeek: Boolean, color: Color, secondary: Color, seek: (Long) -> Unit, visible: Boolean = true, occurrence: Int = -1, showSteps: Boolean = false,
    controls: (@Composable ((Long) -> Unit) -> Unit)? = null) {
    val timeline = remember(id, uri, duration, occurrence) { PlayheadModel(duration) }
    val enabled = canSeek && duration > 0
    val latestSeek by rememberUpdatedState(seek)
    val resume by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = resume.isAtLeast(Lifecycle.State.RESUMED) && visible && !LocalCovered.current
    val currentOwner by rememberUpdatedState(timeline)
    val currentEnabled by rememberUpdatedState(enabled && foreground)
    val smooth = !rememberReduceMotion()
    var display by remember(timeline) { mutableLongStateOf(position.coerceIn(0, duration.coerceAtLeast(0))) }
    var preview by remember(timeline, enabled) { mutableStateOf<Long?>(null) }
    var hint by remember(timeline, enabled) { mutableStateOf("") }
    var generation by remember(timeline) { mutableIntStateOf(0) }
    fun commit(target: Long): Boolean {
        if (!currentSeekOwner(timeline,currentOwner,currentEnabled)) return false
        val clamped = target.coerceIn(0, duration)
        if (clamped == display && (clamped == 0L || clamped == duration)) return false
        timeline.requested(clamped, SystemClock.elapsedRealtime())
        display = clamped
        generation++
        latestSeek(clamped)
        return true
    }
    LaunchedEffect(timeline, position, playing, foreground, smooth, generation) {
        val now = SystemClock.elapsedRealtime()
        timeline.observe(position, playing && foreground && smooth, now)
        display = timeline.shown(now)
        while (foreground && timeline.animating(SystemClock.elapsedRealtime())) {
            withFrameNanos { display = timeline.shown(SystemClock.elapsedRealtime()) }
        }
        display = timeline.shown(SystemClock.elapsedRealtime())
    }
    val ctx = LocalContext.current.applicationContext
    val waveform = LocalPlayerModules.current.let { PlayerModules.on(it, LocalLook.current, PlayerModule.WAVE_PREVIEW) }
    val peaks by produceState<FloatArray?>(null, id, uri, duration, waveform, foreground) {
        value = null
        if (foreground && waveform && id >= 0 && uri != null && duration > 0) {
            kotlinx.coroutines.delay(700)
            value = PulsePeaks.load(ctx, id, uri, duration)
        }
    }
    val ceiling = duration.coerceAtLeast(0)
    val seconds by remember(timeline, enabled) { derivedStateOf { (preview ?: display) / 1000L } }
    val spokenMs by remember(timeline, enabled, ceiling, playing) { derivedStateOf {
        preview ?: if (!playing || display >= ceiling) display else display / 10000L * 10000L
    } }
    controls?.invoke { delta ->
        if (enabled && duration > 0L) {
            val next = (display + delta).coerceIn(0L, duration)
            if (next != display) commit(next)
        }
    }
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .onKeyEvent {
            val delta = when (it.key) {
                Key.DirectionLeft -> -5000L
                Key.DirectionRight -> 5000L
                else -> return@onKeyEvent false
            }
            if (!enabled) false else {
                if (it.type == KeyEventType.KeyUp) commit((preview ?: display) + delta)
                true
            }
        }.focusable(enabled && foreground)
        // An accessible slider is one node, not a merged content-description-only child.
        .clearAndSetSemantics {
            contentDescription = "播放进度"
            stateDescription = formatMs(spokenMs) + " / " + formatMs(ceiling)
            progressBarRangeInfo = ProgressBarRangeInfo(accessibleFraction(spokenMs, ceiling), 0f..1f)
            if (enabled && foreground && ceiling > 0) {
                customActions = listOf(
                    CustomAccessibilityAction("后退 10 秒") { commit((preview ?: display) - 10000L) },
                    CustomAccessibilityAction("前进 10 秒") { commit((preview ?: display) + 10000L) }
                )
            }
            if (!enabled || !foreground || ceiling <= 0) disabled() else setProgress { f ->
                if (!f.isFinite()) false else commit((f.coerceIn(0f, 1f).toDouble() * ceiling).toLong())
            }
        }
        .pointerInput(timeline, enabled, foreground) {
            if (!enabled || !foreground) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                val scale = SeekScale(size.width.toFloat(),8.dp.toPx())
                var x = down.position.x
                var fraction = scale.fraction(x)
                var captured = false
                preview = (fraction * ceiling).toLong()
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        val delta = change.position - down.position
                        if (!captured) {
                            if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) break
                            if (change.pressed && abs(delta.x) <= viewConfiguration.touchSlop) continue
                            captured = true
                        }
                        change.consume()
                        val cancel = delta.y > 52.dp.toPx()
                        val fine = delta.y < -36.dp.toPx()
                        if (!cancel) fraction = (fraction + scale.delta(change.position.x-x)*(if (fine) .1 else 1.0)).coerceIn(0.0, 1.0)
                        x = change.position.x
                        val target = (fraction * ceiling).toLong()
                        preview = target
                        hint = if (cancel) "松开取消" else if (fine) "精调" else ""
                        if (!change.pressed) {
                            if (!cancel) commit(target)
                            break
                        }
                    }
                } finally { preview = null; hint = "" }
            }
        }, verticalArrangement = Arrangement.Center) {
        Canvas(Modifier.fillMaxWidth().height(22.dp)) {
            val r = (if (preview != null) 7.dp else 5.dp).toPx().coerceAtMost(size.width/2f)
            val scale = SeekScale(size.width,8.dp.toPx())
            val left = scale.inset; val right = scale.rightEdge - left; val cy = size.height/2f
            val fraction = if (ceiling > 0) (preview ?: display).toDouble() / ceiling else 0.0
            val tip = scale.x(fraction)
            // Optional real waveform stays in the background; progress itself is never stepped.
            peaks?.let { data ->
                if (data.isNotEmpty()) for (i in data.indices) {
                    val x = left + (right-left)*(i+.5f)/data.size
                    val h = cy*data[i].coerceIn(0f,1f)
                    drawLine(secondary.copy(alpha=.35f), Offset(x,cy-h), Offset(x,cy+h), 1.dp.toPx())
                }
            }
            drawLine(secondary.copy(alpha=.43f), Offset(left,cy), Offset(right,cy), 3.dp.toPx(), StrokeCap.Round)
            drawLine(color, Offset(left,cy), Offset(tip,cy), 3.dp.toPx(), StrokeCap.Round)
            if (enabled) drawCircle(color,r,Offset(tip,cy))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text(formatMs(seconds*1000), color=secondary, fontSize=11.sp, maxLines=1)
            if (hint.isNotEmpty()) Text(hint,color=color,fontSize=11.sp,maxLines=1)
            Text(formatMs(ceiling),color=secondary,fontSize=11.sp,maxLines=1)
        }
    }
    if (showSteps) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            androidx.compose.material3.TextButton(enabled = enabled && foreground,
                onClick = { commit(display - 10000L) }) { Text("后退 10 秒", color = secondary) }
            androidx.compose.material3.TextButton(enabled = enabled && foreground,
                onClick = { commit(display + 10000L) }) { Text("前进 10 秒", color = secondary) }
        }
    }
}
