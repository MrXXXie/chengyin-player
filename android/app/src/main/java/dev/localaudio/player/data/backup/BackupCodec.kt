package dev.localaudio.player.data.backup

import dev.localaudio.player.data.store.Json
import dev.localaudio.player.data.store.JsonParseException
import dev.localaudio.player.data.store.JsonValue
import dev.localaudio.player.data.store.field
import dev.localaudio.player.data.store.jsonLongs
import dev.localaudio.player.data.store.jsonObject
import dev.localaudio.player.data.store.jsonValue
import kotlin.math.floor

/**
 * 版本化备份 JSON 的编解码器。
 *
 * 编码结构：
 * ```json
 * {
 *   "format": "chengyin-backup",
 *   "formatVersion": 1,
 *   "appVersion": "1.5.0",
 *   "createdAt": 0,
 *   "payload": {
 *     "playlists": [ { "name": "歌单", "items": [1, 2] } ],
 *     "corrections": [ { "trackId": 1, "title": "...", ... } ],
 *     "relinkMapping": { "旧ID": "新ID" }
 *   }
 * }
 * ```
 *
 * 解码原则：
 *  - 整包级问题（超 8MB、非 JSON、根非对象、format/formatVersion 不匹配、缺少 payload）直接 Invalid；
 *  - 条目/字段级问题（非法名称、非法 ID、非法字段值、超限数量）跳过并写入 warnings，不让整包失败；
 *  - 只按白名单读取字段，未知字段（例如旧版混入的 coverFile）一律忽略；
 *  - ID 以 JSON 数字保存（沿用 data/store/Json.kt 的数值模型）；解码校验为 >0 且 <= Long.MAX 的整数。
 */
object BackupCodec {
    private const val MAX_WARNINGS = 200

    fun encode(doc: BackupDocument): String {
        val playlists = JsonValue.Arr(doc.playlists.map { playlist ->
            jsonObject(
                "name" to jsonValue(playlist.name),
                "items" to jsonLongs(playlist.ids),
            )
        })
        val corrections = JsonValue.Arr(doc.corrections.map { c ->
            jsonObject(
                "trackId" to JsonValue.Num(c.trackId.toDouble()),
                "title" to jsonValue(c.title),
                "artist" to jsonValue(c.artist),
                "album" to jsonValue(c.album),
                "albumArtist" to jsonValue(c.albumArtist),
                "coverUrl" to jsonValue(c.coverUrl),
                "lyricsPlain" to jsonValue(c.lyricsPlain),
                "lyricsSynced" to jsonValue(c.lyricsSynced),
                "lyricsSource" to jsonValue(c.lyricsSource),
                "source" to jsonValue(c.source),
                "confidence" to jsonValue(c.confidence),
                "updatedAt" to jsonValue(c.updatedAt),
            )
        })
        val payload = jsonObject(
            "playlists" to playlists,
            "corrections" to corrections,
            "relinkMapping" to encodeRelinkMapping(doc.relinkMapping),
        )
        return Json.stringify(
            jsonObject(
                "format" to jsonValue(doc.format),
                "formatVersion" to jsonValue(doc.version),
                "appVersion" to jsonValue(doc.appVersion),
                "createdAt" to jsonValue(doc.createdAt),
                "payload" to payload,
            )
        )
    }

