import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.maintenance.DuplicateConfidence
import dev.localaudio.player.data.maintenance.DuplicateFinder
import dev.localaudio.player.data.maintenance.InvalidRefs
import dev.localaudio.player.data.maintenance.LibraryText
import dev.localaudio.player.data.maintenance.RelinkPlanner

/*
 * 曲库维护纯逻辑的独立 JVM 检查（不依赖 Android / Room / Gradle）。
 * 覆盖：LibraryText、RelinkPlanner、DuplicateFinder、InvalidRefs。
 * 所有断言失败均抛 IllegalStateException，进程以非 0 退出。
 */

private fun track(
    id: Long,
    title: String = "Song",
    artist: String = "Artist",
    album: String = "Album",
    durationMs: Long = 200_000L,
    sizeBytes: Long = 10_000_000L,
    displayName: String = "song.flac",
    addedOrder: Long = id
) = TrackEntity(
    id = id,
    title = title,
    artist = artist,
    album = album,
    durationMs = durationMs,
    mimeType = "audio/flac",
    sizeBytes = sizeBytes,
    displayName = displayName,
    addedOrder = addedOrder
)

private fun checkText() {
    // NFKC + trim + lowercase + 空白折叠
    check(LibraryText.fold("  ＡＢＣ　 Song  ") == "abc song") { "fold NFKC/case/space" }
    check(LibraryText.fold("LIVE") == "live") { "fold lowercase" }
    check(LibraryText.fold("") == "") { "fold empty" }

    // 标题键：去标点与空白
    check(LibraryText.titleKey("晴天（Live）!!") == "晴天live") { "titleKey fullwidth punctuation" }
    check(LibraryText.titleKey(" 晴天 (LIVE) ") == "晴天live") { "titleKey spaces/case" }
    check(LibraryText.titleKey("A-B_C") == "abc") { "titleKey symbols" }
    check(LibraryText.titleKey("《夜曲》") == "夜曲") { "titleKey book marks" }

    // 文件名键：去扩展名、折叠空白
    check(LibraryText.fileKey("01.  Track   Name.FLAC") == "01. track name") { "fileKey extension/space" }
    check(LibraryText.fileKey("Song Title.flac") == "song title") { "fileKey simple" }
    check(LibraryText.fileKey("无扩展名") == "无扩展名") { "fileKey no extension" }
    check(LibraryText.fileKey("dir/Sub/Song.MP3") == "song") { "fileKey path segment" }

    // 版本标记（英文按词边界）
    check(LibraryText.variantTags("晴天 (Live)") == setOf("live")) { "tag live" }
    check(LibraryText.variantTags("Alive") == emptySet<String>()) { "tag Alive must not match live" }
    check(LibraryText.variantTags("Deliver") == emptySet<String>()) { "tag Deliver must not match live" }
    check(LibraryText.variantTags("晴天 现场版") == setOf("现场")) { "tag 现场" }
    check(LibraryText.variantTags("Song (Remastered)") == setOf("remaster")) { "tag remastered" }
    check(LibraryText.variantTags("Song (伴奏)") == setOf("伴奏")) { "tag 伴奏" }
    check(LibraryText.variantTags("Song (Remix)") == setOf("remix")) { "tag remix" }
    check(LibraryText.variantTags("Song (混音)") == setOf("混音")) { "tag 混音" }
    check(LibraryText.variantTags("Song (重制版)") == setOf("重制")) { "tag 重制" }
    check(LibraryText.variantTags("Song (Instrumental)") == setOf("instrumental")) { "tag instrumental" }
    check(LibraryText.variantTags("Song (Acoustic)") == setOf("acoustic")) { "tag acoustic" }
    check(LibraryText.variantTags("Song (翻唱)") == setOf("翻唱")) { "tag 翻唱" }
    check(LibraryText.variantTags("Song (Cover)") == setOf("cover")) { "tag cover" }
    check(LibraryText.variantTags("Song (Demo)") == setOf("demo")) { "tag demo" }
    check(LibraryText.variantTags("Song (Live) [Remix]") == setOf("live", "remix")) { "tag combined" }
    check(LibraryText.variantTags("Song (Live)") != LibraryText.variantTags("Song (Remix)")) { "tag versions differ" }
    println("PASS: LibraryText (fold/titleKey/fileKey/variantTags)")
}

