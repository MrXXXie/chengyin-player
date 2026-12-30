package dev.localaudio.player.data.backup

import dev.localaudio.player.data.MatchRules
import dev.localaudio.player.data.TrackEnrichment

/** 恢复模式。 */
enum class RestoreMode {
    /** 默认：歌单以本地为底合并，人工校正逐字段合并；绝不删除本地数据。 */
    MERGE,

    /** 只替换普通歌单：本地非「收藏」歌单被备份中的普通歌单整体替换，本地「收藏」始终保留并只追加备份收藏中缺失项；人工校正仍按合并规则处理，不删除本地校正。 */
    REPLACE_PLAYLISTS,
}

/**
 * 恢复选项。
 *
 * @param mode 默认 MERGE。
 * @param restoreCorrections 是否恢复人工校正资料；false 时本地校正保持原样。
 * @param resolveIds 旧曲目 ID -> 新曲目 ID 的映射，仅在 existingIds 非 null 时生效。
 */
data class RestoreOptions(
    val mode: RestoreMode = RestoreMode.MERGE,
    val restoreCorrections: Boolean = true,
    val resolveIds: Map<Long, Long> = emptyMap(),
)

/**
 * 歌单变更预览项。
 *
 * action 取值：
 *  - "新增"：新建歌单（MERGE 中本地没有的同名歌单；或 REPLACE 中本地没有的「收藏」）；
 *  - "合并"：已有歌单（含「收藏」）追加了备份中缺失的曲目；
 *  - "保留本地"：已有歌单没有新增曲目，本地内容保持不变；
 *  - "替换"：REPLACE_PLAYLISTS 下备份普通歌单整体替换的结果；
 *  - "移除"：REPLACE_PLAYLISTS 下被替换掉的本地普通歌单（added=0，total=0，normalizedIds 为空）。
 *
 * added = 本次新增的曲目引用数；skipped = 备份中因重复/已存在/非法而未新增的引用数（只用于预览统计）；
 * total = 变更后该歌单的曲目总数；normalizedIds = 变更后的完整曲目 ID 列表（已做 ID 映射与去重）。
 */
data class PlaylistChange(
    val name: String,
    val action: String,
    val added: Int,
    val skipped: Int,
    val total: Int,
    val normalizedIds: List<Long>,
)

/**
 * 人工校正变更预览项。
 *
 * action 取值：
 *  - "新增"：本地原本没有该曲目校正，已从备份写入（coverFile 永远为空）；
 *  - "合并"：本地已有，按字段保护规则采用了备份中的部分字段；
 *  - "保留本地"：本地已有且最终保持不变（本地人工字段受保护、备份为空/较旧/相同等）；
 *  - "未匹配"：existingIds 给定时，映射后的 trackId 不在现有曲目中，未写入（after 为 null）。
 *
 * before = 合并前的本地校正（无则为 null）；after = 合并后的校正（"未匹配" 为 null）。
 * keptManualFields = 因本地为人工校正而保留在本地、未采用备份值的字段（中文名：标题/歌手/专辑/专辑艺人/封面/歌词）。
 * skippedFields = 备份中非法/无法采用的字段（被跳过，中文名同上，另有来源标记）。
 */
data class CorrectionChange(
    val trackId: Long,
    val action: String,
    val before: TrackEnrichment?,
    val after: TrackEnrichment?,
    val keptManualFields: List<String> = emptyList(),
    val skippedFields: List<String> = emptyList(),
)

/**
 * 恢复预览报告。
 *
 * playlistChanges：各歌单的合并/替换/移除预览；correctionChanges：各条校正的字段级预览；
 * warnings：模式说明（如 REPLACE 保留收藏）与未能映射/跳过等提示。
 */
data class RestoreReport(
    val playlistChanges: List<PlaylistChange> = emptyList(),
    val correctionChanges: List<CorrectionChange> = emptyList(),
    val warnings: List<String> = emptyList(),
) {
    /** 所有歌单新增的曲目引用总数。 */
    val playlistAdded: Int get() = playlistChanges.sumOf { it.added }
    /** 所有歌单跳过的备份曲目引用总数（重复/已存在/非法）。 */
    val playlistSkipped: Int get() = playlistChanges.sumOf { it.skipped }
    /** 新增的校正条数（action == "新增"）。 */
    val correctionsAdded: Int get() = correctionChanges.count { it.action == "新增" }
    /** 与本地合并并采用了备份字段的校正条数（action == "合并"）。 */
    val correctionsMerged: Int get() = correctionChanges.count { it.action == "合并" }
    /** 未写入/未变化的校正条数（action == "保留本地" 或 "未匹配"）。 */
    val correctionsSkipped: Int get() = correctionChanges.count { it.action == "保留本地" || it.action == "未匹配" }
}

