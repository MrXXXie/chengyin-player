package dev.localaudio.player.data

/** Two fields are the legacy millisecond format. A third field means CD75 (0: boundary, 1: EOF).
 * The first two fields remain readable by older clients; stable track IDs do not use this fragment. */
internal class CueRange private constructor(
    private val start: Long, val endMs: Long, private val cd: Boolean, private val eof: Boolean
) {
    init {
        require(start in 0 until endMs)
        if (cd) { tick(start); if (!eof) tick(endMs) }
    }

    /** floor(t * 1000 / 75) is injective. ceil(ms * 75 / 1000) recovers the original CD tick. */
    private fun tick(ms: Long): Long {
        require(ms <= 599_999_999L) // 9999:59:74 is the parser's largest CD address.
        val t = (75 * ms + 999) / 1000
        require(t * 1000 / 75 == ms)
        return t
    }

    private fun at(ms: Long, rate: Int): Long {
        require(rate > 0)
        val units = if (cd) 75 else 1000
        val n = if (cd) tick(ms) else ms
        return Math.addExact(Math.multiplyExact(n / units, rate.toLong()), n % units * rate / units)
    }

    /** Legacy two-field rows may use a rounded catalog duration for the final endpoint. */
    val hasCdFrameClock: Boolean get() = cd

    fun startAt(rate: Int) = at(start, rate)
    fun endAt(rate: Int): Long? = if (eof) null else at(endMs, rate)

    fun pcmWindow(rate: Int, sourceFrames: Long): CuePcmWindow {
        val first = startAt(rate)
        val known = sourceFrames.takeIf { it > 0 }
        val last = endAt(rate) ?: known
        // A legacy endpoint is a millisecond estimate; keep its historical EOF behavior.
        require(last == null || last > first && (!cd || known == null || last <= known))
        return CuePcmWindow(first, last?.minus(first), cd)
    }

    companion object {
        fun fragment(start: Long, end: Long, last: Boolean) = "cycue=$start,$end," + if (last) "1" else "0"
        fun parse(fragment: String?): CueRange? {
            if (fragment == null || !fragment.startsWith("cycue=")) return null
            val fields = fragment.substringAfter('=').split(',')
            require(fields.size == 2 || fields.size == 3 && (fields[2] == "0" || fields[2] == "1"))
            return CueRange(fields[0].toLong(), fields[1].toLong(), fields.size == 3, fields.getOrNull(2) == "1")
        }
    }
}

/** Only addresses in the clipped segment are visible to the caller. Unknown final length
 * passes through decoder EOF; a known CD boundary must not accept a truncated read. */
internal class CuePcmWindow(val first: Long, private val length: Long?, private val exact: Boolean) {
    val frameLimit: Long get() = length ?: 0L
    private var cursor = 0L

    inline fun seek(frame: Long, position: (Long) -> Boolean): Boolean {
        if (frame < 0L || frame > Long.MAX_VALUE - first || (length != null && frame > length) ||
            !position(first + frame)) return false
        cursor = frame
        return true
    }

    inline fun read(bytes: Int, stride: Int, fromSource: (Int) -> Int): Int {
        require(bytes >= 0 && stride > 0)
        val remaining = length?.minus(cursor)
        if (remaining == 0L) return -1
        val frames = minOf((bytes / stride).toLong(), remaining ?: Long.MAX_VALUE)
        if (frames == 0L) return 0
        val limit = (frames * stride).toInt()
        val n = fromSource(limit)
        if (n > 0) {
            check(n <= limit && n % stride == 0)
            cursor = Math.addExact(cursor, (n / stride).toLong())
        } else if (n < 0 && exact && remaining != null) error("CUE 分段在边界前结束")
        return n
    }
}

/** Validate the entire sheet before publishing a single virtual row. Unavailable/unsupported
 * sources can still return an empty list; other eligible files retain their original behavior. */
internal inline fun <K, V> CueSheetParser.Sheet.publishInto(found: MutableMap<K, V>,
    key: (V) -> K, buildFile: (String, List<CueSheetParser.Track>) -> List<V>) {
    val staged = LinkedHashMap<K, V>()
    tracks.groupBy { it.file.lowercase() }.values.forEach { group ->
        val file = group.first().file
        buildFile(file, group).forEach { value ->
            val id = key(value)
            require(!staged.containsKey(id)) { "Duplicate CUE identifier" }
            staged[id] = value
        }
    }
    found.putAll(staged)
}