private fun checkRelink() {
    // ① 同文件大小唯一 -> 100 auto
    val old1 = track(1, title = "Hello", artist = "A", album = "Al", durationMs = 200_000, sizeBytes = 1000, displayName = "Hello.flac")
    val new101 = track(101, title = "hello", artist = "a", album = "al", durationMs = 200_400, sizeBytes = 1000, displayName = "ｈｅｌｌｏ.flac")
    val p1 = RelinkPlanner.plan(listOf(old1), listOf(new101))
    check(p1.matches.size == 1 && p1.ambiguous.isEmpty() && p1.unresolvedOldIds.isEmpty()) { "relink 100 shape" }
    val m1 = p1.matches.single()
    check(m1.oldId == 1L && m1.newId == 101L && m1.score == 100 && m1.auto) { "relink 100 auto" }
    check(m1.candidates == listOf(101L)) { "relink 100 candidates" }
    check(p1.mapping() == mapOf(1L to 101L)) { "relink 100 mapping" }
    check(p1.allMapping() == mapOf(1L to 101L)) { "relink 100 allMapping" }
    check(m1.reason.isNotBlank()) { "relink 100 reason" }

    // ② 同名同大小、时长差 >500 -> 95 auto（无第二候选，分差视为满足）
    val old2 = track(2, title = "Song2", artist = "A", album = "Al", durationMs = 100_000, sizeBytes = 2000, displayName = "s2.flac")
    val new102 = track(102, title = "Song2", artist = "A", album = "Al", durationMs = 101_000, sizeBytes = 2000, displayName = "s2.flac")
    val p2 = RelinkPlanner.plan(listOf(old2), listOf(new102))
    check(p2.matches.single().score == 95 && p2.matches.single().auto) { "relink 95 auto" }
    check(p2.mapping() == mapOf(2L to 102L)) { "relink 95 mapping" }

    // ③ 同名、不同大小、时长差 <=1000、标题相同 -> 90，需确认
    val old3 = track(3, title = "Song3", artist = "A", album = "Al", durationMs = 100_000, sizeBytes = 3000, displayName = "s3.flac")
    val new103 = track(103, title = "Song3", artist = "A", album = "Al", durationMs = 100_900, sizeBytes = 3500, displayName = "s3.flac")
    val p3 = RelinkPlanner.plan(listOf(old3), listOf(new103))
    val m3 = p3.matches.single()
    check(m3.score == 90 && !m3.auto && m3.newId == 103L) { "relink 90 needs confirmation" }
    check(p3.ambiguous.isEmpty()) { "relink 90 not ambiguous" }
    check(p3.mapping().isEmpty()) { "relink 90 not auto-applied" }
    check(p3.allMapping() == mapOf(3L to 103L)) { "relink 90 in allMapping" }
    check(p3.pendingConfirmationCount == 1) { "relink 90 pending" }

    // 歧义：两个新曲目同分 -> ambiguous，不进入 auto / mapping / allMapping
    val old4 = track(4, title = "Dup", artist = "B", album = "B", durationMs = 300_000, sizeBytes = 4000, displayName = "dup.flac")
    val new104 = track(104, title = "Dup", artist = "B", album = "B", durationMs = 300_100, sizeBytes = 4000, displayName = "dup.flac")
    val new105 = track(105, title = "Dup", artist = "B", album = "B", durationMs = 300_200, sizeBytes = 4000, displayName = "DUP.FLAC")
    val p4 = RelinkPlanner.plan(listOf(old4), listOf(new104, new105))
    check(p4.matches.isEmpty()) { "ambiguous must not be in matches" }
    val a4 = p4.ambiguous.single()
    check(a4.oldId == 4L && a4.score == 100 && !a4.auto) { "ambiguous entry" }
    check(a4.candidates == listOf(104L, 105L) && a4.newId == 104L) { "ambiguous candidates sorted" }
    check(p4.mapping().isEmpty() && p4.allMapping().isEmpty()) { "ambiguous excluded from mappings" }
    check(p4.unresolvedOldIds.isEmpty()) { "ambiguous not unresolved" }

    // 与第二候选分差 <10 -> 不 auto；分差 >=10 -> auto
    val old5 = track(5, title = "Gap", artist = "C", album = "G", durationMs = 500_000, sizeBytes = 5000, displayName = "gap.flac")
    val new106 = track(106, title = "Gap", artist = "C", album = "G", durationMs = 500_100, sizeBytes = 5000, displayName = "gap.flac") // 100
    val new107 = track(107, title = "Gap", artist = "C", album = "G", durationMs = 500_900, sizeBytes = 5000, displayName = "gap.flac") // 95
    val p5 = RelinkPlanner.plan(listOf(old5), listOf(new106, new107))
    val m5 = p5.matches.single()
    check(m5.newId == 106L && m5.score == 100 && !m5.auto) { "gap 5 must not auto" }
    check(p5.mapping().isEmpty()) { "gap 5 mapping empty" }
    check(p5.allMapping() == mapOf(5L to 106L)) { "gap 5 still confirmable" }

    val old6 = track(6, title = "Ten", artist = "C", album = "T", durationMs = 500_000, sizeBytes = 6000, displayName = "ten.flac")
    val new108 = track(108, title = "Ten", artist = "C", album = "T", durationMs = 500_300, sizeBytes = 6000, displayName = "ten.flac") // 100
    val new109 = track(109, title = "Ten", artist = "C", album = "T", durationMs = 500_500, sizeBytes = 6500, displayName = "ten.flac") // 90
    val p6 = RelinkPlanner.plan(listOf(old6), listOf(new108, new109))
    val m6 = p6.matches.single()
    check(m6.newId == 108L && m6.score == 100 && m6.auto) { "gap 10 must auto" }
    check(p6.mapping() == mapOf(6L to 108L)) { "gap 10 mapping" }

    // 标题冲突：即使文件名/大小/时长完全一致也拒绝
    val old7 = track(7, title = "TitleA", artist = "X", album = "Al", durationMs = 100_000, sizeBytes = 7000, displayName = "same.flac")
    val new110 = track(110, title = "TitleB", artist = "X", album = "Al", durationMs = 100_000, sizeBytes = 7000, displayName = "same.flac")
    val p7 = RelinkPlanner.plan(listOf(old7), listOf(new110))
    check(p7.matches.isEmpty() && p7.ambiguous.isEmpty() && p7.unresolvedOldIds == listOf(7L)) { "title conflict rejected" }

    // 歌手冲突：双方非空且不相等 -> 拒绝
    val old8 = track(8, title = "Track8", artist = "ArtistA", album = "Album8", durationMs = 100_000, sizeBytes = 8000, displayName = "a8.flac")
    val new111 = track(111, title = "track8", artist = "ArtistB", album = "Album8", durationMs = 100_500, sizeBytes = 9000, displayName = "b8.flac")
    val p8 = RelinkPlanner.plan(listOf(old8), listOf(new111))
    check(p8.matches.isEmpty() && p8.ambiguous.isEmpty() && p8.unresolvedOldIds == listOf(8L)) { "artist conflict rejected" }

    // ④ 标题+歌手（一方为空）+专辑+时长 <=1500 -> 85
    val old9 = track(9, title = "Track9", artist = "", album = "Album9", durationMs = 100_000, sizeBytes = 9000, displayName = "a9.flac")
    val new112 = track(112, title = "track9", artist = "Someone", album = "album9", durationMs = 101_200, sizeBytes = 9500, displayName = "b9.flac")
    val p9 = RelinkPlanner.plan(listOf(old9), listOf(new112))
    val m9 = p9.matches.single()
    check(m9.score == 85 && !m9.auto && m9.newId == 112L) { "relink 85 one-side-empty artist" }
    check(p9.mapping().isEmpty() && p9.allMapping() == mapOf(9L to 112L)) { "relink 85 only allMapping" }

    // ⑤ 标题+歌手相同+时长 <=1500（专辑不同）-> 80，不进入 allMapping
    val old10 = track(10, title = "Track10", artist = "ArtistZ", album = "AlbumA", durationMs = 100_000, sizeBytes = 10_000, displayName = "a10.flac")
    val new113 = track(113, title = "track10", artist = "artistz", album = "AlbumB", durationMs = 101_000, sizeBytes = 11_000, displayName = "b10.flac")
    val p10 = RelinkPlanner.plan(listOf(old10), listOf(new113))
    val m10 = p10.matches.single()
    check(m10.score == 80 && !m10.auto && m10.newId == 113L) { "relink 80" }
    check(p10.mapping().isEmpty() && p10.allMapping().isEmpty()) { "relink 80 not confirmable mapping" }

    // 旧 id 仍在当前曲库：不输出（即使另有新候选可匹配）
    val old11 = track(11, title = "Stay", artist = "S", album = "StayAl", durationMs = 120_000, sizeBytes = 11_000, displayName = "stay.flac")
    val new114 = track(114, title = "Stay", artist = "S", album = "StayAl", durationMs = 120_100, sizeBytes = 11_000, displayName = "STAY.flac")
    val p11 = RelinkPlanner.plan(listOf(old11), listOf(old11, new114))
    check(p11.matches.isEmpty() && p11.ambiguous.isEmpty() && p11.unresolvedOldIds.isEmpty()) { "old id still present skipped" }
    check(11L !in p11.mapping() && 11L !in p11.allMapping()) { "old id still present not mapped" }

    // 混合顺序：matches / unresolved 保持 oldTracks 顺序
    val old22 = track(22, title = "Nothing", artist = "N", album = "N", durationMs = 10_000, sizeBytes = 123, displayName = "nothing.ogg")
    val mixed = RelinkPlanner.plan(listOf(old1, old3, old22), listOf(new101, new103))
    check(mixed.matches.map { it.oldId } == listOf(1L, 3L)) { "matches order" }
    check(mixed.unresolvedOldIds == listOf(22L)) { "unresolved order" }
    println("PASS: RelinkPlanner (100/95/90/85/80, ambiguity, gap, conflicts, skip-existing)")
}

