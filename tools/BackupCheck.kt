import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.store.Json
import dev.localaudio.player.data.store.exactLong
import dev.localaudio.player.data.backup.*

private var passed = 0

private fun expect(condition: Boolean, message: () -> String) {
    if (!condition) throw IllegalStateException("FAIL: ${message()}")
    passed++
}

private fun expectInvalid(text: String): BackupDecodeResult.Invalid {
    val r = BackupCodec.decode(text)
    expect(r is BackupDecodeResult.Invalid) { "expected Invalid, got $r" }
    return r as BackupDecodeResult.Invalid
}

private fun expectOk(text: String): BackupDecodeResult.Ok {
    val r = BackupCodec.decode(text)
    expect(r is BackupDecodeResult.Ok) { "expected Ok, got $r" }
    return r as BackupDecodeResult.Ok
}

private fun okDoc(text: String): BackupDocument = expectOk(text).backup

private fun decodeOne(c: CorrectionBackup): Pair<CorrectionBackup?, List<String>> {
    val ok = expectOk(BackupCodec.encode(BackupDocument(corrections = listOf(c))))
    return ok.backup.corrections.firstOrNull() to ok.warnings
}

fun main() {
    for ((raw, expected) in listOf(
        "9.007199254740993e15" to 9007199254740993L,
        "9007199254740993.0" to 9007199254740993L,
        "9223372036854775807.0" to Long.MAX_VALUE,
        "-9.223372036854775808E18" to Long.MIN_VALUE,
        "9223372036854775808.0" to null,
        "9007199254740992.1" to null,
        "1e-99999999" to null,
        "1.0e-1" to null,
        "1.50e1" to 15L
    )) {
        expect(Json.parse(raw).exactLong() == expected) { "exact integer decoding failed for $raw" }
    }
    roundTrip()
    versionAndStructureRejections()
    sizeLimits()
    decodeCleaning()
    idBounds()
    coverAndSourceCleaning()
    mergePlaylists()
    replacePlaylists()
    correctionsManualAndAuto()
    coverAndLyricsGroups()
    existingIdsAndMapping()
    idempotency()
    println("BackupCheck PASS: $passed assertions")
}

private fun roundTrip() {
    val doc = BackupDocument(
        appVersion = "1.5.0",
        createdAt = 1700000000000L,
        playlists = listOf(
            PlaylistBackup("收藏", listOf(1L, 2L, 3L)),
            PlaylistBackup("通勤 / 早上", listOf(9L, 8L)),
            PlaylistBackup("中文歌单", listOf(100000L, 200000L)),
        ),
        corrections = listOf(
            CorrectionBackup(
                trackId = 1L, title = "青空", artist = "A", album = "夏日", albumArtist = "A",
                coverUrl = "https://example.com/cover.jpg",
                lyricsPlain = "第一行\n第二行", lyricsSynced = "[00:01.00]第一行", lyricsSource = "LRCLIB",
                source = "字段|标题=人工确认|歌手=MusicBrainz|专辑=MusicBrainz|封面=|专辑艺人=",
                confidence = 87, updatedAt = 1600000000000L,
            ),
            CorrectionBackup(trackId = 2L, title = "标题", source = "人工确认", updatedAt = 0L),
        ),
        relinkMapping = mapOf(5L to 50L, 7L to 70L),
    )
    val text = BackupCodec.encode(doc)
    expect(!text.contains("coverFile")) { "encode must not contain coverFile: $text" }
    expect(text.contains("\"formatVersion\":1")) { "missing formatVersion: $text" }
    expect(text.contains("\"relinkMapping\":{\"5\":\"50\",\"7\":\"70\"}")) { "relink mapping encoding: $text" }
    val ok = expectOk(text)
    expect(ok.warnings.isEmpty()) { "unexpected warnings: ${ok.warnings}" }
    expect(ok.backup == doc) { "round-trip mismatch: ${ok.backup}" }

    val alt = expectOk(
        """{"format":"chengyin-backup","formatVersion":1,"payload":{"relinkMapping":[{"old":5,"new":50},{"old":"6","new":"60"},{"old":0,"new":1},{"old":8,"new":"x"}]}}"""
    )
    expect(alt.backup.relinkMapping == linkedMapOf(5L to 50L, 6L to 60L)) { "array relink: ${alt.backup.relinkMapping}" }
    expect(alt.warnings.any { it.contains("relinkMapping") }) { "invalid relink mapping warning: ${alt.warnings}" }
    val alt2 = okDoc("""{"format":"chengyin-backup","formatVersion":1,"payload":{"relinkMapping":{"5":"50","6":60}}}""")
    expect(alt2.relinkMapping == linkedMapOf(5L to 50L, 6L to 60L)) { "object relink: ${alt2.relinkMapping}" }
}

private fun versionAndStructureRejections() {
    expect(
        expectInvalid("""{"format":"chengyin-backup","formatVersion":2,"payload":{}}""").message.contains("由更新版本生成")
    ) { "higher version message must mention 由更新版本生成" }
    expect(
        expectInvalid("""{"format":"chengyin-backup","formatVersion":1.5,"payload":{}}""").message.contains("formatVersion")
    ) { "fractional version" }
    expect(
        expectInvalid("""{"format":"chengyin-backup","formatVersion":"1","payload":{}}""").message.contains("formatVersion")
    ) { "string version" }
    expect(
        expectInvalid("""{"format":"chengyin-backup","formatVersion":0,"payload":{}}""").message.contains("版本")
    ) { "zero version" }
    expect(
        expectInvalid("""{"format":"other","formatVersion":1,"payload":{}}""").message.contains("格式")
    ) { "format mismatch" }
    expect(expectInvalid("""[]""").message.contains("对象")) { "root must be object" }
    expect(expectInvalid("""{"format":"chengyin-backup","formatVersion":1}""").message.contains("payload")) { "payload required" }
    expect(expectInvalid("""{"format":"chengyin-backup","formatVersion":1,"payload":[]}""").message.contains("payload")) { "payload must be object" }
    expect(expectInvalid("not json").message.contains("JSON")) { "malformed json" }
    expect(
        expectInvalid("""{"format":"chengyin-backup","formatVersion":1,"payload":{},"format":"chengyin-backup"}""").message.contains("JSON")
    ) { "duplicate key rejected by Json parser" }
}

