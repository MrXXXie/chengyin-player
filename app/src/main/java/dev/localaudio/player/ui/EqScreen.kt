@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.localaudio.player.ui

import androidx.compose.ui.semantics.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.localaudio.player.audio.DspPreset
import dev.localaudio.player.audio.DspStore
import dev.localaudio.player.audio.EqBand
import dev.localaudio.player.audio.GRAPHIC_FREQS
import dev.localaudio.player.audio.GRAPHIC_LABELS
import dev.localaudio.player.audio.eqResponseDb
import dev.localaudio.player.audio.effectiveEqPreamp
import dev.localaudio.player.data.HeadphoneLibrary
import androidx.compose.runtime.produceState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Obsidian
import dev.localaudio.player.ui.theme.OnAccent
import dev.localaudio.player.ui.theme.Surface1
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Surface3
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import dev.localaudio.player.ui.theme.Teal
import kotlin.math.log10
import kotlin.math.pow

/**
 * 调音台：10 段图形 EQ + 耳机曲线库（736 款）+ 内置风格。
 * DSP 由应用内 PEQ 在 PCM 写入 USBDAC 之前完成；DSD（Native/DoP）自动旁路。
 */
@Composable
fun EqScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by DspStore.state.collectAsState()
    val preview by produceState<Pair<dev.localaudio.player.audio.DspSnapshot, Float>?>(null, state) {
        val requested = state
        value = if (requested.autoHeadroom && requested.enabled) withContext(Dispatchers.Default) {
            requested to effectiveEqPreamp(requested.bands, 48000, requested.preampDb, true).toFloat()
        } else null
    }
    val effectiveAt48k = preview?.takeIf { it.first == state }?.second
    val library by produceState(emptyList<DspPreset>()) {
        value = withContext(Dispatchers.IO) { HeadphoneLibrary.load(context) }
    }
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("全部") }
    val compactHeight = LocalConfiguration.current.screenHeightDp < 480
    // 取消平台 Dialog 的上下滑入/滑出窗口动画，改为中心缩放 + 渐显渐隐。
    val visibility = remember { MutableTransitionState(false).apply { targetState = true } }
    var entered by remember { mutableStateOf(false) }
    fun requestClose() {
        if (visibility.targetState) visibility.targetState = false
    }
    LaunchedEffect(visibility) {
        snapshotFlow { visibility.currentState to visibility.isIdle }.collect { (current, idle) ->
            if (idle && current) entered = true
            else if (entered && idle && !current) onDismiss()
        }
    }

    // 直接用应用窗口内的全屏覆盖层，不经过平台 Dialog 窗口动画与遮罩，
    // 缩放渐显叠在原页面上，退出反向渐隐；同时拦截底层点击与系统返回键。
    BackHandler { requestClose() }
    Box(modifier = Modifier.fillMaxSize()) {
        // 底层拦截层：位于调音台内容之后，只吃掉未被内容子控件处理的点击/拖动，
        // 不抢占调音台自身的纵向滚动、滑块和图表拖拽。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
        )
        AnimatedVisibility(
            visibleState = visibility,
            modifier = Modifier.fillMaxSize(),
            enter = scaleIn(
                initialScale = 0.92f,
                animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing)
            ) + fadeIn(animationSpec = tween(durationMillis = 240)),
            exit = scaleOut(
                targetScale = 0.94f,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
            ) + fadeOut(animationSpec = tween(durationMillis = 180))
        ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Obsidian)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { requestClose() }) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "关闭调音台",
                        tint = TextPrimary,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("调音台", style = MaterialTheme.typography.titleLarge, color = TextPrimary, fontWeight = FontWeight.Bold)
                    Text(
                        "PEQ · 离线均衡库",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Switch(
                        checked = state.enabled,
                        onCheckedChange = { DspStore.setEnabled(it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = OnAccent,
                            checkedTrackColor = Amber,
                            uncheckedThumbColor = TextSecondary,
                            uncheckedTrackColor = Surface3,
                            uncheckedBorderColor = Color.Transparent
                        )
                    )
                    Text(
                        if (state.enabled) "DSP 开" else "DSP 关",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.enabled) Amber else TextTertiary
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                if (!compactHeight) {
                    EqCurveCard(
                        label = state.label,
                        bands = state.bands,
                        preampDb = effectiveAt48k ?: state.preampDb,
                        enabled = state.enabled,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                }
                if (state.autoHeadroom) {
                    Text(
                        if (!state.enabled) "自动前级已配置，DSP 关闭"
                        else effectiveAt48k?.let { "自动稳态前级：${formatGain(it)} dB（48 kHz 预估，按实际 PCM 采样率计算）" }
                            ?: "自动稳态前级：计算中…",
                        style = MaterialTheme.typography.labelSmall, color = TextSecondary,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Surface1)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    listOf("图形 EQ", "耳机库", "内置风格").forEachIndexed { idx, title ->
                        val selected = tab == idx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) Surface3 else Color.Transparent)
                                .clickable { tab = idx }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                title,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) TextPrimary else TextTertiary,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (tab) {
                        0 -> GraphicTab(state, onDismissHint = {})
                        1 -> HeadphoneTab(
                            library = library,
                            state = state,
                            query = query,
                            onQueryChange = { query = it },
                            category = category,
                            onCategoryChange = { category = it }
                        )
                        else -> StylesTab(state)
                    }
                }
                if (!compactHeight) {
                    Text(
                        text = if (state.enabled) {
                            "USB DAC 直连：应用内 PEQ 在写入 DAC 前处理 PCM（非源码位精确）；DSD（Native/DoP）自动旁路；Android 系统音效无法挂到 UAC 直通链路。"
                        } else {
                            "USB DAC 直连：应用内 PEQ 可在写入 DAC 前处理 PCM；开启后不再位精确，DSD（Native/DoP）自动旁路。系统混音档不受此处 EQ 影响。"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.enabled) TextSecondary else TextTertiary,
                        modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)
                    )
                }
            }
            Spacer(Modifier.navigationBarsPadding())
        }
        }
    }
}

