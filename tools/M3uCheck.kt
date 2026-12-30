import dev.localaudio.player.data.playlist.M3uCodec
import dev.localaudio.player.data.playlist.M3uEntry
import dev.localaudio.player.data.playlist.M3uMatcher
import dev.localaudio.player.data.playlist.PlaylistNames
import dev.localaudio.player.data.playlist.TrackRef
import java.io.File

// 独立 JVM 自检：只依赖纯 JVM 的 M3uCodec / M3uMatcher / PlaylistNames，不引用 Android 类。
// 运行：kotlinc 编译 3 个纯模块文件 + 本文件后执行 M3uCheckKt（见 _work/ui150-m3u-test/）。

private var checks = 0
private val failures = ArrayList<String>()

private fun expect(condition: Boolean, label: String) {
    checks++
    if (!condition) failures.add(label)
}

private fun expectEq(actual: Any?, expected: Any?, label: String) {
    checks++
    if (actual != expected) failures.add("$label — expected <$expected> but was <$actual>")
}

private fun section(title: String) {
    println("-- $title")
}

private const val ALLOWED_CONTENT = "content://media/external/audio/media/77"

private fun codecCases() {
    section("M3uCodec: BOM / CRLF / EXTINF / PLAYLIST")
    val sample = "\uFEFF#EXTM3U\r\n#PLAYLIST:夜跑\r\n\r\n# 普通注释\r\n#EXTINF:215,周杰伦 - 稻香, 现场版\r\n" +
        "Music/周杰伦/稻香.flac\r\n\r\n#EXTINF:-1,只有标题\r\nsong2.flac\r\n" +
        "#EXTINF:12.6,Artist - Song\r\n$ALLOWED_CONTENT\r\n"
    val parsed = M3uCodec.parse(sample)
    expectEq(parsed.errors, emptyList<String>(), "BOM/CRLF 样本无错误")
    expectEq(parsed.warnings, emptyList<String>(), "BOM/CRLF 样本无告警")
    expectEq(parsed.playlistName, "夜跑", "#PLAYLIST 名称")
    expectEq(parsed.entries.size, 3, "条目数")
    val first = parsed.entries[0]
    expectEq(first.location, "Music/周杰伦/稻香.flac", "相对路径位置行")
    expectEq(first.artist, "周杰伦", "EXTINF 歌手拆分")
    expectEq(first.title, "稻香, 现场版", "标题含逗号时取第一个逗号后的全部")
    expectEq(first.durationSec, 215L, "EXTINF 整秒时长")
    expectEq(first.extra, emptyMap<String, String>(), "extra 默认空")
    val second = parsed.entries[1]
    expectEq(second.location, "song2.flac", "裸文件名位置行")
    expectEq(second.artist, "", "无 ' - ' 时歌手为空")
    expectEq(second.title, "只有标题", "无 ' - ' 时整段作为标题")
    expectEq(second.durationSec, -1L, "-1 时长保留")
    val third = parsed.entries[2]
    expectEq(third.durationSec, 13L, "小数秒四舍五入")
    expectEq(third.location, ALLOWED_CONTENT, "content:// 位置行原样保留")

    section("M3uCodec: baseFolder 纯字符串规范化")
    val withBase = M3uCodec.parse(
        "#EXTM3U\nsub/a.flac\nb.flac\nsub\\c.flac\n$ALLOWED_CONTENT\n../evil.flac\n",
        baseFolder = "Music/Rock/",
    )
    expectEq(
        withBase.entries.map { it.location },
        listOf("Music/Rock/sub/a.flac", "Music/Rock/b.flac", "Music/Rock/sub/c.flac", ALLOWED_CONTENT),
        "baseFolder 拼接/反斜杠/越界跳过",
    )
    expectEq(withBase.errors, emptyList<String>(), "baseFolder 样本无整文件错误")
    expect(withBase.warnings.any { it.contains("..") }, "baseFolder 样本越界告警")
    val docBase = M3uCodec.parse("song.flac\n", baseFolder = "primary:Music")
    expectEq(docBase.entries.single().location, "primary/Music/song.flac", "baseFolder 中 ':' 规范化为 '/'")

    section("M3uCodec: 危险位置行拒绝（http/file/盘符/绝对路径/.. / 不受信任 content）")
    val evil = """
        #EXTM3U
        http://example.com/a.mp3
        https://example.com/a.mp3
        rtsp://example.com/a.mp3
        file:///storage/emulated/0/a.mp3
        C:\Music\a.mp3
        /storage/emulated/0/a.mp3
        ..\secret.flac
        sub/../../secret.flac
        content://com.evil.documents/document/1
        content://com.android.externalstorage.documents/document/primary%3AMusic%2Fa.flac
        content://com.android.providers.media.documents/document/audio%3A12
        content://com.android.providers.downloads.documents/document/msf%3A1
        ftp://host/a.mp3
        #EXTVLCOPT:http-user-agent=x

        #EXTINF:10,Artist - Title
        a/./b//c.flac
    """.trimIndent()
    val rejected = M3uCodec.parse(evil)
    expectEq(rejected.errors, emptyList<String>(), "单条不安全位置行不整文件拒绝")
    expectEq(
        rejected.entries.map { it.location },
        listOf(
            "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fa.flac",
            "content://com.android.providers.media.documents/document/audio%3A12",
            "content://com.android.providers.downloads.documents/document/msf%3A1",
            "a/b/c.flac",
        ),
        "只保留白名单 content:// 与规范化后的合法相对路径",
    )
    expectEq(rejected.entries.last().artist, "Artist", "跳过的行不影响 EXTINF 归属")
    expectEq(rejected.entries.last().title, "Title", "路径规范化后条目仍带标题")
    expectEq(rejected.warnings.size, 10, "10 条不安全位置行各一条告警")
    expect(rejected.warnings.any { it.contains("https://") }, "https 告警")
    expect(rejected.warnings.any { it.contains("file://") }, "file 告警")
    expect(rejected.warnings.any { it.contains("盘符") }, "盘符告警")
    expect(rejected.warnings.any { it.contains("..") }, ".. 越界告警")
    expect(rejected.warnings.any { it.contains("不受信任") }, "content:// authority 告警")
    expect(rejected.entries.none { it.location.startsWith("http") || it.location.startsWith("file") }, "http/file 不进入 entries")
    expect(rejected.entries.none { it.location.contains("..") }, ".. 不进入 entries")

    section("M3uCodec: EXTINF 变体与告警")
    val variants = M3uCodec.parse(
        "#EXTM3U\n#EXTINF:200\nno-comma.flac\n" +
            "#EXTINF:abc,Artist - Broken\nbad-duration.flac\n" +
            "#EXTINF:-5,Artist - Neg\nneg.flac\n" +
            "#EXTINF:10,Artist - Title - Part 2\ndash.flac\n" +
            "#EXTINF:10,NoArtistSong\nplain.flac\n" +
            "#EXTINF:10,OnlyArtist -X\ntrailing.flac\n" +
            "#EXTINF:30,First - One\n#EXTINF:40,Second - Two\noverwrite.flac\n" +
            "#EXTINF:50,Lonely - Tail\n",
    )
    expectEq(variants.errors, emptyList<String>(), "EXTINF 变体无整文件错误")
    expectEq(variants.entries.size, 7, "EXTINF 变体条目数")
    expectEq(variants.entries[0].durationSec, 200L, "无逗号 EXTINF 时长")
    expectEq(variants.entries[0].title, "", "无逗号 EXTINF 标题为空")
    expectEq(variants.entries[1].durationSec, -1L, "非法时长按 -1 处理")
    expect(variants.warnings.any { it.contains("时长无法解析") }, "非法时长告警")
    expectEq(variants.entries[2].durationSec, -1L, "负时长归一为 -1")
    expectEq(variants.entries[3].title, "Title - Part 2", "只按第一个 ' - ' 拆分")
    expectEq(variants.entries[3].artist, "Artist", "只按第一个 ' - ' 拆分歌手")
    expectEq(variants.entries[4].artist, "", "无 ' - ' 时歌手为空（变体）")
    expectEq(variants.entries[4].title, "NoArtistSong", "无 ' - ' 时整段标题（变体）")
    expectEq(variants.entries[5].artist, "", "缺少空格分隔符时不拆歌手")
    expectEq(variants.entries[5].title, "OnlyArtist -X", "缺少空格分隔符时整段作为标题")
    expectEq(variants.entries[6].artist, "Second", "连续 EXTINF 使用最后一条")
    expectEq(variants.entries[6].title, "Two", "连续 EXTINF 标题")
    expectEq(variants.entries[6].durationSec, 40L, "连续 EXTINF 时长")
    expect(variants.warnings.any { it.contains("上一条 #EXTINF") }, "孤立 EXTINF 告警")
    expect(variants.warnings.any { it.contains("末尾的 #EXTINF") }, "文件末尾孤立 EXTINF 告警")

    section("M3uCodec: 控制字符 / bidi 控制符清洗")
    val dirty = M3uCodec.parse("#EXTINF:10,Art\u202Eist - Bad\u0007\nsong.flac\n")
    expectEq(dirty.errors, emptyList<String>(), "控制字符样本无整文件错误")
    expectEq(dirty.entries.size, 1, "控制字符样本条目数")
    val cleaned = dirty.entries[0]
    expectEq(cleaned.artist, "Art ist", "歌手中的 bidi 控制符替换为空格")
    expectEq(cleaned.title, "Bad", "标题尾部控制符被清洗并 trim")
    expect(dirty.warnings.any { it.contains("控制字符") }, "清洗告警")
    expect(cleaned.title.none { it.isISOControl() } && cleaned.artist.none { it.isISOControl() }, "标题/歌手不含控制符")
    val dirtyName = M3uCodec.parse("#PLAYLIST:A\u0007B\nx.flac\n")
    expectEq(dirtyName.playlistName, "A B", "PLAYLIST 名称控制符清洗")
    expect(dirtyName.warnings.any { it.contains("#PLAYLIST") }, "PLAYLIST 清洗告警")

    section("M3uCodec: HLS 整文件拒绝")
    for (tag in listOf(
        "#EXT-X-STREAM-INF:BANDWIDTH=128000",
        "#EXT-X-TARGETDURATION:10",
        "#EXT-X-MEDIA:TYPE=AUDIO",
        "#EXT-X-ENDLIST",
        "#ext-x-version:3",
    )) {
        val result = M3uCodec.parse("#EXTM3U\n#EXTINF:10,A - B\n$ALLOWED_CONTENT\n$tag\nlow.m3u8\n")
        expect(result.entries.isEmpty(), "HLS 标签 $tag：entries 为空")
        expect(result.errors.isNotEmpty() && result.errors[0].contains("HLS"), "HLS 标签 $tag：中文错误")
    }
    val hlsTitle = M3uCodec.parse("#EXTINF:10,A - #EXT-X-STREAM-INF 不是标签\nsong.flac\n")
    expectEq(hlsTitle.entries.size, 1, "标题文本中的 #EXT-X 不触发 HLS 拒绝")
    expectEq(hlsTitle.errors, emptyList<String>(), "标题文本中的 #EXT-X 无错误")
    val longHls = M3uCodec.parse("#EXTM3U\n#EXT-X-STREAM-INF:${"A".repeat(3000)}\nlow.m3u8\n")
    expect(longHls.entries.isEmpty() && longHls.errors.isNotEmpty() && longHls.errors[0].contains("HLS"), "超长 HLS 标签仍整文件拒绝（不因超长行跳过而绕过）")

    section("M3uCodec: 行长 / 大小 / 条目数上限")
    val longLine = M3uCodec.parse("#EXTM3U\n#EXTINF:10,A - ${"x".repeat(2100)}\nsong.flac\n")
    expectEq(longLine.entries.size, 1, "超长 EXTINF 行被跳过，后续位置行仍解析")
    expectEq(longLine.entries[0].location, "song.flac", "超长 EXTINF 丢弃后不污染后续条目")
    expectEq(longLine.entries[0].durationSec, -1L, "超长 EXTINF 丢弃后时长为默认 -1")
    expect(longLine.warnings.any { it.contains("2048") }, "超长行告警")
    val longLocation = M3uCodec.parse("#EXTM3U\n${"a".repeat(3000)}\nok.flac\n")
    expectEq(longLocation.entries.map { it.location }, listOf("ok.flac"), "超长位置行被跳过")
    expect(longLocation.warnings.any { it.contains("2048") }, "超长位置行告警")

    val bigAscii = M3uCodec.parse("#EXTM3U\n" + "a".repeat(M3uCodec.MAX_BYTES))
    expect(bigAscii.entries.isEmpty() && bigAscii.errors.isNotEmpty() && bigAscii.errors[0].contains("2 MB"), "超过 2 MB 整文件拒绝")
    val bigUtf8 = M3uCodec.parse("歌".repeat(M3uCodec.MAX_BYTES / 3 + 1))
    expect(bigUtf8.entries.isEmpty() && bigUtf8.errors.isNotEmpty(), "UTF-8 多字节按字节数计算大小上限")
    val exactlyAtLimit = M3uCodec.parse("a".repeat(M3uCodec.MAX_BYTES))
    expect(exactlyAtLimit.errors.isEmpty(), "恰好 2 MB 不按大小拒绝（单行超长走行告警）")

    val many = buildString {
        append("#EXTM3U\n")
        repeat(M3uCodec.MAX_ENTRIES) { append("s$it.flac\n") }
    }
    val atLimit = M3uCodec.parse(many)
    expectEq(atLimit.entries.size, M3uCodec.MAX_ENTRIES, "恰好 20000 条通过")
    expectEq(atLimit.errors, emptyList<String>(), "恰好 20000 条无错误")
    val overLimit = M3uCodec.parse(many + "one-too-many.flac\n")
    expect(overLimit.entries.isEmpty(), "超过 20000 条 entries 为空")
    expect(overLimit.errors.isNotEmpty() && overLimit.errors[0].contains("20000"), "超过 20000 条中文错误")

    section("M3uCodec: encode / extinf / 往返 / portable")
    val entries = listOf(
        M3uEntry(ALLOWED_CONTENT, title = "稻香, 现场版", artist = "周杰伦", durationSec = 215),
        M3uEntry("Music/Rock/二.flac", title = "二", artist = "", durationSec = -1),
    )
    val encoded = M3uCodec.encode(entries, playlistName = "夜跑")
    expectEq(
        encoded,
        "#EXTM3U\n#PLAYLIST:夜跑\n#EXTINF:215,周杰伦 - 稻香, 现场版\n$ALLOWED_CONTENT\n#EXTINF:-1,二\nMusic/Rock/二.flac\n",
        "encode 精确输出",
    )
    expect(encoded.endsWith("\n") && !encoded.contains("\r"), "encode 以 \\n 结尾且不含 CR")
    expectEq(M3uCodec.extinf(M3uEntry("x", "T", "A", 3)), "#EXTINF:3,A - T", "extinf 行格式")
    expectEq(M3uCodec.extinf(M3uEntry("x", "", "", -1)), "#EXTINF:-1,", "extinf 空标题空歌手")
    expectEq(M3uCodec.extinf(M3uEntry("x", "T", "", 0)), "#EXTINF:0,T", "extinf 0 秒保留")
    expectEq(M3uCodec.extinf(M3uEntry("x", "T", "A", -9)), "#EXTINF:-1,A - T", "extinf 负时长输出 -1")
    expectEq(M3uCodec.encode(emptyList()), "#EXTM3U\n", "空歌单 encode")
    expectEq(M3uCodec.encode(emptyList(), "空歌单", portable = false), "#EXTM3U\n#PLAYLIST:空歌单\n", "空歌单带 PLAYLIST")

    val roundTrip = M3uCodec.parse(M3uCodec.encode(entries, "夜跑"))
    expectEq(roundTrip.errors, emptyList<String>(), "encode→parse 无错误")
    expectEq(roundTrip.playlistName, "夜跑", "encode→parse PLAYLIST 往返")
    expectEq(roundTrip.entries, entries, "encode→parse 条目往返一致")

    // encode 防止换行注入：标题/歌手里的换行与控制符不能产生新行。
    val injected = M3uEntry(
        ALLOWED_CONTENT,
        title = "Title\n#EXTINF:99,Hack - Evil",
        artist = "Artist\r\nhttp://x",
        durationSec = 5,
    )
    val injectedText = M3uCodec.encode(listOf(injected))
    expectEq(injectedText.trimEnd('\n').split("\n").size, 3, "标题/歌手换行不会注入额外行")
    expect(!injectedText.contains("\r"), "encode 输出不含 CR")
    val reinjected = M3uCodec.parse(injectedText)
    expectEq(reinjected.entries.size, 1, "注入样本重解析仍为 1 条")
    expectEq(reinjected.entries[0].location, ALLOWED_CONTENT, "注入样本位置行不变")
    expectEq(reinjected.entries[0].durationSec, 5L, "注入样本时长不变")
    expect(reinjected.entries[0].title.none { it.isISOControl() }, "注入样本标题无控制符")

    // encode 跳过空/含控制符的位置行，其余照常输出。
    val skipped = M3uCodec.encode(listOf(M3uEntry("", "t1"), M3uEntry("a\nb", "t2"), M3uEntry("ok.flac", "t3")))
    expectEq(skipped, "#EXTM3U\n#EXTINF:-1,t3\nok.flac\n", "encode 跳过空/控制符位置行")

    // portable：不改写 content:// 位置行，只把标题/歌手清洗得更严格（NFKC、折叠空白、截断 180）。
    val fancy = M3uEntry(ALLOWED_CONTENT, title = "  Ｈｅｌｌｏ\t\n  World  ", artist = "Ａｒｔｉｓｔ\u202E", durationSec = 7)
    val normalText = M3uCodec.encode(listOf(fancy), portable = false)
    val portableText = M3uCodec.encode(listOf(fancy), portable = true)
    expect(normalText.contains(ALLOWED_CONTENT), "portable=false 保留 content:// 位置行")
    expect(portableText.contains(ALLOWED_CONTENT), "portable=true 保留 content:// 位置行")
    expectEq(
        portableText,
        "#EXTM3U\n#EXTINF:7,Artist - Hello World\n$ALLOWED_CONTENT\n",
        "portable=true 严格清洗标题/歌手",
    )
    expect(!normalText.contains("\u202E"), "portable=false 也去除 bidi 控制符")
    val longPortable = M3uCodec.encode(listOf(M3uEntry(ALLOWED_CONTENT, "字".repeat(300), "A", 1)), portable = true)
    expect(longPortable.contains("#EXTINF:1,A - ${"字".repeat(180)}\n"), "portable=true 截断 180 码点")
    val longNormal = M3uCodec.encode(listOf(M3uEntry(ALLOWED_CONTENT, "字".repeat(600), "A", 1)), portable = false)
    expect(longNormal.contains("#EXTINF:1,A - ${"字".repeat(512)}\n"), "portable=false 截断 512 码点")

    section("M3uCodec: 空输入 / 注释 / authority 白名单")
    val empty = M3uCodec.parse("")
    expect(empty.entries.isEmpty() && empty.warnings.isEmpty() && empty.errors.isEmpty() && empty.playlistName == null, "空文本")
    val commentsOnly = M3uCodec.parse("#EXTM3U\n\n# hello\n#EXTGRP:Rock\n   \n")
    expect(commentsOnly.entries.isEmpty() && commentsOnly.warnings.isEmpty() && commentsOnly.errors.isEmpty(), "纯注释/空行")
    expectEq(
        M3uCodec.localProviders,
        setOf(
            "com.android.externalstorage.documents",
            "com.android.providers.media.documents",
            "com.android.providers.downloads.documents",
        ),
        "localProviders 镜像 LibraryRepository.localProviders 的 3 个 SAF authority",
    )
    expectEq(M3uCodec.MEDIA_AUTHORITY, "media", "MediaStore authority 常量")
    expectEq(
        M3uCodec.allowedContentAuthorities,
        setOf(
            "media",
            "com.android.externalstorage.documents",
            "com.android.providers.media.documents",
            "com.android.providers.downloads.documents",
        ),
        "content:// 允许 MediaStore + 3 个 SAF 文档提供方（与 PlaybackService 一致）",
    )
    val mediaUri = M3uCodec.parse("#EXTM3U\ncontent://media/external/audio/media/77\n")
    expectEq(mediaUri.entries.map { it.location }, listOf("content://media/external/audio/media/77"), "App 导出的 content://media/... 位置行被接受")
    expect(mediaUri.warnings.isEmpty() && mediaUri.errors.isEmpty(), "content://media/... 无告警无错误")
    val lookalikeAuthority = M3uCodec.parse("#EXTM3U\ncontent://media.evil/audio/media/77\n")
    expect(lookalikeAuthority.entries.isEmpty(), "形似 media 的第三方 authority 被拒绝")
    expect(lookalikeAuthority.warnings.any { it.contains("不受信任") }, "形似 media 的 authority 告警")

    // 兼容旧版 LibraryOrdering.playlistText 导出的 M3U8：content://media/... 位置行 + 控制符替换为空格。
    val legacyExport = "#EXTM3U\n#EXTINF:41,歌手 - 新曲 #EXTINF:fake\ncontent://media/6\n"
    val legacy = M3uCodec.parse(legacyExport)
    expectEq(legacy.errors, emptyList<String>(), "旧版导出格式无错误")
    expectEq(legacy.warnings, emptyList<String>(), "旧版导出格式无告警")
    expectEq(legacy.entries.size, 1, "旧版导出格式条目数")
    expectEq(legacy.entries[0].location, "content://media/6", "旧版导出的 content://media/... 位置行被接受")
    expectEq(legacy.entries[0].artist, "歌手", "旧版导出歌手")
    expectEq(legacy.entries[0].title, "新曲 #EXTINF:fake", "旧版导出标题")
    expectEq(legacy.entries[0].durationSec, 41L, "旧版导出时长")
    val legacyReexport = M3uCodec.encode(legacy.entries)
    expectEq(legacyReexport, legacyExport, "旧版导出格式经 encode 往返保持兼容")
}