private fun sizeLimits() {
    expect(expectInvalid(" ".repeat(MAX_TEXT + 1)).message.contains("8 MB")) { "text over 8MB must be rejected" }

    val overPlaylists = BackupDocument(
        playlists = (0 until MAX_PLAYLISTS + 1).map { PlaylistBackup("列表$it", listOf(it.toLong() + 1)) }
    )
    val plOk = expectOk(BackupCodec.encode(overPlaylists))
    expect(plOk.backup.playlists.size == MAX_PLAYLISTS) { "playlist cap: ${plOk.backup.playlists.size}" }
    expect(plOk.warnings.any { it.contains("$MAX_PLAYLISTS") }) { "playlist cap warning: ${plOk.warnings}" }

    val overEntries = BackupDocument(
        playlists = listOf(PlaylistBackup("大歌单", (1L..(MAX_ENTRIES_PER_PLAYLIST + 1L)).toList()))
    )
    val entryOk = expectOk(BackupCodec.encode(overEntries))
    expect(entryOk.backup.playlists[0].ids.size == MAX_ENTRIES_PER_PLAYLIST) { "entry cap: ${entryOk.backup.playlists[0].ids.size}" }
    expect(entryOk.warnings.any { it.contains("$MAX_ENTRIES_PER_PLAYLIST") }) { "entry cap warning: ${entryOk.warnings}" }

    val sb = StringBuilder("""{"format":"chengyin-backup","formatVersion":1,"payload":{"corrections":[""")
    for (i in 1..MAX_CORRECTIONS + 1) {
        if (i > 1) sb.append(',')
        sb.append("""{"trackId":""").append(i).append('}')
    }
    sb.append("]}}")
    val corrOk = expectOk(sb.toString())
    expect(corrOk.backup.corrections.size == MAX_CORRECTIONS) { "correction cap: ${corrOk.backup.corrections.size}" }
    expect(corrOk.warnings.any { it.contains("$MAX_CORRECTIONS") }) { "correction cap warning: ${corrOk.warnings}" }
}

private fun decodeCleaning() {
    val raw = """
    {
      "format": "chengyin-backup",
      "formatVersion": 1,
      "appVersion": "1.5.0",
      "createdAt": -5,
      "payload": {
        "playlists": [
          {"name": "  通勤\u0007  ", "items": [3, 0, -1, "7", 2.5, 3, 4, 1, 4]},
          {"name": "通勤", "items": [9]},
          {"name": "\u0007\u0008", "items": []},
          {"name": "收藏", "items": [1]},
          {"name": "ABCDEFGHIJKLMNOPQRSTUVWXYZABCDEFGHIJKLMNOPQRSTUVWXYZ", "items": []},
          {"name": "Mix", "items": []},
          {"name": "mix", "items": [99]}
        ],
        "corrections": [
          {"trackId": 11, "title": "  合法标题  ", "artist": "A/B", "album": "专辑", "albumArtist": "组合",
           "coverUrl": "http://example.com/a.jpg", "lyricsPlain": "ok\nlyric", "lyricsSynced": "",
           "lyricsSource": "LRCLIB", "source": "人工确认", "confidence": 150, "updatedAt": -7,
           "coverFile": "/sdcard/x.jpg"},
          {"trackId": 0, "title": "bad"},
          {"trackId": -3, "title": "bad"},
          {"trackId": 12, "title": "x", "coverUrl": "https://example.com/c.jpg", "confidence": -3,
           "updatedAt": 123, "source": "字段|标题=人工确认"},
          {"trackId": 13, "coverUrl": "https://exa mple.com/c.jpg"},
          {"trackId": 14, "title": 123, "source": "x", "updatedAt": 1, "confidence": "高"}
        ]
      }
    }
    """.trimIndent()
    val r = expectOk(raw)
    val doc = r.backup
    expect(doc.createdAt == 0L) { "createdAt negative clamps to 0: ${doc.createdAt}" }
    expect(doc.playlists.size == 4) { "playlists after cleaning: ${doc.playlists}" }
    expect(doc.playlists[0].name == "通勤") { "name cleaning: '${doc.playlists[0].name}'" }
    expect(doc.playlists[0].ids == listOf(3L, 4L, 1L)) { "ids cleaned: ${doc.playlists[0].ids}" }
    expect(doc.playlists[1].name == "收藏") { "favorites allowed as system playlist: ${doc.playlists[1].name}" }
    val cutName = "ABCDEFGHIJKLMNOPQRSTUVWXYZABCDEFGHIJKLMNOPQRSTUVWXYZ".take(48)
    expect(doc.playlists[2].name.length == 48 && doc.playlists[2].name == cutName) { "name truncation: '${doc.playlists[2].name}'" }
    expect(doc.playlists[3].name == "Mix") { "fold duplicate skipped keeps first: ${doc.playlists.map { it.name }}" }
    expect(r.warnings.any { it.contains("重复") && it.contains("通勤") }) { "duplicate name warning: ${r.warnings}" }
    expect(r.warnings.any { it.contains("重复") && it.contains("mix", ignoreCase = true) }) { "fold duplicate warning: ${r.warnings}" }
    expect(r.warnings.any { it.contains("缺少有效名称") }) { "empty name warning: ${r.warnings}" }
    expect(r.warnings.any { it.contains("非法曲目 ID") && it.contains("通勤") }) { "invalid ids warning: ${r.warnings}" }
    expect(r.warnings.any { it.contains("重复曲目") && it.contains("通勤") }) { "duplicate ids warning: ${r.warnings}" }

    expect(doc.corrections.size == 4) { "corrections after skipping invalid trackIds: ${doc.corrections}" }
    val c11 = doc.corrections[0]
    expect(c11.trackId == 11L && c11.title == "合法标题") { "title trim: '${c11.title}'" }
    expect(c11.artist == "") { "artist with slash skipped: '${c11.artist}'" }
    expect(c11.album == "专辑" && c11.albumArtist == "组合") { "album fields: $c11" }
    expect(c11.coverUrl == "") { "http cover rejected: '${c11.coverUrl}'" }
    expect(c11.lyricsPlain == "ok\nlyric" && c11.lyricsSource == "LRCLIB" && c11.source == "人工确认") { "lyrics/source kept: $c11" }
    expect(c11.confidence == 100) { "confidence clamp 150: ${c11.confidence}" }
    expect(c11.updatedAt == 0L) { "updatedAt negative clamps 0: ${c11.updatedAt}" }
    val c12 = doc.corrections[1]
    expect(c12.coverUrl == "https://example.com/c.jpg" && c12.confidence == 0 && c12.updatedAt == 123L) { "c12: $c12" }
    expect(c12.source == "字段|标题=人工确认") { "structured source kept: '${c12.source}'" }
    val c13 = doc.corrections[2]
    expect(c13.coverUrl == "") { "cover url with space rejected: '${c13.coverUrl}'" }
    val c14 = doc.corrections[3]
    expect(c14.trackId == 14L && c14.title == "" && c14.confidence == 0 && c14.source == "x") { "wrong-typed fields skipped: $c14" }
    expect(r.warnings.any { it.contains("类型非法") }) { "type errors warned: ${r.warnings}" }
    expect(r.warnings.any { it.contains("封面") && it.contains("非法") }) { "cover warnings: ${r.warnings}" }
    expect(doc.corrections.none { it.trackId == 0L || it.trackId == -3L }) { "invalid trackIds skipped" }
}

