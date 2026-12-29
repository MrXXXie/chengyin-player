package dev.localaudio.player.data.playlist

import java.text.Normalizer
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * 一条 M3U 曲目。
 *
 * [location] 是规范化后的位置行：content:// 地址原样保留；相对路径/裸文件名在 parse 传入 baseFolder 时
 * 会拼成 "base/sub/file.flac"（纯字符串规范化，不访问文件系统）；其余情况只做最小路径规范化
 * （反斜杠转 '/'、去掉空段与 "."）。[extra] 预留给调用方附加信息，encode 不输出。
 */
data class M3uEntry(
    val location: String,
    val title: String = "",
    val artist: String = "",
    val durationSec: Long = -1,
    val extra: Map<String, String> = emptyMap(),
)

/**
 * [entries] 为空且 [errors] 非空表示整文件被拒绝；[warnings] 只描述被跳过/被清洗的单行或单条。
 * [playlistName] 来自 `#PLAYLIST:`。
 */
data class M3uParseResult(
    val entries: List<M3uEntry>,
    val warnings: List<String>,
    val errors: List<String>,
    val playlistName: String? = null,
)

/**
 * 纯 JVM 的 M3U/M3U8 编解码器（不依赖 Android，不访问文件系统）。
 *
 * 解析是 fail-closed 的：
 * - 整文件拒绝：文件超过 [MAX_BYTES]、条目超过 [MAX_ENTRIES]、出现 HLS 标签（`#EXT-X...`）；
 * - 单行/单条跳过并告警：超长行（> [MAX_LINE_LENGTH]）、含控制字符的位置行、网络 scheme（http/https/rtsp 等）、
 *   file://、盘符或根路径、含 `..` 越界、不在 [allowedContentAuthorities] 白名单内的 content:// authority、空位置行。
 * - 标题/歌手里的控制字符与 bidi 控制符会被清洗（替换为空格），不会进入条目。
 */
object M3uCodec {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_ENTRIES = 20000
    const val MAX_LINE_LENGTH = 2048

    /**
     * content:// 允许的 SAF 文档提供方，与 `LibraryRepository.localProviders` 保持同一份 3 个值。
     * 本模块保持纯 JVM 可编译，所以在此镜像而不是引用带 Android 依赖的 LibraryRepository。
     */
    val localProviders: Set<String> = setOf(
        "com.android.externalstorage.documents",
        "com.android.providers.media.documents",
        "com.android.providers.downloads.documents",
    )

    /**
     * MediaStore 自身 authority。LibraryRepository.trackUri 对 MediaStore 曲目返回
     * `content://media/external/audio/media/<id>`，现有导出（Collection.kt 的 M3U8）也会写出这种位置行；
     * 如果不放行 "media"，App 自己导出的歌单再导入时会全部被跳过。授权口径与
     * PlaybackService.ALLOWED_MEDIA_AUTHORITIES 一致：MediaStore + 3 个系统 SAF 文档提供方。
     */
    const val MEDIA_AUTHORITY = "media"

    /** 允许的 content:// authority：3 个系统 SAF 文档提供方 + MediaStore("media")；其余一律拒绝并告警。 */
    val allowedContentAuthorities: Set<String> = localProviders + MEDIA_AUTHORITY

    private const val MAX_FIELD = 512
    private const val PORTABLE_FIELD = 180
    private const val MAX_PLAYLIST_NAME = 120

