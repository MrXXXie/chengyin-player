package dev.localaudio.player.data.playbackstate

/**
 * 随机播放历史的纯函数工具。所有 history 列表约定为“旧 -> 新”，末尾是最近播放的 id。
 */
object ShuffleMemory {

    /**
     * 记录一次播放：把 [playedId] 移到 history 末尾并整体去重（每个 id 只保留最后一次出现），
     * 最后只保留最近 [limit] 项。limit <= 0 时返回空列表。
     */
    fun record(history: List<Long>, playedId: Long, limit: Int = 2000): List<Long> {
        if (limit <= 0) return emptyList()
        val seen = HashSet<Long>()
        val ordered = ArrayList<Long>(minOf(history.size + 1, limit))
        // 从末尾向前扫描，保留每个 id 最近一次出现的位置。
        for (i in history.lastIndex downTo 0) {
            val id = history[i]
            if (seen.add(id)) ordered.add(id)
        }
        ordered.reverse()
        if (seen.contains(playedId)) ordered.remove(playedId)
        ordered.add(playedId)
        return if (ordered.size <= limit) {
            ordered
        } else {
            ArrayList(ordered.subList(ordered.size - limit, ordered.size))
        }
    }

    /**
     * 给出候选播放顺序：返回 [candidates] 中尚未在 [history] 出现过的 id，保持候选顺序，
     * 候选内部去重（保留首次出现），最多 [limit] 项。
     *
     * 若所有候选都已在历史中出现，则返回空列表（不做 least-recent 重排，由调用方决定是否
     * 重新洗牌）；history 中的未知/已删除 id 不参与计算。limit <= 0 或候选为空返回空列表。
     */
    fun upcoming(history: List<Long>, candidates: List<Long>, limit: Int = 2000): List<Long> {
        if (limit <= 0 || candidates.isEmpty()) return emptyList()
        val seen = HashSet<Long>(history.size * 2)
        for (id in history) seen.add(id)
        val out = ArrayList<Long>(minOf(candidates.size, limit))
        for (id in candidates) {
            if (out.size >= limit) break
            if (seen.add(id)) out.add(id)
        }
        return out
    }

    /**
     * 返回 [id] 在 [history] 中的下标（按 0 开始，旧 -> 新）；重复出现时取最后一次出现的下标，
     * 与 [record] 的去重口径一致；未出现返回 -1。
     */
    fun orderIndex(history: List<Long>, id: Long): Int = history.lastIndexOf(id)
}
