package dev.localaudio.player.data.playlist

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * 曲库曲目的最小匹配视图（不含 Android 类型，方便纯 JVM 测试与调用方从 TrackEntity 映射）。
 * [sizeBytes] 目前只随候选返回，不参与打分。
 */
data class TrackRef(
    val id: Long,
    val uri: String = "",
    val displayName: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
)

data class MatchCandidate(val track: TrackRef, val score: Int, val reason: String)

/**
 * 一条 M3U 条目的匹配结果。只有一个最高分候选时 [track] 非空、[ambiguous] 为 false；
 * 多个同分最高候选时 [ambiguous] 为 true 且 [track] 为 null（不猜）；未匹配时 [track] 为 null、
 * [ambiguous] 为 false、[candidates] 为空。[candidates] 只保留最高分档位的全部候选（按曲目 id 排序）。
 */
data class M3uMatch(
    val entryIndex: Int,
    val entry: M3uEntry,
    val track: TrackRef?,
    val ambiguous: Boolean,
    val candidates: List<MatchCandidate>,
)

/**
 * 整个歌单的导入计划。[matchedIds] 是已唯一确定匹配的曲目 id（保序、去重）；
 * [unresolvedCount] 是未解决条目数（含歧义与未匹配）。
 */
data class M3uImportPlan(
    val matches: List<M3uMatch>,
    val matchedIds: List<Long>,
    val unresolvedCount: Int,
) {
    val total: Int get() = matches.size
    val matchedCount: Int get() = matchedIds.size
    val ambiguousCount: Int get() = matches.count { it.ambiguous }
    val unmatchedCount: Int get() = matches.count { !it.ambiguous && it.track == null }
}

/**
 * M3U 条目与本地曲库的确定性匹配器（纯 JVM）。
 *
 * 打分优先级（同一曲目命中多条规则时取最高分）：
 * 1. 100：[M3uEntry.location] 与 [TrackRef.uri] 完全相等；
 * 2. 95：[M3uEntry.location] 与 [TrackRef.id] 的十进制字符串相等；
 * 3. 90：content:// 条目按路径/document id 与曲库 content:// uri 的尾段比对（媒体数字 id、文档 id、路径、卷内路径）；
 * 4. 85：相对路径与 baseFolder/曲库文档路径一致，或与 `baseFolder + 曲库 displayName` 归一化相等；
 * 5. 80：文件名/displayName 归一化相等（NFKC + 小写 + 去扩展名）且时长差 <= 1500ms；
 * 6. 70：标题 + 歌手归一化相等且时长差 <= 1500ms。
 *
 * 时长未知处理：规则 4/5 中任一方时长未知（条目 durationSec <= 0 或曲目 durationMs <= 0）时，
 * 不能验证 1500ms 阈值，因此按名称匹配接受但降 5 分（75 / 65），避免没有 `#EXTINF` 的纯文件名歌单
 * 全部无法导入；双方时长均已知且相差超过 1500ms 时该规则不成立。
 */
object M3uMatcher {
    const val SCORE_EXACT_URI = 100
    const val SCORE_ID_STRING = 95
    const val SCORE_CONTENT_TAIL = 90
    const val SCORE_RELATIVE_PATH = 85
    const val SCORE_FILENAME = 80
    const val SCORE_FILENAME_UNKNOWN_DURATION = 75
    const val SCORE_TITLE_ARTIST = 70
    const val SCORE_TITLE_ARTIST_UNKNOWN_DURATION = 65
    const val DURATION_TOLERANCE_MS = 1500L

    private enum class DurationVerdict { VERIFIED, UNKNOWN, MISMATCH }

