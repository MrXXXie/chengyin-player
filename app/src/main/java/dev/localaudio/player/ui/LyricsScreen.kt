package dev.localaudio.player.ui

import androidx.compose.material.icons.rounded.Search
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Obsidian
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import kotlin.math.max

/*
 * Full-screen lyrics inspired by Olbyine 1.5 / LyricKt:
 * - enhanced LRC <mm:ss.xx> word timings with a per-word karaoke sweep;
 * - automatic spring-like scroll keeping the active line around the upper-middle;
 * - duet lines (v1:/v2:) aligned left/right;
 * - full-screen cover backdrop (tiny 96px cover decode, no heavy blur);
 * - tap a synced line to seek (system player or UAC direct).
 */

@Composable
fun LyricsScreen(
    title: String,
    artist: String,
    enrichment: TrackEnrichment?,
    positionMs: Long,
    durationMs: Long,
    trackId: Long,
    uri: android.net.Uri?,
    coverFile: String?,
    onSeek: ((Long) -> Unit)?,
    album: String, local:Boolean,
    immersive: Boolean = false,
    moving: Boolean = false,
    controls: @Composable () -> Unit = {},
    onDismiss: () -> Unit
) {
    val (synced, plainLines) = remember(enrichment?.lyricsSynced, enrichment?.lyricsPlain, immersive) {
        resolveLyricDocument(enrichment?.lyricsSynced, enrichment?.lyricsPlain, immersive)
    }
    val timing=rememberPrefs("lyric_timing")
    val timingKey="track_$trackId"
    var offset by remember(trackId) { mutableIntStateOf(timing.getInt(timingKey,0).coerceIn(-10000,10000)) }
    // Positive delay moves words later, never the transport or its progress slider.
    val lyricClock=positionMs-offset
    val tools: @Composable ()->Unit = {
        if(synced.isNotEmpty()) LyricTiming(offset) { value ->
            offset=value
            timing.edit().apply { if(value==0) remove(timingKey) else putInt(timingKey,value) }.apply()
        }
    }
    var finder by remember(trackId) { mutableStateOf(false) }
    val lookup: @Composable () -> Unit = {
        IconButton({finder=true}) {
            Icon(Icons.Rounded.Search,"在线找歌词",tint=TextPrimary)
        }
        if(finder) LyricFinder(trackId,title,artist,album,durationMs,local) {finder=false}
    }
    if (immersive) {
        Dialog(onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            SyncDialogBars()
            AfterglowLyrics(title, artist, synced, plainLines, trackId, uri, coverFile, positionMs, durationMs,
                moving, onSeek, controls, lookup, tools, offset, onDismiss)
        }
        return
    }
    val source = enrichment?.lyricsSource.orEmpty()
    val hasLyrics = synced.isNotEmpty() || plainLines.isNotEmpty()
    val prefs = rememberPrefs("lyrics")
    var sweep by remember { mutableIntStateOf(if (prefs.getBoolean("sweep",true)) 1 else 0) }
    var focus by remember { mutableIntStateOf(if (prefs.getBoolean("focus",false)) 1 else 0) }
    val backdrop = if (focus==0) rememberArtworkBitmap(trackId, uri, px=96, coverFile=coverFile) else null
    val listState = rememberLazyListState()
    val activeIndex = remember(synced, lyricClock) {
        synced.activeLyricAt(lyricClock)
    }
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var following by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(dragged) { if (dragged && synced.isNotEmpty()) following = false }
    LaunchedEffect(activeIndex, focus, following) {
        if (following && activeIndex >= 0) {
            val target = (activeIndex - if (focus==1) 1 else 2).coerceAtLeast(0)
            if (focus==1) listState.scrollToItem(target) else listState.animateScrollToItem(target)
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        SyncDialogBars()
        Box(modifier = Modifier.fillMaxSize().background(Obsidian)) {
            if (backdrop != null) {
                val imageBitmap = remember(backdrop) { backdrop.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    alpha = 0.18f
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Obsidian.copy(alpha = 0.72f),
                                Obsidian.copy(alpha = 0.90f),
                                Obsidian
                            )
                        )
                    )
            )
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 8.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "收起歌词",
                            tint = TextPrimary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append(artist)
                                if (source.isNotBlank()) append(" · 歌词：$source")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    lookup()
                    if(synced.isNotEmpty()) androidx.compose.material3.TextButton(onClick = {
                        focus = 1 - focus
                        prefs.edit().putBoolean("focus",focus==1).apply()
                    }) { Text(if(focus==1) "专注" else "标准", color=Amber) }
                    if(synced.isNotEmpty() && focus==0) androidx.compose.material3.TextButton(onClick = {
                        sweep = 1 - sweep
                        prefs.edit().putBoolean("sweep",sweep==1).apply()
                    }) { Text(if(sweep==1) "逐字" else "逐行", color=Amber) }
                }
                tools()
                if (!hasLyrics) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Rounded.Subtitles,
                                contentDescription = null,
                                tint = TextTertiary,
                                modifier = Modifier.size(44.dp)
                            )
                            Spacer(Modifier.height(12.dp))
                            Text("暂无歌词", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "点击顶部搜索按钮在线找歌词，支持 LRC / 增强逐字 LRC",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else if (synced.isNotEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 36.dp, bottom = 160.dp),
                        verticalArrangement = Arrangement.spacedBy(if(focus==1) 36.dp else 24.dp)
                    ) {
                        itemsIndexed(synced) { index, line ->
                            val isActive = index == activeIndex
                            val distance = kotlin.math.abs(index - max(activeIndex, 0))
                            val align = when (line.voice) {
                                1 -> TextAlign.Start
                                2 -> TextAlign.End
                                else -> TextAlign.Center
                            }
                            val rowModifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .let { m ->
                                    if (onSeek != null) m.clickable { following = true; onSeek(lyricTarget(line.timeMs,offset,durationMs)) } else m
                                }
                            Box(modifier = rowModifier) {
                                if (isActive && (sweep == 0 || focus == 1)) {
                                    Text(line.text, Modifier.fillMaxWidth(), color = Amber, fontSize = if(focus==1) 29.sp else 22.sp,
                                        lineHeight = if(focus==1) 41.sp else 32.sp,
                                        fontWeight = FontWeight.Bold, textAlign = align)
                                } else if (isActive) {
                                    KaraokeLine(
                                        line = line,
                                        positionMs = lyricClock,
                                        voice = line.voice,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                } else {
                                    Text(
                                        text = line.text,
                                        modifier = Modifier.fillMaxWidth(),
                                        style = TextStyle(
                                            fontSize = if (distance <= 1) 18.sp else 16.sp,
                                            lineHeight = 28.sp,
                                            fontWeight = if (distance <= 1) FontWeight.Medium else FontWeight.Normal,
                                            textAlign = align
                                        ),
                                        color = TextSecondary.copy(
                                            alpha = when {
                                                focus==1 && distance>1 -> 0.80f
                                                distance <= 1 -> 0.92f
                                                distance == 2 -> 0.84f
                                                else -> 0.80f
                                            }
                                        )
                                    )
                                }
                            }
                        }
                    }
                    if (!following) FilledTonalButton(
                        onClick = { following = true },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                    ) { Text("回到当前行") }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 28.dp, vertical = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        plainLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp),
                                color = TextPrimary.copy(alpha = 0.88f),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Spacer(Modifier.height(40.dp))
                    }
                }
                controls()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatMs(positionMs),
                        style = dev.localaudio.player.ui.theme.TimeStyle,
                        color = TextSecondary
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp)
                            .height(2.dp)
                            .clip(RoundedCornerShape(1.dp))
                    .background(TextTertiary.copy(alpha = 0.38f))
                    ) {
                        val frac = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(frac)
                                .height(2.dp)
                                .background(Amber)
                        )
                    }
                    Text(
                        text = formatMs(durationMs),
                        style = dev.localaudio.player.ui.theme.TimeStyle,
                        color = TextTertiary
                    )
                }
            }
        }
    }
}

