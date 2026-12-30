package dev.localaudio.player.data

import java.text.Normalizer
import kotlin.math.abs

internal data class AlbumEdition(val id: Long, val album: String, val artist: String, val year: Int, val count: Int)
internal data class AlbumSong(val title: String, val artist: String, val ms: Long, val disc: Int, val number: Int)
internal data class AlbumOrder(val edition: Long, val ids: List<Long>, val complete: Boolean = true)

internal object AlbumRules {
    /** The display and the playback queue must use the same complete permutation. */
    fun orderedMembers(local: List<TrackEntity>, verifiedIds: List<Long>?): List<TrackEntity> {
        if (verifiedIds == null || verifiedIds.size != local.size) return local
        val byId = local.associateBy { it.id }
        if (byId.size != local.size || byId.keys != verifiedIds.toSet()) return local
        return verifiedIds.map { byId.getValue(it) }
    }

    private val COMPILATION_KEYS = setOf("various artists", "various", "va", "群星", "群星合集", "合辑").map(::key)

    private fun key(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFKC)
        .lowercase().replace(Regex("""\s+"""), " ")

    /** 严格 key 相同，或仅标点/空格不同（compact 非空）。版本的 Live/Remaster/Deluxe 等词仍保留比较。 */
    private fun sameText(a: String, b: String): Boolean {
        if (key(a) == key(b)) return true
        val ca = MatchRules.compact(a)
        return ca.isNotEmpty() && ca == MatchRules.compact(b)
    }

    private fun known(s: String): Boolean {
        val t = s.trim()
        return t.isNotEmpty() && !t.startsWith("未知") && !t.equals("<unknown>", true) &&
            t != "未分类" && t != "—"
    }

    private fun effective(s: String): String = s.trim().takeIf(::known).orEmpty()

    /** 专辑级艺人：ALBUMARTIST 优先，缺省回退 ARTIST（过滤空白与占位值）。 */
    fun artist(t: TrackEntity): String = effective(t.albumArtist).ifBlank { effective(t.artist) }

    /** 逐曲表演者：只有 ARTIST 为空（或 <unknown>）时才回退 ALBUMARTIST；"未知歌手" 等占位值仍会被 eligible 拒绝。 */
    fun performer(t: TrackEntity): String {
        val a = t.artist.trim()
        return if (a.isEmpty() || a.equals("<unknown>", true)) t.albumArtist.trim() else a
    }

    private fun artistKey(s: String): String {
        val parts = MatchRules.artists(Normalizer.normalize(s, Normalizer.Form.NFKC))
            .map(::key).filter { it.isNotEmpty() }.distinct().sorted()
        return if (parts.isEmpty()) key(s) else parts.joinToString("\u0001")
    }

    // "A / B" 这类多艺人写法允许通过；无空格斜杠（AC/DC）仍被 safe() 拒绝。
    private fun safeArtist(s: String): Boolean =
        MatchRules.artists(s).let { parts -> parts.isNotEmpty() && parts.all(MatchRules::safe) }

    fun eligible(tracks: List<TrackEntity>): Boolean {
        if (tracks.isEmpty()) return false
        // Only the album and this query artist leave the device. Mixed credits stay local.
        val queryArtist = albumArtist(tracks)
        if (queryArtist.isNotEmpty() && !safeArtist(queryArtist)) return false
        return tracks.all { t ->
            listOf(t.album, performer(t), t.title).all(::known) &&
                MatchRules.safe(t.album) && t.durationMs > 0
        }
    }

    private fun albumArtistMatches(local: List<TrackEntity>, onlineArtist: String): Boolean {
        val online = artistKey(onlineArtist)
        val declared = local.map { effective(it.albumArtist) }.filter(String::isNotEmpty).map(::artistKey).distinct()
        if (declared.isNotEmpty()) {
            val owner = declared.singleOrNull() ?: return false
            return online == owner || (owner in COMPILATION_KEYS && online in COMPILATION_KEYS)
        }
        val albumKeys = local.map { artistKey(artist(it)) }.distinct()
        val performerKeys = local.map { artistKey(performer(it)) }.distinct()
        if (online in albumKeys) return true
        // 合辑 / 多表演者：线上专辑艺人取某位表演者也可，最终仍由 verify 逐曲严格一一对应兜底。
        if (performerKeys.size > 1 && online in performerKeys) return true
        // 合辑标记（Various Artists / 群星…）与本地合辑 / 多表演者等价。
        if (online in COMPILATION_KEYS) return albumKeys.any { it in COMPILATION_KEYS } || performerKeys.size > 1
        return false
    }

    fun matches(local: List<TrackEntity>, edition: AlbumEdition) =
        edition.id > 0 && local.size == edition.count && eligible(local) &&
            local.all { sameText(it.album, edition.album) && (it.year <= 0 || it.year == edition.year) } &&
            albumArtistMatches(local, edition.artist)

    /** 整张专辑的专辑名（首个有效 album）；用于查询串与校验提示。 */
    fun albumName(local: List<TrackEntity>): String =
        local.firstOrNull { known(it.album) }?.album?.trim().orEmpty()

