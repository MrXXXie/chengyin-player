package dev.localaudio.player.data.maintenance

import android.content.Context

/**
 * 应用内引用维护的 Android 实现。
 *
 * 只读写两份 SharedPreferences：
 *  - `playlists`：与现有界面完全相同的格式——每个键是一个歌单名，值是用逗号分隔的曲目 id 串。
 *  - `relink_map`：可选持久化的重关联映射（`old:new,old:new`），供跨重启撤销/重放。
 *
 * 本对象不访问 Room，也绝不删除、移动、重命名或改写任何音频文件；清理失效引用只改歌单文本。
 * 空曲库保护由调用方负责：应用清理前先检查 `InvalidRefPlan.applicable(knownCount)`。
 */
data class RelinkApplyResult(
    val ok: Boolean = true,
    /** 实际被改写（含去重）的歌单名，按名称排序。 */
    val changedPlaylists: List<String> = emptyList(),
    /** 歌单里实际被替换掉的旧 id（去重，按首次出现顺序）。 */
    val changedIds: List<Long> = emptyList(),
    /** 被改写的引用槽位数（旧 id != 新 id 的出现次数，含随后因重复被丢弃的项）。 */
    val rewrittenRefs: Int = 0,
    /** 因映射后重复或原本重复而被去掉的引用数。 */
    val removedDuplicates: Int = 0,
    /** 失败原因；成功时为 null。 */
    val error: String? = null
)

object MaintenanceApplier {
    const val PLAYLISTS_PREFS = "playlists"
    const val RELINK_MAP_PREFS = "relink_map"
    const val FAVORITES = "收藏"
    private const val RELINK_MAP_KEY = "map"

    private fun playlists(context: Context) =
        context.getSharedPreferences(PLAYLISTS_PREFS, Context.MODE_PRIVATE)

    private fun relinkStore(context: Context) =
        context.getSharedPreferences(RELINK_MAP_PREFS, Context.MODE_PRIVATE)

    /**
     * 把歌单 prefs 中所有旧 id 映射为新 id，并在每个歌单内去重保序；不删除任何歌单键。
     * mapping 中的链（a->b、b->c）会先解析为最终目标（a->c、b->c）；环与自映射被丢弃。
     * 非数字脏标记原样保留；非 String 类型的 prefs 条目不动。
     */
    fun applyRelink(context: Context, mapping: Map<Long, Long>): RelinkApplyResult {
        if (mapping.any { (old, new) -> old <= 0L || new <= 0L }) {
            return RelinkApplyResult(ok = false, error = "重关联映射包含无效 ID")
        }
        return try {
            synchronized(dev.localaudio.player.data.playlist.PlaylistStore) {
            val resolved = resolveMapping(mapping)
            if (resolved.isEmpty()) return RelinkApplyResult(ok = true)

            val store = playlists(context)
            val all = store.all
            val editor = store.edit()
            val changedPlaylists = ArrayList<String>()
            val changedIds = LinkedHashSet<Long>()
            var rewrittenRefs = 0
            var removedDuplicates = 0

            for (name in all.keys.sorted()) {
                val value = all[name] as? String ?: continue
                val tokens = value.split(',').filter { it.isNotBlank() }
                if (tokens.isEmpty()) continue

                val out = ArrayList<String>(tokens.size)
                val seen = HashSet<Long>(tokens.size * 2)
                var changed = false

                for (token in tokens) {
                    val id = token.trim().toLongOrNull()
                    if (id == null) {
                        // 保留无法解析的文本，不因重关联而丢弃。
                        out += token
                        continue
                    }
                    val mapped = resolved[id] ?: id
                    if (mapped != id) {
                        changed = true
                        rewrittenRefs++
                        changedIds += id
                    }
                    if (!seen.add(mapped)) {
                        changed = true
                        removedDuplicates++
                        continue
                    }
                    out += mapped.toString()
                }

                if (!changed) continue
                editor.putString(name, out.joinToString(","))
                changedPlaylists += name
            }

            if (changedPlaylists.isEmpty()) return RelinkApplyResult(ok = true)
            val committed = editor.commit()
            if (!committed) {
                return RelinkApplyResult(
                    ok = false,
                    changedPlaylists = changedPlaylists,
                    changedIds = changedIds.toList(),
                    rewrittenRefs = rewrittenRefs,
                    removedDuplicates = removedDuplicates,
                    error = "歌单保存失败"
                )
            }
            RelinkApplyResult(
                ok = true,
                changedPlaylists = changedPlaylists,
                changedIds = changedIds.toList(),
                rewrittenRefs = rewrittenRefs,
                removedDuplicates = removedDuplicates
            )
            }
        } catch (e: Exception) {
            RelinkApplyResult(ok = false, error = e.message?.takeIf { it.isNotBlank() } ?: "重关联写入失败")
        }
    }

