package dev.localaudio.player.data

import java.util.Locale

/**
 * 曲库歌手索引中的一个条目。
 *
 * [name] 是首次出现的原始拼写；折叠后相同的歌手会合并为一条。
 * [trackIds] 是歌曲的 artist 拆分后包含该歌手的曲目 ID（按曲库首次出现顺序，去重）。
 * [albumKeys] 是归属该歌手的专辑（排除 [AlbumKey.UNKNOWN]），按年份降序（未知年份最后）、
 * 再按标题自然序排列。
 */
internal data class ArtistSummary(
    val name: String,
    val trackIds: List<Long>,
    val albumKeys: List<AlbumKey>
)

/** Search and the home counters do not need every album and its member IDs. */
internal data class ArtistCount(val name: String, val count: Int)

/** 归属某位歌手的专辑引用（含展示字段与成员曲目 ID）。 */
internal data class ArtistAlbumRef(
    val key: AlbumKey,
    val title: String,
    val artist: String,
    val year: Int,
    val memberIds: List<Long>
)

/**
 * 纯 Kotlin 的歌手索引，基于补全后的曲库数据构建，不依赖 Android / Compose。
 *
 * 规则：
 * - 歌曲歌手按 [MatchRules.artists] 拆分；空则记为「未知艺术家」。
 * - 歌手按 [AlbumGrouping.fold] 合并，展示名保留首次出现的原始拼写。
 * - 专辑归属：该专辑的 albumArtist 折叠后等于歌手，或任一成员歌曲的 artist 拆分包含该歌手。
 * - 永不归属 [AlbumKey.UNKNOWN]（未知专辑桶）。
 * - 专辑排序：年份降序（0 / 非法年份排最后）→ 标题自然序（忽略大小写）。
 * - 歌手列表按名称排序。
 */
internal object ArtistIndex {
    private val albumOrder: Comparator<ArtistAlbumRef> =
        compareByDescending<ArtistAlbumRef> { if (it.year > 0) it.year else Int.MIN_VALUE }
            .thenBy { it.title.lowercase(Locale.ROOT) }
            .thenBy { it.title }

    private val artistOrder: Comparator<ArtistSummary> =
        compareBy<ArtistSummary> { AlbumGrouping.fold(it.name) }
            .thenBy { it.name }

    /** 单曲的歌手署名：拆分后的原始名字；标签为空时归入「未知艺术家」。 */
    private fun artistsOf(track: TrackEntity): List<String> =
        MatchRules.artists(track.artist).ifEmpty { listOf(AlbumGrouping.UNKNOWN_ARTIST) }

    private fun yearOf(members: List<TrackEntity>): Int =
        members.firstNotNullOfOrNull { t -> t.year.takeIf { year -> year > 0 } } ?: 0

    /** 优先用传入的 tracks（通常是补全后的数据）作为成员来源，缺失时回退索引里的成员。 */
    private fun membersOf(
        key: AlbumKey,
        tracksById: Map<Long, TrackEntity>,
        albumIndex: AlbumIndex
    ): List<TrackEntity> =
        albumIndex.members(key).map { t -> tracksById[t.id] ?: t }

    private fun albumRef(
        key: AlbumKey,
        members: List<TrackEntity>,
        albumIndex: AlbumIndex
    ): ArtistAlbumRef = ArtistAlbumRef(
        key = key,
        title = albumIndex.albumTitle(key, members),
        artist = albumIndex.artistLabel(key, members),
        year = yearOf(members),
        memberIds = members.map { it.id }
    )