    /**
     * 为每条 [entries] 计算匹配结果。索引化实现：O(条目数 + 曲库数) 次哈希查找，避免 O(N×M) 扫描。
     * [baseFolder] 只在 ③ 的相对路径规则中使用（纯字符串，不访问文件系统）。
     */
    fun plan(entries: List<M3uEntry>, tracks: List<TrackRef>, baseFolder: String? = null): M3uImportPlan {
        val base = normalizeFolder(baseFolder)
        val index = TrackIndex(tracks)
        val matches = ArrayList<M3uMatch>(entries.size)
        val matchedIds = LinkedHashSet<Long>()
        var unresolved = 0
        entries.forEachIndexed { i, entry ->
            val match = matchOne(i, entry, index, base)
            matches.add(match)
            val track = match.track
            if (track != null) matchedIds.add(track.id) else unresolved++
        }
        return M3uImportPlan(matches, matchedIds.toList(), unresolved)
    }

    /** MediaStore IDs are scoped to a device. Portable imports need independent evidence. */
    fun portable(plan: M3uImportPlan): M3uImportPlan {
        val checked = plan.matches.map { match ->
            val t = match.track ?: return@map match
            val entry = match.entry
            val path = entry.location.trim()
            if (path.toLongOrNull() == null && !(isContentUri(path) &&
                    (path.substringAfterLast('/').toLongOrNull() != null ||
                     contentKeys(path)?.numericId != null))) return@map match
            val title = fold(entry.title)
            if (title.isNotEmpty() && title == fold(t.title) &&
                (entry.artist.isBlank() || fold(entry.artist) == fold(t.artist)) &&
                durationVerdict(entry.durationSec, t.durationMs) != DurationVerdict.MISMATCH) match
            else match.copy(track=null, candidates=emptyList())
        }
        return M3uImportPlan(checked,checked.mapNotNull { it.track?.id }.distinct(),checked.count { it.track==null })
    }

    /**
     * 文件名/显示名归一化：NFKC + 小写 + 空白折叠 + 取路径最后一段 + 去掉最后一段扩展名
     * （以点开头的隐藏文件名如 ".nomedia" 保留原样）。用于规则 ④ 的相等比较。
     */
    fun normalizeName(raw: String): String {
        val folded = fold(raw.replace('\\', '/'))
        val name = folded.substringAfterLast('/').trim()
        if (name.isEmpty()) return ""
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        return base.trim()
    }

    /**
     * 通用文本折叠：NFKC 归一化、小写、控制符/bidi 控制符/零宽字符转空格、空白折叠为单个空格并 trim。
     * 用于标题、歌手、路径段的比较键。
     */
    fun fold(raw: String): String {
        if (raw.isEmpty()) return ""
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val cleaned = StringBuilder(normalized.length)
        for (ch in normalized) {
            if (ch.isISOControl() || ch in INVISIBLE_CHARS || ch.isWhitespace()) cleaned.append(' ') else cleaned.append(ch)
        }
        return WHITESPACE_RUN.replace(cleaned.toString(), " ").trim().lowercase(Locale.ROOT)
    }

    // ---------------------------------------------------------------------------------------------
    // 单条匹配
    // ---------------------------------------------------------------------------------------------