private fun idBounds() {
    val ok = okDoc("""{"format":"chengyin-backup","formatVersion":1,"payload":{"playlists":[{"name":"数字","items":[1e30, 9223372036854775807, 3.5, 2]}]}}""")
    expect(ok.playlists[0].ids == listOf(Long.MAX_VALUE, 2L)) { "id bounds: ${ok.playlists[0].ids}" }
    val rt = expectOk(BackupCodec.encode(BackupDocument(playlists = listOf(PlaylistBackup("max", listOf(Long.MAX_VALUE))))))
    expect(rt.backup.playlists[0].ids == listOf(Long.MAX_VALUE)) { "Long.MAX playlist id round trip: ${rt.backup.playlists[0].ids}" }
}

private fun coverAndSourceCleaning() {
    fun cover(url: String) = decodeOne(CorrectionBackup(trackId = 1L, coverUrl = url))
    val prefix = "https://example.com/"
    val url2048 = prefix + "a".repeat(2048 - prefix.length)
    expect(cover(url2048).first?.coverUrl == url2048) { "exact 2048 https url accepted" }
    expect(cover(url2048 + "a").first?.coverUrl == "") { "2049 url rejected" }
    expect(cover("https://example.com/a.jpg").first?.coverUrl == "https://example.com/a.jpg") { "plain https accepted" }
    expect(cover("http://example.com/a.jpg").first?.coverUrl == "") { "http rejected" }
    expect(cover("ftp://example.com/a.jpg").first?.coverUrl == "") { "ftp rejected" }
    expect(cover("HTTPS://example.com/a.jpg").first?.coverUrl == "") { "uppercase scheme rejected" }
    expect(cover("https://exa mple.com/a.jpg").first?.coverUrl == "") { "whitespace rejected" }
    expect(cover("https://user@example.com/a.jpg").first?.coverUrl == "") { "userinfo rejected" }
    expect(cover("https:///path").first?.coverUrl == "") { "empty host rejected" }
    expect(cover("https://").first?.coverUrl == "") { "empty host rejected 2" }
    expect(cover("").first?.coverUrl == "") { "empty cover allowed" }

    val srcOk = decodeOne(
        CorrectionBackup(trackId = 1L, source = "字段|标题=人工确认|歌手=自动", lyricsSource = "LRCLIB 人工\n")
    ).first!!
    expect(srcOk.source == "字段|标题=人工确认|歌手=自动") { "structured source preserved: '${srcOk.source}'" }
    expect(srcOk.lyricsSource == "LRCLIB 人工") { "control stripped from lyricsSource: '${srcOk.lyricsSource}'" }

    val srcBad = decodeOne(CorrectionBackup(trackId = 1L, source = "x".repeat(513), lyricsSource = "y".repeat(513)))
    expect(srcBad.first!!.source == "" && srcBad.first!!.lyricsSource == "") { "over-512 source skipped" }
    expect(srcBad.second.any { it.contains("来源") || it.contains("歌词来源") }) { "source warnings: ${srcBad.second}" }
    val srcEdge = decodeOne(CorrectionBackup(trackId = 1L, source = "x".repeat(512)))
    expect(srcEdge.first!!.source == "x".repeat(512)) { "512 source accepted" }

    val lyrics = decodeOne(CorrectionBackup(trackId = 1L, lyricsPlain = "a".repeat(70000), lyricsSynced = "词\n第二行\u0007"))
    expect(lyrics.first!!.lyricsPlain.length == 65536) { "lyrics truncated to 65536: ${lyrics.first!!.lyricsPlain.length}" }
    expect(lyrics.first!!.lyricsSynced == "词\n第二行") { "lyrics control stripped: '${lyrics.first!!.lyricsSynced}'" }
    expect(lyrics.second.any { it.contains("截断") }) { "lyrics truncation warning: ${lyrics.second}" }
}