private fun matcherCases() {
    val hello = TrackRef(1, "content://media/external/audio/media/101", "01 - Hello.flac", "Hello", "Adele", "", 300_000)
    val dupeA = TrackRef(2, "content://media/external/audio/media/102", "Dupe.mp3", "Dupe A", "X", "", 200_000)
    val dupeB = TrackRef(3, "content://media/external/audio/media/103", "Dupe.mp3", "Dupe B", "X", "", 200_400)
    val docRock = TrackRef(
        4,
        "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2FRock%2Fsong.flac",
        "song.flac", "Rock Song", "Doc", "", 180_000,
    )
    val docRoot = TrackRef(
        5,
        "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fsong.flac",
        "song.flac", "Root Song", "Doc", "", 190_000,
    )
    val media1234 = TrackRef(6, "content://media/external/audio/media/1234", "1234.flac", "Media", "M", "", 100_000)
    val tracks = listOf(hello, dupeA, dupeB, docRock, docRoot, media1234)

    fun one(entry: M3uEntry, pool: List<TrackRef> = tracks, base: String? = null) =
        M3uMatcher.plan(listOf(entry), pool, base).matches.single()

    section("M3uMatcher: 优先级 ① URI / ID")
    val exact = one(M3uEntry("content://media/external/audio/media/101"))
    expectEq(exact.track?.id, 1L, "URI 完全相等命中")
    expectEq(exact.candidates.size, 1, "URI 完全相等唯一候选")
    expectEq(exact.candidates[0].score, 100, "URI 完全相等分数 100")
    expect(!exact.ambiguous, "URI 完全相等不歧义")
    // 同时命中 ID 与标题+歌手时取 ID 的最高分，只保留最高分候选。
    val byId = one(M3uEntry("3", title = "Dupe A", artist = "X", durationSec = 200))
    expectEq(byId.track?.id, 3L, "ID 字符串相等命中")
    expectEq(byId.candidates.size, 1, "同分只保留最高分；低分候选不保留")
    expectEq(byId.candidates[0].score, 95, "ID 字符串分数 95")

    section("M3uMatcher: 优先级 ② content:// 尾段 / 文档 ID")
    val crossVolume = one(M3uEntry("content://media/external_primary/audio/media/101"))
    expectEq(crossVolume.track?.id, 1L, "媒体尾段数字跨卷命中")
    expectEq(crossVolume.candidates[0].score, 90, "content:// 尾段分数 90")
    val mediaDoc = one(M3uEntry("content://com.android.providers.media.documents/document/audio%3A1234"))
    expectEq(mediaDoc.track?.id, 6L, "MediaStore 文档 audio:1234 与媒体尾段 1234 命中")
    expectEq(mediaDoc.candidates[0].score, 90, "MediaStore 文档分数 90")
    val docNoTree = one(M3uEntry("content://com.android.externalstorage.documents/document/primary%3AMusic%2FRock%2Fsong.flac"))
    expectEq(docNoTree.track?.id, 4L, "externalstorage 文档树前缀不同但文档 ID 相同命中")
    expectEq(docNoTree.candidates[0].score, 90, "文档 ID 分数 90")
    val unknownAuthority = one(M3uEntry("content://com.example.other/document/primary%3AMusic%2FRock%2Fsong.flac"))
    expectEq(unknownAuthority.track?.id, 4L, "matcher 对 content:// 只做尾段比对（authority 白名单由 M3uCodec 拒绝）")
    expectEq(unknownAuthority.candidates[0].score, 90, "文档 ID 尾段分数 90")

    section("M3uMatcher: 优先级 ③ 相对路径 + baseFolder")
    val relResolved = one(M3uEntry("Rock/song.flac"), base = "Music")
    expectEq(relResolved.track?.id, 4L, "Rock/song.flac + base=Music 命中曲库文档路径 music/rock/song.flac")
    expectEq(relResolved.candidates.size, 1, "相对路径命中后只保留最高分候选")
    expectEq(relResolved.candidates[0].score, 85, "相对路径规则分数 85")
    val relBare = one(M3uEntry("song.flac"), base = "Music")
    expectEq(relBare.track?.id, 5L, "裸文件名 + base=Music 解析为 music/song.flac 命中 docRoot")
    expectEq(relBare.candidates[0].score, 85, "裸文件名 + base 路径分数 85")
    val literal = one(M3uEntry("Other/01 - Hello.flac"), pool = listOf(hello), base = "Other")
    expectEq(literal.track?.id, 1L, "baseFolder + displayName 归一化相等命中")
    expectEq(literal.candidates[0].score, 85, "baseFolder + displayName 分数 85")
    val bodyUp = one(M3uEntry("../secret/song.flac"), base = "Music")
    expect(bodyUp.track == null, "matcher 直接拒绝含 .. 的相对路径")
    // codec(base) → matcher 联动：parse 已拼好 base，plan 不再传 base 也能命中。
    val parsed = M3uCodec.parse("Rock/song.flac\n", baseFolder = "Music")
    val linked = M3uMatcher.plan(parsed.entries, tracks).matches.single()
    expectEq(linked.track?.id, 4L, "codec(baseFolder) → matcher 联动命中")
    expectEq(linked.candidates[0].score, 85, "联动走文档路径规则 85")

    section("M3uMatcher: 优先级 ④ 文件名 / displayName + 时长阈值")
    val byName = one(M3uEntry("any/dir/01 - HELLO.FLAC", durationSec = 300))
    expectEq(byName.track?.id, 1L, "文件名 NFKC + 小写 + 去扩展名命中")
    expectEq(byName.candidates[0].score, 80, "文件名规则分数 80")
    expectEq(byName.candidates[0].reason, "文件名一致且时长吻合", "文件名规则原因")
    val fullWidth = one(M3uEntry("elsewhere/０１ - Ｈｅｌｌｏ.flac", durationSec = 300))
    expectEq(fullWidth.track?.id, 1L, "全角文件名 NFKC 归一后命中")
    val tooFar = one(M3uEntry("elsewhere/01 - Hello.flac", durationSec = 302))
    expect(tooFar.track == null && !tooFar.ambiguous && tooFar.candidates.isEmpty(), "文件名相同但时长差 2000ms 不匹配")
    val unknownDuration = one(M3uEntry("elsewhere/01 - Hello.flac", durationSec = -1))
    expectEq(unknownDuration.track?.id, 1L, "时长未知的单候选文件名仍可匹配")
    expectEq(unknownDuration.candidates[0].score, 75, "时长未知降权为 75")
    val zeroDuration = one(M3uEntry("elsewhere/01 - Hello.flac", durationSec = 0))
    expectEq(zeroDuration.candidates[0].score, 75, "0 秒按未知时长降权")

    val boundary = TrackRef(20, "content://media/external/audio/media/500", "Boundary.flac", "Boundary", "B", "", 301_500)
    val passBoundary = one(M3uEntry("x/Boundary.flac", durationSec = 300), pool = listOf(boundary))
    expectEq(passBoundary.track?.id, 20L, "时长差恰好 1500ms 通过")
    val failBoundary = one(M3uEntry("x/Boundary.flac", durationSec = 300), pool = listOf(boundary.copy(durationMs = 301_501)))
    expect(failBoundary.track == null && !failBoundary.ambiguous, "时长差 1501ms 拒绝")

    section("M3uMatcher: 优先级 ⑤ 标题 + 歌手 + 时长阈值")
    val titleArtist = one(M3uEntry("unknown/blob.bin", title = "Ｈｅｌｌｏ", artist = "adele", durationSec = 301))
    expectEq(titleArtist.track?.id, 1L, "标题+歌手 NFKC/大小写归一命中")
    expectEq(titleArtist.candidates[0].score, 70, "标题+歌手规则分数 70")
    val titleArtistUnknown = one(M3uEntry("unknown/blob.bin", title = "Hello", artist = "Adele", durationSec = -1))
    expectEq(titleArtistUnknown.track?.id, 1L, "标题+歌手时长未知仍可匹配")
    expectEq(titleArtistUnknown.candidates[0].score, 65, "标题+歌手时长未知降权 65")
    val wrongArtist = one(M3uEntry("unknown/blob.bin", title = "Hello", artist = "Someone", durationSec = 300))
    expect(wrongArtist.track == null, "歌手不一致不匹配")
    val wrongDuration = one(M3uEntry("unknown/blob.bin", title = "Hello", artist = "Adele", durationSec = 302))
    expect(wrongDuration.track == null, "标题+歌手一致但时长差 2000ms 不匹配")
    val blankArtist = one(M3uEntry("unknown/blob.bin", title = "Hello", artist = "", durationSec = 300))
    expect(blankArtist.track == null, "歌手为空但曲目有歌手时不按标题+歌手规则匹配")
    val noTitle = one(M3uEntry("unknown/blob.bin", title = "", artist = "Adele", durationSec = 300))
    expect(noTitle.track == null, "空标题不按标题+歌手规则匹配")

    section("M3uMatcher: 歧义不猜 / 候选列表")
    val ambiguous = one(M3uEntry("any/Dupe.mp3", durationSec = 200))
    expect(ambiguous.track == null && ambiguous.ambiguous, "同分多候选 ambiguous=true 且 track=null")
    expectEq(ambiguous.candidates.map { it.track.id }, listOf(2L, 3L), "同分候选保留全部并按 id 排序")
    expect(ambiguous.candidates.all { it.score == 80 }, "歧义候选同分 80")
    val ambiguousUnknown = one(M3uEntry("any/Dupe.mp3", durationSec = -1))
    expect(ambiguousUnknown.track == null && ambiguousUnknown.ambiguous, "时长未知时同名多曲也歧义")
    expect(ambiguousUnknown.candidates.all { it.score == 75 }, "歧义候选同分 75")
    val disambiguated = one(M3uEntry("any/Dupe.mp3", durationSec = 200), pool = listOf(dupeA, dupeB.copy(durationMs = 201_600)))
    expectEq(disambiguated.track?.id, 2L, "一个候选超出时长阈值后唯一命中")
    expect(!disambiguated.ambiguous, "唯一命中不歧义")
    val sameName = listOf(
        TrackRef(30, "content://media/external/audio/media/301", "Same.flac", "Same", "S", "", 120_000),
        TrackRef(31, "content://media/external/audio/media/302", "same.flac", "Same", "S", "", 120_000),
    )
    val exactTie = one(M3uEntry("x/Same.flac", durationSec = 120), pool = sameName)
    expect(exactTie.track == null && exactTie.ambiguous && exactTie.candidates.size == 2, "不同 id 的同名同长曲目歧义")

    section("M3uMatcher: plan 聚合")
    val plan = M3uMatcher.plan(
        listOf(
            M3uEntry("content://media/external/audio/media/102"),
            M3uEntry("content://media/external/audio/media/101"),
            M3uEntry("content://media/external/audio/media/102"),
            M3uEntry("none/whatever.bin", title = "Nothing", artist = "Nobody", durationSec = 5),
            M3uEntry("any/Dupe.mp3", durationSec = 200),
        ),
        listOf(hello, dupeA, dupeB),
    )
    expectEq(plan.total, 5, "plan.total == matches.size")
    expectEq(plan.matchedIds, listOf(2L, 1L), "matchedIds 保序去重")
    expectEq(plan.matchedCount, 2, "matchedCount")
    expectEq(plan.unresolvedCount, 2, "unresolvedCount 含未匹配与歧义")
    expectEq(plan.unmatchedCount, 1, "unmatchedCount")
    expectEq(plan.ambiguousCount, 1, "ambiguousCount")
    expectEq(plan.matches.map { it.entryIndex }, listOf(0, 1, 2, 3, 4), "entryIndex 对应输入顺序")
    expectEq(plan.matches.map { it.entry }, listOf(
        M3uEntry("content://media/external/audio/media/102"),
        M3uEntry("content://media/external/audio/media/101"),
        M3uEntry("content://media/external/audio/media/102"),
        M3uEntry("none/whatever.bin", title = "Nothing", artist = "Nobody", durationSec = 5),
        M3uEntry("any/Dupe.mp3", durationSec = 200),
    ), "plan.matches 保留原条目")
    val emptyPlan = M3uMatcher.plan(emptyList(), tracks)
    expect(emptyPlan.total == 0 && emptyPlan.matchedIds.isEmpty() && emptyPlan.unresolvedCount == 0, "空输入 plan")
    val dupPlan = M3uMatcher.plan(listOf(M3uEntry("content://media/external/audio/media/101"), M3uEntry("content://media/external/audio/media/101")), tracks)
    expectEq(dupPlan.matchedIds, listOf(1L), "重复条目 matchedIds 去重")
    expectEq(dupPlan.unresolvedCount, 0, "重复命中都算已解决")

    section("M3uMatcher: fold / normalizeName")
    expectEq(M3uMatcher.normalizeName("Ｍｕｓｉｃ/01 - Ｈｅｌｌｏ.FLAC"), "01 - hello", "normalizeName NFKC+小写+去路径+去扩展名")
    expectEq(M3uMatcher.normalizeName("dir\\sub\\a.b.mp3"), "a.b", "normalizeName 反斜杠路径与多点扩展名")
    expectEq(M3uMatcher.normalizeName(".nomedia"), ".nomedia", "normalizeName 隐藏文件保留")
    expectEq(M3uMatcher.normalizeName("  Spaced   Name .flac"), "spaced name", "normalizeName 空白折叠与扩展名前空白")
    expectEq(M3uMatcher.normalizeName("noext"), "noext", "normalizeName 无扩展名")
    expectEq(M3uMatcher.normalizeName(""), "", "normalizeName 空串")
    expectEq(M3uMatcher.fold("  Ａ  B\t\nC  "), "a b c", "fold NFKC+空白折叠+小写")
    expectEq(M3uMatcher.fold("A\u200BB\u202EC"), "a b c", "fold 零宽/bidi 控制符转空格")
    expectEq(M3uMatcher.fold("歌　曲"), "歌 曲", "fold 全角空格 NFKC")
}

