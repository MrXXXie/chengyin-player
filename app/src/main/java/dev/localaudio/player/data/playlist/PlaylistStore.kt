package dev.localaudio.player.data.playlist

import android.content.SharedPreferences

/** M3U 导入写入模式：MERGE 追加去重；REPLACE 用本次导入结果覆盖（保留歌单「收藏」除外）。 */
enum class ImportMode { MERGE, REPLACE }

/**
 * 一次歌单导入的结果。
 * - [name]：实际写入/命中的歌单 key（名称非法未写入时为归一化后的名字）；
 * - [added]：本次实际写入歌单的曲目数（MERGE 为其中不在原歌单里的数量；REPLACE 为去重后的导入数）；
 * - [skipped]：`输入 ids 数 - added`（输入内重复项 + 已存在于歌单的项；REPLACE 模式仅输入重复项）；
 * - [total]：操作后歌单内的曲目总数（未写入时为原歌单总数）。
 */
data class ImportResult(val name: String, val added: Int, val skipped: Int, val total: Int)

/** 带写入成功标志的导入结果；ok=false 时不得向用户报告成功。 */
data class ImportOutcome(val ok: Boolean, val result: ImportResult)

/** 一次批量的歌单写入结果；单次 commit，失败时不会留下半写状态。 */
data class PlaylistBatchResult(val written: Int, val failed: Int, val removed: Int, val ok: Boolean = true)

/**
 * 歌单存储的唯一 Android 依赖入口：直接操作既有的 `SharedPreferences("playlists")`。
 *
 * 既有格式（必须保持兼容）：`key = 歌单名`，`value = 逗号分隔的 Long 曲目 id`；`"收藏"` 是保留歌单名。
 * 本对象不迁移、不改名、不删除旧 key，也不写入任何额外元数据 key；对所有非歌单 key（非 String 值、
 * 形似保留名的历史 key）只读跳过、原样保留。
 *
 * 注意：
 * - Android 的 SharedPreferences 不保证迭代顺序；[readAll] 保持 `getAll()` 的顺序，并固定把「收藏」放在首位。
 * - 复合读改写（rename / saveFromQueue / importPlanToPlaylist）不是原子的，请由同一线程或串行调用方执行。
 * - 名称规则本体在纯 JVM 的 [PlaylistNames] 中（便于 tools/M3uCheck.kt 无 Android 测试），这里只做包装。
 */
object PlaylistStore {
    const val PREFS = "playlists"
    const val FAVORITES = PlaylistNames.FAVORITES
    const val MAX_NAME = PlaylistNames.MAX_NAME

    /** trim、去控制符、限长 48（按码点截断，不拆代理对）。 */
    fun normalizeName(raw: String): String = PlaylistNames.normalize(raw)

    /**
     * 校验歌单名：合法返回 null，否则返回中文错误文案。
     * 规则：非空、<=48 码点、禁止控制符/换行/不可见 bidi 控制符、禁止 '/' '\\'、折叠重名检查（忽略大小写/空白）；
     * [allowFavorites] 为 false 时禁止把「收藏」用作其他歌单名（改名/新建其他歌单时传 false）。
     */
    fun validName(raw: String, existing: Set<String> = emptySet(), allowFavorites: Boolean = true): String? =
        PlaylistNames.validate(raw, existing, allowFavorites)

    /**
     * 读取全部歌单（只读）。过滤非 Long 的 token、去重保序、保护保留名：
     * - 「收藏」始终存在且位于首位（缺失为空列表）；
     * - 非 String 值（不属于歌单格式）跳过；
     * - 形似「收藏」（忽略大小写/空白后相同）却不是精确 `"收藏"` 的历史 key 跳过（不展示、不删除、不改名）。
     */
    @Synchronized
    fun readAll(prefs: SharedPreferences): LinkedHashMap<String, List<Long>> {
        val all = prefs.all
        val result = LinkedHashMap<String, List<Long>>()
        result[FAVORITES] = parseIds(all[FAVORITES] as? String)
        for ((rawKey, value) in all) {
            val key: String = rawKey ?: continue
            if (key == FAVORITES) continue
            if (value !is String) continue
            if (PlaylistNames.isFavorites(key)) continue
            result[key] = parseIds(value)
        }
        return result
    }

    /**
     * 覆盖写入一个歌单（id 去重保序）。名称非法/与历史非歌单 key 冲突时返回 false。
     * 已存在的旧 key（哪怕含历史遗留字符）原样写回，不迁移；新名称先归一化并复用折叠重名的已有 key。
     * 「收藏」永远只写精确的 `"收藏"` key。不触碰任何其他 key。
     */
    @Synchronized
    fun write(prefs: SharedPreferences, name: String, ids: List<Long>): Boolean {
        val key = resolveKey(prefs, name) ?: return false
        return prefs.edit().putString(key, encodeIds(ids)).commit()
    }

