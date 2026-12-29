package dev.localaudio.player.ui

import androidx.compose.material.icons.rounded.Search
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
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

data class LyricToken(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val charStart: Int,
    val charEnd: Int
)

data class LyricLine(
    val timeMs: Long,
    val text: String,
    val tokens: List<LyricToken>,
    val voice: Int = 0,
    val explicitWords: Boolean = false,
    val secondary: List<String> = emptyList()
)

private val LINE_TIME_RE = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
private val WORD_TIME_RE = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
private val OFFSET_RE = Regex("""^\[offset:\s*([+-]?\d+)]""", RegexOption.IGNORE_CASE)
private val VOICE_RE = Regex("""^(?:v|V)([12])\s*[:：]\s*""")

private const val MAX_LYRIC_LINE_CHARS = 512
private const val MAX_LYRIC_LINES = 2000

/**
 * Local / imported lyrics can come from arbitrary files: strip ISO control characters and
 * bidi / BOM controls (keeping \n and \t) and cap line length / line count so one line can
 * never produce a huge per-character token list.
 */
private fun isStrippedLyricChar(c: Char): Boolean =
    (c.code < 0x20 && c != '\n' && c != '\t') ||
        c.code in 0x7F..0x9F ||
        c == '\u061C' || c == '\u200E' || c == '\u200F' ||
        c.code in 0x202A..0x202E || c.code in 0x2066..0x2069 ||
        c == '\uFEFF'

private fun truncateLyricLine(line: String): String {
    if (line.length <= MAX_LYRIC_LINE_CHARS) return line
    var end = MAX_LYRIC_LINE_CHARS
    if (end > 0 && line[end - 1].isHighSurrogate()) end--
    return line.substring(0, end)
}

private fun sanitizeLyricLine(raw: String): String {
    val sb = StringBuilder(minOf(raw.length, MAX_LYRIC_LINE_CHARS))
    for (ch in raw) {
        if (ch == '\n') break
        if (!isStrippedLyricChar(ch)) {
            sb.append(ch)
            if (sb.length > MAX_LYRIC_LINE_CHARS) break
        }
    }
    return truncateLyricLine(sb.toString())
}

/** Splits raw lyrics into sanitized lines, keeping at most [MAX_LYRIC_LINES] lines. */
private fun sanitizeLyricLines(rawInput: String): List<String> {
    val out = ArrayList<String>(minOf(64, MAX_LYRIC_LINES))
    var start = 0
    while (start <= rawInput.length && out.size < MAX_LYRIC_LINES) {
        val nl = rawInput.indexOf('\n', start)
        val end = if (nl < 0) rawInput.length else nl
        out.add(sanitizeLyricLine(rawInput.substring(start, end)))
        if (nl < 0) break
        start = nl + 1
    }
    return out
}

private fun timeToMs(min: String, sec: String, frac: String): Long {
    val m = min.toLongOrNull() ?: 0L
    val s = sec.toLongOrNull() ?: 0L
    val f = when (frac.length) {
        0 -> 0L
        1 -> (frac.toLongOrNull() ?: 0L) * 100L
        2 -> (frac.toLongOrNull() ?: 0L) * 10L
        else -> frac.take(3).toLongOrNull() ?: 0L
    }
    return m * 60_000L + s * 1_000L + f
}

/** Parses plain or enhanced LRC. Returns sorted lines with word tokens (implicit if no <tags>). */
fun parseEnhancedLyrics(lrc: String): List<LyricLine> = parseLyricLayers(lrc, false)