private fun nameCases() {
    section("PlaylistNames: normalizeName 与保留名")
    expectEq(PlaylistNames.normalize("  夜跑  "), "夜跑", "normalize trim")
    expectEq(PlaylistNames.normalize("a\u0000b\nc\u202Ed"), "abcd", "normalize 去控制符/换行/bidi")
    expectEq(PlaylistNames.normalize("x".repeat(60)), "x".repeat(48), "normalize 限长 48")
    val emoji = "🎵".repeat(50)
    val normalizedEmoji = PlaylistNames.normalize(emoji)
    expectEq(normalizedEmoji.codePointCount(0, normalizedEmoji.length), 48, "normalize 按码点截断 48")
    expectEq(normalizedEmoji.length, 96, "normalize 不拆代理对")
    expectEq(PlaylistNames.normalize("  " + "字".repeat(48) + "  "), "字".repeat(48), "48 字截断前后 trim")
    expectEq(PlaylistNames.MAX_NAME, 48, "MAX_NAME=48")
    expectEq(PlaylistNames.FAVORITES, "收藏", "FAVORITES=收藏")

    expect(PlaylistNames.validate("", emptySet()) != null, "空名拒绝")
    expect(PlaylistNames.validate("   ", emptySet()) != null, "全空白名拒绝")
    expect(PlaylistNames.validate("My/List", emptySet()) != null, "路径分隔符 / 拒绝")
    expect(PlaylistNames.validate("My\\List", emptySet()) != null, "路径分隔符 \\ 拒绝")
    expect(PlaylistNames.validate("a\nb", emptySet()) != null, "换行拒绝")
    expect(PlaylistNames.validate("a\u0007b", emptySet()) != null, "控制符拒绝")
    expect(PlaylistNames.validate("a\u202Eb", emptySet()) != null, "bidi 控制符拒绝")
    expect(PlaylistNames.validate("字".repeat(48), emptySet()) == null, "48 字合法")
    expect(PlaylistNames.validate("字".repeat(49), emptySet()) != null, "49 字拒绝")
    expect(PlaylistNames.validate("夜跑", emptySet()) == null, "合法新名")
    expect(PlaylistNames.validate("收藏", emptySet(), allowFavorites = true) == null, "allowFavorites=true 允许「收藏」")
    val reserved = PlaylistNames.validate("收藏", emptySet(), allowFavorites = false)
    expect(reserved != null && reserved.contains("收藏"), "allowFavorites=false 拒绝保留名并给中文文案")
    expect(PlaylistNames.validate(" 收 藏 ", emptySet(), allowFavorites = false) != null, "忽略空白的保留名形似名也拒绝")
    expect(PlaylistNames.validate("收\u200B藏", emptySet(), allowFavorites = false) != null, "含零宽字符的保留名形似名也拒绝")
    expect(PlaylistNames.validate("收藏夹", emptySet(), allowFavorites = false) == null, "含保留名的更长名称可用")
    val duplicate = PlaylistNames.validate("Rock", setOf("夜跑", "rock"))
    expect(duplicate != null && duplicate.contains("已存在同名歌单"), "折叠重名（忽略大小写）拒绝并给中文文案")
    expect(PlaylistNames.validate("My Playlist", setOf("myplaylist")) != null, "折叠重名（忽略空白）拒绝")
    expect(PlaylistNames.validate("My Playlist", setOf("My Playlist")) != null, "同名已存在拒绝")
    expect(PlaylistNames.validate("Rock", setOf("夜跑"), allowFavorites = false) == null, "合法新名（allowFavorites=false）")
    expect(PlaylistNames.validate("收藏", setOf("收藏"), allowFavorites = true) != null, "收藏已存在时重名拒绝（新建场景）")
    expect(PlaylistNames.isFavorites("收藏"), "精确收藏是保留名")
    expect(PlaylistNames.isFavorites(" 收 藏 "), "忽略空白的收藏形似名是保留名")
    expect(PlaylistNames.isFavorites("收藏\u200B"), "含零宽字符的收藏形似名是保留名")
    expect(!PlaylistNames.isFavorites("收藏夹"), "收藏夹不是保留名")
    expectEq(PlaylistNames.key("My Playlist"), "myplaylist", "key 忽略大小写与空白")
    expectEq(PlaylistNames.key("Ｍｙ　Ｐｌａｙｌｉｓｔ"), "myplaylist", "key NFKC 全角归一")
}