private fun mergePlaylists() {
    val local = linkedMapOf(
        "收藏" to listOf(1L, 2L),
        "通勤" to listOf(5L, 3L, 7L),
        "旧歌单" to listOf(8L),
    )
    val backup = BackupDocument(
        playlists = listOf(
            PlaylistBackup("通勤", listOf(3L, 4L, 5L, 9L)),
            PlaylistBackup("收藏", listOf(2L, 10L)),
            PlaylistBackup("新歌单", listOf(11L, 12L)),
        ),
    )
    val r = BackupMerger.merge(local, emptyMap(), backup)
    expect(r.playlists.keys.toList() == listOf("收藏", "通勤", "旧歌单", "新歌单")) { "merge order: ${r.playlists.keys}" }
    expect(r.playlists["收藏"] == listOf(1L, 2L, 10L)) { "fav merge: ${r.playlists["收藏"]}" }
    expect(r.playlists["通勤"] == listOf(5L, 3L, 7L, 4L, 9L)) { "local order base then backup order: ${r.playlists["通勤"]}" }
    expect(r.playlists["旧歌单"] == listOf(8L)) { "untouched local playlist" }
    expect(r.playlists["新歌单"] == listOf(11L, 12L)) { "new playlist: ${r.playlists["新歌单"]}" }
    val commute = r.report.playlistChanges.single { it.name == "通勤" }
    expect(
        commute.action == "合并" && commute.added == 2 && commute.skipped == 2 && commute.total == 5 &&
            commute.normalizedIds == listOf(5L, 3L, 7L, 4L, 9L)
    ) { "commute change: $commute" }
    val fav = r.report.playlistChanges.single { it.name == "收藏" }
    expect(fav.action == "合并" && fav.added == 1 && fav.skipped == 1 && fav.total == 3) { "fav change: $fav" }
    val added = r.report.playlistChanges.single { it.name == "新歌单" }
    expect(added.action == "新增" && added.added == 2 && added.skipped == 0 && added.total == 2) { "added change: $added" }
    expect(r.report.playlistAdded == 5 && r.report.playlistSkipped == 3) { "report totals: added=${r.report.playlistAdded} skipped=${r.report.playlistSkipped}" }
    expect(r.report.correctionChanges.isEmpty() && r.report.correctionsAdded == 0) { "no corrections" }
    expect(local["通勤"] == listOf(5L, 3L, 7L)) { "input not mutated" }

    // 本地歌单名规范化与合并
    val normalized = BackupMerger.merge(
        mapOf("  收藏 " to listOf(1L), "列表\u0001A" to listOf(2L), "\u0007" to listOf(3L)),
        emptyMap(),
        BackupDocument(playlists = listOf(PlaylistBackup("  列表A ", listOf(2L, 4L)))),
    )
    expect(normalized.playlists["收藏"] == listOf(1L)) { "local favorites name normalized: ${normalized.playlists}" }
    expect(normalized.playlists["列表A"] == listOf(2L, 4L)) { "normalized name merge: ${normalized.playlists["列表A"]}" }
    expect(normalized.report.warnings.any { it.contains("规范化后为空") }) { "empty local playlist warning: ${normalized.report.warnings}" }

    // 本地没有收藏，备份有收藏 -> MERGE 恢复收藏（系统收藏）
    val favRestore = BackupMerger.merge(
        emptyMap(), emptyMap(),
        BackupDocument(playlists = listOf(PlaylistBackup("收藏", listOf(1L, 2L)))),
    )
    expect(favRestore.playlists["收藏"] == listOf(1L, 2L)) { "favorites restored in MERGE: ${favRestore.playlists}" }
    expect(favRestore.report.playlistChanges.single().action == "新增") { "favorites added change: ${favRestore.report.playlistChanges}" }

    // 已存在的歌单没有新增 -> 保留本地
    val kept = BackupMerger.merge(
        mapOf("通勤" to listOf(1L, 2L)), emptyMap(),
        BackupDocument(playlists = listOf(PlaylistBackup("通勤", listOf(2L, 1L)))),
    )
    expect(kept.playlists["通勤"] == listOf(1L, 2L)) { "local order preserved when nothing added" }
    expect(kept.report.playlistChanges.single().let { it.action == "保留本地" && it.added == 0 && it.skipped == 2 && it.total == 2 }) { "kept change: ${kept.report.playlistChanges}" }
}

private fun replacePlaylists() {
    val localPlaylists = linkedMapOf(
        "收藏" to listOf(1L, 2L),
        "旧歌单" to listOf(9L),
        "通勤" to listOf(5L),
    )
    val localCorrections = mapOf(
        1L to TrackEnrichment(1L, title = "本地校正", source = "人工确认", updatedAt = 10L),
    )
    val backup = BackupDocument(
        playlists = listOf(
            PlaylistBackup("通勤", listOf(5L, 6L)),
            PlaylistBackup("收藏", listOf(2L, 3L)),
            PlaylistBackup("新歌单", listOf(7L)),
        ),
        corrections = listOf(CorrectionBackup(trackId = 2L, title = "备份新校正", source = "MusicBrainz", updatedAt = 100L)),
    )
    val r = BackupMerger.merge(
        localPlaylists, localCorrections, backup,
        options = RestoreOptions(mode = RestoreMode.REPLACE_PLAYLISTS),
    )
    expect(r.playlists.keys.toList() == listOf("收藏", "通勤", "新歌单")) { "replace order: ${r.playlists.keys}" }
    expect(r.playlists["收藏"] == listOf(1L, 2L, 3L)) { "favorites preserved+appended: ${r.playlists["收藏"]}" }
    expect(r.playlists["旧歌单"] == null) { "local non-favorite replaced: ${r.playlists}" }
    expect(r.playlists["通勤"] == listOf(5L, 6L) && r.playlists["新歌单"] == listOf(7L)) { "backup lists replace: ${r.playlists}" }
    expect(r.corrections.containsKey(1L) && r.corrections[1L]!!.title == "本地校正") { "local correction never deleted by REPLACE: ${r.corrections}" }
    expect(r.corrections.containsKey(2L) && r.corrections[2L]!!.title == "备份新校正") { "corrections still merged in REPLACE: ${r.corrections.keys}" }
    expect(r.report.warnings.any { it.contains("收藏") && it.contains("保留") }) { "favorites warning: ${r.report.warnings}" }
    val favChange = r.report.playlistChanges.single { it.name == "收藏" }
    expect(
        favChange.action == "合并" && favChange.added == 1 && favChange.skipped == 1 && favChange.total == 3 &&
            favChange.normalizedIds == listOf(1L, 2L, 3L)
    ) { "fav change: $favChange" }
    expect(
        r.report.playlistChanges.any {
            it.name == "旧歌单" && it.action == "移除" && it.added == 0 && it.skipped == 0 && it.total == 0 &&
                it.normalizedIds.isEmpty()
        }
    ) { "removed report: ${r.report.playlistChanges}" }
    expect(r.report.playlistChanges.single { it.name == "通勤" }.action == "替换") { "replace action: ${r.report.playlistChanges}" }

    val noFav = BackupMerger.merge(
        localPlaylists, localCorrections,
        BackupDocument(playlists = listOf(PlaylistBackup("新", listOf(8L)))),
        options = RestoreOptions(mode = RestoreMode.REPLACE_PLAYLISTS),
    )
    expect(noFav.playlists.keys.toList() == listOf("收藏", "新")) { "local favorite kept when backup has none: ${noFav.playlists.keys}" }
    expect(noFav.playlists["收藏"] == listOf(1L, 2L)) { "local favorites content kept: ${noFav.playlists["收藏"]}" }
    expect(noFav.report.warnings.any { it.contains("收藏") }) { "noFav warning: ${noFav.report.warnings}" }
    expect(noFav.report.playlistChanges.first { it.name == "收藏" }.let { it.action == "保留本地" && it.added == 0 && it.total == 2 }) { "fav kept change: ${noFav.report.playlistChanges}" }

    val onlyFav = BackupMerger.merge(
        mapOf("旧" to listOf(1L)), emptyMap(),
        BackupDocument(playlists = listOf(PlaylistBackup("收藏", listOf(3L, 4L)))),
        options = RestoreOptions(mode = RestoreMode.REPLACE_PLAYLISTS),
    )
    expect(onlyFav.playlists.keys.toList() == listOf("收藏")) { "backup favorite restored when local missing: ${onlyFav.playlists.keys}" }
    expect(onlyFav.playlists["收藏"] == listOf(3L, 4L)) { "backup favorite: ${onlyFav.playlists["收藏"]}" }
}