/** 合并结果：预览后可直接写回的歌单表、校正表以及变更报告。 */
data class MergeResult(
    val playlists: LinkedHashMap<String, List<Long>>,
    val corrections: Map<Long, TrackEnrichment>,
    val report: RestoreReport,
)

/**
 * 备份恢复合并器（纯 Kotlin，不依赖 Android）。
 *
 * 设计约定：
 *  - 歌单：默认 MERGE 以本地歌单及顺序为底，追加备份中缺失 ID（按备份顺序）；REPLACE_PLAYLISTS
 *    用备份普通歌单整体替换本地普通歌单，但始终保留本地「收藏」并只追加备份收藏中缺失项（发 warning）。
 *  - 歌单名统一 normalizePlaylistName（去控制符、trim、<=48），空名跳过；重名合并。
 *    名称 "收藏" 作为系统收藏特殊处理：REPLACE 时永不删除本地收藏。
 *  - ID 映射：仅当 existingIds 非 null 时生效。歌单 ID 先经 resolveIds 映射，映射结果存在则用映射值，
 *    否则保留原 ID 等待后续重新关联（不静默丢弃）。校正 trackId 映射后仍不在 existingIds 的记为 "未匹配"。
 *  - 校正字段保护：本地字段来源含「人工」（含 "字段|" 时按 origin(字段)，旧式整条来源时整条判断）
 *    则保留本地并记 keptManualFields；否则备份值非空时，本地为空 / 备份为人工 / 备份 updatedAt 更新则采用备份，
 *    相等保留本地。封面只合并 coverUrl，coverFile 永远保持本地值（新增时为空），绝不恢复备份的绝对路径。
 *    歌词组（lyricsPlain/lyricsSynced/lyricsSource）整体保留或整体采用。
 *  - 合并后用 origins 结构重组 source，lyricsSource 按组保持不变/采用；confidence 取 max；updatedAt = max(now, local, remote)。
 *  - 任何情况下都不删除本地歌单（REPLACE 替换普通歌单除外，那正是该模式语义）和本地人工校正。
 */
object BackupMerger {
    private const val FAVORITES = "收藏"
    private const val FIELD_TITLE = "标题"
    private const val FIELD_ARTIST = "歌手"
    private const val FIELD_ALBUM = "专辑"
    private const val FIELD_ALBUM_ARTIST = "专辑艺人"
    private const val FIELD_COVER = "封面"
    private const val FIELD_LYRICS = "歌词"
    private const val FIELD_SOURCE = "来源"

    private const val ACTION_ADDED = "新增"
    private const val ACTION_MERGED = "合并"
    private const val ACTION_KEPT = "保留本地"
    private const val ACTION_REPLACED = "替换"
    private const val ACTION_REMOVED = "移除"
    private const val ACTION_UNMATCHED = "未匹配"