// 静态核对：PlaylistStore 依赖 Android，纯 JVM 测试不编译它；找不到源码时跳过。
private fun sourceCases() {
    section("源码核对: PlaylistStore.kt / M3uCodec 白名单镜像")
    val relativeStore = "app/src/main/java/dev/localaudio/player/data/playlist/PlaylistStore.kt"
    val relativeRepo = "app/src/main/java/dev/localaudio/player/data/LibraryRepository.kt"
    val relativeCodec = "app/src/main/java/dev/localaudio/player/data/playlist/M3uCodec.kt"
    val relativeMatcher = "app/src/main/java/dev/localaudio/player/data/playlist/M3uMatcher.kt"
    var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
    var foundRoot: File? = null
    repeat(6) {
        val current = dir
        if (current != null && File(current, relativeStore).isFile) foundRoot = current
        if (foundRoot == null) dir = current?.parentFile
    }
    val root: File = foundRoot ?: run {
        println("   (跳过源码核对：未从当前目录向上找到 $relativeStore)")
        return
    }
    val store = File(root, relativeStore).readText()
    for (needle in listOf(
        "package dev.localaudio.player.data.playlist",
        "import android.content.SharedPreferences",
        "const val PREFS = \"playlists\"",
        "const val FAVORITES = PlaylistNames.FAVORITES",
        "const val MAX_NAME = PlaylistNames.MAX_NAME",
        "enum class ImportMode { MERGE, REPLACE }",
        "data class ImportResult(val name: String, val added: Int, val skipped: Int, val total: Int)",
        "fun normalizeName(raw: String): String",
        "fun validName(raw: String, existing: Set<String> = emptySet(), allowFavorites: Boolean = true): String?",
        "fun readAll(prefs: SharedPreferences): LinkedHashMap<String, List<Long>>",
        "fun write(prefs: SharedPreferences, name: String, ids: List<Long>): Boolean",
        "fun rename(prefs: SharedPreferences, old: String, new: String): Boolean",
        "fun remove(prefs: SharedPreferences, name: String, expected: List<Long>? = null): Boolean",
        "fun saveFromQueue(prefs: SharedPreferences, name: String, ids: List<Long>): Int",
        "fun importPlanToPlaylist(",
        "ImportMode.MERGE",
        "ImportMode.REPLACE",
        ".commit()",
    )) {
        expect(store.contains(needle), "PlaylistStore.kt 包含: $needle")
    }
    expect(!store.contains(".apply()"), "PlaylistStore.kt 不使用 apply()（需要返回提交结果）")
    expect(!store.contains(".clear()"), "PlaylistStore.kt 不清空 prefs（不得删除其他 key）")
    expect(!store.contains("putLong") && !store.contains("putInt") && !store.contains("putBoolean"), "PlaylistStore.kt 不写非歌单类型 key")
    val codecFile = File(root, relativeCodec)
    val repoFile = File(root, relativeRepo)
    val matcherFile = File(root, relativeMatcher)
    expect(codecFile.isFile && repoFile.isFile && matcherFile.isFile, "源码核对目标文件存在")
    if (codecFile.isFile && repoFile.isFile && matcherFile.isFile) {
        val codecText = codecFile.readText()
        val repoText = repoFile.readText()
        val matcherText = matcherFile.readText()
        for (authority in listOf(
            "com.android.externalstorage.documents",
            "com.android.providers.media.documents",
            "com.android.providers.downloads.documents",
        )) {
            expect(repoText.contains(authority), "LibraryRepository.localProviders 含 $authority")
            expect(codecText.contains(authority), "M3uCodec.localProviders 镜像 $authority")
        }
        expect(codecText.contains("val localProviders: Set<String>"), "M3uCodec 暴露 localProviders 白名单")
        expect(codecText.contains("const val MEDIA_AUTHORITY = \"media\""), "M3uCodec 放行 MediaStore authority")
        expect(codecText.contains("val allowedContentAuthorities: Set<String> = localProviders + MEDIA_AUTHORITY"), "M3uCodec 授权口径 = SAF 3 个 + media")
        val playbackFile = File(root, "app/src/main/java/dev/localaudio/player/playback/PlaybackService.kt")
        if (playbackFile.isFile) {
            val playbackText = playbackFile.readText()
            val allowedBlock = playbackText.substringAfter("ALLOWED_MEDIA_AUTHORITIES = setOf(", "")
            expect(allowedBlock.isNotEmpty(), "PlaybackService.ALLOWED_MEDIA_AUTHORITIES 存在（对齐参照）")
            expect(playbackText.contains("MediaStore.AUTHORITY"), "PlaybackService 放行 MediaStore.AUTHORITY")
            for (authority in listOf(
                "com.android.externalstorage.documents",
                "com.android.providers.media.documents",
                "com.android.providers.downloads.documents",
            )) {
                expect(playbackText.contains(authority), "PlaybackService 放行 $authority")
            }
        } else {
            println("   (跳过 PlaybackService 对齐核对：未找到源码)")
        }
        // M3uCodec/M3uMatcher 必须保持纯 JVM：不得 import android.* 或其它项目文件。
        val foreignImport = Regex("(?m)^import\\s+(?!java\\.|javax\\.|kotlin\\.)(\\S+)")
        expect(!foreignImport.containsMatchIn(codecText), "M3uCodec.kt 只 import JDK/Kotlin（纯 JVM）")
        expect(!foreignImport.containsMatchIn(matcherText), "M3uMatcher.kt 只 import JDK/Kotlin（纯 JVM）")
        expect(!codecText.contains("import android.") && !matcherText.contains("import android."), "纯模块不含 android import")
    }
}

fun main() {
    codecCases()
    matcherCases()
    val uri = "content://media/external/audio/media/812"
    val library = listOf(TrackRef(812, uri, "a.wav", "Test", "Artist", "", 90000))
    fun checkImport(entry: M3uEntry) = M3uMatcher.portable(M3uMatcher.plan(listOf(entry),library)).matchedIds
    check(checkImport(M3uEntry(uri)).isEmpty())
    check(checkImport(M3uEntry(uri,"Other","Artist",90)).isEmpty())
    check(checkImport(M3uEntry(uri,"Test","Artist",10)).isEmpty())
    check(checkImport(M3uEntry(uri,"Test","Artist",90))==listOf(812L))
    nameCases()
    sourceCases()
    if (failures.isNotEmpty()) {
        failures.forEach { System.err.println("FAIL: $it") }
        System.err.println("M3uCheck FAILED: ${failures.size} of $checks checks failed")
        kotlin.system.exitProcess(1)
    }
    println("M3uCheck passed: $checks checks")
}