private fun correctionsManualAndAuto() {
    val localManual = TrackEnrichment(
        trackId = 1L,
        title = "本地人工标题", artist = "本地自动歌手", album = "本地专辑", albumArtist = "本地专辑艺人",
        coverUrl = "https://local.example.com/local.jpg", coverFile = "/local/cache/1.jpg",
        lyricsPlain = "本地歌词", lyricsSynced = "[00:01]本地", lyricsSource = "LRCLIB",
        source = "字段|标题=人工确认|歌手=MusicBrainz|专辑=MusicBrainz|封面=MusicBrainz|专辑艺人=MusicBrainz",
        confidence = 50, updatedAt = 100L,
    )
    val remote = CorrectionBackup(
        trackId = 1L, title = "备份人工标题", artist = "备份歌手", album = "备份专辑", albumArtist = "备份专辑艺人",
        coverUrl = "https://remote.example.com/remote.jpg", lyricsPlain = "备份歌词", lyricsSynced = "[00:02]备份",
        lyricsSource = "备份歌词来源",
        source = "字段|标题=人工确认|歌手=MusicBrainz|专辑=MusicBrainz|封面=MusicBrainz|专辑艺人=MusicBrainz",
        confidence = 90, updatedAt = 500L,
    )
    val ch = BackupMerger.mergeCorrection(localManual, remote, now = 1000L)
    expect(ch.action == "合并") { "expected merged, got ${ch.action}" }
    val after = ch.after!!
    expect(ch.before == localManual) { "before must be local" }
    expect(after.title == "本地人工标题" && ch.keptManualFields.contains("标题")) { "manual title protected: $ch" }
    expect(after.artist == "备份歌手" && after.album == "备份专辑" && after.albumArtist == "备份专辑艺人") { "per-field origin: auto fields take newer backup: $after" }
    expect(after.coverUrl == "https://remote.example.com/remote.jpg") { "auto cover updated: ${after.coverUrl}" }
    expect(after.coverFile == "/local/cache/1.jpg") { "coverFile not restored, local kept: ${after.coverFile}" }
    expect(after.lyricsPlain == "备份歌词" && after.lyricsSynced == "[00:02]备份" && after.lyricsSource == "备份歌词来源") { "auto lyrics group adopted: $after" }
    expect(after.source.startsWith("字段|") && after.source.contains("标题=人工确认") && after.source.contains("歌手=MusicBrainz")) { "source rebuilt: ${after.source}" }
    expect(after.confidence == 90) { "confidence max: ${after.confidence}" }
    expect(after.updatedAt == 1000L) { "updatedAt max(now,...): ${after.updatedAt}" }
    expect(ch.skippedFields.isEmpty()) { "no skipped fields: ${ch.skippedFields}" }
    expect(ch.keptManualFields == listOf("标题")) { "kept manual fields: ${ch.keptManualFields}" }

    // 旧式整条来源含人工 -> 整条保护
    val legacy = TrackEnrichment(2L, title = "旧人工", artist = "旧人工歌手", source = "人工确认", updatedAt = 10L)
    val backupLegacy = CorrectionBackup(2L, title = "备份标题", artist = "备份歌手", source = "自动 · MusicBrainz", updatedAt = 9999L)
    val ch2 = BackupMerger.mergeCorrection(legacy, backupLegacy, now = 10000L)
    expect(ch2.action == "保留本地" && ch2.after == legacy) { "legacy manual whole record protected: ${ch2.action}" }
    expect(ch2.keptManualFields.containsAll(listOf("标题", "歌手"))) { "legacy kept fields: ${ch2.keptManualFields}" }

    // 备份人工优先于更新的本地自动
    val localAuto = TrackEnrichment(
        trackId = 3L, title = "自动标题", artist = "自动歌手",
        source = "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=|封面=|专辑艺人=", updatedAt = 900L,
    )
    val backupManual = CorrectionBackup(
        trackId = 3L, title = "备份人工标题", artist = "自动备份歌手",
        source = "字段|标题=人工确认|歌手=MusicBrainz|专辑=|封面=|专辑艺人=", updatedAt = 10L,
    )
    val ch3 = BackupMerger.mergeCorrection(localAuto, backupManual, now = 1000L)
    expect(ch3.action == "合并") { "ch3 action: ${ch3.action}" }
    expect(ch3.after!!.title == "备份人工标题") { "backup manual wins even if older: ${ch3.after!!.title}" }
    expect(ch3.after!!.artist == "自动歌手") { "older auto backup does not override: ${ch3.after!!.artist}" }
    expect(ch3.after!!.source.contains("标题=人工确认") && ch3.after!!.source.contains("歌手=MusicBrainz")) { "rebuilt source: ${ch3.after!!.source}" }

    // 双方自动：更新的采用；相等保留本地；更旧保留本地
    val localAuto4 = TrackEnrichment(
        trackId = 4L, title = "本地", artist = "本地歌手", album = "本地专辑",
        source = "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=MusicBrainz|封面=|专辑艺人=", updatedAt = 100L,
    )
    val backupEqual = CorrectionBackup(
        trackId = 4L, title = "备份", artist = "备份歌手", album = "本地专辑",
        source = "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=MusicBrainz|封面=|专辑艺人=", updatedAt = 100L,
    )
    val ch4 = BackupMerger.mergeCorrection(localAuto4, backupEqual, now = 200L)
    expect(ch4.action == "保留本地" && ch4.after == localAuto4) { "equal timestamp keeps local: ${ch4.action}" }
    val ch4b = BackupMerger.mergeCorrection(localAuto4, backupEqual.copy(updatedAt = 101L), now = 200L)
    expect(ch4b.action == "合并") { "newer auto merges: ${ch4b.action}" }
    expect(ch4b.after!!.title == "备份" && ch4b.after!!.artist == "备份歌手" && ch4b.after!!.album == "本地专辑") { "newer auto adopted: ${ch4b.after}" }
    expect(ch4b.after!!.updatedAt == 200L) { "updatedAt uses now: ${ch4b.after!!.updatedAt}" }
    val ch4c = BackupMerger.mergeCorrection(localAuto4, backupEqual.copy(updatedAt = 99L, title = "旧备份", artist = "旧备份歌手"), now = 200L)
    expect(ch4c.action == "保留本地" && ch4c.after == localAuto4) { "older auto keeps local: ${ch4c.action}" }

    // 本地为空（即使备份较旧且自动）也采用备份值
    val localEmpty = TrackEnrichment(5L, source = "", updatedAt = 500L)
    val remoteOld = CorrectionBackup(5L, title = "备份标题", artist = "备份歌手", source = "MusicBrainz", updatedAt = 1L, confidence = 80)
    val ch5 = BackupMerger.mergeCorrection(localEmpty, remoteOld, now = 600L)
    expect(ch5.action == "合并") { "empty local adopts: ${ch5.action}" }
    val a5 = ch5.after!!
    expect(a5.title == "备份标题" && a5.artist == "备份歌手") { "empty local values adopted" }
    expect(a5.coverFile == "" && a5.source == "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=|封面=|专辑艺人=") { "source rebuild for empty local: ${a5.source}" }
    expect(a5.confidence == 80 && a5.updatedAt == 600L) { "confidence/updated: ${a5.confidence}/${a5.updatedAt}" }

    // 新增校正：coverFile 永远为空，updatedAt=max(now, remote)
    val newRemote = CorrectionBackup(
        trackId = 6L, title = "新标题", artist = "新歌手", album = "新专辑", albumArtist = "新专辑艺人",
        coverUrl = "https://example.com/6.jpg", lyricsPlain = "词", lyricsSynced = "[00:00]词", lyricsSource = "LRCLIB",
        source = "MusicBrainz", confidence = 120, updatedAt = 50L,
    )
    val ch6 = BackupMerger.mergeCorrection(null, newRemote, now = 200L)
    expect(ch6.action == "新增" && ch6.before == null) { "new action: ${ch6.action}" }
    val a6 = ch6.after!!
    expect(a6.trackId == 6L && a6.title == "新标题" && a6.artist == "新歌手" && a6.album == "新专辑" && a6.albumArtist == "新专辑艺人") { "new fields: $a6" }
    expect(a6.coverFile == "" && a6.coverUrl == "https://example.com/6.jpg") { "new cover: ${a6.coverUrl} / ${a6.coverFile}" }
    expect(a6.lyricsPlain == "词" && a6.lyricsSynced == "[00:00]词" && a6.lyricsSource == "LRCLIB") { "new lyrics: $a6" }
    expect(a6.source == "MusicBrainz" && a6.confidence == 100 && a6.updatedAt == 200L) { "new source/conf/updated: ${a6.source}/${a6.confidence}/${a6.updatedAt}" }

    // 直接构造的非法备份字段在合并阶段兜底跳过
    val localValid = TrackEnrichment(9L, title = "本地标题", source = "人工确认", updatedAt = 100L)
    val badRemote = CorrectionBackup(
        9L, title = "坏/标题", coverUrl = "http://bad.example.com/x.jpg",
        lyricsSource = "x".repeat(520), source = "y".repeat(520), updatedAt = -5L, confidence = -10,
    )
    val ch9 = BackupMerger.mergeCorrection(localValid, badRemote, now = 500L)
    expect(ch9.action == "保留本地" && ch9.after == localValid) { "invalid remote fields skipped: ${ch9.action}" }
    expect(ch9.skippedFields.size == 4 && ch9.skippedFields.containsAll(listOf("标题", "封面", "歌词", "来源"))) { "skipped fields: ${ch9.skippedFields}" }
}