    /**
     * 合并备份到本地数据，返回可直接写回的结果与预览报告。纯函数，不修改入参。
     *
     * @param localPlaylists 本地歌单（playlists SharedPreferences 中的 名称 -> id 列表）。
     * @param localCorrections 本地人工校正（trackId -> TrackEnrichment）。
     * @param backup 已通过 BackupCodec.decode 的备份文档（直接构造时也会做兜底清洗）。
     * @param existingIds 现有曲目 ID 集合；为 null 表示不做存在性校验与 ID 映射。
     * @param options 恢复模式等选项。
     */
    fun merge(
        localPlaylists: Map<String, List<Long>>,
        localCorrections: Map<Long, TrackEnrichment>,
        backup: BackupDocument,
        existingIds: Set<Long>? = null,
        options: RestoreOptions = RestoreOptions(),
    ): MergeResult {
        val warnings = ArrayList<String>()
        val local = normalizeLocalPlaylists(localPlaylists, warnings)
        val backupLists = normalizeBackupPlaylists(backup.playlists, warnings)

        val result = LinkedHashMap<String, List<Long>>()
        val playlistChanges = ArrayList<PlaylistChange>()
        var unresolved = 0

        if (options.mode == RestoreMode.REPLACE_PLAYLISTS) {
            val localFav = local[FAVORITES]
            val backupFav = backupLists[FAVORITES]
            if (localFav != null) {
                val mappedFav = backupFav?.let { mapPlaylistIds(it, existingIds, options.resolveIds) }
                unresolved += mappedFav?.unresolved ?: 0
                val localSet = localFav.toHashSet()
                val toAdd = mappedFav?.ids?.filter { it !in localSet }.orEmpty()
                val fav = localFav + toAdd
                result[FAVORITES] = fav
                val backupCount = backupFav?.size ?: 0
                playlistChanges += PlaylistChange(
                    name = FAVORITES,
                    action = if (toAdd.isNotEmpty()) ACTION_MERGED else ACTION_KEPT,
                    added = toAdd.size,
                    skipped = backupCount - toAdd.size,
                    total = fav.size,
                    normalizedIds = fav,
                )
                warnings += "「替换歌单」模式保留本地「收藏」：本地收藏不会被覆盖或删除，仅追加备份收藏中缺失的曲目"
            } else if (backupFav != null) {
                val mappedFav = mapPlaylistIds(backupFav, existingIds, options.resolveIds)
                unresolved += mappedFav.unresolved
                result[FAVORITES] = mappedFav.ids
                playlistChanges += PlaylistChange(
                    name = FAVORITES,
                    action = ACTION_ADDED,
                    added = mappedFav.ids.size,
                    skipped = backupFav.size - mappedFav.ids.size,
                    total = mappedFav.ids.size,
                    normalizedIds = mappedFav.ids,
                )
            }
            for ((name, ids) in backupLists) {
                if (name == FAVORITES) continue
                val mapped = mapPlaylistIds(ids, existingIds, options.resolveIds)
                unresolved += mapped.unresolved
                result[name] = mapped.ids
                playlistChanges += PlaylistChange(
                    name = name,
                    action = ACTION_REPLACED,
                    added = mapped.ids.size,
                    skipped = ids.size - mapped.ids.size,
                    total = mapped.ids.size,
                    normalizedIds = mapped.ids,
                )
            }
            for (name in local.keys) {
                if (name == FAVORITES || backupLists.containsKey(name)) continue
                playlistChanges += PlaylistChange(name, ACTION_REMOVED, 0, 0, 0, emptyList())
            }
        } else {
            result.putAll(local)
            for ((name, ids) in backupLists) {
                val mapped = mapPlaylistIds(ids, existingIds, options.resolveIds)
                unresolved += mapped.unresolved
                val base = result[name]
                if (base == null) {
                    result[name] = mapped.ids
                    playlistChanges += PlaylistChange(
                        name = name,
                        action = ACTION_ADDED,
                        added = mapped.ids.size,
                        skipped = ids.size - mapped.ids.size,
                        total = mapped.ids.size,
                        normalizedIds = mapped.ids,
                    )
                } else {
                    val baseSet = base.toHashSet()
                    val toAdd = mapped.ids.filter { it !in baseSet }
                    val merged = base + toAdd
                    result[name] = merged
                    playlistChanges += PlaylistChange(
                        name = name,
                        action = if (toAdd.isEmpty()) ACTION_KEPT else ACTION_MERGED,
                        added = toAdd.size,
                        skipped = ids.size - toAdd.size,
                        total = merged.size,
                        normalizedIds = merged,
                    )
                }
            }
        }
        if (unresolved > 0) {
            warnings += "有 $unresolved 条歌单曲目引用未匹配到本地曲目，已保留原 ID 等待重新关联"
        }

        val corrections = LinkedHashMap<Long, TrackEnrichment>()
        corrections.putAll(localCorrections)
        val correctionChanges = ArrayList<CorrectionChange>()
        if (!options.restoreCorrections) {
            if (backup.corrections.isNotEmpty()) warnings += "本次未恢复人工校正资料，本地人工校正保持不变"
        } else {
            val now = System.currentTimeMillis()
            var unmatched = 0
            for (remote in backup.corrections) {
                val targetId = if (existingIds == null) {
                    remote.trackId
                } else {
                    options.resolveIds[remote.trackId] ?: remote.trackId
                }
                if (existingIds != null && targetId !in existingIds) {
                    unmatched++
                    correctionChanges += CorrectionChange(
                        trackId = targetId,
                        action = ACTION_UNMATCHED,
                        before = corrections[targetId],
                        after = null,
                    )
                    continue
                }
                val before = corrections[targetId]
                val change = mergeCorrection(before, remote.copy(trackId = targetId), now)
                correctionChanges += change
                if (change.after != null && change.after != before) {
                    corrections[targetId] = change.after
                }
            }
            if (unmatched > 0) {
                warnings += "有 $unmatched 条人工校正未匹配到本地曲目，未写入；本地校正保持不变"
            }
        }

        return MergeResult(
            playlists = result,
            corrections = corrections,
            report = RestoreReport(
                playlistChanges = playlistChanges,
                correctionChanges = correctionChanges,
                warnings = warnings.toList(),
            ),
        )
    }