    /** Compare and write under the same lock as import, restore and relinking.
     * null means a new key, never reuse an existing folded alias in that case.
     */
    @Synchronized
    fun writeIfUnchanged(prefs: SharedPreferences, name: String, ids: List<Long>, expected: List<Long>?): Boolean {
        val key = resolveKey(prefs, name) ?: return false
        val all = prefs.all
        if (expected == null) {
            if (key in all || key == FAVORITES) return false
        } else {
            if (key != name || (key != FAVORITES && key !in all)) return false
            if (parseIds(all[key] as? String) != expected) return false
        }
        return prefs.edit().putString(key, encodeIds(ids)).commit()
    }

    /**
     * 重命名歌单：一次 commit 内 remove 旧 key + putString 新 key；保留原 id 串。
     * 禁止改名「收藏」（含形似名）；新名称非法、折叠重名、目标 key 被占用或不存在旧 key 时返回 false。
     */
    @Synchronized
    fun rename(prefs: SharedPreferences, old: String, new: String): Boolean {
        if (old.isEmpty() || PlaylistNames.isFavorites(old)) return false
        val map = prefs.all
        val value = map[old] as? String ?: return false
        val existing = map.keys.filterNotNull().filter { it != old }.toSet()
        if (validName(new, existing, allowFavorites = false) != null) return false
        val target = normalizeName(new)
        if (target.isEmpty() || PlaylistNames.isFavorites(target)) return false
        if (target == old) return true
        if (map.containsKey(target)) return false // 已存在同名 key（含非歌单值），不覆盖
        return prefs.edit().remove(old).putString(target, value).commit()
    }

    /** 删除歌单。禁止删除「收藏」（含形似名）；key 不存在或不是歌单值时返回 false。 */
    @Synchronized
    fun remove(prefs: SharedPreferences, name: String, expected: List<Long>? = null): Boolean {
        if (name.isEmpty() || PlaylistNames.isFavorites(name)) return false
        val map = prefs.all
        val raw = map[name] as? String ?: return false
        if (expected != null && parseIds(raw) != expected) return false
        return prefs.edit().remove(name).commit()
    }

    /**
     * 把播放队列保存为歌单：歌单已存在（含折叠重名）则追加其中没有的曲目，不存在则新建。
     * 返回本次新增的曲目数；名称非法、队列为空或没有新增时返回 0（不写空歌单、不重写未变化的歌单）。
     */
    @Synchronized
    fun saveFromQueue(prefs: SharedPreferences, name: String, ids: List<Long>): Int {
        val key = resolveKey(prefs, name) ?: return 0
        val current = readAll(prefs)[key] ?: emptyList()
        val merged = LinkedHashSet(current)
        var added = 0
        for (id in ids) if (merged.add(id)) added++
        if (added == 0) return 0
        return if (prefs.edit().putString(key, merged.joinToString(",")).commit()) added else 0
    }

    /**
     * 把 M3U 导入计划的曲目 id 写入歌单。
     * - [ImportMode.MERGE]（默认）：在原歌单基础上追加不在其中的曲目（去重保序）；
     * - [ImportMode.REPLACE]：用本次导入的曲目替换原歌单（输入为空时不写，避免误清空）；
     * - 目标名忽略大小写/空白后命中已有歌单（含旧 key）时写入该已有歌单，不产生重复歌单；
     * - 名称去除控制符并 trim 后为空，或含 '/' '\\' 等非法字符时返回 added=0、skipped=输入总数、total=0，不写入；
     * - 保留歌单「收藏」允许 MERGE 追加，但 REPLACE 一律拒绝（等同于清空收藏），返回 added=0；
     * - 提交失败时返回 added=0、skipped=输入总数、total=原曲目数。
     */
    @Synchronized
    fun importPlanToPlaylist(
        prefs: SharedPreferences,
        name: String,
        ids: List<Long>,
        mode: ImportMode = ImportMode.MERGE,
    ): ImportResult = importPlanToPlaylistDetailed(prefs, name, ids, mode).result

    @Synchronized
    fun importPlanToPlaylistDetailed(
        prefs: SharedPreferences,
        name: String,
        ids: List<Long>,
        mode: ImportMode = ImportMode.MERGE,
        expected: Map<String,List<Long>>? = null,
    ): ImportOutcome {
        if (expected != null && expected != readAll(prefs))
            return ImportOutcome(false, ImportResult(name, 0, ids.size, 0))
        val inputCount = ids.size
        val requested = ids.distinct()
        val normalized = normalizeName(name)
        if (normalized.isEmpty() || normalized.contains('/') || normalized.contains('\\')) {
            return ImportOutcome(false, ImportResult(normalized, 0, inputCount, 0))
        }
        val existing = readAll(prefs)
        val folded = PlaylistNames.key(normalized)
        val key = existing.keys.firstOrNull { PlaylistNames.key(it) == folded } ?: normalized
        if (!existing.containsKey(key)) {
            val occupied = prefs.all[key]
            if (occupied != null && occupied !is String) return ImportOutcome(false, ImportResult(key, 0, inputCount, 0))
        }
        val old = existing[key] ?: emptyList()
        if (mode == ImportMode.REPLACE && PlaylistNames.isFavorites(key)) {
            return ImportOutcome(false, ImportResult(key, 0, inputCount, old.size))
        }
        val result: List<Long>
        val added: Int
        when (mode) {
            ImportMode.MERGE -> {
                val known = old.toHashSet()
                val additions = requested.filter { it !in known }
                added = additions.size
                result = if (additions.isEmpty()) old else old + additions
            }
            ImportMode.REPLACE -> {
                added = requested.size
                result = requested
            }
        }
        if (added == 0) return ImportOutcome(true, ImportResult(key, 0, inputCount, old.size))
        val ok = prefs.edit().putString(key, encodeIds(result)).commit()
        return if (ok) ImportOutcome(true, ImportResult(key, added, inputCount - added, result.size))
        else ImportOutcome(false, ImportResult(key, 0, inputCount, old.size))
    }

