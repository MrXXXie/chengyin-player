package check

import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.backup.BackupCodec
import dev.localaudio.player.data.backup.BackupDecodeResult
import dev.localaudio.player.data.backup.BackupDocument
import dev.localaudio.player.data.backup.BackupMerger
import dev.localaudio.player.data.backup.CorrectionBackup
import dev.localaudio.player.data.backup.PlaylistBackup
import dev.localaudio.player.data.playbackstate.PlaybackMemo
import dev.localaudio.player.data.playbackstate.PlaybackQueueItem
import dev.localaudio.player.data.playbackstate.PlaybackStateCodec
import dev.localaudio.player.data.playlist.M3uCodec
import dev.localaudio.player.data.playlist.M3uEntry
import dev.localaudio.player.data.store.Json
import dev.localaudio.player.data.store.asLong
import dev.localaudio.player.data.store.jsonValue
import java.nio.charset.Charset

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

fun main() {
    // ---- M3U: ambiguous " - " round-trips without regressing ordinary output ----
    val ambiguous = listOf(
        M3uEntry("Music/a.flac", "X - Y", "A - B", 100),
        M3uEntry("Music/b.flac", "Part A - Part B", "", 100),
        M3uEntry("Music/c.flac", "Title - Part 2", "Artist", 100),
        M3uEntry("Music/d.flac", "X - Y", "A - B - C", 100),
    )
    val ambText = M3uCodec.encode(ambiguous)
    val ambParsed = M3uCodec.parse(ambText)
    expectEq(ambParsed.entries, ambiguous, "M3U ambiguous EXTINF round-trip")
    expect(ambText.contains("#EXTARTIST:A - B"), "M3U artist tag emitted only for ambiguous artist")
    val normalText = M3uCodec.encode(listOf(M3uEntry("Music/n.flac", "Title", "Artist", 100)))
    expectEq(normalText, "#EXTM3U\n#EXTINF:100,Artist - Title\nMusic/n.flac\n", "M3U ordinary output byte-compatible")

    // ---- M3U: GBK bytes decode via the new entry point, no U+FFFD ----
    val gbkText = "#EXTM3U\r\n#EXTINF:261,歌手 - 夜に駆ける\r\n中文 目录/日本語 曲.flac\r\n"
    val gbkDecoded = M3uCodec.decode(gbkText.toByteArray(Charset.forName("GBK")))
    expect(!gbkDecoded.contains('\uFFFD'), "M3U GBK decode has no replacement character")
    val gbkParsed = M3uCodec.parse(gbkDecoded)
    expectEq(gbkParsed.entries.single().location, "中文 目录/日本語 曲.flac", "M3U GBK location")
    expectEq(gbkParsed.entries.single().artist, "歌手", "M3U GBK artist")
    expectEq(gbkParsed.entries.single().title, "夜に駆ける", "M3U GBK title")
    val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
        "#EXTM3U\n#EXTINF:10,歌手 - 标题\nMusic/a.flac\n".toByteArray(Charsets.UTF_8)
    expect(!M3uCodec.decode(utf8Bom).startsWith("\uFEFF"), "M3U UTF-8 BOM stripped")

    // ---- JSON exact 64-bit numbers ----
    expectEq(Json.stringify(jsonValue(Long.MAX_VALUE)), Long.MAX_VALUE.toString(), "jsonValue(Long.MAX_VALUE) exact")
    expectEq(Json.parse(Long.MAX_VALUE.toString()).asLong(), Long.MAX_VALUE, "Json.parse(Long.MAX_VALUE).asLong")
    expectEq(Json.stringify(Json.parse("42")), "42", "Json.parse integer stringify")

    // ---- Backup: SAF stableId (> 2^53) round-trip ----
    val huge1 = (1L shl 62) + 123456789L
    val huge2 = (1L shl 62) + 987654321L
    val backup = BackupDocument(
        createdAt = 1L,
        playlists = listOf(PlaylistBackup("大ID歌单", listOf(huge1, huge2, 42L))),
        corrections = listOf(CorrectionBackup(trackId = huge1, title = "人工标题", source = "人工确认")),
        relinkMapping = mapOf(huge1 to huge2),
    )
    val encoded = BackupCodec.encode(backup)
    expect(encoded.contains(huge1.toString()) && encoded.contains(huge2.toString()), "Backup JSON contains exact large IDs")
    val decoded = BackupCodec.decode(encoded)
    expect(decoded is BackupDecodeResult.Ok, "Backup large-ID decode Ok")
    if (decoded is BackupDecodeResult.Ok) {
        expectEq(decoded.backup.playlists.single().ids, listOf(huge1, huge2, 42L), "Backup playlist large IDs")
        expectEq(decoded.backup.corrections.single().trackId, huge1, "Backup correction large ID")
        expectEq(decoded.backup.relinkMapping[huge1], huge2, "Backup relink large mapping")
    }
    val legacyBackup = """{"format":"chengyin-backup","formatVersion":1,"payload":{"playlists":[{"name":"L","items":[42,43]}],"corrections":[],"relinkMapping":{}}}"""
    val legacyDecoded = BackupCodec.decode(legacyBackup)
    expect(legacyDecoded is BackupDecodeResult.Ok, "Legacy small-ID backup still decodes")
    if (legacyDecoded is BackupDecodeResult.Ok) {
        expectEq(legacyDecoded.backup.playlists.single().ids, listOf(42L, 43L), "Legacy backup IDs")
    }

    // ---- Playback state: large IDs round-trip ----
    val memo = PlaybackMemo(
        queue = listOf(PlaybackQueueItem(huge1, "u", "t"), PlaybackQueueItem(42L, "u2", "t2")),
        index = 0, positionMs = 1000, durationMs = 5000, mode = "SHUFFLE",
        shuffleHistory = listOf(huge1, huge2, 42L), shuffleUpcoming = listOf(huge2),
        wasPlaying = true, updatedAt = 1L,
    )
    val memoText = PlaybackStateCodec.encode(memo)
    expect(memoText.contains(huge1.toString()), "Playback JSON contains exact large ID")
    val memoBack = PlaybackStateCodec.decode(memoText)
    expectEq(memoBack?.queue?.map { it.id }, listOf(huge1, 42L), "Playback queue large IDs")
    expectEq(memoBack?.shuffleHistory, listOf(huge1, huge2, 42L), "Playback history large IDs")

    // ---- Backup merge: manually confirmed empty title must not be overwritten ----
    val localManualEmpty = mapOf(
        1L to TrackEnrichment(
            trackId = 1L, title = "",
            source = "字段|标题=人工确认|歌手=自动|专辑=自动|封面=|专辑艺人=", updatedAt = 100L,
        )
    )
    val remoteTitle = BackupDocument(
        corrections = listOf(CorrectionBackup(trackId = 1L, title = "备份标题", source = "自动", updatedAt = 9_999_999_999L))
    )
    val mergedManual = BackupMerger.merge(emptyMap(), localManualEmpty, remoteTitle, existingIds = setOf(1L))
    expectEq(mergedManual.corrections[1L]?.title, "", "Manual empty title preserved against newer backup")
    val localAutoEmpty = mapOf(
        1L to TrackEnrichment(
            trackId = 1L, title = "",
            source = "字段|标题=自动|歌手=自动|专辑=自动|封面=|专辑艺人=", updatedAt = 100L,
        )
    )
    val mergedAuto = BackupMerger.merge(emptyMap(), localAutoEmpty, remoteTitle, existingIds = setOf(1L))
    expectEq(mergedAuto.corrections[1L]?.title, "备份标题", "Automatic empty title still filled from backup")

    if (failures.isNotEmpty()) {
        failures.forEach { System.err.println("FAIL: $it") }
        System.err.println("PatchedRegressionCheck FAILED: ${failures.size} of $checks checks failed")
        kotlin.system.exitProcess(1)
    }
    println("PatchedRegressionCheck passed: $checks checks")
}