private fun coverAndLyricsGroups() {
    val localManualCover = TrackEnrichment(
        trackId = 20L, title = "标题",
        coverUrl = "https://local.example.com/cover.jpg", coverFile = "/local/cache/20.jpg",
        source = "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=|封面=人工确认 iTunes 12345|专辑艺人=",
        updatedAt = 10L,
    )
    val backupCover = CorrectionBackup(
        trackId = 20L, coverUrl = "https://backup.example.com/cover.jpg",
        source = "MusicBrainz", updatedAt = 5000L,
    )
    val c20 = BackupMerger.mergeCorrection(localManualCover, backupCover, now = 6000L)
    expect(c20.action == "保留本地" && c20.after == localManualCover) { "manual cover protected: ${c20.action}" }
    expect(c20.keptManualFields == listOf("封面")) { "kept cover: ${c20.keptManualFields}" }

    val localAutoCover = localManualCover.copy(
        trackId = 21L, source = "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=|封面=MusicBrainz|专辑艺人=",
    )
    val c21 = BackupMerger.mergeCorrection(localAutoCover, backupCover.copy(trackId = 21L), now = 6000L)
    expect(c21.action == "合并" && c21.after!!.coverUrl == "https://backup.example.com/cover.jpg") { "auto cover adopted: ${c21.after!!.coverUrl}" }
    expect(c21.after!!.coverFile == "/local/cache/20.jpg") { "local coverFile kept, backup path never restored: ${c21.after!!.coverFile}" }

    val localManualLyrics = TrackEnrichment(
        trackId = 22L, title = "标题",
        lyricsPlain = "人工歌词", lyricsSynced = "[00:01]人工", lyricsSource = "人工确认",
        source = "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=|封面=|专辑艺人=",
        updatedAt = 5000L,
    )
    val backupLyrics = CorrectionBackup(
        trackId = 22L, title = "标题", lyricsPlain = "备份歌词", lyricsSynced = "[00:02]备份",
        lyricsSource = "LRCLIB", source = "MusicBrainz", updatedAt = 999L,
    )
    val c22 = BackupMerger.mergeCorrection(localManualLyrics, backupLyrics, now = 6000L)
    expect(c22.action == "保留本地" && c22.after == localManualLyrics) { "manual lyrics protected: ${c22.action}" }
    expect(c22.keptManualFields == listOf("歌词")) { "kept lyrics: ${c22.keptManualFields}" }

    // 结构 source 中标题是人工，但歌词自动且备份更新 -> 歌词可被采用（不被其他字段的"人工"锁死）
    val localMixedLyrics = localManualLyrics.copy(
        trackId = 23L, lyricsSource = "LRCLIB",
        source = "字段|标题=人工确认|歌手=MusicBrainz|专辑=|封面=|专辑艺人=",
    )
    val c23 = BackupMerger.mergeCorrection(
        localMixedLyrics, backupLyrics.copy(trackId = 23L, title = "新标题", updatedAt = 9000L), now = 10000L,
    )
    expect(c23.action == "合并" && c23.after!!.title == "标题") { "manual title kept while lyrics adopted: ${c23.after}" }
    expect(c23.after!!.lyricsPlain == "备份歌词" && c23.after!!.lyricsSynced == "[00:02]备份" && c23.after!!.lyricsSource == "LRCLIB") { "lyrics group adopted: ${c23.after}" }
    expect(c23.keptManualFields == listOf("标题")) { "kept title only: ${c23.keptManualFields}" }

    // 旧式 source 含人工 + 本地已有非空歌词 -> 整组保留
    val legacyLyrics = TrackEnrichment(
        trackId = 24L, title = "标题", lyricsPlain = "旧人工歌词", lyricsSynced = "", lyricsSource = "LRCLIB",
        source = "人工确认", updatedAt = 10L,
    )
    val backupLyrics24 = CorrectionBackup(
        trackId = 24L, lyricsPlain = "新歌词", lyricsSynced = "[00:01]新", lyricsSource = "LRCLIB",
        source = "LRCLIB", updatedAt = 5000L,
    )
    val c24 = BackupMerger.mergeCorrection(legacyLyrics, backupLyrics24, now = 6000L)
    expect(c24.action == "保留本地" && c24.after == legacyLyrics && c24.keptManualFields.contains("歌词")) { "legacy manual lyrics protected: ${c24.action} / ${c24.keptManualFields}" }

    // 本地无歌词 + 备份有歌词（即使更旧）-> 整组采用
    val localNoLyrics = TrackEnrichment(trackId = 25L, title = "标题", source = "MusicBrainz", updatedAt = 5000L)
    val backupLyrics25 = CorrectionBackup(
        trackId = 25L, lyricsPlain = "新歌词", lyricsSynced = "[00:01]新", lyricsSource = "LRCLIB",
        source = "LRCLIB", updatedAt = 1L,
    )
    val c25 = BackupMerger.mergeCorrection(localNoLyrics, backupLyrics25, now = 6000L)
    expect(c25.after!!.lyricsPlain == "新歌词" && c25.after!!.lyricsSynced == "[00:01]新" && c25.after!!.lyricsSource == "LRCLIB") { "empty local lyrics adopt whole group: ${c25.after}" }

    // 备份人工歌词优先于更新的本地自动歌词
    val localAutoLyrics = TrackEnrichment(
        trackId = 26L, lyricsPlain = "自动歌词", lyricsSynced = "[00:01]自动", lyricsSource = "LRCLIB",
        source = "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=|封面=|专辑艺人=", updatedAt = 9000L,
    )
    val backupManualLyrics = CorrectionBackup(
        trackId = 26L, lyricsPlain = "备份人工歌词", lyricsSynced = "[00:02]人工", lyricsSource = "人工确认",
        source = "人工确认", updatedAt = 1L,
    )
    val c26 = BackupMerger.mergeCorrection(localAutoLyrics, backupManualLyrics, now = 10000L)
    expect(c26.after!!.lyricsPlain == "备份人工歌词" && c26.after!!.lyricsSource == "人工确认") { "backup manual lyrics win even older: ${c26.after}" }

    val backupOldLyrics = backupLyrics.copy(
        trackId = 26L, title = "", lyricsPlain = "旧备份歌词", lyricsSynced = "[00:01]旧",
        updatedAt = 1L, source = "MusicBrainz", lyricsSource = "LRCLIB",
    )
    val c26b = BackupMerger.mergeCorrection(localAutoLyrics, backupOldLyrics, now = 10000L)
    expect(c26b.after!!.lyricsPlain == "自动歌词" && c26b.after!!.lyricsSynced == "[00:01]自动" && c26b.after!!.lyricsSource == "LRCLIB") {
        "older auto backup lyrics keep local lyrics: ${c26b.after}"
    }
    expect(c26b.after!!.lyricsPlain == localAutoLyrics.lyricsPlain && c26b.after!!.title == localAutoLyrics.title) {
        "older auto backup keeps local content: ${c26b.after}"
    }
}