    /**
     * 批量写入/删除歌单，全部改动在同一个 Editor 中一次 commit。
     * 名称解析、折叠重名、保留名与历史 key 兼容规则与 [write]/[remove] 一致；
     * 某个更新名无法解析时计入 failed，其余仍会在同一次提交中写入。
     */
    @Synchronized
    fun applyChanges(
        prefs: SharedPreferences,
        updates: Map<String, List<Long>>,
        removals: List<String> = emptyList(),
        expected: Map<String,List<Long>>? = null,
    ): PlaylistBatchResult {
        if (expected != null && expected != readAll(prefs))
            return PlaylistBatchResult(0, updates.size, 0, ok = false)
        val map = prefs.all
        val pending = ArrayList<Pair<String, List<Long>>>()
        var failed = 0
        for ((rawName, ids) in updates) {
            val key = resolveKey(prefs, rawName)
            if (key == null) failed++ else pending += key to ids.distinct()
        }
        // Restore must reject the whole replacement before scheduling any removals.
        if (expected != null && (failed > 0 || pending.map { it.first }.distinct().size != pending.size))
            return PlaylistBatchResult(0, updates.size, 0, ok = false)
        val editor = prefs.edit()
        var removed = 0
        for (name in removals) {
            if (name.isEmpty() || PlaylistNames.isFavorites(name)) continue
            if (map[name] !is String) continue
            if (pending.any { it.first == name }) continue
            editor.remove(name)
            removed++
        }
        for ((key, ids) in pending) editor.putString(key, encodeIds(ids))
        if (pending.isEmpty() && removed == 0) return PlaylistBatchResult(0, failed, 0)
        if (!editor.commit()) return PlaylistBatchResult(0, failed + pending.size, 0, ok = false)
        return PlaylistBatchResult(pending.size, failed, removed)
    }

    // ---------------------------------------------------------------------------------------------

    /** 逗号分隔 Long：非法 token 过滤、保序去重；null/空串为空列表。 */
    private fun parseIds(raw: String?): List<Long> {
        if (raw.isNullOrEmpty()) return emptyList()
        val ids = LinkedHashSet<Long>()
        for (token in raw.split(',')) {
            val id = token.toLongOrNull() ?: continue
            ids.add(id)
        }
        return ids.toList()
    }

    private fun encodeIds(ids: List<Long>): String = ids.distinct().joinToString(",")

    /**
     * 把调用方给的名字解析成实际要写入的 SharedPreferences key（纯字符串解析，不写）：
     * 1. 归一化后是保留名「收藏」→ 永远写/读精确的 FAVORITES key（遗留形似 key 不碰）；
     * 2. 精确存在的旧 String key → 原样（兼容旧数据、不迁移）；
     * 3. 去空白后存在的旧 String key → 原样；
     * 4. 新名称含路径分隔符或为空 → null；
     * 5. 折叠重名（忽略大小写/空白）命中已有 String key → 复用该 key；
     * 6. 同名 key 被非歌单值占用 → null（不覆盖）；否则用归一化名。
     */
    private fun resolveKey(prefs: SharedPreferences, rawName: String): String? {
        if (rawName.isEmpty()) return null
        val map = prefs.all
        val normalized = normalizeName(rawName)
        if (normalized.isNotEmpty() && PlaylistNames.isFavorites(normalized)) {
            val existingFavorites = map[FAVORITES]
            return if (existingFavorites == null || existingFavorites is String) FAVORITES else null
        }
        val exact = map[rawName]
        if (exact != null) return if (exact is String) rawName else null
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed != rawName) {
            val trimmedValue = map[trimmed]
            if (trimmedValue != null) return if (trimmedValue is String) trimmed else null
        }
        if (normalized.isEmpty() || normalized.contains('/') || normalized.contains('\\')) return null
        val folded = PlaylistNames.key(normalized)
        for ((rawKey, value) in map) {
            val key: String = rawKey ?: continue
            if (value is String && PlaylistNames.key(key) == folded) return key
        }
        if (map.containsKey(normalized)) return null
        return normalized
    }
}
