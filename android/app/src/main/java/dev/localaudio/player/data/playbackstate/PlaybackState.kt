package dev.localaudio.player.data.playbackstate

import dev.localaudio.player.data.store.Json
import dev.localaudio.player.data.store.JsonValue
import dev.localaudio.player.data.store.jsonLongs
import dev.localaudio.player.data.store.jsonObject
import dev.localaudio.player.data.store.jsonValue

/**
 * 播放队列里的一首曲目快照。uri/title/artist/album 只作展示与兜底，恢复播放时应优先
 * 使用曲库当前解析出的 [PlaybackQueueItem]（见 [PlaybackRestorePlanner]）。
 */
data class PlaybackQueueItem(
    val id: Long,
    val uri: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
)

/** 播放来源：本地系统曲库或 USB 存储。字符串解析不区分大小写，未知值回退 SYSTEM。 */
enum class PlaybackSource {
    SYSTEM,
    USB;

    companion object {
        fun parse(text: String?): PlaybackSource = when (text?.trim()?.uppercase()) {
            "USB" -> USB
            else -> SYSTEM
        }
    }
}

/** 播放模式的持久化字符串集合；未知值一律回退 ORDER。 */
object PlaybackModes {
    const val ORDER = "ORDER"
    const val ALL = "ALL"
    const val ONE = "ONE"
    const val SHUFFLE = "SHUFFLE"
    val VALID: Set<String> = setOf(ORDER, ALL, ONE, SHUFFLE)

    /** 大小写不敏感地解析模式，返回规范大写字符串；未知/空值返回 ORDER。 */
    fun normalize(text: String?): String {
        val candidate = text?.trim()?.uppercase() ?: return ORDER
        return if (candidate in VALID) candidate else ORDER
    }

    fun isValid(text: String?): Boolean = text?.trim()?.uppercase() in VALID
}

/** 一份可持久化的播放记忆：队列、当前项、进度、模式与随机播放历史。 */
data class PlaybackMemo(
    val version: Int = 1,
    val source: PlaybackSource = PlaybackSource.SYSTEM,
    val queue: List<PlaybackQueueItem> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val mode: String = "ORDER",
    val shuffleHistory: List<Long> = emptyList(),
    val shuffleUpcoming: List<Long> = emptyList(),
    val wasPlaying: Boolean = false,
    val updatedAt: Long = 0L,
)

/**
 * 播放记忆的 JSON 编解码与清洗。
 *
 * 解码对损坏文本 fail-closed（返回 null）；对结构正确但取值越界/未知的数据做钳制与回退：
 * - queue 上限 [MAX_QUEUE]，history/upcoming 上限 [MAX_HISTORY]/[MAX_UPCOMING]；空队列也保留，
 *   是否可恢复由 [PlaybackRestorePlanner] 判断。
 * - 队列中重复 id 仅保留首次出现，顺序保持不变。
 * - index 钳到合法范围；positionMs 钳到 [0, durationMs]，且 durationMs > 0 时若
 *   positionMs >= durationMs - [END_GUARD_MS] 则归零，避免从曲目结尾恢复。
 * - history 去重（保留最近一次出现，即靠后的位置）后截取最近 [MAX_HISTORY] 项；
 *   upcoming 去重（保留首次出现）后截取前 [MAX_UPCOMING] 项。
 * - 未知 source -> SYSTEM；未知 mode -> ORDER；未知字段忽略。
 */
object PlaybackStateCodec {
    const val MAX_QUEUE = 20_000
    const val MAX_HISTORY = 5_000
    const val MAX_UPCOMING = 5_000
    const val END_GUARD_MS = 1_500L
    const val MAX_CHARS = 16 * 1024 * 1024

    private const val MAX_SAFE_DOUBLE = 9.007199254740992E15

