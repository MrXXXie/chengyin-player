import dev.localaudio.player.ui.AlbumWallLayout
import dev.localaudio.player.ui.LibraryTab

/** Pure JVM checks for stable library tab identities and persisted display order. */
fun main() {
    check(LibraryTab.entries.size == 6)
    check(LibraryTab.DEFAULT_ORDER.map { it.id } == listOf("songs", "folders", "artists", "albums", "playlists", "recent"))
    check(LibraryTab.DEFAULT_ORDER.map { it.legacyIndex } == listOf(0, 1, 2, 3, 4, 5))
    check(LibraryTab.fromId("folders") == LibraryTab.FOLDERS)
    check(LibraryTab.fromLegacyIndex(4) == LibraryTab.PLAYLISTS)

    // 默认兼容：旧版本没有 tab_order 键。
    check(LibraryTab.parseOrder(null) == LibraryTab.DEFAULT_ORDER)
    check(LibraryTab.parseOrder("") == LibraryTab.DEFAULT_ORDER)

    // 合法自定义顺序保留。
    val custom = listOf(LibraryTab.PLAYLISTS, LibraryTab.SONGS, LibraryTab.RECENT, LibraryTab.FOLDERS, LibraryTab.ALBUMS, LibraryTab.ARTISTS)
    val encoded = LibraryTab.encodeOrder(custom)
    check(encoded == "playlists,songs,recent,folders,albums,artists")
    check(LibraryTab.parseOrder(encoded) == custom)

    // 未知项、重复项忽略；缺失项按默认顺序补齐，不丢分类。
    check(LibraryTab.parseOrder("unknown,playlists,playlists,songs") ==
        listOf(LibraryTab.PLAYLISTS, LibraryTab.SONGS, LibraryTab.FOLDERS, LibraryTab.ARTISTS, LibraryTab.ALBUMS, LibraryTab.RECENT))
    check(LibraryTab.normalizeOrder(listOf(LibraryTab.RECENT, LibraryTab.RECENT)) ==
        listOf(LibraryTab.RECENT, LibraryTab.SONGS, LibraryTab.FOLDERS, LibraryTab.ARTISTS, LibraryTab.ALBUMS, LibraryTab.PLAYLISTS))

    // 移动保持全部元素且越界不改变。
    val moved = LibraryTab.move(LibraryTab.DEFAULT_ORDER, LibraryTab.PLAYLISTS, -2)
    check(moved == listOf(LibraryTab.SONGS, LibraryTab.FOLDERS, LibraryTab.PLAYLISTS, LibraryTab.ARTISTS, LibraryTab.ALBUMS, LibraryTab.RECENT))
    check(LibraryTab.move(LibraryTab.DEFAULT_ORDER, LibraryTab.SONGS, -1) == LibraryTab.DEFAULT_ORDER)
    check(LibraryTab.move(LibraryTab.DEFAULT_ORDER, LibraryTab.RECENT, 1) == LibraryTab.DEFAULT_ORDER)
    check(LibraryTab.move(LibraryTab.DEFAULT_ORDER, LibraryTab.SONGS, 1).first() == LibraryTab.FOLDERS)

    // 每个分类的稳定 legacyIndex 不随显示顺序变化。
    val byId = custom.associateBy { it.id }
    check(byId.getValue("songs").legacyIndex == 0)
    check(byId.getValue("folders").legacyIndex == 1)
    check(byId.getValue("artists").legacyIndex == 2)
    check(byId.getValue("albums").legacyIndex == 3)
    check(byId.getValue("playlists").legacyIndex == 4)
    check(byId.getValue("recent").legacyIndex == 5)

    // Every category can be first. A restored page or a shortcut always outranks that default.
    fun permutations(items: List<LibraryTab>): List<List<LibraryTab>> = if (items.isEmpty()) listOf(emptyList())
        else items.flatMap { head -> permutations(items - head).map { listOf(head) + it } }
    val all = permutations(LibraryTab.DEFAULT_ORDER)
    check(all.size == 720)
    for (order in all) {
        val raw = "retired," + LibraryTab.encodeOrder(order) + "," + order.first().id
        check(LibraryTab.entry(null, raw) == order.first())
        check(LibraryTab.entry("unknown", raw) == order.first())
        for (target in LibraryTab.entries) check(LibraryTab.entry(target.id, raw) == target)
    }
    var widths = 0
    for (indexed in listOf(true, false)) for (font in listOf(.85f, 1f, 1.15f, 1.3f, 1.55f, 2f, 3f)) {
        var previous = 1
        for (w in 0..1600) {
            val cols = AlbumWallLayout.columns(w.toFloat(), font, indexed)
            check(cols in previous..8)
            check(cols == 1 || (w - AlbumWallLayout.START_DP - AlbumWallLayout.endDp(indexed) -
                (cols-1) * AlbumWallLayout.GAP_DP) / cols >= kotlin.math.ceil(120f * font.coerceAtLeast(1f)).toInt())
            previous = cols
            widths++
        }
    }
    check(AlbumWallLayout.columns(312f, 1f, true) == 2) // 360dp phone, 48dp rail
    check(AlbumWallLayout.columns(312f, 2f, true) == 1)
    check(AlbumWallLayout.columns(732f, 1f, true) > 3)
    println("LibraryTabsCheck PASS: 720 root permutations, override precedence, $widths measured-width/font cases")
}