    private fun matchOne(entryIndex: Int, entry: M3uEntry, index: TrackIndex, base: String?): M3uMatch {
        val best = HashMap<Int, MatchCandidate>()
        fun offer(trackIndex: Int, score: Int, reason: String) {
            val old = best[trackIndex]
            if (old == null || score > old.score) {
                best[trackIndex] = MatchCandidate(index.items[trackIndex], score, reason)
            }
        }

        fun offerAll(map: Map<String, List<Int>>, key: String?, score: Int, reason: String) {
            if (key.isNullOrEmpty()) return
            map[key]?.forEach { offer(it, score, reason) }
        }

        val location = entry.location.trim()
        if (location.isEmpty()) return M3uMatch(entryIndex, entry, null, false, emptyList())

        // ① URI 完全相等 / 曲目 ID 字符串相等
        offerAll(index.byUri, location, SCORE_EXACT_URI, "URI 完全一致")
        offerAll(index.byId, location, SCORE_ID_STRING, "曲目 ID 一致")

        val content = isContentUri(location)
        var fileNameKey = ""

        if (content) {
            // ② content:// 路径 / document id / 媒体 id 与曲库 uri 尾段比对
            val keys = contentKeys(location)
            if (keys != null) {
                offerAll(index.byContentNumeric, keys.numericId, SCORE_CONTENT_TAIL, "content:// 媒体 ID 一致")
                offerAll(index.byContentDoc, keys.docId, SCORE_CONTENT_TAIL, "content:// 文档 ID 一致")
                offerAll(index.byContentPath, keys.pathKey, SCORE_CONTENT_TAIL, "content:// 路径一致")
                offerAll(index.byContentSuffix, keys.suffixKey, SCORE_CONTENT_TAIL, "content:// 卷内路径一致")
                offerAll(index.byContentFull, keys.full, SCORE_CONTENT_TAIL, "content:// 地址一致")
            }
            fileNameKey = entryFileNameKey(location)
        } else if (!looksLikeScheme(location)) {
            // ③ 相对路径
            val relative = normalizeRelPath(location)
            if (relative != null) {
                offerAll(index.byDocStrippedPath, relative, SCORE_RELATIVE_PATH, "相对路径与曲库文档路径一致")
                offerAll(index.byDocFullPath, relative, SCORE_RELATIVE_PATH, "相对路径与曲库文档路径一致")
                if (base != null) {
                    val resolved = "$base/$relative"
                    offerAll(index.byDocFullPath, resolved, SCORE_RELATIVE_PATH, "相对路径与曲库文档路径一致")
                    offerAll(index.byDocStrippedPath, resolved, SCORE_RELATIVE_PATH, "相对路径与曲库文档路径一致")
                    val prefix = "$base/"
                    if (relative.startsWith(prefix)) {
                        val rest = relative.substring(prefix.length)
                        if (rest.isNotEmpty()) {
                            offerAll(index.byDisplayFull, rest, SCORE_RELATIVE_PATH, "相对路径与 baseFolder + 文件名一致")
                        }
                    }
                }
            }
            fileNameKey = normalizeName(location)
        }

        // ④ 文件名 / displayName 归一化相等 + 时长阈值
        if (fileNameKey.isNotEmpty()) {
            index.byDisplayName[fileNameKey]?.forEach { trackIndex ->
                when (durationVerdict(entry.durationSec, index.items[trackIndex].durationMs)) {
                    DurationVerdict.VERIFIED -> offer(trackIndex, SCORE_FILENAME, "文件名一致且时长吻合")
                    DurationVerdict.UNKNOWN -> offer(trackIndex, SCORE_FILENAME_UNKNOWN_DURATION, "文件名一致（时长未知，降权）")
                    DurationVerdict.MISMATCH -> {}
                }
            }
        }

        // ⑤ 标题 + 歌手归一化相等 + 时长阈值
        val foldedTitle = fold(entry.title)
        if (foldedTitle.isNotEmpty()) {
            val key = titleArtistKey(foldedTitle, fold(entry.artist))
            index.byTitleArtist[key]?.forEach { trackIndex ->
                when (durationVerdict(entry.durationSec, index.items[trackIndex].durationMs)) {
                    DurationVerdict.VERIFIED -> offer(trackIndex, SCORE_TITLE_ARTIST, "标题与歌手一致且时长吻合")
                    DurationVerdict.UNKNOWN -> offer(trackIndex, SCORE_TITLE_ARTIST_UNKNOWN_DURATION, "标题与歌手一致（时长未知，降权）")
                    DurationVerdict.MISMATCH -> {}
                }
            }
        }

        if (best.isEmpty()) return M3uMatch(entryIndex, entry, null, false, emptyList())
        val top = best.values.maxOf { it.score }
        val candidates = best.values.filter { it.score == top }
            .sortedWith(compareBy({ it.track.id }, { it.track.uri }))
        return if (candidates.size == 1) {
            M3uMatch(entryIndex, entry, candidates[0].track, false, candidates)
        } else {
            M3uMatch(entryIndex, entry, null, true, candidates)
        }
    }

    private fun durationVerdict(entrySec: Long, trackMs: Long): DurationVerdict {
        if (entrySec <= 0L || trackMs <= 0L) return DurationVerdict.UNKNOWN
        if (entrySec > MAX_DURATION_SEC) return DurationVerdict.MISMATCH
        return if (abs(entrySec * 1000L - trackMs) <= DURATION_TOLERANCE_MS) DurationVerdict.VERIFIED else DurationVerdict.MISMATCH
    }