private fun checkDuplicate() {
    // EXACT_METADATA：fold(displayName)+size 相同（即使标题/时长不同），keep 取最小 id
    val exactA = track(9, title = "One", artist = "A", album = "X", durationMs = 100_000, sizeBytes = 1111, displayName = "Same Name.flac")
    val exactB = track(3, title = "Other Title", artist = "B", album = "Y", durationMs = 400_000, sizeBytes = 1111, displayName = " same   name.FLAC ")
    val rExact = DuplicateFinder.find(listOf(exactA, exactB))
    check(rExact.groups.size == 1 && rExact.totalGroups == 1) { "exact group count" }
    val gExact = rExact.groups.single()
    check(gExact.confidence == DuplicateConfidence.EXACT_METADATA) { "exact confidence" }
    check(gExact.trackIds == listOf(3L, 9L) && gExact.suggestedKeepId == 3L) { "exact ids/keep" }
    check(gExact.reason.contains("未做内容哈希")) { "exact reason warns no content hash" }
    check(rExact.duplicateTrackCount == 1 && rExact.affectedTrackCount == 2) { "exact counts" }

    // 没有 size 数据：不得归入 EXACT_METADATA（此例落到 POSSIBLE）
    val noSizeA = track(1, title = "NoSize", artist = "A", album = "Z", durationMs = 200_000, sizeBytes = 0, displayName = "nosize.flac")
    val noSizeB = track(2, title = "NoSize", artist = "A", album = "Z", durationMs = 200_500, sizeBytes = 0, displayName = "nosize.flac")
    val rNoSize = DuplicateFinder.find(listOf(noSizeA, noSizeB))
    val gNoSize = rNoSize.groups.single()
    check(gNoSize.confidence == DuplicateConfidence.POSSIBLE) { "missing size must not be EXACT" }
    check(gNoSize.trackIds == listOf(1L, 2L) && gNoSize.suggestedKeepId == 1L) { "missing size possible ids" }

    // LIKELY：同 size(>0) + 同 titleKey + 时长差<=500
    val likelyA = track(4, title = "Sky", artist = "A", album = "X", durationMs = 100_000, sizeBytes = 2222, displayName = "sky.flac")
    val likelyB = track(5, title = "sky!!", artist = "B", album = "Y", durationMs = 100_400, sizeBytes = 2222, displayName = "sky-renamed.flac")
    val rLikely = DuplicateFinder.find(listOf(likelyA, likelyB))
    val gLikely = rLikely.groups.single()
    check(gLikely.confidence == DuplicateConfidence.LIKELY && gLikely.trackIds == listOf(4L, 5L)) { "likely group" }
    check(gLikely.suggestedKeepId == 4L && rLikely.duplicateTrackCount == 1) { "likely keep/count" }

    // POSSIBLE：titleKey + 歌手 + 专辑 + 版本标记相同 + 时长差<=1500（名称/大小不同）
    val possibleA = track(6, title = "Moon", artist = "A", album = "X", durationMs = 100_000, sizeBytes = 3333, displayName = "moon.flac")
    val possibleB = track(7, title = "moon", artist = "a", album = "x", durationMs = 101_400, sizeBytes = 4444, displayName = "moon-copy.flac")
    val rPossible = DuplicateFinder.find(listOf(possibleA, possibleB))
    val gPossible = rPossible.groups.single()
    check(gPossible.confidence == DuplicateConfidence.POSSIBLE && gPossible.trackIds == listOf(6L, 7L)) { "possible group" }
    check(gPossible.suggestedKeepId == 6L) { "possible keep" }

    // 不同版本标记不归组（Live vs Remix）
    val liveTrack = track(8, title = "Star (Live)", artist = "A", album = "X", durationMs = 100_000, sizeBytes = 5555, displayName = "star-live.flac")
    val remixTrack = track(9, title = "Star (Remix)", artist = "A", album = "X", durationMs = 100_000, sizeBytes = 6666, displayName = "star-remix.flac")
    val rVersions = DuplicateFinder.find(listOf(liveTrack, remixTrack))
    check(rVersions.groups.isEmpty() && rVersions.duplicateTrackCount == 0) { "different versions must not group" }

    // 相同版本标记（大小写/标点不同）可归入 POSSIBLE
    val liveCopy = track(11, title = "star (live)", artist = "a", album = "x", durationMs = 101_000, sizeBytes = 7777, displayName = "Star Live Copy.flac")
    val rLive = DuplicateFinder.find(listOf(liveTrack, liveCopy))
    val gLive = rLive.groups.single()
    check(gLive.confidence == DuplicateConfidence.POSSIBLE && gLive.trackIds == listOf(8L, 11L)) { "same live version groups" }

    // 同一曲只进入一个最高置信度组：EXACT 组之外的潜在 POSSIBLE 伙伴不成组
    val multiP = track(20, title = "Echo (Live)", artist = "A", album = "X", durationMs = 200_000, sizeBytes = 8888, displayName = "echo.flac")
    val multiQ = track(21, title = "Echo (Live)", artist = "A", album = "X", durationMs = 200_100, sizeBytes = 8888, displayName = "ECHO.FLAC")
    val multiR = track(22, title = "Echo (Live)", artist = "A", album = "X", durationMs = 200_200, sizeBytes = 9999, displayName = "echo live alt.flac")
    val rMulti = DuplicateFinder.find(listOf(multiP, multiQ, multiR))
    check(rMulti.groups.size == 1) { "only one highest group" }
    val gMulti = rMulti.groups.single()
    check(gMulti.confidence == DuplicateConfidence.EXACT_METADATA && gMulti.trackIds == listOf(20L, 21L)) { "exact wins over possible" }
    check(rMulti.groups.count { 20L in it.trackIds } == 1) { "track appears once" }
    check(rMulti.groups.none { 22L in it.trackIds }) { "r not grouped with assigned track" }

    // 最高置信度为 LIKELY，潜在 POSSIBLE 伙伴不成组
    val riverP = track(30, title = "River", artist = "A", album = "X", durationMs = 300_000, sizeBytes = 1234, displayName = "river.flac")
    val riverQ = track(31, title = "river!!", artist = "B", album = "Y", durationMs = 300_300, sizeBytes = 1234, displayName = "river-2.flac")
    val riverR = track(32, title = "River", artist = "A", album = "X", durationMs = 300_100, sizeBytes = 4321, displayName = "river-alt.flac")
    val rRiver = DuplicateFinder.find(listOf(riverP, riverQ, riverR))
    val gRiver = rRiver.groups.single()
    check(gRiver.confidence == DuplicateConfidence.LIKELY && gRiver.trackIds == listOf(30L, 31L)) { "likely wins over possible" }
    check(rRiver.groups.count { 30L in it.trackIds } == 1 && rRiver.groups.none { 32L in it.trackIds }) { "river single group" }

    // suggestedKeepId 取最小 id，与输入顺序无关
    val unsorted = listOf(
        track(50, title = "Keep", artist = "A", album = "X", durationMs = 10_000, sizeBytes = 5050, displayName = "keep.flac"),
        track(12, title = "Keep", artist = "B", album = "Y", durationMs = 20_000, sizeBytes = 5050, displayName = "KEEP.FLAC"),
        track(33, title = "Keep", artist = "C", album = "Z", durationMs = 30_000, sizeBytes = 5050, displayName = "keep.flac")
    )
    val rKeep = DuplicateFinder.find(unsorted)
    val gKeep = rKeep.groups.single()
    check(gKeep.trackIds == listOf(12L, 33L, 50L) && gKeep.suggestedKeepId == 12L) { "keep min id" }
    check(rKeep.duplicateTrackCount == 2) { "keep duplicate count" }

    // 时长容差按组内两两满足，禁止链式扩散：1(1000) 2(1400) 3(1800) -> 仅 [1,2] 成组
    val chain1 = track(1, title = "Chain", artist = "A", album = "X", durationMs = 1000, sizeBytes = 9000, displayName = "chain1.flac")
    val chain2 = track(2, title = "Chain", artist = "A", album = "X", durationMs = 1400, sizeBytes = 9000, displayName = "chain2.flac")
    val chain3 = track(3, title = "Chain", artist = "A", album = "X", durationMs = 1800, sizeBytes = 9000, displayName = "chain3.flac")
    val rChain = DuplicateFinder.find(listOf(chain1, chain2, chain3))
    val gChain = rChain.groups.single()
    check(gChain.confidence == DuplicateConfidence.LIKELY && gChain.trackIds == listOf(1L, 2L)) { "no chain grouping" }
    check(rChain.groups.none { 3L in it.trackIds }) { "chain3 not grouped" }

    // 输入重复同一 track.id 只算一次
    val rDupInput = DuplicateFinder.find(listOf(exactA, exactA))
    check(rDupInput.groups.isEmpty() && rDupInput.duplicateTrackCount == 0) { "same id only once in report" }

    // 完全不同：无组
    val unique = DuplicateFinder.find(listOf(
        track(1, title = "Alpha", artist = "A", album = "X", durationMs = 10_000, sizeBytes = 100, displayName = "a.flac"),
        track(2, title = "Beta", artist = "B", album = "Y", durationMs = 20_000, sizeBytes = 200, displayName = "b.flac")
    ))
    check(unique.groups.isEmpty() && unique.duplicateTrackCount == 0 && unique.totalGroups == 0) { "no duplicates" }
    println("PASS: DuplicateFinder (EXACT_METADATA/LIKELY/POSSIBLE, version separation, single group, keep=min id, counts)")
}

