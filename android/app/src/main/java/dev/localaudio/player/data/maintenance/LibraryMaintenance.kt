package dev.localaudio.player.data.maintenance

import dev.localaudio.player.data.TrackEntity
import java.text.Normalizer
import java.util.Locale

/**
 * 曲库维护的纯逻辑（不依赖 Android / Room / 文件系统）。
 *
 * 这里的全部结果都只是「计划」：只读 TrackEntity 快照，绝不删除、移动或重命名
 * 用户的原始音频文件；真正落地的只有应用内引用（歌单 SharedPreferences）。
 */

// ---------------------------------------------------------------------------
// 文本归一化
// ---------------------------------------------------------------------------

object LibraryText {
    private val spaces = Regex("\\s+")
    private val nonWord = Regex("[^\\p{L}\\p{N}]")

    /** NFKC + trim + lowercase(Locale.ROOT)，并把连续空白折叠为单个空格。 */
    fun fold(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .trim()
            .lowercase(Locale.ROOT)
            .replace(spaces, " ")

    /** 标题键：fold 后去除全部标点与空白（只保留 Unicode 字母/数字，中文按字保留）。 */
    fun titleKey(raw: String): String = nonWord.replace(fold(raw), "")

    /** 文件名键：取末段文件名、fold、折叠空白，并去掉最后一个扩展名。 */
    fun fileKey(raw: String): String {
        val name = fold(raw).substringAfterLast('/').substringAfterLast('\\')
            .replace(spaces, " ").trim()
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        return base.replace(spaces, " ").trim()
    }

    // 英文标记一律按词边界匹配（前后不能紧邻 ASCII 字母/数字），避免 Alive -> live。
    // 识别到的标记保留规范化后的原词；英文屈折形式归并到词根（remastered -> remaster）。
    private val englishMarkers: List<Pair<String, Regex>> = listOf(
        "live" to Regex("(?<![a-z0-9])live(?![a-z0-9])"),
        "remix" to Regex("(?<![a-z0-9])remix(?:es|ed)?(?![a-z0-9])"),
        "remaster" to Regex("(?<![a-z0-9])remaster(?:ed|s)?(?![a-z0-9])"),
        "instrumental" to Regex("(?<![a-z0-9])instrumentals?(?![a-z0-9])"),
        "acoustic" to Regex("(?<![a-z0-9])acoustic(?![a-z0-9])"),
        "cover" to Regex("(?<![a-z0-9])covers?(?![a-z0-9])"),
        "demo" to Regex("(?<![a-z0-9])demos?(?![a-z0-9])"),
        "mix" to Regex("(?<![a-z0-9])mix(?![a-z0-9])"),
        "karaoke" to Regex("(?<![a-z0-9])karaoke(?![a-z0-9])"),
        "unplugged" to Regex("(?<![a-z0-9])unplugged(?![a-z0-9])"),
        "edit" to Regex("(?<![a-z0-9])edit(?:s|ed)?(?![a-z0-9])")
    )

    // 中文标记没有词边界，直接按子串识别（"现场版" 含 "现场"）。
    // Pair = (匹配的中文写法, 归并后的标记)；少数与英文同义的词归并到英文词根。
    private val chineseMarkers: List<Pair<String, String>> = listOf(
        "现场" to "现场",
        "混音" to "混音",
        "重制" to "重制",
        "伴奏" to "伴奏",
        "翻唱" to "翻唱",
        "卡拉ok" to "karaoke",
        "不插电" to "acoustic"
    )

    /** 版本标记集合（live / 现场 / remix / 混音 / remaster / 重制 / 伴奏 / instrumental / acoustic / 翻唱 / cover / demo 等）。 */
    fun variantTags(raw: String): Set<String> {
        val text = fold(raw)
        val tags = linkedSetOf<String>()
        for ((tag, regex) in englishMarkers) if (regex.containsMatchIn(text)) tags += tag
        for ((word, tag) in chineseMarkers) if (text.contains(word)) tags += tag
        return tags
    }
}

// ---------------------------------------------------------------------------
// 文件移动/重新扫描后的重关联
// ---------------------------------------------------------------------------

data class RelinkMatch(
    val oldId: Long,
    val newId: Long,
    val score: Int,
    val reason: String,
    val candidates: List<Long> = listOf(newId),
    val auto: Boolean = false
)

data class RelinkPlan(
    /** 最高分候选唯一的旧曲目（含 auto 与需要人工确认的 85~90 分匹配）。 */
    val matches: List<RelinkMatch>,
    /** 最高分同分多候选的旧曲目；auto 恒为 false，newId 只是 candidates 的第一个（按 id 升序）。 */
    val ambiguous: List<RelinkMatch>,
    /** 没有任何合格候选的旧曲目（仍在当前曲库中的旧 id 不会出现在这里）。 */
    val unresolvedOldIds: List<Long>
) {
    /** 只含 auto=true 的唯一匹配，可直接应用。 */
    fun mapping(): Map<Long, Long> = linkedMapOf<Long, Long>().apply {
        for (m in matches) {
            if (m.auto && m.candidates.distinct().size == 1) put(m.oldId, m.newId)
        }
    }

    /** 含 score>=85 且最高分候选唯一的匹配（含需用户确认的 90/85 分项；不含同分歧义）。 */
    fun allMapping(): Map<Long, Long> = linkedMapOf<Long, Long>().apply {
        for (m in matches) {
            if (m.score >= 85 && m.candidates.distinct().size == 1) put(m.oldId, m.newId)
        }
    }

    /** 需要用户处理（待确认 + 歧义）的旧曲目数。 */
    val pendingConfirmationCount: Int
        get() = matches.count { !it.auto } + ambiguous.size
}

object RelinkPlanner {
    private const val AUTO_MIN_SCORE = 95
    private const val AUTO_MIN_GAP = 10