@Composable
private fun EqCurveCard(
    label: String,
    bands: List<EqBand>,
    preampDb: Float,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(shape = RoundedCornerShape(16.dp), color = Surface2, modifier = modifier) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "当前曲线",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextTertiary,
                        letterSpacing = 1.1.sp
                    )
                    Text(
                        label.ifBlank { "平直" },
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (enabled) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Amber.copy(alpha = 0.16f))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text("DSP 已配置 · 下次开流应用", style = MaterialTheme.typography.labelSmall, color = Amber)
                    }
                } else {
                    Text("旁路直通", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                }
            }
            Spacer(Modifier.height(4.dp))
            val curveColor = if (enabled) Amber else TextTertiary
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
            ) {
                val w = size.width
                val h = size.height
                val midY = h / 2f
                val dbMax = 15f
                val minLog = log10(20.0).toFloat()
                val maxLog = log10(20000.0).toFloat()
                fun xOf(freq: Float): Float = ((log10(freq.toDouble()).toFloat() - minLog) / (maxLog - minLog)) * w
                fun yOf(db: Float): Float = midY - (db.coerceIn(-dbMax, dbMax) / dbMax) * (h / 2f - 6f)

                // vertical grid (50Hz, 100Hz, 200Hz, 500Hz, 1k, 2k, 5k, 10k)
                for (f in listOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)) {
                    val x = xOf(f)
                    drawLine(TextTertiary.copy(alpha = 0.28f), Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                }
                drawLine(TextTertiary.copy(alpha = 0.42f), Offset(0f, midY), Offset(w, midY), strokeWidth = 1f)
                // ±6 dB guides
                for (db in listOf(-6f, 6f)) {
                    val y = yOf(db)
                    drawLine(TextTertiary.copy(alpha = 0.24f), Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                }
                if (bands.isNotEmpty() || preampDb != 0f) {
                    val points = 140
                    val path = Path()
                    val fillPath = Path()
                    var first = true
                    for (i in 0..points) {
                        val t = i.toFloat() / points
                        val freq = 10f.pow(minLog + (maxLog - minLog) * t).toDouble()
                        val db = eqResponseDb(freq, bands, 48000, preampDb)
                        val x = w * t
                        val y = yOf(db)
                        if (first) {
                            path.moveTo(x, y)
                            fillPath.moveTo(x, midY)
                            fillPath.lineTo(x, y)
                            first = false
                        } else {
                            path.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                    }
                    fillPath.lineTo(w, midY)
                    fillPath.close()
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            listOf(curveColor.copy(alpha = 0.20f), Color.Transparent),
                            startY = 0f,
                            endY = h
                        )
                    )
                    drawPath(path = path, color = curveColor, style = Stroke(width = 2.4f, cap = StrokeCap.Round))
                } else {
                    drawLine(curveColor.copy(alpha = 0.7f), Offset(0f, midY), Offset(w, midY), strokeWidth = 2f)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                for (t in listOf("20", "100", "1k", "10k", "20k")) {
                    Text(t, style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                }
            }
        }
    }
}