private fun parseLyricLayers(lrc: String, layered: Boolean): List<LyricLine> {
    if (lrc.isBlank()) return emptyList()
    val rawLines = sanitizeLyricLines(lrc)
    val globalOffset = rawLines.firstNotNullOfOrNull { line ->
        OFFSET_RE.find(line.trim().removePrefix("\uFEFF"))?.groupValues?.get(1)?.toLongOrNull()
            // Reserve room for the largest timestamp, token alignment and line end.
            ?.takeIf { it in (Long.MIN_VALUE + 86_400_000L)..(Long.MAX_VALUE - 86_400_000L) }
    } ?: 0L
    val entries = ArrayList<RawLine>()
    for (raw in rawLines) {
        if (entries.size >= MAX_LYRIC_LINES) break
        val t = raw.trim()
        if (t.isEmpty()) continue
        if (OFFSET_RE.matches(t)) continue
        val matches = LINE_TIME_RE.findAll(raw).toList()
        if (matches.isEmpty()) continue
        var rest = LINE_TIME_RE.replace(raw, "").trim()
        if (rest.isEmpty()) continue
        var voice = 0
        VOICE_RE.find(rest)?.let { m ->
            voice = m.groupValues[1].toIntOrNull() ?: 0
            rest = rest.substring(m.range.last + 1).trim()
        }
        if (rest.isEmpty()) continue
        val bases = matches.map { m -> timeToMs(m.groupValues[1], m.groupValues[2], m.groupValues[3]) }
        val wordsRaw = ArrayList<Pair<String, Long>>()
        var explicit = false
        val wordMatches = WORD_TIME_RE.findAll(rest).toList()
        if (wordMatches.isNotEmpty()) {
            explicit = true
            val firstTag = wordMatches.first().range.first
            val lead = rest.substring(0, firstTag)
            if (lead.isNotEmpty()) {
                wordsRaw.add(lead to bases.first())
            }
            for ((idx, wm) in wordMatches.withIndex()) {
                val start = wm.range.last + 1
                val end = if (idx + 1 < wordMatches.size) wordMatches[idx + 1].range.first else rest.length
                val text = rest.substring(start, end)
                val ms = timeToMs(wm.groupValues[1], wm.groupValues[2], wm.groupValues[3])
                if (text.isNotEmpty()) wordsRaw.add(text to ms)
            }
        }
        val plainText = if (explicit) wordsRaw.joinToString("") { it.first }.trimEnd() else rest
        if (plainText.isEmpty()) continue
        for (base in bases) {
            if (entries.size >= MAX_LYRIC_LINES) break
            entries.add(RawLine(base + globalOffset, plainText, voice, explicit, wordsRaw, base))
        }
    }
    if (entries.isEmpty()) return emptyList()
    entries.sortBy { it.timeMs }
    // Keep distinct text at a shared timestamp as secondary lines, never invent a translation.
    val companions = if (layered) entries.groupBy { it.timeMs } else emptyMap()
    // Keep explicit timing when available.
    val dedup = ArrayList<RawLine>()
    for (e in entries) {
        if (dedup.isNotEmpty() && dedup.last().timeMs == e.timeMs) {
            if (if (layered) e.explicit && !dedup.last().explicit else e.plain.length > dedup.last().plain.length) {
                dedup[dedup.lastIndex] = e
            }
        } else {
            dedup.add(e)
        }
    }
    val out = ArrayList<LyricLine>(dedup.size)
    for (i in dedup.indices) {
        val e = dedup[i]
        val nextTime = dedup.getOrNull(i + 1)?.timeMs
        val heuristicEnd = e.timeMs + max(1800L, e.plain.length * 260L)
        val lineEnd = when {
            nextTime != null && nextTime > e.timeMs -> minOf(nextTime, e.timeMs + max(6500L, e.plain.length * 520L))
            else -> heuristicEnd
        }
        val tokens = ArrayList<LyricToken>(e.plain.length)
        if (e.explicit && e.wordsRaw.isNotEmpty()) {
            var charCursor = 0
            val words = e.wordsRaw.toMutableList()
            // Align explicit word start times relative to the entry timestamp.
            val delta = e.timeMs - e.baseMs
            for (wi in words.indices) {
                val w = words[wi]
                val start = (w.second + delta).coerceAtLeast(e.timeMs)
                var end = if (wi + 1 < words.size) (words[wi + 1].second + delta).coerceAtLeast(start) else lineEnd
                if (end <= start) end = start + 180L
                val text = w.first
                val cStart = charCursor
                val cEnd = (charCursor + text.length).coerceAtMost(e.plain.length)
                if (cEnd > cStart) {
                    tokens.add(LyricToken(text.take(cEnd - cStart), start, end, cStart, cEnd))
                }
                charCursor += text.length
            }
        }
        if (tokens.isEmpty()) {
            // Implicit word timing: distribute characters evenly across the line duration.
            val chars = e.plain
            val n = chars.length
            val total = (lineEnd - e.timeMs).coerceAtLeast(600L)
            for (ci in 0 until n) {
                val start = e.timeMs + (total * ci / n)
                val end = e.timeMs + (total * (ci + 1) / n)
                tokens.add(LyricToken(chars[ci].toString(), start, max(start + 60L, end), ci, ci + 1))
            }
        }
        val secondary = companions[e.timeMs].orEmpty().asSequence().map { it.plain }
            .filter { it != e.plain }.distinct().take(2).toList()
        out.add(LyricLine(e.timeMs, e.plain, tokens, e.voice, e.explicit, secondary))
    }
    return out
}

private data class RawLine(
    val timeMs: Long,
    val plain: String,
    val voice: Int,
    val explicit: Boolean,
    val wordsRaw: List<Pair<String, Long>>,
    val baseMs: Long
)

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
    val synced = remember(enrichment?.lyricsSynced, immersive) {
        enrichment?.lyricsSynced?.takeIf { it.isNotBlank() }?.let { parseLyricLayers(it, immersive) }.orEmpty()
    }
    val plainLines = remember(enrichment?.lyricsPlain) {
        enrichment?.lyricsPlain?.takeIf { it.isNotBlank() }?.let { raw ->
            sanitizeLyricLines(raw).map { it.trim() }.filter { it.isNotEmpty() }
        }.orEmpty()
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
        if (synced.isEmpty()) -1 else synced.indexOfLast { it.timeMs <= lyricClock }
    }
    LaunchedEffect(activeIndex,focus) {
        if (activeIndex >= 0) {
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
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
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
                                .let { m ->
                                    if (onSeek != null) m.clickable { onSeek(lyricTarget(line.timeMs,offset,durationMs)) } else m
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
                                                focus==1 && distance>1 -> .22f
                                                distance <= 1 -> 0.82f
                                                distance == 2 -> 0.58f
                                                else -> 0.40f
                                            }
                                        )
                                    )
                                }
                            }
                        }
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
                            .background(TextTertiary.copy(alpha = 0.28f))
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
            val baseColor = TextPrimary.copy(alpha = 0.42f)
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