    /**
     * oldTracks = 扫描前的曲库快照，newTracks = 扫描后的曲库快照。
     *
     * 只输出 `oldId != newId` 且 `oldId` 不在 newTracks 中的匹配：旧 id 仍在当前曲库时
     * 无需重关联，既不进入 matches/ambiguous，也不进入 unresolvedOldIds。
     *
     * 匹配级联（每个候选先经过标题/歌手冲突拒绝；同分多候选记为 ambiguous，不进入 auto）：
     *  1. fold(displayName) 相同 + sizeBytes 相同(>0) + |durationMs 差|<=500      -> 100
     *  2. fold(displayName) 相同 + sizeBytes 相同(>0)                             -> 95
     *  3. fold(displayName) 相同 + |durationMs 差|<=1000 + titleKey 相同          -> 90
     *  4. titleKey 相同 + 歌手 fold 相同（或一方为空）+ album fold 相同
     *     + |durationMs 差|<=1500                                                -> 85
     *  5. titleKey 相同 + 歌手 fold 相同 + |durationMs 差|<=1500                  -> 80
     *
     * 冲突拒绝：标题键双方非空且不相等，或歌手 fold 双方非空且不相等时，该候选直接 0 分
     * （即使文件名与大小一致也不重关联）。
     *
     * auto 条件：最高分 >= 95、最高分候选唯一，且与第二高分候选的分差 >= 10
     * （没有第二候选视为满足）。没有内容哈希，分数只是元数据置信度。
     */
    fun plan(oldTracks: List<TrackEntity>, newTracks: List<TrackEntity>): RelinkPlan {
        val newIds = HashSet<Long>(newTracks.size * 2)
        for (t in newTracks) newIds += t.id

        val matches = ArrayList<RelinkMatch>()
        val ambiguous = ArrayList<RelinkMatch>()
        val unresolved = ArrayList<Long>()

        for (old in oldTracks) {
            if (old.id in newIds) continue

            val scored = ArrayList<Pair<Int, TrackEntity>>()
            for (candidate in newTracks) {
                val s = score(old, candidate)
                if (s > 0) scored += s to candidate
            }
            if (scored.isEmpty()) {
                unresolved += old.id
                continue
            }

            val best = scored.maxOf { it.first }
            val top = scored.filter { it.first == best }
            if (top.size > 1) {
                val ids = top.map { it.second.id }.sorted()
                ambiguous += RelinkMatch(
                    oldId = old.id,
                    newId = ids.first(),
                    score = best,
                    reason = reasonFor(best) + "；${ids.size} 个同分候选，需人工确认",
                    candidates = ids,
                    auto = false
                )
                continue
            }

            val winner = top.single().second
            val second = scored.asSequence()
                .filter { it.second.id != winner.id }
                .maxOfOrNull { it.first }
            val gap = if (second == null) Int.MAX_VALUE else best - second
            val auto = best >= AUTO_MIN_SCORE && gap >= AUTO_MIN_GAP
            val note = if (second != null && best >= AUTO_MIN_SCORE && !auto) {
                "；第二候选低 $gap 分（< $AUTO_MIN_GAP），需人工确认"
            } else ""
            matches += RelinkMatch(
                oldId = old.id,
                newId = winner.id,
                score = best,
                reason = reasonFor(best) + note,
                candidates = listOf(winner.id),
                auto = auto
            )
        }
        return RelinkPlan(matches, ambiguous, unresolved)
    }