    private fun credits(tracks: List<TrackEntity>, countOnly: Boolean = false): Map<String, Credit> {
        // fold -> 展示名 / 曲目 ID 集合（保持首次出现顺序）
        val names = LinkedHashMap<String, Credit>()
        val repeated = HashMap<String, List<Credit>>()
        for (track in tracks) {
            val credits = repeated.getOrPut(track.artist) {
                artistsOf(track).mapNotNull { raw ->
                    val fold = AlbumGrouping.fold(raw)
                    if (fold.isEmpty()) null else names.getOrPut(fold) { Credit(raw.trim()) }
                }.distinct() // one folded name per track, even for repeated or aliased tags
            }
            for (i in credits.indices) {
                val credit = credits[i]
                if (countOnly) credit.count++ else credit.ids.add(track.id)
            }
        }
        return names
    }

    private class Credit(val name: String) {
        var count = 0
        val ids = LinkedHashSet<Long>()
    }

    // Only the Room projection (one row per primary key) can count without
    // materializing every artist's ordered set of boxed track IDs.
    fun counts(tracks: List<TrackEntity>, uniqueIds: Boolean = false): List<ArtistCount> =
        credits(tracks, uniqueIds).entries.sortedBy { it.key }.map {
            ArtistCount(it.value.name, if (uniqueIds) it.value.count else it.value.ids.size)
        }

    /**
     * 构建歌手列表。只包含在曲库曲目 artist 字段中实际出现的歌手；
     * 仅作为 albumArtist 出现、没有演唱曲目的名字不会单列。
     */
    fun build(tracks: List<TrackEntity>, albumIndex: AlbumIndex): List<ArtistSummary> {
        val tracksById = tracks.associateBy { it.id }
        val names = credits(tracks)
        // 一次遍历专辑索引，算好每张专辑的归属歌手折叠加集合。
        val albumsToOwners = ArrayList<Pair<ArtistAlbumRef, Set<String>>>()
        for (key in albumIndex.keys) {
            if (key == AlbumKey.UNKNOWN) continue
            val members = membersOf(key, tracksById, albumIndex)
            val owners = LinkedHashSet<String>()
            val albumArtistFold = AlbumGrouping.fold(key.albumArtist)
            if (albumArtistFold.isNotEmpty()) owners.add(albumArtistFold)
            for (track in members) {
                for (raw in artistsOf(track)) {
                    val fold = AlbumGrouping.fold(raw)
                    if (fold.isNotEmpty()) owners.add(fold)
                }
            }
            if (owners.isNotEmpty()) albumsToOwners.add(albumRef(key, members, albumIndex) to owners)
        }

        val albumsByArtist = HashMap<String, MutableList<ArtistAlbumRef>>()
        for ((ref, owners) in albumsToOwners) {
            for (fold in owners) {
                if (fold in names) albumsByArtist.getOrPut(fold) { ArrayList() }.add(ref)
            }
        }

        return names.map { (fold, credit) ->
            val albums = albumsByArtist[fold].orEmpty().sortedWith(albumOrder)
            ArtistSummary(
                name = credit.name,
                trackIds = credit.ids.toList(),
                albumKeys = albums.map { it.key }
            )
        }.sortedWith(artistOrder)
    }

    /**
     * 某位歌手的关联专辑（不含未知专辑桶）。
     * [name] 会先折叠再比较；专辑按年份降序（未知最后）→ 标题自然序返回。
     */
    fun albumsFor(name: String, tracks: List<TrackEntity>, albumIndex: AlbumIndex): List<ArtistAlbumRef> {
        val target = AlbumGrouping.fold(name)
        if (target.isEmpty()) return emptyList()
        val tracksById = tracks.associateBy { it.id }
        val result = ArrayList<ArtistAlbumRef>()
        for (key in albumIndex.keys) {
            if (key == AlbumKey.UNKNOWN) continue
            val members = membersOf(key, tracksById, albumIndex)
            val albumArtistMatches = AlbumGrouping.fold(key.albumArtist) == target
            val songArtistMatches = members.any { track ->
                artistsOf(track).any { raw -> AlbumGrouping.fold(raw) == target }
            }
            if (albumArtistMatches || songArtistMatches) {
                result.add(albumRef(key, members, albumIndex))
            }
        }
        return result.sortedWith(albumOrder)
    }
}