@Composable
internal fun KaraokeLine(
    line: LyricLine,
    positionMs: Long,
    voice: Int,
    highlight: androidx.compose.ui.graphics.Color = Amber,
    modifier: Modifier = Modifier
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = remember {
        TextStyle(
            fontSize = 22.sp,
            lineHeight = 32.sp,
            fontWeight = FontWeight.Bold
        )
    }
    val annotated = remember(line.text) { AnnotatedString(line.text) }
    BoxWithConstraints(modifier = modifier) {
        val maxWidthPx = with(density) { maxWidth.roundToPx() }
        val layout = remember(line.text, maxWidthPx, density) {
            measurer.measure(
                text = annotated,
                style = style,
                maxLines = 8,
                constraints = Constraints(maxWidth = maxWidthPx)
            )
        }
        val layoutW = layout.size.width.toFloat()
        val offsetX = when (voice) {
            1 -> 0f
            2 -> max(0f, maxWidthPx - layoutW)
            else -> max(0f, (maxWidthPx - layoutW) / 2f)
        }
        val lineHeightDp = with(density) { layout.size.height.toDp() }
        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(lineHeightDp)
        ) {
            val baseColor = TextPrimary.copy(alpha = 0.66f)
            drawText(
                textLayoutResult = layout,
                color = baseColor,
                topLeft = Offset(offsetX, 0f)
            )
            val luminous = highlight
            for (token in line.tokens) {
                if (token.charStart >= line.text.length) continue
                val endChar = (token.charEnd - 1).coerceIn(token.charStart, line.text.length - 1)
                val startBox = runCatching { layout.getBoundingBox(token.charStart) }.getOrNull() ?: continue
                val endBox = runCatching { layout.getBoundingBox(endChar) }.getOrNull() ?: startBox
                val progress = when {
                    positionMs >= token.endMs -> 1f
                    positionMs <= token.startMs -> 0f
                    else -> ((positionMs - token.startMs).toFloat() / (token.endMs - token.startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                }
                if (progress <= 0f) continue
                val boxLeft = startBox.left
                val boxRight = if (endBox.top == startBox.top) endBox.right else startBox.right
                val width = (boxRight - boxLeft).coerceAtLeast(1f)
                clipRect(
                    left = offsetX + boxLeft,
                    top = startBox.top,
                    right = offsetX + boxLeft + width * progress,
                    bottom = startBox.bottom
                ) {
                    drawText(
                        textLayoutResult = layout,
                        color = luminous,
                        topLeft = Offset(offsetX, 0f)
                    )
                }
            }
        }
    }
}