    /** 编码前先清洗，保证落盘内容始终满足不变量。 */
    fun encode(memo: PlaybackMemo): String {
        val safe = sanitize(memo)
        val root = jsonObject(
            "version" to jsonValue(safe.version),
            "source" to jsonValue(safe.source.name),
            "queue" to JsonValue.Arr(safe.queue.map { encodeItem(it) }),
            "index" to jsonValue(safe.index),
            "positionMs" to jsonValue(safe.positionMs),
            "durationMs" to jsonValue(safe.durationMs),
            "mode" to jsonValue(safe.mode),
            "shuffleHistory" to jsonLongs(safe.shuffleHistory),
            "shuffleUpcoming" to jsonLongs(safe.shuffleUpcoming),
            "wasPlaying" to jsonValue(safe.wasPlaying),
            "updatedAt" to jsonValue(safe.updatedAt),
        )
        return Json.stringify(root)
    }

    /** 损坏/非对象/超长文本返回 null；有效对象清洗后返回。 */
    fun decode(text: String): PlaybackMemo? {
        if (text.length > MAX_CHARS) return null
        val root = Json.parseOrNull(text, Json.DEFAULT_MAX_DEPTH, MAX_CHARS) as? JsonValue.Obj
            ?: return null
        val queueValues = (root.fields["queue"] as? JsonValue.Arr)?.items
        val queue = ArrayList<PlaybackQueueItem>()
        if (queueValues != null) {
            for (value in queueValues) {
                val obj = value as? JsonValue.Obj ?: continue
                val id = obj.fields["id"].strictLong() ?: continue
                queue.add(
                    PlaybackQueueItem(
                        id = id,
                        uri = (obj.fields["uri"] as? JsonValue.Str)?.value ?: "",
                        title = (obj.fields["title"] as? JsonValue.Str)?.value ?: "",
                        artist = (obj.fields["artist"] as? JsonValue.Str)?.value ?: "",
                        album = (obj.fields["album"] as? JsonValue.Str)?.value ?: "",
                        durationMs = (obj.fields["durationMs"].strictLong() ?: 0L).coerceAtLeast(0L),
                    ),
                )
            }
        }
        val history = ((root.fields["shuffleHistory"] as? JsonValue.Arr)?.items ?: emptyList())
            .mapNotNull { it.strictLong() }
        val upcoming = ((root.fields["shuffleUpcoming"] as? JsonValue.Arr)?.items ?: emptyList())
            .mapNotNull { it.strictLong() }
        val versionLong = root.fields["version"].strictLong()
        val version = if (versionLong == null || versionLong < 1L || versionLong > Int.MAX_VALUE.toLong()) {
            1
        } else {
            versionLong.toInt()
        }
        val indexLong = root.fields["index"].strictLong()
        val index = when {
            indexLong == null -> 0
            indexLong > Int.MAX_VALUE.toLong() -> Int.MAX_VALUE
            indexLong < Int.MIN_VALUE.toLong() -> Int.MIN_VALUE
            else -> indexLong.toInt()
        }
        val parsed = PlaybackMemo(
            version = version,
            source = PlaybackSource.parse((root.fields["source"] as? JsonValue.Str)?.value),
            queue = queue,
            index = index,
            positionMs = root.fields["positionMs"].strictLong() ?: 0L,
            durationMs = root.fields["durationMs"].strictLong() ?: 0L,
            mode = PlaybackModes.normalize((root.fields["mode"] as? JsonValue.Str)?.value),
            shuffleHistory = history,
            shuffleUpcoming = upcoming,
            wasPlaying = (root.fields["wasPlaying"] as? JsonValue.Bool)?.value ?: false,
            updatedAt = root.fields["updatedAt"].strictLong() ?: 0L,
        )
        return sanitize(parsed)
    }