@Composable
private fun GraphicTab(state: dev.localaudio.player.audio.DspSnapshot, onDismissHint: () -> Unit) {
    var gains by remember { mutableStateOf(state.graphicGains) }
    LaunchedEffect(state.mode, state.presetId) {
        if (state.mode == "graphic") gains = state.graphicGains
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "10 段图形 EQ",
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(
                "拖动柱体 ±12 dB",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary
            )
        }
        Spacer(Modifier.height(8.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
            val bandWidth = maxOf(48.dp, (maxWidth - 30.dp) / 10, (38 * scale).dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(maxOf(236.dp, (150 * scale).dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(Surface2)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                for (i in GRAPHIC_FREQS.indices) {
                    Column(
                        modifier = Modifier.width(bandWidth).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            modifier = Modifier.clearAndSetSemantics {},
                            text = formatGain(gains.getOrElse(i) { 0f }),
                            style = MaterialTheme.typography.labelSmall,
                            color = if ((gains.getOrElse(i) { 0f }) != 0f) Amber else TextTertiary,
                            maxLines = 1
                        )
                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        ) {
                            val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                            val currentGain by rememberUpdatedState(gains.getOrElse(i) { 0f })
                            val currentOnChange by rememberUpdatedState<(Float) -> Unit> { v ->
                                val next = gains.toMutableList()
                                next[i] = v
                                gains = next
                                DspStore.applyGraphic(next, state.preampDb, enabled = state.enabled)
                            }
                            fun yToGain(y: Float): Float {
                                val frac = 1f - (y / heightPx).coerceIn(0f, 1f)
                                return ((frac * 24f - 12f).coerceIn(-12f, 12f) * 10f).toInt() / 10f
                            }
                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .semantics {
                                        contentDescription = "第${i+1}段 ${GRAPHIC_FREQS[i].toInt()} 赫兹"
                                        stateDescription = formatGain(currentGain) + " 分贝"
                                        progressBarRangeInfo = ProgressBarRangeInfo(currentGain.coerceIn(-12f,12f), -12f..12f)
                                        fun adjust(value: Float): Boolean {
                                            if (!value.isFinite()) return false
                                            val v = value.coerceIn(-12f, 12f)
                                            if (v == currentGain) return false
                                            currentOnChange(v)
                                            return true
                                        }
                                        setProgress { adjust(it) }
                                        customActions = listOf(
                                            CustomAccessibilityAction("降低 0.5 分贝") { adjust(currentGain - .5f) },
                                            CustomAccessibilityAction("提高 0.5 分贝") { adjust(currentGain + .5f) }
                                        )
                                    }
                                    .pointerInput(heightPx) {
                                        detectTapGestures { off -> currentOnChange(yToGain(off.y)) }
                                    }
                                    .pointerInput(heightPx) {
                                        detectVerticalDragGestures { change, _ ->
                                            change.consume()
                                            currentOnChange(yToGain(change.position.y))
                                        }
                                    }
                            ) {
                                val w = size.width
                                val h = size.height
                                val cx = w / 2f
                                val midY = h / 2f
                                val thumbY = midY - (currentGain / 12f) * (h / 2f - 7f)
                                val trackW = 3.dp.toPx()
                                val thumbR = 7.dp.toPx()
                                drawLine(
                                    color = TextTertiary.copy(alpha = 0.28f),
                                    start = Offset(cx, 6.dp.toPx()),
                                    end = Offset(cx, h - 6.dp.toPx()),
                                    strokeWidth = trackW,
                                    cap = StrokeCap.Round
                                )
                                drawLine(
                                    color = TextTertiary.copy(alpha = 0.42f),
                                    start = Offset(0f, midY),
                                    end = Offset(w, midY),
                                    strokeWidth = 1.dp.toPx()
                                )
                                drawLine(
                                    color = if (currentGain == 0f) TextTertiary.copy(alpha = 0.62f) else Amber,
                                    start = Offset(cx, midY),
                                    end = Offset(cx, thumbY),
                                    strokeWidth = trackW,
                                    cap = StrokeCap.Round
                                )
                                drawCircle(
                                    color = if (currentGain == 0f) TextSecondary else Amber,
                                    radius = thumbR,
                                    center = Offset(cx, thumbY)
                                )
                                drawCircle(
                                    color = Obsidian,
                                    radius = 2.4.dp.toPx(),
                                    center = Offset(cx, thumbY)
                                )
                            }
                        }
                        Text(
                            modifier = Modifier.clearAndSetSemantics {},
                            text = GRAPHIC_LABELS.getOrElse(i) { "" },
                            style = MaterialTheme.typography.labelSmall,
                            color = TextTertiary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Surface(shape = RoundedCornerShape(14.dp), color = Surface2, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("前级增益", style = MaterialTheme.typography.labelMedium, color = TextSecondary, modifier = Modifier.weight(1f))
                    Text(formatGain(state.preampDb) + " dB", style = MaterialTheme.typography.labelMedium, color = Amber)
                }
                Slider(
                    value = state.preampDb.coerceIn(-24f, 0f),
                    onValueChange = { DspStore.setPreamp(it) },
                    valueRange = -24f..0f,
                    thumb = {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Amber)
                    )
                },
                    colors = SliderDefaults.colors(
                        thumbColor = Amber,
                        activeTrackColor = Amber,
                        inactiveTrackColor = Surface3
                    )
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    EqActionButton("全部归零", onClick = {
                        gains = List(GRAPHIC_FREQS.size) { 0f }
                        DspStore.applyGraphic(List(GRAPHIC_FREQS.size) { 0f }, 0f, enabled = state.enabled, label = "自定义 10 段")
                    })
                    EqActionButton("自动前级", onClick = {
                        val maxBoost = gains.maxOrNull()?.coerceAtLeast(0f) ?: 0f
                        val auto = -(0.6f * maxBoost).coerceIn(0f, 24f)
                        DspStore.applyGraphic(gains, auto, enabled = state.enabled, label = "自定义 10 段")
                    })
                    EqActionButton("平直 / 关闭 DSP", onClick = { DspStore.resetFlat() })
                }
            }
        }
        Text(
            "提示：提升频段时请保留负前级增益，避免数字削波（日志会显示 clipped 计数）。",
            style = MaterialTheme.typography.labelSmall,
            color = TextTertiary,
            modifier = Modifier.padding(vertical = 8.dp)
        )
    }
}