    /**
     * 合并单条人工校正（供预览与校验复用）。
     *
     * @param local 本地现有校正，无则为 null。
     * @param remote 备份中的校正。
     * @param now 当前时间戳（毫秒），用于 updatedAt = max(now, local.updatedAt, remote.updatedAt)。
     */
    fun mergeCorrection(local: TrackEnrichment?, remote: CorrectionBackup, now: Long): CorrectionChange {
        val targetId = remote.trackId
        if (targetId <= 0L) {
            return CorrectionChange(targetId, ACTION_UNMATCHED, local, null)
        }

        val skipped = LinkedHashSet<String>()
        fun cleanMeta(raw: String, field: String): String {
            val cleaned = MatchRules.cleanOptionalField(raw)
            if (cleaned == null) {
                skipped += field
                return ""
            }
            return cleaned
        }

        // decode 已清洗；直接调用本方法时仍做同样的兜底清洗，非法字段跳过并进 skippedFields。
        val rTitle = cleanMeta(remote.title, FIELD_TITLE)
        
        val rArtist = cleanMeta(remote.artist, FIELD_ARTIST)
        val rAlbum = cleanMeta(remote.album, FIELD_ALBUM)
        val rAlbumArtist = cleanMeta(remote.albumArtist, FIELD_ALBUM_ARTIST)
        val rCoverUrl = BackupSanitize.cleanCoverUrl(remote.coverUrl) ?: run {
            skipped += FIELD_COVER
            ""
        }
        val rLyricsPlain = if (remote.lyricsPlain.isEmpty()) "" else MatchRules.cleanLyrics(remote.lyricsPlain, BackupSanitize.MAX_LYRICS)
        val rLyricsSynced = if (remote.lyricsSynced.isEmpty()) "" else MatchRules.cleanLyrics(remote.lyricsSynced, BackupSanitize.MAX_LYRICS)
        val rLyricsSourceOrNull = BackupSanitize.cleanSource(remote.lyricsSource)
        val lyricsUsable = rLyricsSourceOrNull != null
        if (!lyricsUsable) skipped += FIELD_LYRICS
        val rLyricsSource = rLyricsSourceOrNull.orEmpty()
        val rSourceOrNull = BackupSanitize.cleanSource(remote.source)
        if (rSourceOrNull == null) skipped += FIELD_SOURCE
        val rSource = rSourceOrNull.orEmpty()
        val rConfidence = remote.confidence.coerceIn(0, 100)
        val rUpdatedAt = remote.updatedAt.coerceAtLeast(0L)

        if (local == null) {
            val created = TrackEnrichment(
                trackId = targetId,
                title = rTitle,
                artist = rArtist,
                album = rAlbum,
                coverUrl = rCoverUrl,
                coverFile = "",
                lyricsPlain = if (lyricsUsable) rLyricsPlain else "",
                lyricsSynced = if (lyricsUsable) rLyricsSynced else "",
                lyricsSource = if (lyricsUsable) rLyricsSource else "",
                source = rSource,
                confidence = rConfidence,
                updatedAt = maxOf(now, 0L, rUpdatedAt),
                albumArtist = rAlbumArtist,
            )
            return CorrectionChange(
                trackId = targetId,
                action = ACTION_ADDED,
                before = null,
                after = created,
                skippedFields = skipped.toList(),
            )
        }

        val localStructured = local.source.startsWith("字段|")
        fun localManual(field: String): Boolean {
            if (local.origin(field).contains("人工")) return true
            // 旧式整条来源（非 "字段|" 结构）时 origin(field) 即整条 source；这里显式保留该兜底。
            return !localStructured && local.source.contains("人工")
        }
        val keptManual = ArrayList<String>()

        class Pick(val value: String, val origin: String, val added: Boolean)

        fun pickScalar(field: String, localValue: String, remoteValue: String): Pick {
            val localOrigin = local.origin(field)
            if (remoteValue.isEmpty()) return Pick(localValue, localOrigin, false)
            if (localManual(field)) {
                if (remoteValue != localValue) keptManual += field
                return Pick(localValue, localOrigin, false)
            }
            val remoteOrigin = BackupSanitize.originOf(rSource, field).ifEmpty { rSource }
            val remoteManual = remoteOrigin.contains("人工")
            if (localValue.isEmpty()) {
                return Pick(remoteValue, remoteOrigin, remoteValue.isNotEmpty())
            }
            if (remoteValue.isEmpty()) return Pick(localValue, localOrigin, false)
            if (remoteValue == localValue) return Pick(localValue, localOrigin, false)
            if (remoteManual || rUpdatedAt > local.updatedAt) {
                return Pick(remoteValue, remoteOrigin, true)
            }
            return Pick(localValue, localOrigin, false)
        }

        val titlePickFinal = pickScalar(FIELD_TITLE, local.title, rTitle)
        val artistPick = pickScalar(FIELD_ARTIST, local.artist, rArtist)
        val albumPick = pickScalar(FIELD_ALBUM, local.album, rAlbum)
        val albumArtistPick = pickScalar(FIELD_ALBUM_ARTIST, local.albumArtist, rAlbumArtist)
        val coverPick = pickScalar(FIELD_COVER, local.coverUrl, rCoverUrl)
        // pickScalar already fills an empty local title from the backup unless the
        // user explicitly confirmed the empty value; manual empty values must win.
        val titlePick = titlePickFinal


        val localHasLyrics = local.lyricsPlain.isNotBlank() || local.lyricsSynced.isNotBlank()
        val remoteHasLyrics = lyricsUsable && (rLyricsPlain.isNotBlank() || rLyricsSynced.isNotBlank())
        val localLyricsManual = local.origin("歌词").contains("人工") ||
            local.lyricsSource.contains("人工") ||
            local.origin("歌词来源").contains("人工") ||
            local.source.contains("歌词来源=人工") ||
            (!localStructured && local.source.contains("人工") && localHasLyrics)
        val remoteLyricsOrigin = BackupSanitize.originOf(rSource, "歌词")
        val remoteLyricsManual = remoteLyricsOrigin.contains("人工") ||
            rLyricsSource.contains("人工") ||
            BackupSanitize.originOf(rSource, "歌词来源").contains("人工") ||
            (!rSource.startsWith("字段|") && rSource.contains("人工"))

        var lyricsPlain = local.lyricsPlain
        var lyricsSynced = local.lyricsSynced
        var lyricsSource = local.lyricsSource
        var lyricsAdopted = false
        if (remoteHasLyrics) {
            val differs = rLyricsPlain != local.lyricsPlain ||
                rLyricsSynced != local.lyricsSynced ||
                rLyricsSource != local.lyricsSource
            if (localLyricsManual) {
                if (differs) keptManual += FIELD_LYRICS
            } else if (!localHasLyrics) {
                lyricsPlain = rLyricsPlain
                lyricsSynced = rLyricsSynced
                lyricsSource = rLyricsSource
                lyricsAdopted = true
            } else if (differs && (remoteLyricsManual || rUpdatedAt > local.updatedAt)) {
                lyricsPlain = rLyricsPlain
                lyricsSynced = rLyricsSynced
                lyricsSource = rLyricsSource
                lyricsAdopted = true
            }
            if (!lyricsAdopted) {
                lyricsPlain = local.lyricsPlain
                lyricsSynced = local.lyricsSynced
                lyricsSource = local.lyricsSource
            }
        }

        val adopted = titlePick.added || artistPick.added || albumPick.added || albumArtistPick.added ||
            coverPick.added || lyricsAdopted
        if (!adopted) {
            return CorrectionChange(
                trackId = targetId,
                action = ACTION_KEPT,
                before = local,
                after = local,
                keptManualFields = keptManual.distinct(),
                skippedFields = skipped.toList(),
            )
        }

        val after = local.copy(
            title = titlePick.value,
            artist = artistPick.value,
            album = albumPick.value,
            albumArtist = albumArtistPick.value,
            coverUrl = coverPick.value,
            // coverFile 不恢复：保持本地已有值，新增时为空
            lyricsPlain = lyricsPlain,
            lyricsSynced = lyricsSynced,
            lyricsSource = lyricsSource,
            confidence = maxOf(local.confidence, rConfidence).coerceIn(0, 100),
            updatedAt = if (titlePick.added || artistPick.added || albumPick.added ||
                albumArtistPick.added || coverPick.added || lyricsAdopted) {
                maxOf(now, local.updatedAt, rUpdatedAt)
            } else {
                local.updatedAt
            },
            source = if (titlePick.added || artistPick.added || albumPick.added ||
                albumArtistPick.added || coverPick.added || lyricsAdopted) {
                BackupSanitize.rebuildSource(
                    titlePick.origin,
                    artistPick.origin,
                    albumPick.origin,
                    coverPick.origin,
                    albumArtistPick.origin,
                )
            } else {
                local.source
            },
        )
        val action = if (after == local) ACTION_KEPT else ACTION_MERGED
        return CorrectionChange(
            trackId = targetId,
            action = action,
            before = local,
            after = after,
            keptManualFields = keptManual.distinct(),
            skippedFields = skipped.toList(),
        )
    }