    /**
     * 清洗一份播放记忆。
     *
     * @param knownIds 给定且非 null 时，队列中不在集合内的曲目会被移除，但保留其余项的顺序。
     *   当前曲目仍存在（哪怕它因重复项被去重而在新队列里换了位置）时保留进度；当前曲目失效时
     *   回退到原队列里距离当前位最近的可解析项（距离相同优先后一项，与 TrackQueue 前进语义一致），
     *   并把进度归零。
     */
    fun sanitize(memo: PlaybackMemo, knownIds: Set<Long>? = null): PlaybackMemo {
        val sourceQueue = memo.queue.take(MAX_QUEUE)
        val queue = ArrayList<PlaybackQueueItem>(sourceQueue.size)
        val keptOldPositions = ArrayList<Int>(sourceQueue.size)
        val keptIndexById = HashMap<Long, Int>(sourceQueue.size * 2)
        for ((oldPos, item) in sourceQueue.withIndex()) {
            if (item.id in keptIndexById) continue
            if (knownIds != null && item.id !in knownIds) continue
            keptIndexById[item.id] = queue.size
            queue.add(item.copy(durationMs = item.durationMs.coerceAtLeast(0L)))
            keptOldPositions.add(oldPos)
        }

        val oldSize = sourceQueue.size
        val oldIndex = if (oldSize == 0) 0 else memo.index.coerceIn(0, oldSize - 1)
        var newIndex = 0
        var currentKept = false
        if (queue.isNotEmpty()) {
            val currentId = sourceQueue[oldIndex].id
            val mapped = keptIndexById[currentId]
            if (mapped != null) {
                newIndex = mapped
                currentKept = true
            } else {
                var bestPos = 0
                var bestDistance = Long.MAX_VALUE
                for (i in keptOldPositions.indices) {
                    val oldPos = keptOldPositions[i]
                    val distance = kotlin.math.abs(oldPos.toLong() - oldIndex.toLong())
                    if (distance < bestDistance ||
                        (distance == bestDistance && oldPos > keptOldPositions[bestPos])
                    ) {
                        bestDistance = distance
                        bestPos = i
                    }
                }
                newIndex = bestPos
            }
        }

        val durationMs = memo.durationMs.coerceAtLeast(0L)
        var positionMs = if (currentKept) memo.positionMs.coerceAtLeast(0L) else 0L
        if (positionMs > durationMs) positionMs = durationMs
        if (durationMs > 0L && positionMs >= durationMs - END_GUARD_MS) positionMs = 0L

        val history = sanitizeIds(memo.shuffleHistory, MAX_HISTORY, keepLast = true)
        val upcoming = sanitizeIds(memo.shuffleUpcoming, MAX_UPCOMING, keepLast = false)
        return memo.copy(
            version = if (memo.version < 1) 1 else memo.version,
            queue = queue,
            index = newIndex,
            positionMs = positionMs,
            durationMs = durationMs,
            mode = PlaybackModes.normalize(memo.mode),
            shuffleHistory = history,
            shuffleUpcoming = upcoming,
            updatedAt = memo.updatedAt.coerceAtLeast(0L),
        )
    }

    private fun sanitizeIds(ids: List<Long>, limit: Int, keepLast: Boolean): List<Long> {
        if (ids.isEmpty() || limit <= 0) return emptyList()
        val seen = HashSet<Long>()
        return if (keepLast) {
            val reversed = ArrayList<Long>(minOf(ids.size, limit))
            for (i in ids.lastIndex downTo 0) {
                val id = ids[i]
                if (seen.add(id)) {
                    reversed.add(id)
                    if (reversed.size >= limit) break
                }
            }
            reversed.reverse()
            reversed
        } else {
            val out = ArrayList<Long>(minOf(ids.size, limit))
            for (id in ids) {
                if (out.size >= limit) break
                if (seen.add(id)) out.add(id)
            }
            out
        }
    }

    private fun encodeItem(item: PlaybackQueueItem): JsonValue.Obj = jsonObject(
        "id" to jsonValue(item.id),
        "uri" to jsonValue(item.uri),
        "title" to jsonValue(item.title),
        "artist" to jsonValue(item.artist),
        "album" to jsonValue(item.album),
        "durationMs" to jsonValue(item.durationMs.coerceAtLeast(0L)),
    )

    /**
     * JSON 数字在底层是 Double：只有有限、为整数且在 2^53 安全范围内的值才接受为 Long，
     * 其余返回 null（由调用方回退默认值或丢弃该条目）。
     */
    private fun JsonValue?.strictLong(): Long? {
        val number = (this as? JsonValue.Num)?.value ?: return null
        if (!number.isFinite()) return null
        if (number != kotlin.math.floor(number)) return null
        if (number > MAX_SAFE_DOUBLE || number < -MAX_SAFE_DOUBLE) return null
        return number.toLong()
    }
}