    /** 标题/歌手冲突时拒绝该候选；一方为空时允许继续比较。 */
    private fun compatible(old: TrackEntity, new: TrackEntity): Boolean {
        val oldTitle = LibraryText.titleKey(old.title)
        val newTitle = LibraryText.titleKey(new.title)
        if (oldTitle.isNotEmpty() && newTitle.isNotEmpty() && oldTitle != newTitle) return false
        val oldArtist = LibraryText.fold(old.artist)
        val newArtist = LibraryText.fold(new.artist)
        if (oldArtist.isNotEmpty() && newArtist.isNotEmpty() && oldArtist != newArtist) return false
        return true
    }

    private fun durationDiff(a: Long, b: Long): Long = if (a >= b) a - b else b - a

    private fun score(old: TrackEntity, new: TrackEntity): Int {
        if (!compatible(old, new)) return 0
        val oldName = LibraryText.fold(old.displayName)
        val newName = LibraryText.fold(new.displayName)
        val sameName = oldName.isNotEmpty() && oldName == newName
        val sameSize = old.sizeBytes > 0L && old.sizeBytes == new.sizeBytes
        val dur = durationDiff(old.durationMs, new.durationMs)

        val oldTitle = LibraryText.titleKey(old.title)
        val newTitle = LibraryText.titleKey(new.title)
        val sameTitle = oldTitle.isNotEmpty() && oldTitle == newTitle

        val oldArtist = LibraryText.fold(old.artist)
        val newArtist = LibraryText.fold(new.artist)
        val sameArtist = oldArtist == newArtist
        val artistCompatible = sameArtist || oldArtist.isEmpty() || newArtist.isEmpty()
        val sameAlbum = LibraryText.fold(old.album) == LibraryText.fold(new.album)

        return when {
            sameName && sameSize && dur <= 500L -> 100
            sameName && sameSize -> 95
            sameName && dur <= 1000L && sameTitle -> 90
            sameTitle && artistCompatible && sameAlbum && dur <= 1500L -> 85
            sameTitle && sameArtist && dur <= 1500L -> 80
            else -> 0
        }
    }

    private fun reasonFor(score: Int): String = when (score) {
        100 -> "文件名归一化后一致、文件大小一致，时长相差不超过 500ms"
        95 -> "文件名归一化后一致、文件大小一致"
        90 -> "文件名一致、标题一致，时长相差不超过 1000ms"
        85 -> "标题一致、歌手相同或一方为空、专辑一致，时长相差不超过 1500ms"
        80 -> "标题一致、歌手一致，时长相差不超过 1500ms"
        else -> "无匹配"
    }
}

// ---------------------------------------------------------------------------
// 重复音乐检查（仅元数据，不做内容哈希）
// ---------------------------------------------------------------------------

enum class DuplicateConfidence { EXACT_METADATA, LIKELY, POSSIBLE }

data class DuplicateGroup(
    val key: String,
    val trackIds: List<Long>,
    val confidence: DuplicateConfidence,
    val reason: String,
    val suggestedKeepId: Long
)

data class DuplicateReport(
    val groups: List<DuplicateGroup>,
    /** 多出来的重复曲目数 = Σ(组内曲目数 - 1)，即建议保留每组的 suggestedKeepId 后可清理的其余首数。 */
    val duplicateTrackCount: Int
) {
    val totalGroups: Int get() = groups.size
    /** 涉及重复的曲目总数（含每组建议保留的一首）。 */
    val affectedTrackCount: Int get() = groups.sumOf { it.trackIds.size }
}

/**
 * 重复音乐检查。本版只比较元数据，不做内容哈希：
 * EXACT_METADATA 只表示文件名与文件大小一致，不代表字节完全相同。
 * 任何一首曲目最多进入一个最高置信度组；只给出建议保留 id（最小 id），绝不删除。
 */
object DuplicateFinder {
    private const val LIKELY_TOLERANCE_MS = 500L
    private const val POSSIBLE_TOLERANCE_MS = 1500L