    fun decode(text: String): BackupDecodeResult {
        if (text.length > MAX_TEXT) {
            return BackupDecodeResult.Invalid("备份文本超过 8 MB 上限，无法恢复")
        }
        if (text.toByteArray(Charsets.UTF_8).size > MAX_TEXT) {
            return BackupDecodeResult.Invalid("备份文本超过 8 MB 上限，无法恢复")
        }
        val rootValue = try {
            Json.parse(text, maxDepth = 24, maxChars = MAX_TEXT)
        } catch (e: JsonParseException) {
            return BackupDecodeResult.Invalid("备份内容不是有效的 JSON：${e.message ?: "解析失败"}")
        } catch (e: IllegalArgumentException) {
            return BackupDecodeResult.Invalid("备份内容不是有效的 JSON：${e.message ?: "解析失败"}")
        } catch (_: StackOverflowError) {
            return BackupDecodeResult.Invalid("备份内容嵌套过深，无法读取")
        }
        val root = rootValue as? JsonValue.Obj
            ?: return BackupDecodeResult.Invalid("备份根节点必须是对象")
        if ((root.field("format") as? JsonValue.Str)?.value != BACKUP_FORMAT) {
            return BackupDecodeResult.Invalid("备份格式不匹配：不是澄音备份文件")
        }
        val versionField = root.field("formatVersion") as? JsonValue.Num
            ?: return BackupDecodeResult.Invalid("缺少或非法的 formatVersion")
        val versionDouble = versionField.value
        if (!versionDouble.isFinite() || versionDouble != floor(versionDouble)) {
            return BackupDecodeResult.Invalid("缺少或非法的 formatVersion")
        }
        if (versionDouble > BACKUP_VERSION.toDouble()) {
            return BackupDecodeResult.Invalid(
                "该备份由更新版本生成（formatVersion=${numberText(versionDouble)}，当前仅支持版本 $BACKUP_VERSION），请先升级澄音后再恢复"
            )
        }
        if (versionDouble != BACKUP_VERSION.toDouble()) {
            return BackupDecodeResult.Invalid("不支持的备份版本：${numberText(versionDouble)}")
        }
        val payload = root.field("payload") as? JsonValue.Obj
            ?: return BackupDecodeResult.Invalid("备份格式不完整：缺少 payload 对象")

        val warnings = Warnings()
        val playlists = decodePlaylists(payload, warnings)
        val corrections = decodeCorrections(payload, warnings)
        val relinkMapping = decodeRelinkMapping(payload, warnings)
        val createdAt = decodeTimestamp(root, "createdAt", "备份信息", warnings)
        val appVersion = (root.field("appVersion") as? JsonValue.Str)?.value
            ?.let { BackupSanitize.stripControls(it).trim() }
            ?.let { BackupSanitize.cut(it, 64) }
            ?.takeIf { it.isNotEmpty() }
            ?: "1.5.0"

        return BackupDecodeResult.Ok(
            backup = BackupDocument(
                format = BACKUP_FORMAT,
                version = BACKUP_VERSION,
                appVersion = appVersion,
                createdAt = createdAt,
                playlists = playlists,
                corrections = corrections,
                relinkMapping = relinkMapping,
            ),
            warnings = warnings.toList(),
        )
    }

    private fun encodeRelinkMapping(mapping: Map<Long, Long>): JsonValue.Obj {
        val fields = LinkedHashMap<String, JsonValue>()
        for (key in mapping.keys.sorted()) {
            fields[key.toString()] = jsonValue(mapping.getValue(key).toString())
        }
        return JsonValue.Obj(fields)
    }

    private fun decodePlaylists(payload: JsonValue.Obj, warnings: Warnings): List<PlaylistBackup> {
        val raw = payload.field("playlists")
        if (raw == null || raw is JsonValue.Null) return emptyList()
        if (raw !is JsonValue.Arr) {
            warnings.add("playlists 不是数组，已忽略")
            return emptyList()
        }
        val items = raw.items
        if (items.size > MAX_PLAYLISTS) {
            warnings.add("歌单数量超过上限 $MAX_PLAYLISTS，仅处理前 $MAX_PLAYLISTS 条")
        }
        val count = minOf(items.size, MAX_PLAYLISTS)
        val out = ArrayList<PlaylistBackup>()
        val seenNames = HashSet<String>()
        for (index in 0 until count) {
            val obj = items[index] as? JsonValue.Obj
            if (obj == null) {
                warnings.add("第 ${index + 1} 个歌单不是对象，已跳过")
                continue
            }
            val nameRaw = (obj.field("name") as? JsonValue.Str)?.value
            val name = nameRaw?.let { BackupSanitize.normalizePlaylistName(it) }
            if (name == null) {
                warnings.add("第 ${index + 1} 个歌单缺少有效名称，已跳过")
                continue
            }
            if (!seenNames.add(name.lowercase())) {
                warnings.add("歌单名重复（不区分大小写）：「$name」，第二条已跳过")
                continue
            }
            out += PlaylistBackup(name = name, ids = decodePlaylistIds(obj, name, warnings))
        }
        return out
    }

