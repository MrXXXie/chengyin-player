package dev.localaudio.player.data

/**
 * CUE 分轨表解析器。
 * 支持 REM/TITLE/PERFORMER/FILE/TRACK/INDEX 00/01；时间单位 mm:ss:ff（ff=1/75 s）。
 */
object CueSheetParser {

    data class Track(
        val number: Int,
        val title: String = "",
        val performer: String = "",
        val file: String = "",
        val index00Ms: Long = -1,
        val index01Ms: Long = -1
    )

    data class Sheet(
        val title: String = "",
        val performer: String = "",
        val tracks: List<Track>
    )

    /** Never guess a legacy code page: misdecoded filenames could match another file. */
    internal fun decode(bytes: ByteArray): String {
        val first = bytes.getOrNull(0)?.toInt()?.and(255)
        val second = bytes.getOrNull(1)?.toInt()?.and(255)
        val encoding = when {
            first == 0xFF && second == 0xFE -> Charsets.UTF_16LE
            first == 0xFE && second == 0xFF -> Charsets.UTF_16BE
            else -> return bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        }
        return encoding.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes, 2, bytes.size - 2)).toString()
    }

    private fun parseMs(s: String): Long? {
        val p = s.trim().split(':')
        if (p.size != 3 || p.any { part -> part.isEmpty() || part.any { it !in '0'..'9' } }) return null
        val mm = p[0].toLongOrNull() ?: return null
        val ss = p[1].toLongOrNull() ?: return null
        val ff = p[2].toLongOrNull() ?: return null
        if (mm !in 0..9999 || ss !in 0..59 || ff !in 0..74) return null
        return mm * 60_000 + ss * 1_000 + ff * 1000 / 75
    }

    private fun unquote(s: String): String {
        val t = s.trim()
        val q = t.indexOf('"')
        if (q >= 0) {
            val e = t.indexOf('"', q + 1)
            return if (e > q) t.substring(q + 1, e) else t.trim('"')
        }
        return t
    }

    fun parse(text: String): Sheet {
        var sheetTitle = ""
        var sheetPerformer = ""
        var curFile = ""
        var cur: Track? = null
        var seenTrack = false
        var seenIndex01 = false
        val mixedOrDataFiles = mutableSetOf<String>()
        val tracks = ArrayList<Track>()
        fun flush() { cur?.let { tracks.add(it) }; cur = null }

        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val line = raw.trim().removePrefix("\uFEFF").replace('\t', ' ')
            if (line.isEmpty() || line.startsWith("REM") && !line.startsWith("REM ")) continue
            val sp = line.indexOf(' ')
            val cmd = (if (sp < 0) line else line.substring(0, sp)).uppercase()
            val rest = if (sp < 0) "" else line.substring(sp + 1).trim()
            when (cmd) {
                "REM" -> { /* 忽略 DATE/GENRE 等 */ }
                "FILE" -> {
                    flush()
                    val split = rest.lastIndexOf(' ')
                    curFile = if (split <= 0) "" else rest.substring(0, split).trim().let {
                        if (it.startsWith('"') && it.endsWith('"') && it.length >= 2) it.drop(1).dropLast(1)
                        else if ('"' in it) "" else it
                    }
                }
                "TITLE" -> {
                    if (cur != null) cur = cur!!.copy(title = unquote(rest))
                    else if (!seenTrack) sheetTitle = unquote(rest)
                }
                "PERFORMER" -> {
                    if (cur != null) cur = cur!!.copy(performer = unquote(rest))
                    else if (!seenTrack) sheetPerformer = unquote(rest)
                }
                "TRACK" -> {
                    flush()
                    seenTrack = true
                    seenIndex01 = false
                    val fields = rest.split(' ').filter(String::isNotEmpty)
                    val num = fields.firstOrNull()?.toIntOrNull() ?: 0
                    if (fields.size != 2 || !fields[1].equals("AUDIO", ignoreCase = true)) {
                        // No decoder contract for data sectors in a mixed-mode source.
                        mixedOrDataFiles.add(curFile.lowercase())
                        continue
                    }
                    cur = Track(number = num, file = curFile)
                }
                "INDEX" -> {
                    val pp = rest.split(' ').filter(String::isNotEmpty)
                    if (pp.size >= 2 && cur != null) {
                        val t = parseMs(pp[1]) ?: -1
                        when (pp[0]) {
                            "00" -> cur = cur!!.copy(index00Ms = t)
                            "01" -> {
                                cur = cur!!.copy(index01Ms = if (seenIndex01) -1 else t)
                                seenIndex01 = true
                            }
                        }
                    }
                }
            }
        }
        flush()
        return Sheet(sheetTitle, sheetPerformer, tracks.filterNot { it.file.lowercase() in mixedOrDataFiles })
    }
}