    private const val REASON_EXACT = "文件名与文件大小相同（仅元数据一致；本版未做内容哈希，不代表字节完全相同）"
    private const val REASON_LIKELY = "文件大小与标题一致，且时长相差不超过 500ms（仅元数据）"
    private const val REASON_POSSIBLE = "标题、歌手、专辑与版本标记一致，且时长相差不超过 1500ms（仅元数据）"

    fun find(tracks: List<TrackEntity>): DuplicateReport {
        // 输入若重复出现同一 id，只保留第一次，保证报告中同一 track.id 只出现一次。
        val uniqueTracks = tracks.distinctBy { it.id }
        val assigned = HashSet<Long>()
        val usedKeys = HashSet<String>()
        val groups = ArrayList<DuplicateGroup>()

        fun uniqueKey(base: String): String {
            if (usedKeys.add(base)) return base
            var n = 2
            while (!usedKeys.add("$base#$n")) n++
            return "$base#$n"
        }

        fun emit(ids: List<Long>, confidence: DuplicateConfidence, reason: String, baseKey: String) {
            if (ids.size < 2) return
            val sorted = ids.sorted()
            groups += DuplicateGroup(
                key = uniqueKey(baseKey),
                trackIds = sorted,
                confidence = confidence,
                reason = reason,
                suggestedKeepId = sorted.first()
            )
            assigned += sorted
        }

        // 1) EXACT_METADATA：fold(displayName) 相同且 sizeBytes 相同（必须 >0；缺失大小不归入）。
        val exactBuckets = LinkedHashMap<String, MutableList<TrackEntity>>()
        for (t in uniqueTracks) {
            val name = LibraryText.fold(t.displayName)
            if (name.isEmpty() || t.sizeBytes <= 0L) continue
            exactBuckets.getOrPut("name:$name|size:${t.sizeBytes}") { mutableListOf() } += t
        }
        for ((key, bucket) in exactBuckets) {
            if (bucket.size < 2) continue
            emit(bucket.map { it.id }, DuplicateConfidence.EXACT_METADATA, REASON_EXACT, "exact|$key")
        }

        // 2) LIKELY：sizeBytes 相同(>0) + titleKey 相同 + 时长差<=500（组内两两满足）。
        val likelyBuckets = LinkedHashMap<String, MutableList<TrackEntity>>()
        for (t in uniqueTracks) {
            if (t.id in assigned) continue
            val title = LibraryText.titleKey(t.title)
            if (t.sizeBytes <= 0L || title.isEmpty()) continue
            likelyBuckets.getOrPut("title:$title|size:${t.sizeBytes}") { mutableListOf() } += t
        }
        for ((key, bucket) in likelyBuckets) {
            for (cluster in clusterByDuration(bucket, LIKELY_TOLERANCE_MS)) {
                if (cluster.size < 2) continue
                emit(cluster.map { it.id }, DuplicateConfidence.LIKELY, REASON_LIKELY,
                    "likely|$key|dur:${cluster.first().durationMs}")
            }
        }

        // 3) POSSIBLE：titleKey 相同 + 歌手 fold 相同（双方非空）或皆空 + album fold 相同
        //    + 版本标记集合相同 + 时长差<=1500（组内两两满足）。
        val possibleBuckets = LinkedHashMap<String, MutableList<TrackEntity>>()
        for (t in uniqueTracks) {
            if (t.id in assigned) continue
            val title = LibraryText.titleKey(t.title)
            if (title.isEmpty()) continue
            val artist = LibraryText.fold(t.artist)
            val album = LibraryText.fold(t.album)
            val tags = LibraryText.variantTags("${t.title} ${t.album} ${t.displayName}")
                .sorted().joinToString("+")
            possibleBuckets.getOrPut("title:$title|artist:$artist|album:$album|variants:$tags") { mutableListOf() } += t
        }
        for ((key, bucket) in possibleBuckets) {
            for (cluster in clusterByDuration(bucket, POSSIBLE_TOLERANCE_MS)) {
                if (cluster.size < 2) continue
                emit(cluster.map { it.id }, DuplicateConfidence.POSSIBLE, REASON_POSSIBLE,
                    "possible|$key|dur:${cluster.first().durationMs}")
            }
        }

        val duplicates = groups.sumOf { it.trackIds.size - 1 }
        return DuplicateReport(groups, duplicates)
    }