@Composable
private fun HeadphoneTab(
    library: List<DspPreset>,
    state: dev.localaudio.player.audio.DspSnapshot,
    query: String,
    onQueryChange: (String) -> Unit,
    category: String,
    onCategoryChange: (String) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("eq_catalog", 0) }
    var favorites by remember { mutableStateOf(prefs.getStringSet("stars", emptySet()).orEmpty()) }
    var imported by remember { mutableStateOf(prefs.getStringSet("imports", emptySet()).orEmpty()) }
    var page by remember(query, category, favorites, imported) { mutableIntStateOf(0) }
    fun matchesId(set: Set<String>, id: String): Boolean {
        return set.any { samePreset(it, id) }
    }
    val result by produceState<Pair<DspPreset?, List<DspPreset>>?>(null,
        query, category, page, library, favorites, imported, state.presetId) {
        value = null
        kotlinx.coroutines.delay(120)
        value = withContext(Dispatchers.IO) {
            HeadphoneLibrary.page(context, library, query.trim(), category, page, favorites, imported, state.presetId)
        }
    }
    val selected = result?.first
    val filtered = result?.second.orEmpty()
    var showBands by remember { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("搜索品牌 / 型号 / 来源", color = TextTertiary) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = TextSecondary) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除搜索", tint = TextSecondary)
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Amber.copy(alpha = 0.45f),
                    unfocusedBorderColor = Color.Transparent,
                    focusedContainerColor = Surface1,
                    unfocusedContainerColor = Surface1,
                    cursorColor = Amber
                )
            )
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (cat in listOf("全部", "收藏", "已导入", "头戴", "入耳", "平头/真无线")) {
                    val sel = category == cat
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(50))
                            .background(if (sel) Amber.copy(alpha = 0.16f) else Surface1)
                            .clickable { onCategoryChange(cat) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            cat,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (sel) Amber else TextSecondary,
                            fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
        if (selected != null) {
            item {
                Surface(shape = RoundedCornerShape(14.dp), color = Surface2, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        BindPreset(selected.id)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(if (state.bands != selected.bands || state.preampDb != selected.preampDb) "已修改" else "已选耳机", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                                Text(selected.name, style = MaterialTheme.typography.titleSmall, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${selected.kind} · ${selected.bands.size} 段 PEQ · 原前级 ${formatGain(selected.preampDb)} dB · ${selected.note}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextTertiary
                                )
                            }
                            EqActionButton("恢复默认", onClick = { DspStore.applyPreset(selected, enabled = true) })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("自动前级保护（稳态余量）", style = MaterialTheme.typography.labelMedium,
                                color = TextSecondary, modifier = Modifier.weight(1f))
                            Switch(checked = state.autoHeadroom, onCheckedChange = { DspStore.setAutoHeadroom(it) })
                        }
                        if (!state.autoHeadroom) {
                            Slider(value = state.preampDb.coerceIn(-24f, 12f),
                                onValueChange = { DspStore.setPreamp(it) }, valueRange = -24f..12f)
                        } else {
                            Text("不更改原前级；瞬态峰值仍可能削波。仅在 USB PCM 下次开流时生效。",
                                style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            EqActionButton(if (showBands) "收起频段细调" else "频段细调", onClick = { showBands = !showBands })
                            EqActionButton("关闭 DSP", onClick = { DspStore.setEnabled(false) })
                        }
                        if (showBands) {
                            Spacer(Modifier.height(6.dp))
                            state.bands.forEachIndexed { idx, b ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(34.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "${b.type.label} ${formatFreq(b.freqHz)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary,
                                        modifier = Modifier.width(96.dp)
                                    )
                                    Slider(
                                        value = b.gainDb.coerceIn(-20f, 20f),
                                        onValueChange = { DspStore.updateHeadphoneBandGain(idx, it) },
                                        valueRange = -20f..20f,
                                        modifier = Modifier.weight(1f),
                                        thumb = {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Amber)
                    )
                },
                                        colors = SliderDefaults.colors(
                                            thumbColor = Amber,
                                            activeTrackColor = Amber,
                                            inactiveTrackColor = Surface3
                                        )
                                    )
                                    Text(
                                        formatGain(b.gainDb),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Amber,
                                        modifier = Modifier.width(40.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            Text(
                if (result == null) "正在读取…" else "第 ${page + 1} 页 · PCM 下次开流应用，DSD 旁路",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary,
                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
            )
        }
        items(filtered.take(60), key = { it.id }) { preset ->
            val isSelected = state.mode == "headphone" &&
                samePreset(state.presetId, preset.id)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isSelected) Amber.copy(alpha = 0.10f) else Surface1.copy(alpha = 0.6f))
                    .border(1.dp, if (isSelected) Amber.copy(alpha = 0.35f) else Color.Transparent, RoundedCornerShape(12.dp))
                    .clickable { DspStore.applyPreset(preset, enabled = true) }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        preset.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isSelected) Amber else TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${preset.brand} · ${preset.kind} · ${preset.bands.size} 段 · 前级 ${formatGain(preset.preampDb)} dB",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                fun toggle(key: String, ids: Set<String>): Set<String> {
                    val present = matchesId(ids, preset.id)
                    val updated = if (present) {
                        ids.filterNot { samePreset(it, preset.id) }.toSet()
                    } else ids + preset.id
                    prefs.edit().putStringSet(key, updated).apply()
                    return updated
                }
                Column {
                    TextButton(onClick = { favorites = toggle("stars", favorites) }) {
                        Text(if (matchesId(favorites, preset.id)) "取消收藏" else "收藏")
                    }
                    TextButton(onClick = { imported = toggle("imports", imported) }) {
                        Text(if (matchesId(imported, preset.id)) "取消导入" else "导入")
                    }
                }
                if (isSelected) Text("使用中", style = MaterialTheme.typography.labelSmall, color = Amber)
            }
        }
        item {
            Row {
                if (page > 0) TextButton(onClick = { page-- }) { Text("上一页") }
                if (filtered.size > 60) TextButton(onClick = { page++ }) { Text("下一页") }
            }
        }
    }
}

