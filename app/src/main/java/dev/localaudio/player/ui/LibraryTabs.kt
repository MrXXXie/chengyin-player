package dev.localaudio.player.ui

/**
 * 曲库分类的稳定业务身份。
 *
 * [legacyIndex] 只用于兼容旧版本已经保存的偏好键（style_N、view_N_*），
 * 不参与分类排序或页面渲染逻辑；显示顺序由 [PREFS_KEY] 单独持久化。
 */
enum class LibraryTab(val id: String, val label: String, val legacyIndex: Int) {
    SONGS("songs", "歌曲", 0),
    FOLDERS("folders", "文件夹", 1),
    ARTISTS("artists", "歌手", 2),
    ALBUMS("albums", "专辑", 3),
    PLAYLISTS("playlists", "歌单", 4),
    RECENT("recent", "最近", 5);

    companion object {
        const val PREFS_KEY = "tab_order"
        val DEFAULT_ORDER: List<LibraryTab> = entries.toList()

        fun fromId(id: String?): LibraryTab? = entries.firstOrNull { it.id == id }

        fun fromLegacyIndex(index: Int): LibraryTab? = entries.firstOrNull { it.legacyIndex == index }

        /** 读取持久化顺序：忽略未知项与重复项，缺失的旧分类按默认顺序补到末尾。 */
        fun parseOrder(raw: String?): List<LibraryTab> {
            if (raw.isNullOrBlank()) return DEFAULT_ORDER
            val seen = LinkedHashSet<LibraryTab>()
            for (token in raw.split(',')) fromId(token.trim())?.let { seen.add(it) }
            for (tab in DEFAULT_ORDER) seen.add(tab)
            return seen.toList()
        }

        /** A deep link/restored route outranks the preferred root. Unknown saved IDs are safe. */
        fun entry(explicitId: String?, storedOrder: String?): LibraryTab =
            fromId(explicitId) ?: parseOrder(storedOrder).first()

        /** 对任意传入顺序做去重与缺项补齐，保证永远返回全部 6 个分类且默认兼容。 */
        fun normalizeOrder(order: List<LibraryTab>): List<LibraryTab> {
            val seen = LinkedHashSet<LibraryTab>()
            for (tab in order) seen.add(tab)
            for (tab in DEFAULT_ORDER) seen.add(tab)
            return seen.toList()
        }

        fun encodeOrder(order: List<LibraryTab>): String = normalizeOrder(order).joinToString(",") { it.id }

        fun move(order: List<LibraryTab>, item: LibraryTab, direction: Int): List<LibraryTab> {
            val from = order.indexOf(item)
            val to = from + direction
            if (from < 0 || to !in order.indices) return order
            val next = order.toMutableList()
            next.add(to, next.removeAt(from))
            return next
        }
    }
}