    /**
     * 按 id 升序贪心成簇，簇内任意两首的时长差都必须 <= tolerance（避免 A-B、B-C 链式扩散）。
     * 单首簇也返回，由调用方丢弃（其曲目仍未分配，可继续进入下一置信度）。
     */
    private fun clusterByDuration(bucket: List<TrackEntity>, tolerance: Long): List<List<TrackEntity>> {
        if (bucket.isEmpty()) return emptyList()
        val sorted = bucket.sortedBy { it.id }
        val clusters = ArrayList<MutableList<TrackEntity>>()
        for (t in sorted) {
            var placed = false
            for (cluster in clusters) {
                if (cluster.all { durationDiff(it.durationMs, t.durationMs) <= tolerance }) {
                    cluster += t
                    placed = true
                    break
                }
            }
            if (!placed) clusters += mutableListOf(t)
        }
        return clusters
    }

    private fun durationDiff(a: Long, b: Long): Long = if (a >= b) a - b else b - a
}

// ---------------------------------------------------------------------------
// 歌单失效引用
// ---------------------------------------------------------------------------

data class InvalidRefPlan(
    /** (原列表索引, 原 id, 映射后 id)，仅记录 relink 真正改变 id 的位置（按原顺序，含之后被去重的位置）。 */
    val remapped: List<Triple<Int, Long, Long>>,
    /** (原列表索引, 映射后的有效 id)：映射并去重后仍不在 knownIds 的引用。 */
    val invalid: List<Pair<Int, Long>>,
    /** 最终有效的歌单 id 列表（已映射、去重、保序）。 */
    val keptIds: List<Long>
) {
    /**
     * 空曲库保护：纯函数在 knownIds 为空时仍返回完整计划（便于展示/测试），
     * 但调用方在 apply 前必须检查 knownCount > 0，否则会把整份歌单误清空。
     */
    fun applicable(knownCount: Int): Boolean = knownCount > 0

    val hasInvalid: Boolean get() = invalid.isNotEmpty()

    /** invalid 中的有效 id 集合（用于已经从歌单写回 relink 映射后的场景）。 */
    fun invalidIds(): Set<Long> = invalid.mapTo(linkedSetOf()) { it.second }

    /** invalid 位置在原输入 ids 中对应的旧 id 集合（用于尚未把 relink 写回歌单时直接移除）。 */
    fun invalidStoredIds(originalIds: List<Long>): Set<Long> =
        invalid.mapNotNullTo(linkedSetOf()) { (index, _) -> originalIds.getOrNull(index) }
}

object InvalidRefs {
    /**
     * 先按 relink 单步映射（old -> new），再去重保序；映射后仍不在 knownIds 的记入 invalid。
     * 同一有效 id 的后续重复项会被去重丢弃，不再重复计入 invalid。
     */
    fun plan(
        ids: List<Long>,
        knownIds: Set<Long>,
        relink: Map<Long, Long> = emptyMap()
    ): InvalidRefPlan {
        val seen = HashSet<Long>(ids.size * 2)
        val kept = ArrayList<Long>(ids.size)
        val remapped = ArrayList<Triple<Int, Long, Long>>()
        val invalid = ArrayList<Pair<Int, Long>>()

        ids.forEachIndexed { index, original ->
            val mapped = relink[original] ?: original
            if (mapped != original) remapped += Triple(index, original, mapped)
            if (!seen.add(mapped)) return@forEachIndexed
            if (mapped in knownIds) kept += mapped else invalid += index to mapped
        }
        return InvalidRefPlan(remapped, invalid, kept)
    }
}