    private fun titleArtistKey(foldedTitle: String, foldedArtist: String): String = foldedTitle + '\u0000' + foldedArtist

    // ---------------------------------------------------------------------------------------------
    // 曲库索引
    // ---------------------------------------------------------------------------------------------

    private class TrackIndex(val tracks: List<TrackRef>) {
        val items: List<TrackRef> = tracks
        val byUri = HashMap<String, MutableList<Int>>()
        val byId = HashMap<String, MutableList<Int>>()
        val byContentNumeric = HashMap<String, MutableList<Int>>()
        val byContentDoc = HashMap<String, MutableList<Int>>()
        val byContentPath = HashMap<String, MutableList<Int>>()
        val byContentSuffix = HashMap<String, MutableList<Int>>()
        val byContentFull = HashMap<String, MutableList<Int>>()
        val byDocFullPath = HashMap<String, MutableList<Int>>()
        val byDocStrippedPath = HashMap<String, MutableList<Int>>()
        val byDisplayName = HashMap<String, MutableList<Int>>()
        val byDisplayFull = HashMap<String, MutableList<Int>>()
        val byTitleArtist = HashMap<String, MutableList<Int>>()

        init {
            tracks.forEachIndexed { i, track ->
                val uri = track.uri.trim()
                if (uri.isNotEmpty()) {
                    add(byUri, uri, i)
                    if (isContentUri(uri)) {
                        val keys = contentKeys(uri)
                        if (keys != null) {
                            keys.numericId?.let { add(byContentNumeric, it, i) }
                            keys.docId?.let { add(byContentDoc, it, i) }
                            keys.pathKey?.let { add(byContentPath, it, i) }
                            keys.suffixKey?.let { add(byContentSuffix, it, i) }
                            keys.full?.let { add(byContentFull, it, i) }
                            if (keys.docId != null) {
                                keys.pathKey?.let { add(byDocFullPath, it, i) }
                                keys.suffixKey?.let { add(byDocStrippedPath, it, i) }
                            }
                        }
                    }
                }
                add(byId, track.id.toString(), i)
                val display = displayNameOf(track)
                val foldedDisplay = fold(display)
                if (foldedDisplay.isNotEmpty()) add(byDisplayFull, foldedDisplay, i)
                val nameKey = normalizeName(display)
                if (nameKey.isNotEmpty()) add(byDisplayName, nameKey, i)
                val foldedTitle = fold(track.title)
                if (foldedTitle.isNotEmpty()) add(byTitleArtist, titleArtistKey(foldedTitle, fold(track.artist)), i)
            }
        }

        private fun add(map: HashMap<String, MutableList<Int>>, key: String, index: Int) {
            if (key.isEmpty()) return
            map.getOrPut(key) { ArrayList(2) }.add(index)
        }
    }

    private fun displayNameOf(track: TrackRef): String {
        val name = track.displayName.substringAfterLast('/').substringAfterLast('\\').trim()
        if (name.isNotEmpty()) return name
        val uri = track.uri.trim()
        if (isContentUri(uri)) {
            val doc = contentKeys(uri)?.docId
            if (doc != null) {
                val tail = docName(doc)
                if (tail.isNotEmpty()) return tail
            }
        }
        return track.title
    }

    private fun entryFileNameKey(location: String): String {
        val doc = contentKeys(location)?.docId ?: return ""
        return normalizeName(docName(doc))
    }

    /** 文档 id 末尾的文件名（"primary:Music/song.flac" → "song.flac"）；纯数字文档 id（"audio:1234"）返回空。 */
    private fun docName(docId: String): String {
        val tail = docId.substringAfter(':', docId).substringAfterLast('/')
        return if (tail.isEmpty() || tail.all { it in '0'..'9' }) "" else tail
    }

    // ---------------------------------------------------------------------------------------------
    // content:// 键提取与路径规范化
    // ---------------------------------------------------------------------------------------------