private fun existingIdsAndMapping() {
    val localCorrections = mapOf(
        10L to TrackEnrichment(10L, title = "本地10", source = "人工确认", updatedAt = 1L),
    )
    val backup = BackupDocument(
        playlists = listOf(PlaylistBackup("歌单", listOf(5L, 6L, 7L))),
        corrections = listOf(
            CorrectionBackup(5L, title = "备份5", source = "MusicBrainz", updatedAt = 10L),
            CorrectionBackup(10L, title = "备份10", source = "MusicBrainz", updatedAt = 20L),
            CorrectionBackup(8L, title = "备份8", source = "MusicBrainz", updatedAt = 30L),
        ),
    )
    val r = BackupMerger.merge(
        localPlaylists = mapOf("收藏" to listOf(100L)),
        localCorrections = localCorrections,
        backup = backup,
        existingIds = setOf(100L, 20L, 30L),
        options = RestoreOptions(resolveIds = mapOf(5L to 100L, 10L to 30L, 8L to 999L)),
    )
    expect(r.playlists["歌单"] == listOf(100L, 6L, 7L)) { "playlist ids mapped/kept: ${r.playlists["歌单"]}" }
    expect(r.corrections[10L] == localCorrections[10L]) { "local correction never deleted or mis-mapped: ${r.corrections}" }
    expect(r.corrections[100L]!!.title == "备份5" && r.corrections[100L]!!.trackId == 100L) { "mapped correction added at new id: ${r.corrections}" }
    expect(r.corrections[30L]!!.title == "备份10" && r.corrections[30L]!!.trackId == 30L) { "mapped correction added at 30: ${r.corrections}" }
    expect(r.corrections[8L] == null && r.corrections[999L] == null) { "unmatched correction not written" }
    val unmatched = r.report.correctionChanges.single { it.action == "未匹配" }
    expect(unmatched.trackId == 999L && unmatched.after == null && unmatched.before == null) { "unmatched change: $unmatched" }
    expect(r.report.correctionsAdded == 2 && r.report.correctionsMerged == 0 && r.report.correctionsSkipped == 1) {
        "report counts: added=${r.report.correctionsAdded} merged=${r.report.correctionsMerged} skipped=${r.report.correctionsSkipped}"
    }
    expect(r.report.warnings.any { it.contains("2 条歌单曲目引用未匹配") }) { "unresolved playlist warning: ${r.report.warnings}" }
    expect(r.report.warnings.any { it.contains("1 条人工校正未匹配") }) { "unmatched correction warning: ${r.report.warnings}" }

    // 映射后不在 existingIds：即使原 ID 在本地，按给定规则也不写入
    val remap = BackupMerger.merge(
        emptyMap(), emptyMap(),
        BackupDocument(corrections = listOf(CorrectionBackup(5L, title = "五", source = "MusicBrainz", updatedAt = 1L))),
        existingIds = setOf(5L),
        options = RestoreOptions(resolveIds = mapOf(5L to 999L)),
    )
    expect(remap.corrections.isEmpty()) { "mapped-away correction not written: ${remap.corrections}" }
    expect(remap.report.correctionChanges.single().let { it.action == "未匹配" && it.trackId == 999L }) { "remap unmatched: ${remap.report.correctionChanges}" }

    // existingIds == null：不校验不映射
    val noCheck = BackupMerger.merge(
        linkedMapOf("歌单" to listOf(100L)), emptyMap(), backup,
        existingIds = null,
        options = RestoreOptions(resolveIds = mapOf(5L to 100L, 10L to 30L)),
    )
    expect(noCheck.playlists["歌单"] == listOf(100L, 5L, 6L, 7L)) { "null existingIds keeps original ids: ${noCheck.playlists["歌单"]}" }
    expect(noCheck.corrections.keys == setOf(5L, 10L, 8L)) { "null existingIds no mapping: ${noCheck.corrections.keys}" }
    expect(noCheck.report.warnings.isEmpty()) { "null existingIds no unresolved warning: ${noCheck.report.warnings}" }

    // restoreCorrections=false：本地校正保持原样
    val restoreOff = BackupMerger.merge(
        linkedMapOf("收藏" to listOf(1L)), localCorrections, backup,
        options = RestoreOptions(restoreCorrections = false),
    )
    expect(restoreOff.corrections == localCorrections) { "restoreCorrections=false keeps local corrections" }
    expect(restoreOff.report.correctionChanges.isEmpty()) { "restoreCorrections=false no correction changes" }
    expect(restoreOff.report.warnings.any { it.contains("未恢复人工校正") }) { "restore off warning: ${restoreOff.report.warnings}" }
}