@Composable
private fun StylesTab(state: dev.localaudio.player.audio.DspSnapshot) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(HeadphoneLibrary.builtinStyles, key = { it.id }) { preset ->
            val isSelected = state.presetId == preset.id ||
                (preset.id == "style_monitor" && !state.enabled)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isSelected) Amber.copy(alpha = 0.10f) else Surface2)
                    .border(1.dp, if (isSelected) Amber.copy(alpha = 0.35f) else Color.Transparent, RoundedCornerShape(14.dp))
                    .clickable {
                        if (preset.id == "style_monitor") DspStore.resetFlat()
                        else DspStore.applyPreset(preset, enabled = true)
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        preset.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isSelected) Amber else TextPrimary
                    )
                    Text(
                        preset.note,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    Text(
                        "${preset.bands.size} 段 PEQ · 前级 ${formatGain(preset.preampDb)} dB",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextTertiary
                    )
                }
                if (isSelected) Text("使用中", style = MaterialTheme.typography.labelSmall, color = Amber)
            }
        }
        item {
            Spacer(Modifier.height(8.dp))
            Text(
                "耳机曲线为本地离线数据（736 款），无需联网即可使用。\n" +
                    "可按品牌或型号搜索并应用到当前输出设备。",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun EqActionButton(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(50))
            .background(Surface1)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = TextSecondary, fontWeight = FontWeight.Medium)
    }
}

private fun formatGain(db: Float): String = if (db >= 0f) "+%.1f".format(db) else "%.1f".format(db)

private fun formatFreq(f: Float): String = when {
    f >= 1000f -> "%.1fk".format(f / 1000f)
    else -> "%.0fHz".format(f)
}