    private const val MAX_DURATION_SEC = 9_000_000_000_000L
    private const val MEDIA_DOCUMENTS = "com.android.providers.media.documents"
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.\\-]*:")

    private data class ContentKeys(
        val full: String?,
        val numericId: String?,
        val docId: String?,
        val pathKey: String?,
        val suffixKey: String?,
    )

    private fun isContentUri(uri: String): Boolean = uri.startsWith("content://", ignoreCase = true)

    private fun looksLikeScheme(value: String): Boolean = SCHEME.containsMatchIn(value)

    private fun digitsKey(raw: String): String = raw.trimStart('0').ifEmpty { "0" }

    /**
     * 从 content:// 地址提取可比较的尾段键（纯字符串，不访问 provider）：
     * - 媒体型（`.../media/123`）：numericId = "123"；
     * - 文档型（`.../document/<encoded docId>`）：docId = 解码后的 document id（如 `primary:Music/song.flac`、
     *   `audio:1234`），pathKey = 把卷分隔 `:` 视作 `/` 的完整路径，suffixKey = 卷内路径（去掉卷名）；
     * - MediaStore 文档（`com.android.providers.media.documents` 的 `audio:1234`）额外提供 numericId = "1234"，
     *   可与媒体型 uri 的尾段数字互相比对。
     */
    private fun contentKeys(raw: String): ContentKeys? {
        val uri = raw.trim()
        if (!isContentUri(uri)) return null
        val rest = uri.substring("content://".length)
        val cut = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = (if (cut < 0) rest else rest.substring(0, cut)).lowercase(Locale.ROOT)
        if (authority.isEmpty()) return null
        val after = if (cut < 0) "" else rest.substring(cut)
        val path = after.substringBefore('?').substringBefore('#')
        val rawSegments = path.split('/').filter { it.isNotEmpty() }
        val decodedSegments = rawSegments.map { percentDecode(it) }
        val document = rawSegments.size >= 2 && rawSegments[rawSegments.size - 2] == "document"
        val last = decodedSegments.lastOrNull().orEmpty()
        val docId = if (document) last else null
        val docSuffix = if (docId != null && ':' in docId) docId.substringAfter(':') else null
        val pathKey = if (docId != null) {
            pathKeyOf(docId, colonAsSlash = true)
        } else {
            pathKeyOf(decodedSegments.joinToString("/"), colonAsSlash = false)
        }
        val suffixKey = docSuffix?.let { pathKeyOf(it, colonAsSlash = false) }
        val numericId = when {
            !document && last.isNotEmpty() && last.all { it in '0'..'9' } -> digitsKey(last)
            document && authority == MEDIA_DOCUMENTS && docSuffix != null && docSuffix.isNotEmpty() &&
                docSuffix.all { it in '0'..'9' } -> digitsKey(docSuffix)
            else -> null
        }
        val full = if (decodedSegments.isEmpty()) null else fold("$authority/${decodedSegments.joinToString("/")}")
        return ContentKeys(full, numericId, docId, pathKey, suffixKey)
    }

    private fun pathKeyOf(raw: String, colonAsSlash: Boolean): String? {
        var value = raw.replace('\\', '/')
        if (colonAsSlash) value = value.replace(':', '/')
        val folded = fold(value)
        val parts = folded.split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    /** 相对路径规范化（小写折叠、反斜杠转 '/'、去空段与 "."、拒绝 ".." 与绝对路径）；非法时返回 null。 */
    private fun normalizeRelPath(raw: String): String? {
        val replaced = raw.replace('\\', '/')
        val folded = fold(replaced)
        if (folded.startsWith("/")) return null
        val parts = ArrayList<String>()
        for (piece in folded.split('/')) {
            val part = piece.trim()
            when (part) {
                "", "." -> {}
                ".." -> return null
                else -> parts.add(part)
            }
        }
        if (parts.isEmpty()) return null
        return parts.joinToString("/")
    }

    /** baseFolder 规范化：小写折叠、'\' 与 ':' 视作 '/'、去空段与 "."；含 ".." 时整体作废（返回 null）。 */
    private fun normalizeFolder(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val folded = fold(raw.trim().replace('\\', '/').replace(':', '/'))
        val parts = folded.split('/').map { it.trim() }.filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    /** 百分号解码（不把 '+' 当空格，路径段语义正确）。非法百分号序列按字面保留。 */
    private fun percentDecode(raw: String): String {
        if ('%' !in raw) return raw
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '%' && i + 2 < raw.length) {
                val hi = hexValue(raw[i + 1])
                val lo = hexValue(raw[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val end = if (Character.isHighSurrogate(c) && i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1])) i + 2 else i + 1
            val bytes = raw.substring(i, end).toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            i = end
        }
        return out.toString("UTF-8")
    }

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}

