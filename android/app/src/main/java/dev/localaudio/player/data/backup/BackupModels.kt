package dev.localaudio.player.data.backup

import dev.localaudio.player.data.MatchRules

/**
 * 澄音本地备份格式常量。
 *
 * 备份只包含两类用户数据：
 *  - 本地歌单（SharedPreferences "playlists" 中的「名称 -> id 列表」，含系统「收藏」歌单）；
 *  - 人工校正资料（Room "corrections" 表对应的 TrackEnrichment 中可移植字段）。
 *
 * 明确不备份、不恢复：外观/主题、网络端点、任何封面绝对路径（coverFile）、
 * 音频文件本机路径、播放队列等。恢复只写白名单字段，绝不删除本地数据。
 */
const val BACKUP_FORMAT = "chengyin-backup"
const val BACKUP_VERSION = 1
const val MAX_PLAYLISTS = 500
const val MAX_ENTRIES_PER_PLAYLIST = 20000
const val MAX_CORRECTIONS = 100000
const val MAX_TEXT = 8 * 1024 * 1024

/** 一个歌单的备份内容。name 为规范化后的显示名；ids 按顺序保存、不含非法引用。 */
data class PlaylistBackup(val name: String, val ids: List<Long>)

/**
 * 一条人工校正资料的备份内容（白名单字段）。
 *
 * 故意不包含 coverFile：封面在本机的绝对路径不可移植，也不允许从备份恢复。
 */
data class CorrectionBackup(
    val trackId: Long,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val coverUrl: String = "",
    val lyricsPlain: String = "",
    val lyricsSynced: String = "",
    val lyricsSource: String = "",
    val source: String = "",
    val confidence: Int = 0,
    val updatedAt: Long = 0L,
)

/** 一份完整备份的文档模型。relinkMapping 为旧曲目 ID -> 新曲目 ID 的人工重关联映射。 */
data class BackupDocument(
    val format: String = BACKUP_FORMAT,
    val version: Int = BACKUP_VERSION,
    val appVersion: String = "1.5.0",
    val createdAt: Long = 0L,
    val playlists: List<PlaylistBackup> = emptyList(),
    val corrections: List<CorrectionBackup> = emptyList(),
    val relinkMapping: Map<Long, Long> = emptyMap(),
)

/** 解码结果：Ok 携带清洗后的文档与逐项警告；Invalid 表示整包不可用（结构/版本/大小不符）。 */
sealed interface BackupDecodeResult {
    data class Ok(val backup: BackupDocument, val warnings: List<String>) : BackupDecodeResult
    data class Invalid(val message: String) : BackupDecodeResult
}

/**
 * 备份字段的共用清洗/规范化工具（BackupCodec 与 BackupMerger 共用，保证编码、解码、
 * 合并三处规则一致）。全部为纯 Kotlin，不依赖 Android。
 */
internal object BackupSanitize {
    const val MAX_NAME = 48
    const val MAX_SOURCE = 512
    const val MAX_LYRICS = 65536
    const val MAX_METADATA = 180
    const val MAX_COVER_URL = 2048
    /** 重组 source 时单个字段来源标签的上限，保证 "字段|标题=..|歌手=..|专辑=..|封面=..|专辑艺人=.." 总长不超过 512。 */
    const val MAX_ORIGIN_PART = 96

    private val BIDI = setOf(
        '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
        '\u2066', '\u2067', '\u2068', '\u2069',
        '\u200E', '\u200F', '\u061C'
    )

    /** 去除 ISO 控制字符与双向控制符；换行、制表也属于控制符，会被移除。 */
    fun stripControls(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            if (!ch.isISOControl() && ch !in BIDI) append(ch)
        }
    }

    /** 截断到 [max] 个 Char，不拆开代理对。 */
    fun cut(raw: String, max: Int): String {
        if (raw.length <= max) return raw
        var end = max
        if (end > 0 && Character.isHighSurrogate(raw[end - 1])) end--
        return raw.substring(0, end)
    }

    /**
     * 歌单名规范化：去控制符 -> trim -> 截断到 48 字符（不拆代理对）。
     * 返回 null 表示规范化后为空，调用方应跳过该项。系统歌单「收藏」按原样允许。
     */
    fun normalizePlaylistName(raw: String): String? {
        val trimmed = stripControls(raw).trim()
        if (trimmed.isEmpty()) return null
        val cut = cut(trimmed, MAX_NAME).trim()
        return cut.ifEmpty { null }
    }

    /**
     * 封面地址清洗：空串返回 ""；否则只允许 https:// 前缀、无空白/控制符、无 userinfo（authority 不含 @）、
     * 主机非空、总长 <= 2048。不合法返回 null（fail-closed，调用方跳过该字段）。
     */
    fun cleanCoverUrl(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.length > MAX_COVER_URL) return null
        if (!s.startsWith("https://")) return null
        if (s.any { it.isWhitespace() || it.isISOControl() || it in BIDI }) return null
        val rest = s.substring("https://".length)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return null
        if (authority.contains('@')) return null
        val host = authority.substringBefore(':')
        if (host.isEmpty()) return null
        return s
    }

    /** 来源标记（source / lyricsSource）：去控制符 -> trim；超过 512 返回 null。保留 `字段|...` 中的中文与 | =。 */
    fun cleanSource(raw: String): String? {
        val cleaned = stripControls(raw).trim()
        if (cleaned.length > MAX_SOURCE) return null
        return cleaned
    }

    /** 与 TrackEnrichment.origin 相同的解析规则，用于备份侧的 source 字段。 */
    fun originOf(source: String, field: String): String {
        if (!source.startsWith("字段|")) return source
        return source.split('|').firstOrNull { it.startsWith("$field=") }?.substringAfter('=').orEmpty()
    }

    /**
     * 合并后用 origins 的结构重组 source（标题/歌手/专辑/封面/专辑艺人）。
     * 每个来源标签去控制符、去 '|'（防止破坏字段分隔）、截断到 96 字符，保证总长 <= 512。
     */
    fun rebuildSource(title: String, artist: String, album: String, cover: String, albumArtist: String): String {
        fun part(value: String): String = cut(stripControls(value).trim().replace('|', ' '), MAX_ORIGIN_PART)
        val rebuilt = "字段|标题=${part(title)}|歌手=${part(artist)}|专辑=${part(album)}|封面=${part(cover)}|专辑艺人=${part(albumArtist)}"
        return cut(rebuilt, MAX_SOURCE)
    }

    /** 元数据字段清洗：空白视为缺失（返回 ""）；非法返回 null（调用方跳过该字段）。 */
    fun cleanMetadata(raw: String): String? = MatchRules.cleanOptionalField(raw, MAX_METADATA)
}