    private fun normalizeLocalPlaylists(
        local: Map<String, List<Long>>,
        warnings: MutableList<String>,
    ): LinkedHashMap<String, List<Long>> {
        val out = LinkedHashMap<String, List<Long>>()
        for ((rawName, rawIds) in local) {
            val name = BackupSanitize.normalizePlaylistName(rawName)
            if (name == null) {
                warnings += "本地歌单名「${BackupSanitize.cut(rawName, 16)}」规范化后为空，已跳过"
                continue
            }
            val ids = rawIds.distinct()
            val existing = out[name]
            if (existing == null) {
                out[name] = ids
            } else {
                val seen = existing.toHashSet()
                out[name] = existing + ids.filter { it !in seen }
                warnings += "本地歌单重名（名称规范化后）已合并：$name"
            }
        }
        return out
    }

    private fun normalizeBackupPlaylists(
        playlists: List<PlaylistBackup>,
        warnings: MutableList<String>,
    ): LinkedHashMap<String, List<Long>> {
        val out = LinkedHashMap<String, List<Long>>()
        var capReported = false
        for (p in playlists) {
            val name = BackupSanitize.normalizePlaylistName(p.name)
            if (name == null) {
                warnings += "备份歌单缺少有效名称，已跳过"
                continue
            }
            val existing = out[name]
            if (existing != null) {
                val seen = existing.toHashSet()
                val added = p.ids.filter { it > 0L && it !in seen }
                out[name] = existing + added
                if (added.size < p.ids.size) warnings += "备份歌单「$name」含无效或重复曲目引用，已跳过"
                continue
            }
            if (out.size >= MAX_PLAYLISTS) {
                if (!capReported) {
                    warnings += "备份歌单数量超过上限 $MAX_PLAYLISTS，超出部分已忽略"
                    capReported = true
                }
                continue
            }
            var distinct = p.ids.filter { it > 0L }.distinct()
            if (distinct.size < p.ids.size) warnings += "备份歌单「$name」含无效或重复曲目引用，已跳过"
            if (distinct.size > MAX_ENTRIES_PER_PLAYLIST) {
                warnings += "备份歌单「$name」条目数超过上限 $MAX_ENTRIES_PER_PLAYLIST，超出部分已忽略"
                distinct = distinct.take(MAX_ENTRIES_PER_PLAYLIST)
            }
            out[name] = distinct
        }
        return out
    }

    private class MappedIds(val ids: List<Long>, val unresolved: Int)

    /**
     * 歌单 ID 映射与去重：
     * existingIds 非 null 时，先查 resolveIds[old]，映射结果存在且 >0 时采用，否则保留原 ID（计入 unresolved）。
     */
    private fun mapPlaylistIds(
        ids: List<Long>,
        existingIds: Set<Long>?,
        resolveIds: Map<Long, Long>,
    ): MappedIds {
        val out = ArrayList<Long>(ids.size)
        val seen = HashSet<Long>(ids.size)
        var unresolved = 0
        for (id in ids) {
            if (id <= 0L) continue
            var target = id
            if (existingIds != null) {
                val mapped = resolveIds[id] ?: id
                if (mapped > 0L && mapped in existingIds) {
                    target = mapped
                } else {
                    unresolved++
                }
            }
            if (seen.add(target)) out += target
        }
        return MappedIds(out, unresolved)
    }
}