private fun checkInvalidRefs() {
    // 映射 + 去重保序 + 失效项（保留原索引）
    val ids = listOf(5L, 1L, 2L, 1L, 3L)
    val p1 = InvalidRefs.plan(ids, knownIds = setOf(10L, 2L, 3L), relink = mapOf(1L to 10L))
    check(p1.remapped == listOf(Triple(1, 1L, 10L), Triple(3, 1L, 10L))) { "remapped entries" }
    check(p1.invalid == listOf(0 to 5L)) { "invalid entries" }
    check(p1.keptIds == listOf(10L, 2L, 3L)) { "kept order" }
    check(p1.invalidIds() == setOf(5L)) { "invalidIds" }
    check(p1.invalidStoredIds(ids) == setOf(5L)) { "invalidStoredIds" }
    check(p1.hasInvalid && p1.applicable(3) && !p1.applicable(0)) { "applicable guard" }

    // 缺失项（无 relink）
    val p2 = InvalidRefs.plan(listOf(1L, 2L, 3L), knownIds = setOf(1L, 3L))
    check(p2.remapped.isEmpty()) { "no remap" }
    check(p2.invalid == listOf(1 to 2L)) { "missing id" }
    check(p2.keptIds == listOf(1L, 3L)) { "kept after missing" }

    // 映射后仍缺失：invalid 记录映射后的有效 id；invalidStoredIds 给出原存储旧 id
    val p3 = InvalidRefs.plan(listOf(1L), knownIds = setOf(2L), relink = mapOf(1L to 3L))
    check(p3.remapped == listOf(Triple(0, 1L, 3L))) { "remap to missing" }
    check(p3.invalid == listOf(0 to 3L)) { "invalid uses mapped id" }
    check(p3.keptIds.isEmpty()) { "kept empty when mapped missing" }
    check(p3.invalidStoredIds(listOf(1L)) == setOf(1L)) { "stored old id for removal" }

    // 空曲库：纯函数仍返回计划，但 applicable(0)=false 禁止应用
    val p4 = InvalidRefs.plan(listOf(1L, 2L), knownIds = emptySet())
    check(p4.keptIds.isEmpty()) { "empty library keeps nothing" }
    check(p4.invalid == listOf(0 to 1L, 1 to 2L)) { "empty library marks all invalid" }
    check(!p4.applicable(0) && p4.applicable(2)) { "empty library guard" }

    // 无 relink 的去重
    val p5 = InvalidRefs.plan(listOf(7L, 7L, 8L), knownIds = setOf(7L, 8L))
    check(p5.remapped.isEmpty() && p5.invalid.isEmpty() && p5.keptIds == listOf(7L, 8L)) { "dedupe without relink" }

    // 映射后重复去重：保留首次出现
    val p6 = InvalidRefs.plan(listOf(20L, 10L), knownIds = setOf(10L), relink = mapOf(20L to 10L))
    check(p6.remapped == listOf(Triple(0, 20L, 10L))) { "mapped duplicate remap" }
    check(p6.keptIds == listOf(10L) && p6.invalid.isEmpty()) { "mapped duplicate dedupe" }
    println("PASS: InvalidRefs (map+dedupe order, missing refs, empty library guard, stored ids)")
}

fun main() {
    checkText()
    checkRelink()
    checkDuplicate()
    checkInvalidRefs()
    println("ALL PASS: MaintenanceCheck (pure JVM, no Android/Gradle)")
}