    /**
     * 从指定歌单移除失效引用，返回按原顺序排列的被移除 id（含重复出现，供撤销原样写回）。
     *
     * - 歌单不存在、值不是字符串、或写入失败时返回 null（不修改任何内容）。
     * - 没有可移除项时返回空列表。
     * - 「收藏」同样允许清理，但只写回剩余 id（可能为空串），不会删除歌单键本身；其它歌单也不删除。
     *
     * 注意：invalidIds 必须与当前存储的 id 对应。若歌单里还是重关联前的旧 id，
     * 请使用 `InvalidRefPlan.invalidStoredIds(originalIds)`；若已先 applyRelink，则用 `invalidIds()`。
     */
    fun removeInvalid(context: Context, playlistName: String, invalidIds: Set<Long>): List<Long>? {
        if (playlistName.isBlank()) return null
        if (invalidIds.isEmpty()) return if (readPlaylistIds(context, playlistName) != null) emptyList() else null
        return try {
            synchronized(dev.localaudio.player.data.playlist.PlaylistStore) {
            val store = playlists(context)
            val value = store.all[playlistName] as? String ?: return null
            val removed = ArrayList<Long>()
            val kept = ArrayList<Long>()
            for (token in value.split(',')) {
                val id = token.trim().toLongOrNull() ?: continue
                if (id in invalidIds) removed += id else kept += id
            }
            if (removed.isEmpty()) return emptyList()
            val committed = store.edit().putString(playlistName, kept.joinToString(",")).commit()
            if (committed) removed else null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 直接写回原 ids（撤销 removeInvalid 用），保留给定顺序与重复项；不校验歌单是否存在。
     * 返回 commit 是否成功。
     */
    fun restoreIds(context: Context, playlistName: String, ids: List<Long>): Boolean {
        if (playlistName.isBlank()) return false
        return try {
            synchronized(dev.localaudio.player.data.playlist.PlaylistStore) {
                playlists(context).edit().putString(playlistName, ids.joinToString(",")).commit()
            }
        } catch (e: Exception) {
            false
        }
    }

    /** 读取歌单当前 id 列表；歌单不存在或不是字符串时返回 null。 */
    fun readPlaylistIds(context: Context, playlistName: String): List<Long>? {
        if (playlistName.isBlank()) return null
        return try {
            val value = playlists(context).all[playlistName] as? String ?: return null
            value.split(',').mapNotNull { it.trim().takeIf(String::isNotEmpty)?.toLongOrNull() }
        } catch (e: Exception) {
            null
        }
    }

    /** 列出当前所有歌单名（仅值为 String 的键），按名称排序。 */
    fun playlistNames(context: Context): List<String> = try {
        playlists(context).all.filterValues { it is String }.keys.sorted()
    } catch (e: Exception) {
        emptyList()
    }

    // -----------------------------------------------------------------------
    // 重关联映射的持久化（跨重启撤销 / 重放）
    // -----------------------------------------------------------------------

    /** 保存重关联映射；空映射等同于清空。返回 commit 是否成功。 */
    fun saveRelinkMap(context: Context, mapping: Map<Long, Long>): Boolean {
        return try {
            val resolved = resolveMapping(mapping)
            val editor = relinkStore(context).edit()
            if (resolved.isEmpty()) editor.remove(RELINK_MAP_KEY)
            else editor.putString(
                RELINK_MAP_KEY,
                resolved.entries.joinToString(",") { "${it.key}:${it.value}" }
            )
            editor.commit()
        } catch (e: Exception) {
            false
        }
    }

    /** 读取持久化的重关联映射；缺失或损坏时返回空映射。 */
    fun loadRelinkMap(context: Context): Map<Long, Long> {
        return try {
            val raw = relinkStore(context).getString(RELINK_MAP_KEY, "").orEmpty()
            if (raw.isBlank()) return emptyMap()
            val parsed = LinkedHashMap<Long, Long>()
            for (part in raw.split(',')) {
                val sep = part.indexOf(':')
                if (sep <= 0) continue
                val old = part.substring(0, sep).trim().toLongOrNull() ?: continue
                val new = part.substring(sep + 1).trim().toLongOrNull() ?: continue
                if (old > 0L && new > 0L) parsed[old] = new
            }
            resolveMapping(parsed)
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /**
     * 把新映射合并进已持久化的映射并保存，返回合并解析后的完整映射。
     * 同一旧 id 以新传入的目标为准；链会被解析到最终目标。
     */
    fun mergeRelinkMap(context: Context, mapping: Map<Long, Long>): Map<Long, Long> {
        val merged = LinkedHashMap<Long, Long>()
        merged.putAll(loadRelinkMap(context))
        for ((old, new) in mapping) {
            if (old > 0L && new > 0L) merged[old] = new
        }
        val resolved = resolveMapping(merged)
        saveRelinkMap(context, resolved)
        return resolved
    }

    /** 清除持久化的重关联映射。返回 commit 是否成功。 */
    fun clearRelinkMap(context: Context): Boolean {
        return try {
            relinkStore(context).edit().remove(RELINK_MAP_KEY).commit()
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 把映射解析为单步 old -> 最终 new：跟随链、丢弃环/自映射/非正 ID。
     * 只用于应用引用时的等价变换，不涉及任何文件操作。
     */
    private fun resolveMapping(mapping: Map<Long, Long>): Map<Long, Long> {
        val out = LinkedHashMap<Long, Long>()
        for ((old, first) in mapping) {
            if (old <= 0L || first <= 0L) continue
            var target = first
            val visited = HashSet<Long>()
            visited += old
            var steps = 0
            while (target != old && target in mapping && steps < 64) {
                if (!visited.add(target)) {
                    target = old
                    break
                }
                target = mapping.getValue(target)
                steps++
            }
            if (target > 0L && target != old) out[old] = target
        }
        return out
    }
}