    private fun decodePlaylistIds(obj: JsonValue.Obj, name: String, warnings: Warnings): List<Long> {
        val raw = obj.field("items")
        if (raw == null || raw is JsonValue.Null) return emptyList()
        if (raw !is JsonValue.Arr) {
            warnings.add("歌单「$name」的 items 不是数组，已忽略")
            return emptyList()
        }
        val items = raw.items
        if (items.size > MAX_ENTRIES_PER_PLAYLIST) {
            warnings.add("歌单「$name」条目数超过上限 $MAX_ENTRIES_PER_PLAYLIST，仅处理前 $MAX_ENTRIES_PER_PLAYLIST 条")
        }
        val count = minOf(items.size, MAX_ENTRIES_PER_PLAYLIST)
        val out = ArrayList<Long>(count)
        val seen = HashSet<Long>(count)
        var invalid = 0
        var duplicate = 0
        for (index in 0 until count) {
            val id = strictPositiveLong(items[index])
            if (id == null) {
                invalid++
                continue
            }
            if (!seen.add(id)) {
                duplicate++
                continue
            }
            out += id
        }
        if (invalid > 0) warnings.add("歌单「$name」跳过 $invalid 条非法曲目 ID（必须为大于 0 的整数）")
        if (duplicate > 0) warnings.add("歌单「$name」去除 $duplicate 条重复曲目")
        return out
    }

    private fun decodeCorrections(payload: JsonValue.Obj, warnings: Warnings): List<CorrectionBackup> {
        val raw = payload.field("corrections")
        if (raw == null || raw is JsonValue.Null) return emptyList()
        if (raw !is JsonValue.Arr) {
            warnings.add("corrections 不是数组，已忽略")
            return emptyList()
        }
        val items = raw.items
        if (items.size > MAX_CORRECTIONS) {
            warnings.add("人工校正数量超过上限 $MAX_CORRECTIONS，仅处理前 $MAX_CORRECTIONS 条")
        }
        val count = minOf(items.size, MAX_CORRECTIONS)
        val out = ArrayList<CorrectionBackup>(count)
        for (index in 0 until count) {
            val obj = items[index] as? JsonValue.Obj
            if (obj == null) {
                warnings.add("第 ${index + 1} 条校正不是对象，已跳过")
                continue
            }
            val trackId = strictPositiveLong(obj.field("trackId"))
            if (trackId == null) {
                warnings.add("第 ${index + 1} 条校正缺少合法 trackId（必须为大于 0 的整数），已跳过")
                continue
            }
            val context = "校正 trackId=$trackId"
            out += CorrectionBackup(
                trackId = trackId,
                title = decodeMetadata(obj, "title", "标题", context, warnings),
                artist = decodeMetadata(obj, "artist", "歌手", context, warnings),
                album = decodeMetadata(obj, "album", "专辑", context, warnings),
                albumArtist = decodeMetadata(obj, "albumArtist", "专辑艺人", context, warnings),
                coverUrl = decodeCoverUrl(obj, context, warnings),
                lyricsPlain = decodeLyrics(obj, "lyricsPlain", "歌词原文", context, warnings),
                lyricsSynced = decodeLyrics(obj, "lyricsSynced", "同步歌词", context, warnings),
                lyricsSource = decodeSource(obj, "lyricsSource", "歌词来源", context, warnings),
                source = decodeSource(obj, "source", "来源标记", context, warnings),
                confidence = decodeConfidence(obj, context, warnings),
                updatedAt = decodeTimestamp(obj, "updatedAt", context, warnings),
            )
        }
        return out
    }

    private fun decodeMetadata(
        obj: JsonValue.Obj,
        key: String,
        label: String,
        context: String,
        warnings: Warnings,
    ): String {
        val value = obj.field(key)
        if (value == null || value is JsonValue.Null) return ""
        if (value !is JsonValue.Str) {
            warnings.add("$context 的「$label」字段类型非法，已跳过")
            return ""
        }
        val cleaned = BackupSanitize.cleanMetadata(value.value)
        if (cleaned == null) {
            warnings.add("$context 的「$label」字段含不支持字符或超长，已跳过")
            return ""
        }
        return cleaned
    }

    private fun decodeCoverUrl(obj: JsonValue.Obj, context: String, warnings: Warnings): String {
        val value = obj.field("coverUrl")
        if (value == null || value is JsonValue.Null) return ""
        if (value !is JsonValue.Str) {
            warnings.add("$context 的「封面」URL 类型非法，已跳过")
            return ""
        }
        val cleaned = BackupSanitize.cleanCoverUrl(value.value)
        if (cleaned == null) {
            warnings.add("$context 的「封面」URL 非法（仅支持 https://、无空白/控制符、不含 userinfo、最长 2048 字符），已跳过")
            return ""
        }
        return cleaned
    }

