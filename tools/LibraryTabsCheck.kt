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

    println("LibraryTabsCheck PASS: identities, default compatibility, persistence parsing, normalization, move")
}