private fun idempotency() {
    val doc = BackupDocument(
        playlists = listOf(
            PlaylistBackup("收藏", listOf(1L, 2L)),
            PlaylistBackup("通勤", listOf(2L, 3L, 4L)),
        ),
        corrections = listOf(
            CorrectionBackup(
                1L, title = "人工标题", artist = "歌手", album = "专辑", albumArtist = "",
                coverUrl = "https://example.com/1.jpg", lyricsPlain = "词", lyricsSynced = "[00:01]词", lyricsSource = "LRCLIB",
                source = "字段|标题=人工确认|歌手=MusicBrainz|专辑=MusicBrainz|封面=MusicBrainz|专辑艺人=",
                confidence = 88, updatedAt = 100L,
            ),
            CorrectionBackup(2L, title = "自动标题", source = "MusicBrainz", confidence = 70, updatedAt = 200L),
            CorrectionBackup(3L, title = "旧自动标题", artist = "旧歌手", source = "MusicBrainz", confidence = 50, updatedAt = 5L),
        ),
    )
    val localPlaylists = linkedMapOf(
        "收藏" to listOf(1L),
        "通勤" to listOf(4L),
        "本地独有" to listOf(5L),
    )
    val localCorrections = mapOf(
        1L to TrackEnrichment(1L, title = "本地人工标题", source = "人工确认", updatedAt = 50L),
        3L to TrackEnrichment(3L, title = "本地较新自动标题", artist = "本地较新歌手", source = "字段|标题=MusicBrainz|歌手=MusicBrainz|专辑=|封面=|专辑艺人=", updatedAt = 5000L),
    )
    val first = BackupMerger.merge(localPlaylists, localCorrections, doc)
    expect(first.report.playlistAdded == 3) { "first merge added ids: ${first.report.playlistAdded}" }
    expect(first.report.correctionsAdded == 1) { "first merge new corrections: ${first.report.correctionsAdded}" }
    expect(first.report.correctionsMerged == 0) { "first merge merged corrections: ${first.report.correctionsMerged}" }
    expect(first.report.correctionsSkipped == 2) { "first merge kept-local corrections: ${first.report.correctionsSkipped}" }
    expect(first.playlists["本地独有"] == listOf(5L)) { "local-only playlist retained" }
    expect(first.corrections[1L]!!.title == "本地人工标题") { "manual title kept in real merge" }
    expect(first.corrections[1L]!!.coverFile == "") { "new coverFile empty" }
    expect(first.corrections[3L] == localCorrections[3L]) { "older auto backup keeps newer local correction" }

    val second = BackupMerger.merge(first.playlists, first.corrections, doc)
    expect(second.playlists == first.playlists) { "playlists idempotent" }
    expect(second.corrections == first.corrections) { "corrections idempotent" }
    expect(second.report.playlistAdded == 0) { "second run playlistAdded must be 0: ${second.report.playlistAdded}" }
    expect(second.report.correctionsAdded == 0) { "second run correctionsAdded must be 0: ${second.report.correctionsAdded}" }
    expect(second.report.correctionsMerged == 0) { "second run correctionsMerged must be 0: ${second.report.correctionsMerged}" }
    expect(second.report.playlistChanges.all { it.action == "保留本地" }) { "second run playlists kept: ${second.report.playlistChanges}" }
    expect(second.report.correctionChanges.all { it.action == "保留本地" }) { "second run corrections kept: ${second.report.correctionChanges}" }
    expect(second.report.correctionsSkipped == doc.corrections.size) { "second run all corrections counted as skipped: ${second.report.correctionsSkipped}" }
}