/** 供 M3uMatcher / M3uCodec 等纯 JVM 代码共用的不可见字符集合。 */
internal val INVISIBLE_CHARS: Set<Char> = setOf(
    '\u061C', '\u200B', '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
    '\u2060', '\u2066', '\u2067', '\u2068', '\u2069', '\uFEFF',
)

internal val WHITESPACE_RUN: Regex = Regex("\\s+")

/**
 * 歌单名称规则（纯 JVM，无 Android 依赖）。[PlaylistStore] 把它包成 SharedPreferences 操作，
 * `tools/M3uCheck.kt` 则可以在没有 Android 运行时的环境里直接验证这些规则：
 * - 非空、最多 [MAX_NAME] 个码点（不拆代理对）、禁止控制符/换行/不可见 bidi 控制符、禁止路径分隔符 '/' '\\'；
 * - 保留名 [FAVORITES]（"收藏"）：allowFavorites=false 时禁止其他歌单使用（含忽略大小写/空白后的形似名）；
 * - 折叠重名检查：忽略大小写与全部空白（含全角/Unicode 空白）后比较。
 */
object PlaylistNames {
    const val FAVORITES = "收藏"
    const val MAX_NAME = 48

    /** trim、去控制符/bidi 控制符、限长 [MAX_NAME] 个码点（不拆代理对）。保留大小写与内部空白。 */
    fun normalize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch.isISOControl() || ch in INVISIBLE_CHARS) continue
            if (ch == '\u2028' || ch == '\u2029') continue
            sb.append(ch)
        }
        var value = sb.toString().trim()
        if (value.codePointCount(0, value.length) > MAX_NAME) {
            value = value.substring(0, value.offsetByCodePoints(0, MAX_NAME)).trimEnd()
        }
        return value
    }

    /** 折叠重名键：normalize 后 NFKC + 小写 + 去掉全部空白。 */
    fun key(raw: String): String {
        val normalized = Normalizer.normalize(normalize(raw), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        return normalized.filterNot { it.isWhitespace() || it in INVISIBLE_CHARS || it.code < 0x20 }
    }

    fun isFavorites(raw: String): Boolean = key(raw) == key(FAVORITES)

    /**
     * 校验用户输入的歌单名；合法返回 null，否则返回中文错误文案。
     * 新建/改名到已存在的名字时 [existing] 应包含现有歌单名（改名时排除旧名自身）。
     */
    fun validate(raw: String, existing: Set<String> = emptySet(), allowFavorites: Boolean = true): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "歌单名称不能为空"
        if (trimmed.any { it.isISOControl() || it in INVISIBLE_CHARS || it == '\u2028' || it == '\u2029' }) {
            return "歌单名称不能包含控制字符或换行"
        }
        if (trimmed.contains('/') || trimmed.contains('\\')) return "歌单名称不能包含路径分隔符（/ 或 \\）"
        if (trimmed.codePointCount(0, trimmed.length) > MAX_NAME) return "歌单名称不能超过 $MAX_NAME 个字符"
        val folded = key(trimmed)
        if (folded.isEmpty()) return "歌单名称不能为空"
        if (!allowFavorites && folded == key(FAVORITES)) return "「$FAVORITES」是保留歌单名，不能用于其他歌单"
        if (existing.any { key(it) == folded }) return "已存在同名歌单「${normalize(trimmed)}」（忽略大小写和空白）"
        return null
    }
}