    private val BIDI_AND_INVISIBLE = setOf(
        '\u061C', '\u200B', '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
        '\u2060', '\u2066', '\u2067', '\u2068', '\u2069', '\uFEFF',
    )
    private val LINE_BREAKERS = setOf('\u2028', '\u2029')
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.\\-]*:")
    private val SPACE_RUN = Regex("\\s+")
    private val NETWORK_SCHEMES = setOf(
        "http", "https", "rtsp", "rtsps", "ftp", "ftps", "sftp", "mms", "mmsh", "mmst",
        "rtmp", "rtmps", "smb", "udp", "rtp", "icy", "ssh", "ws", "wss",
    )
    private const val ARTIST_TAG = "#EXTARTIST:"
    private val GB18030: Charset = Charset.forName("GB18030")

    private data class Pending(val title: String, val artist: String, val durationSec: Long)

    private sealed interface LocationCheck {
        data class Ok(val location: String) : LocationCheck
        data class Skip(val warning: String) : LocationCheck
    }

    /**
     * Decode an M3U file's raw bytes.
     *
     * UTF-8 (with optional BOM) is the default. Strict validation avoids silently
     * replacing legacy GBK/GB18030 text with U+FFFD; if the bytes are not valid
     * UTF-8, fall back to GB18030 (a superset of GBK/GB2312). UTF-16 BOMs are
     * honored as well. Truly undecodable input still falls back to lossy UTF-8.
     */
    fun decode(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        strictDecode(bytes, Charsets.UTF_8)?.let { return it }
        strictDecode(bytes, GB18030)?.let { return it }
        return String(bytes, Charsets.UTF_8)
    }

    private fun strictDecode(bytes: ByteArray, charset: Charset): String? {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /**
     * 解析 M3U 文本。
     *
     * @param baseFolder 可选基准目录（如 "Music" 或 "primary:Music"；':' 按 '/' 规范化，'..' 段丢弃）。
     *   传入时把相对位置规范化为 "base/sub/file.flac" 写入 [M3uEntry.location]；content:// 条目不受影响。
     */
    fun parse(text: String, baseFolder: String? = null): M3uParseResult {
        if (utf8SizeExceeds(text, MAX_BYTES)) {
            return reject("文件大小超过 ${MAX_BYTES / (1024 * 1024)} MB 上限，已拒绝导入")
        }
        val base = normalizeBaseFolder(baseFolder)
        val entries = ArrayList<M3uEntry>()
        val warnings = ArrayList<String>()
        var playlistName: String? = null
        var pending: Pending? = null
        var pendingArtistTag: String? = null

        val body = if (text.startsWith("\uFEFF")) text.substring(1) else text
        val lines = if (body.isEmpty()) emptyList() else body.split("\r\n", "\n", "\r")
        for ((index, line) in lines.withIndex()) {
            val lineNo = index + 1
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            // HLS 识别先于行长/条目上限检查，避免超长 HLS 标签借“超长行跳过”绕过整文件拒绝。
            if (trimmed.startsWith("#EXT-X", ignoreCase = true)) {
                val tag = trimmed.substringBefore(':').take(48)
                return M3uParseResult(
                    entries = emptyList(),
                    warnings = warnings,
                    errors = listOf("检测到 HLS 流媒体标签 $tag，仅支持本地曲目歌单，已拒绝导入"),
                )
            }
            if (trimmed.length > MAX_LINE_LENGTH) {
                warnings.add("第 $lineNo 行超过 $MAX_LINE_LENGTH 字符，已跳过")
                pending = null
                continue
            }
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith(ARTIST_TAG, ignoreCase = true)) {
                    val raw = trimmed.substring(ARTIST_TAG.length)
                    pendingArtistTag = cleanInline(raw, portable = false, max = MAX_FIELD)
                    continue
                }
                if (trimmed.startsWith("#EXTINF:", ignoreCase = true)) {
                    if (pending != null) warnings.add("第 $lineNo 行：上一条 #EXTINF 后没有位置行，已忽略")
                    // Keep the payload's trailing spaces: `#EXTINF:100,Artist - ` carries an empty title.
                    pending = parseExtinf(line.trimStart().substring(8), lineNo, warnings, pendingArtistTag)
                    pendingArtistTag = null
                    continue
                }
                if (trimmed.startsWith("#PLAYLIST:", ignoreCase = true)) {
                    val raw = trimmed.substring(10)
                    val cleaned = cleanInline(raw, portable = false, max = MAX_PLAYLIST_NAME)
                    if (cleaned != raw.trim()) warnings.add("第 $lineNo 行：#PLAYLIST 名称包含控制字符，已清洗")
                    playlistName = cleaned.ifEmpty { null }
                    continue
                }
                // #EXTM3U、普通注释与未知 # 标签：忽略。
                continue
            }
            val ext = pending
            pending = null
            pendingArtistTag = null
            when (val check = checkLocation(trimmed, lineNo, base)) {
                is LocationCheck.Skip -> if (check.warning.isNotEmpty()) warnings.add(check.warning)
                is LocationCheck.Ok -> {
                    if (entries.size >= MAX_ENTRIES) {
                        return reject("歌单条目数超过 $MAX_ENTRIES 上限，已拒绝导入")
                    }
                    entries.add(
                        if (ext == null) M3uEntry(check.location)
                        else M3uEntry(check.location, ext.title, ext.artist, ext.durationSec)
                    )
                }
            }
        }
        if (pending != null) warnings.add("末尾的 #EXTINF 后没有位置行，已忽略")
        if (pendingArtistTag != null) warnings.add("末尾的 #EXTARTIST 后没有对应的 #EXTINF，已忽略")
        return M3uParseResult(entries, warnings, emptyList(), playlistName)
    }

    /**
     * 输出 M3U 文本（UTF-8，`\n` 换行，始终以 `\n` 结尾）。
     *
     * [portable] 只影响标题/歌手（以及 `#PLAYLIST:` 名）的清洗强度：NFKC 归一化、折叠空白、截断到 180 码点；
     * 本版**不**改写或跳过 content:// 位置行，位置行始终按 `entries.location` 原样输出（仅跳过空串或含控制符
     * /bidi 控制符的位置行，避免破坏行结构）。`extra` 不输出。
     */
    fun encode(entries: List<M3uEntry>, playlistName: String? = null, portable: Boolean = false): String {
        val out = StringBuilder()
        out.append("#EXTM3U\n")
        if (playlistName != null) {
            val name = cleanInline(playlistName, portable, if (portable) PORTABLE_FIELD else MAX_PLAYLIST_NAME)
            if (name.isNotEmpty()) out.append("#PLAYLIST:").append(name).append('\n')
        }
        for (entry in entries) {
            val location = entry.location.trim()
            if (location.isEmpty() || location.any(::isUnsafeLocationChar)) continue
            val max = if (portable) PORTABLE_FIELD else MAX_FIELD
            val artist = cleanInline(entry.artist, portable, max)
            val title = cleanInline(entry.title, portable, max)
            if (needsArtistTag(artist, title)) {
                out.append(ARTIST_TAG).append(artist).append('\n')
            }
            out.append(extinfLine(entry, portable)).append('\n')
            out.append(location).append('\n')
        }
        return out.toString()
    }

    /** 单条 `#EXTINF:<秒或-1>,<艺人> - <标题>` 行（不含换行），清洗换行/控制符/bidi 控制符。 */
    fun extinf(entry: M3uEntry): String = extinfLine(entry, portable = false)

    /**
     * `#EXTINF:"artist - title"` is ambiguous when the artist contains " - " or
     * when an empty artist leaves a title containing " - ". Only those entries
     * get an `#EXTARTIST:` line so ordinary M3U stays byte-compatible; external
     * players ignore the extra tag and our parser can round-trip exactly.
     */
    private fun needsArtistTag(artist: String, title: String): Boolean =
        artist.contains(" - ") || (artist.isEmpty() && title.contains(" - ")) ||
            (artist.isNotEmpty() && title.isEmpty())

    private fun extinfLine(entry: M3uEntry, portable: Boolean): String {
        val max = if (portable) PORTABLE_FIELD else MAX_FIELD
        val artist = cleanInline(entry.artist, portable, max)
        val title = cleanInline(entry.title, portable, max)
        val label = listOf(artist, title).filter { it.isNotEmpty() }.joinToString(" - ")
        val seconds = if (entry.durationSec < 0L) -1L else entry.durationSec
        return "#EXTINF:$seconds,$label"
    }

    private fun reject(message: String) = M3uParseResult(emptyList(), emptyList(), listOf(message))

    private fun parseExtinf(
        payload: String,
        lineNo: Int,
        warnings: MutableList<String>,
        artistTag: String? = null,
    ): Pending {
        val comma = payload.indexOf(',')
        val head = (if (comma >= 0) payload.substring(0, comma) else payload).trim()
        val rest = if (comma >= 0) payload.substring(comma + 1) else ""
        val duration = parseDuration(head, lineNo, warnings)
        val rawArtist: String
        val rawTitle: String
        if (artistTag != null) {
            rawArtist = artistTag
            rawTitle = if (artistTag.isEmpty()) {
                rest
            } else {
                val prefix = "$artistTag - "
                if (rest == artistTag) {
                    ""
                } else if (rest.startsWith(prefix)) {
                    rest.substring(prefix.length)
                } else {
                    val separator = rest.indexOf(" - ")
                    if (separator >= 0) rest.substring(separator + 3) else rest
                }
            }
        } else {
            val separator = rest.indexOf(" - ")
            if (separator >= 0) {
                rawArtist = rest.substring(0, separator)
                rawTitle = rest.substring(separator + 3)
            } else {
                rawArtist = ""
                rawTitle = rest
            }
        }
        val dirty = (rawArtist + rawTitle).any { it.isISOControl() || it in BIDI_AND_INVISIBLE || it in LINE_BREAKERS }
        val artist = cleanInline(rawArtist, portable = false, max = MAX_FIELD)
        val title = cleanInline(rawTitle, portable = false, max = MAX_FIELD)
        if (dirty) warnings.add("第 $lineNo 行：标题或歌手包含控制字符，已清洗")
        return Pending(title = title, artist = artist, durationSec = duration)
    }

    private fun parseDuration(head: String, lineNo: Int, warnings: MutableList<String>): Long {
        if (head.isEmpty()) {
            warnings.add("第 $lineNo 行：#EXTINF 缺少时长，按未知处理")
            return -1L
        }
        val value = head.toDoubleOrNull()
        if (value == null || value.isNaN() || value.isInfinite()) {
            warnings.add("第 $lineNo 行：#EXTINF 时长无法解析（${head.take(24)}），按未知处理")
            return -1L
        }
        if (value < 0.0) return -1L
        return Math.round(value)
    }

    private fun checkLocation(line: String, lineNo: Int, base: String?): LocationCheck {
        if (line.any(::isUnsafeLocationChar)) {
            return LocationCheck.Skip("第 $lineNo 行：位置行包含控制字符，已跳过")
        }
        if (line.startsWith("content://", ignoreCase = true)) {
            if (line.any { it.isWhitespace() }) {
                return LocationCheck.Skip("第 $lineNo 行：content:// 地址包含空白字符，已跳过")
            }
            val rest = line.substring("content://".length)
            val cut = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            val authority = (if (cut < 0) rest else rest.substring(0, cut)).lowercase(Locale.ROOT)
            if (authority !in allowedContentAuthorities) {
                val shown = authority.ifEmpty { "缺少 authority" }
                return LocationCheck.Skip("第 $lineNo 行：content:// 来源不受信任（$shown），已跳过")
            }
            return LocationCheck.Ok(line)
        }
        if (SCHEME.containsMatchIn(line)) {
            val scheme = line.substringBefore(':').lowercase(Locale.ROOT)
            val message = when {
                scheme.length == 1 && scheme[0] in 'a'..'z' ->
                    "第 $lineNo 行：位置行不能以盘符或 URL 协议开头（$scheme:），已跳过"
                scheme == "content" -> "第 $lineNo 行：content:// 地址格式无效，已跳过"
                scheme == "file" -> "第 $lineNo 行：不支持 file:// 本地绝对路径，已跳过"
                scheme in NETWORK_SCHEMES -> "第 $lineNo 行：不支持网络串流地址（$scheme://），已跳过"
                else -> "第 $lineNo 行：不支持的位置协议（$scheme:），已跳过"
            }
            return LocationCheck.Skip(message)
        }
        if (line.startsWith("/") || line.startsWith("\\")) {
            return LocationCheck.Skip("第 $lineNo 行：位置行不能以 / 或盘符开头（仅支持相对路径），已跳过")
        }
        val segments = ArrayList<String>()
        for (part in line.replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> return LocationCheck.Skip("第 $lineNo 行：路径包含 .. 越界，已跳过")
                else -> segments.add(part)
            }
        }
        if (segments.isEmpty()) return LocationCheck.Skip("第 $lineNo 行：位置行为空，已跳过")
        val relative = segments.joinToString("/")
        return LocationCheck.Ok(if (base.isNullOrEmpty()) relative else "$base/$relative")
    }

    /** baseFolder 纯字符串规范化：保留大小写，'\' 与 ':' 视为 '/'，丢弃空段/"."/".." 段。 */
    private fun normalizeBaseFolder(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().replace('\\', '/').replace(':', '/')
            .split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
        return parts.joinToString("/").ifEmpty { null }
    }

    private fun isUnsafeLocationChar(c: Char): Boolean =
        c.isISOControl() || c in BIDI_AND_INVISIBLE || c in LINE_BREAKERS

    /**
     * 单行文本清洗：控制符/bidi 控制符/行分隔符替换为空格；portable 模式额外做 NFKC 归一化、
     * 折叠所有空白并截断到 [max] 码点（不拆代理对）；非 portable 模式仅 trim 并按 [max] 截断。
     */
    private fun cleanInline(raw: String, portable: Boolean, max: Int): String {
        if (raw.isEmpty()) return ""
        val source = if (portable) Normalizer.normalize(raw, Normalizer.Form.NFKC) else raw
        val sb = StringBuilder(source.length)
        for (c in source) {
            when {
                c.isISOControl() || c in BIDI_AND_INVISIBLE || c in LINE_BREAKERS || (portable && c.isWhitespace()) -> sb.append(' ')
                else -> sb.append(c)
            }
        }
        var s = sb.toString()
        if (portable) s = SPACE_RUN.replace(s, " ").trim() else s = s.trim()
        return cap(s, max)
    }

    private fun cap(s: String, max: Int): String {
        if (s.codePointCount(0, s.length) <= max) return s
        val end = s.offsetByCodePoints(0, max)
        return s.substring(0, end).trimEnd()
    }

    private fun utf8SizeExceeds(text: String, limit: Int): Boolean {
        var total = 0L
        var i = 0
        while (i < text.length) {
            val c = text[i]
            total += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    i++
                    4
                }
                else -> 3
            }
            if (total > limit) return true
            i++
        }
        return false
    }
}