    /**
     * 专辑级艺人：唯一非空 ALBUMARTIST 优先；否则仅当全体曲目表演者一致时用该表演者；
     * 冲突或多表演者（合辑）返回空串（fail-closed，不做猜测）。
     */
    fun albumArtist(local: List<TrackEntity>): String {
        val explicit = local.map { effective(it.albumArtist) }.filter { it.isNotEmpty() }.distinctBy(::artistKey)
        if (explicit.size == 1) return explicit.first()
        if (explicit.isNotEmpty()) return ""
        val performers = local.map { performer(it) }.filter { known(it) }.distinctBy(::artistKey)
        return if (performers.size == 1) performers.first() else ""
    }

    /** 返回唯一完美匹配（online slot -> local index）；不存在完美匹配或不唯一时返回 null。 */
    private fun uniqueMatching(adj: Array<IntArray>): IntArray? {
        val n = adj.size
        val matchL = IntArray(n) { -1 }
        val matchR = IntArray(n) { -1 }
        fun aug(u: Int, seen: BooleanArray): Boolean {
            for (v in adj[u]) {
                if (seen[v]) continue
                seen[v] = true
                val w = matchR[v]
                if (w < 0 || aug(w, seen)) {
                    matchL[u] = v
                    matchR[v] = u
                    return true
                }
            }
            return false
        }
        for (u in 0 until n) if (!aug(u, BooleanArray(n))) return null
        // 唯一性判定：非匹配边 + 匹配边构成交替有向图 u -> matchR[v]；有环 ⇔ 存在第二个完美匹配。
        val state = IntArray(n) // 0 未访问 1 栈中 2 完成
        fun cyclic(u: Int): Boolean {
            state[u] = 1
            for (v in adj[u]) {
                if (v == matchL[u]) continue
                val w = matchR[v]
                if (w < 0) continue
                if (state[w] == 1) return true
                if (state[w] == 0 && cyclic(w)) return true
            }
            state[u] = 2
            return false
        }
        for (u in 0 until n) if (state[u] == 0 && cyclic(u)) return null
        return matchL
    }

    private fun hasPerfectMatching(adj: Array<IntArray>): Boolean {
        val n = adj.size
        val matchR = IntArray(n) { -1 }
        fun aug(u: Int, seen: BooleanArray): Boolean {
            for (v in adj[u]) {
                if (seen[v]) continue
                seen[v] = true
                val w = matchR[v]
                if (w < 0 || aug(w, seen)) {
                    matchR[v] = u
                    return true
                }
            }
            return false
        }
        return (0 until n).all { aug(it, BooleanArray(n)) }
    }

    fun verify(local: List<TrackEntity>, edition: AlbumEdition, online: List<AlbumSong>): AlbumOrder? {
        if (!matches(local, edition) || online.size != local.size || local.distinctBy { it.id }.size != local.size) return null
        val discs = online.groupBy { it.disc }.toSortedMap()
        if (discs.keys.toList() != (1..discs.size).toList()) return null
        val slots = ArrayList<AlbumSong>(online.size)
        for (songs in discs.values) {
            for ((index, song) in songs.sortedBy { it.number }.withIndex()) {
                if (song.number != index + 1 || song.ms <= 0) return null
                slots += song
            }
        }
        val n = slots.size
        val tTitle = Array(n) { key(local[it].title) }
        val tCompact = Array(n) { MatchRules.compact(local[it].title) }
        val tArtist = Array(n) { artistKey(performer(local[it])) }
        val sTitle = Array(n) { key(slots[it].title) }
        val sCompact = Array(n) { MatchRules.compact(slots[it].title) }
        val sArtist = Array(n) { artistKey(slots[it].artist) }
        fun edges(pred: (AlbumSong, TrackEntity) -> Boolean): Array<IntArray> = Array(n) { i ->
            val s = slots[i]
            (0 until n).filter { j ->
                abs(local[j].durationMs - s.ms) <= 2000 &&
                    (tTitle[j] == sTitle[i] || (tCompact[j].isNotEmpty() && tCompact[j] == sCompact[i])) &&
                    tArtist[j] == sArtist[i] && pred(s, local[j])
            }.toIntArray()
        }
        val base = edges { _, _ -> true }
        uniqueMatching(base)?.let { return AlbumOrder(edition.id, it.map { j -> local[j].id }) }
        if (!hasPerfectMatching(base)) return null
        // 基础匹配不唯一 → 仅用本地碟号/曲号辅助消歧；仍不唯一则拒绝（fail-closed）。
        val discAdj = edges { s, t -> t.discNumber <= 0 || t.discNumber == s.disc }
        uniqueMatching(discAdj)?.let { return AlbumOrder(edition.id, it.map { j -> local[j].id }) }
        val numAdj = edges { s, t ->
            (t.discNumber <= 0 || t.discNumber == s.disc) &&
                (t.trackNumber <= 0 || t.trackNumber == s.number)
        }
        uniqueMatching(numAdj)?.let { return AlbumOrder(edition.id, it.map { j -> local[j].id }) }
        return null
    }

    // Cache only the verified ID sequence. Any relevant tag or membership change invalidates it.
    fun fingerprint(local: List<TrackEntity>): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        java.io.DataOutputStream(java.security.DigestOutputStream(java.io.ByteArrayOutputStream(), md)).use { out ->
            for (t in local.sortedBy { it.id }) {
                out.writeLong(t.id)
                out.writeLong(t.durationMs)
                out.writeInt(t.year)
                out.writeInt(t.discNumber)
                out.writeInt(t.trackNumber)
                for (s in listOf(t.album, t.albumArtist, t.artist, t.title, t.displayName)) {
                    val bytes = s.toByteArray()
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
