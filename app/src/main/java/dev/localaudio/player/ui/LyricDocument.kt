package dev.localaudio.player.ui

import kotlin.math.max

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

private val LINE_TIME_RE = Regex("""\[(\d{1,3}):([0-5]?\d)(?:[.:](\d{1,3}))?]""")
private val WORD_TIME_RE = Regex("""<(\d{1,3}):([0-5]?\d)(?:[.:](\d{1,3}))?>""")
private val OFFSET_RE = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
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
private fun sanitizeLyricLines(rawInput: String): List<String> =
    rawInput.lineSequence().take(MAX_LYRIC_LINES).map(::sanitizeLyricLine).toList()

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
            ?.takeIf { it in (Long.MIN_VALUE + 172_800_000L)..(Long.MAX_VALUE - 172_800_000L) }
    } ?: 0L
    val entries = ArrayList<RawLine>()
    for (raw in rawLines) {
        if (entries.size >= MAX_LYRIC_LINES) break
        val t = raw.trim()
        if (t.isEmpty()) continue
        if (META_TAG.matches(t)) continue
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
        var endMarker: Long? = null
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
                else if (idx == wordMatches.lastIndex) endMarker = ms
            }
        }
        val plainText = if (explicit) wordsRaw.joinToString("") { it.first }.trimEnd() else rest
        if (plainText.isEmpty()) continue
        for (base in bases) {
            if (entries.size >= MAX_LYRIC_LINES) break
            entries.add(RawLine(base + globalOffset, plainText, voice, explicit, wordsRaw, bases.first(), endMarker))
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
            val current = dedup.last()
            if ((e.explicit && !current.explicit) ||
                (!layered && e.explicit == current.explicit && e.plain.length > current.plain.length)) {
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
            val words = e.wordsRaw
            // Repeated line tags share the word offsets from the first tag.
            val delta = e.timeMs - e.wordOriginMs
            for (wi in words.indices) {
                val w = words[wi]
                val start = maxOf(w.second + delta, tokens.lastOrNull()?.startMs ?: e.timeMs)
                val endTag = words.getOrNull(wi + 1)?.second ?: e.endMarker
                var end = endTag?.let { it + delta } ?: lineEnd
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
    val wordOriginMs: Long,
    val endMarker: Long?
)

/** A display document is either timed or plain; plain text never fabricates seek targets. */
internal data class LyricDocument(val timed: List<LyricLine>, val plain: List<String>)

private val META_TAG = Regex("""^\[[a-zA-Z#]+:.*]$""")

internal fun resolveLyricDocument(synced: String?, plain: String?, layered: Boolean): LyricDocument {
    val candidates = listOfNotNull(synced, plain).distinct()
    for (raw in candidates) {
        val lines = parseLyricLayers(raw, layered)
        if (lines.isNotEmpty()) return LyricDocument(lines, emptyList())
    }
    for (raw in listOfNotNull(plain, synced).distinct()) {
        val lines = sanitizeLyricLines(raw).map { it.trim() }.filter { it.isNotEmpty() && !META_TAG.matches(it) }
        if (lines.isNotEmpty()) return LyricDocument(emptyList(), lines)
    }
    return LyricDocument(emptyList(), emptyList())
}

internal fun List<LyricLine>.activeLyricAt(clockMs: Long): Int =
    binarySearchBy(clockMs) { it.timeMs }.let { if (it < 0) -it - 2 else it }