    private fun decodeLyrics(
        obj: JsonValue.Obj,
        key: String,
        label: String,
        context: String,
        warnings: Warnings,
    ): String {
        val value = obj.field(key)
        if (value == null || value is JsonValue.Null) return ""
        if (value !is JsonValue.Str) {
            warnings.add("$context 的「$label」字段类型非法，已跳过")
            return ""
        }
        if (value.value.length > BackupSanitize.MAX_LYRICS) {
            warnings.add("$context 的「$label」超过 65536 字符，已截断")
        }
        return dev.localaudio.player.data.MatchRules.cleanLyrics(value.value, BackupSanitize.MAX_LYRICS)
    }

    private fun decodeSource(
        obj: JsonValue.Obj,
        key: String,
        label: String,
        context: String,
        warnings: Warnings,
    ): String {
        val value = obj.field(key)
        if (value == null || value is JsonValue.Null) return ""
        if (value !is JsonValue.Str) {
            warnings.add("$context 的「$label」字段类型非法，已跳过")
            return ""
        }
        val cleaned = BackupSanitize.cleanSource(value.value)
        if (cleaned == null) {
            warnings.add("$context 的「$label」超过 512 字符，已跳过")
            return ""
        }
        return cleaned
    }

    private fun decodeConfidence(obj: JsonValue.Obj, context: String, warnings: Warnings): Int {
        val value = obj.field("confidence")
        if (value == null || value is JsonValue.Null) return 0
        if (value !is JsonValue.Num || !value.value.isFinite()) {
            warnings.add("$context 的 confidence 类型非法，已设为 0")
            return 0
        }
        return value.value.toInt().coerceIn(0, 100)
    }

    private fun decodeTimestamp(
        obj: JsonValue.Obj,
        key: String,
        context: String,
        warnings: Warnings,
    ): Long {
        val value = obj.field(key)
        if (value == null || value is JsonValue.Null) return 0L
        if (value !is JsonValue.Num || !value.value.isFinite()) {
            warnings.add("$context 的 $key 类型非法，已设为 0")
            return 0L
        }
        return value.value.toLong().coerceAtLeast(0L)
    }

    private fun decodeRelinkMapping(payload: JsonValue.Obj, warnings: Warnings): Map<Long, Long> {
        val raw = payload.field("relinkMapping")
        if (raw == null || raw is JsonValue.Null) return emptyMap()
        val out = LinkedHashMap<Long, Long>()
        var invalid = 0
        fun put(old: Long?, new: Long?) {
            if (old == null || new == null) {
                invalid++
                return
            }
            val previous = out[old]
            if (previous != null) {
                if (previous != new) warnings.add("relinkMapping 旧 ID $old 出现多次，保留首次映射")
                return
            }
            out[old] = new
        }
        when (raw) {
            is JsonValue.Obj -> {
                for ((key, value) in raw.fields) {
                    put(digitsToPositiveLong(key), parseIdValue(value))
                }
            }
            is JsonValue.Arr -> {
                for (item in raw.items) {
                    val obj = item as? JsonValue.Obj
                    put(
                        old = obj?.field("old")?.let { parseIdValue(it) },
                        new = obj?.field("new")?.let { parseIdValue(it) },
                    )
                }
            }
            else -> {
                warnings.add("relinkMapping 类型非法，已忽略")
                return emptyMap()
            }
        }
        if (invalid > 0) warnings.add("relinkMapping 有 $invalid 条映射非法（old/new 必须为大于 0 的整数），已跳过")
        return out
    }

    private fun digitsToPositiveLong(text: String): Long? {
        if (text.isEmpty() || text.any { it < '0' || it > '9' }) return null
        return text.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun parseIdValue(value: JsonValue?): Long? = when (value) {
        is JsonValue.Num -> strictPositiveLong(value)
        is JsonValue.Str -> digitsToPositiveLong(value.value)
        else -> null
    }

    private fun strictPositiveLong(value: JsonValue?): Long? {
        val number = (value as? JsonValue.Num)?.value ?: return null
        if (!number.isFinite() || number <= 0.0) return null
        if (number > Long.MAX_VALUE.toDouble()) return null
        if (number != floor(number)) return null
        return number.toLong()
    }

    private fun numberText(value: Double): String =
        if (value == floor(value) && kotlin.math.abs(value) < 1.0e15) value.toLong().toString() else value.toString()

    private class Warnings(private val limit: Int = MAX_WARNINGS) {
        private val items = ArrayList<String>()
        private var suppressed = 0

        fun add(message: String) {
            if (items.size < limit) items.add(message) else suppressed++
        }

        fun toList(): List<String> =
            if (suppressed > 0) items + "另有 $suppressed 条警告未逐条列出" else items.toList()
    }
}
