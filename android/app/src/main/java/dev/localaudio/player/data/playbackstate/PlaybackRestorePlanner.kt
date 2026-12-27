package dev.localaudio.player.data.playbackstate

/**
 * 把播放记忆规划成一次可恢复的播放队列。纯数据计算：不调用任何播放 API，
 * 由调用方（主理人接线处）拿到 [Plan] 后自行恢复队列与进度。
 */
object PlaybackRestorePlanner {

    /**
     * @param memo 清洗后的播放记忆；其中 queue/index/positionMs/durationMs 已按恢复结果更新，
     *   其余字段（mode、shuffleHistory、shuffleUpcoming、wasPlaying 等）原样保留。
     * @param items 恢复后的播放列表：只包含 [available] 中可解析的曲目，顺序与 memo 队列一致，
     *   曲目元数据取自 [available] 的最新解析结果。
     * @param index [items] 中当前曲目下标。
     * @param positionMs 恢复进度：当前曲目与记忆中的当前曲目一致时保留（按最新时长重新钳制并做
     *   结尾归零保护）；当前曲目缺失而回退到其他曲目时归零。
     * @param missingIds 原队列中在 [available] 里找不到的曲目 id（按原队列顺序，不放入 [items]）。
     */
    data class Plan(
        val memo: PlaybackMemo,
        val items: List<PlaybackQueueItem>,
        val index: Int,
        val positionMs: Long,
        val missingIds: List<Long>,
    )

    /**
     * 规划恢复；[memo] 为 null、队列为空或没有任何可用曲目时返回 null。
     * 当前曲目缺失时回退到原队列里距离当前位最近的可解析项（距离相同优先后一项，与 TrackQueue
     * 前进语义一致；末尾缺失则自然回退到前一项）。
     */
    fun plan(memo: PlaybackMemo?, available: Map<Long, PlaybackQueueItem>): Plan? {
        if (memo == null) return null
        val safe = PlaybackStateCodec.sanitize(memo)
        if (safe.queue.isEmpty()) return null

        val items = ArrayList<PlaybackQueueItem>(safe.queue.size)
        val missingIds = ArrayList<Long>()
        val restoredIndexById = HashMap<Long, Int>(safe.queue.size * 2)
        val keptOldPositions = ArrayList<Int>(safe.queue.size)
        for ((oldPos, queued) in safe.queue.withIndex()) {
            val resolved = available[queued.id]
            if (resolved == null) {
                if (queued.id !in missingIds) missingIds.add(queued.id)
                continue
            }
            restoredIndexById[queued.id] = items.size
            items.add(resolved.copy(id = queued.id, durationMs = resolved.durationMs.coerceAtLeast(0L)))
            keptOldPositions.add(oldPos)
        }
        if (items.isEmpty()) return null

        val oldIndex = safe.index.coerceIn(0, safe.queue.lastIndex)
        val currentId = safe.queue[oldIndex].id
        val mapped = restoredIndexById[currentId]
        val newIndex: Int
        val sameTrack: Boolean
        if (mapped != null) {
            newIndex = mapped
            sameTrack = true
        } else {
            sameTrack = false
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

        val currentItem = items[newIndex]
        val durationMs = if (currentItem.durationMs > 0L) currentItem.durationMs else safe.durationMs
        var positionMs = if (sameTrack) safe.positionMs else 0L
        if (positionMs > durationMs) positionMs = durationMs
        if (positionMs < 0L) positionMs = 0L
        if (durationMs > 0L && positionMs >= durationMs - PlaybackStateCodec.END_GUARD_MS) positionMs = 0L

        val restoredMemo = safe.copy(
            queue = items,
            index = newIndex,
            positionMs = positionMs,
            durationMs = durationMs,
        )
        return Plan(
            memo = restoredMemo,
            items = items,
            index = newIndex,
            positionMs = positionMs,
            missingIds = missingIds,
        )
    }
}
