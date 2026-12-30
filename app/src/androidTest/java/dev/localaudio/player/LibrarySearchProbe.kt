package dev.localaudio.player

import android.app.Instrumentation
import android.icu.text.Transliterator
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.looksLikeDsd
import dev.localaudio.player.data.resolved
import dev.localaudio.player.data.playbackstate.PlaybackMemo
import dev.localaudio.player.data.playbackstate.PlaybackQueueItem
import dev.localaudio.player.data.playbackstate.PlaybackRestorePlanner
import dev.localaudio.player.ui.LibraryIcu
import dev.localaudio.player.ui.SystemQueueLookup
import dev.localaudio.player.ui.LibraryLookup
import dev.localaudio.player.ui.TrackSearch
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Correctness only, in a separate process after collecting the unchanged UI timings. */
internal class LibrarySearchProbe(private val runner: Instrumentation, private val report: StringBuilder) {
    fun run() {
        runBlocking { compare() }
        queueLookup()
        latestResult()
    }

    private fun queueLookup() {
        val song = TrackEntity(51L, "Original", "Artist", "Album", 60000, "audio/flac", 2048L, "file.flac")
        val library = listOf(song, song.copy(id = 52L, displayName = "dsd.DSF"),
            song.copy(id = 53L, mimeType = "audio/x-dsd-iso"), song.copy(id = 54L, codec = "DSD128"),
            song.copy(id = 55L, durationMs = -1), song.copy(id = 56L))
        val correction = mapOf(51L to TrackEnrichment(51L, title = "Corrected"))
        val indexed = library.associateBy { it.id }
        val lazy = SystemQueueLookup(indexed, correction)
        val original = library.filterNot { it.looksLikeDsd() }.associate { t ->
            val info = t.resolved(correction[t.id])
            t.id to PlaybackQueueItem(t.id, LibraryRepository.trackUri(t.id).toString(),
                info.title, info.artist, info.album, t.durationMs.coerceAtLeast(0))
        }
        for (id in 51L..57L) check(lazy[id] == original[id])
        check(lazy[51L]?.title == "Corrected" && SystemQueueLookup(indexed, emptyMap())[51L]?.title == "Original")
        val queue = listOf(51L, 51L, 52L, 53L, 54L, 57L, 55L).map { PlaybackQueueItem(it) }
        for (i in queue.indices) {
            val memo = PlaybackMemo(queue = queue, index = i, positionMs = 9000, wasPlaying = true)
            val subset = lazy.forRestore(memo)
            check(subset.keys == setOf(51L, 55L))
            check(PlaybackRestorePlanner.plan(memo, subset) == PlaybackRestorePlanner.plan(memo, original))
        }
        report.appendLine("PASS queue-lookup corrections, DSD exclusion, missing, duplicate and resume")
    }

    /** Extra stress pass. The original audio worker and all byte/close checks stay intact. */
    fun withSearchLoad(rows: Int, stress: () -> Unit) = runBlocking {
        require(rows == 10000 || rows == 30000 || rows == 50000)
        val context = runner.targetContext
        check(File(context.filesDir, "cy-synthetic-${rows / 1000}k-v1").isFile)
        val tracks = LibraryRepository(context).tracks.first()
        check(tracks.size == rows && tracks.withIndex().all { (i, t) ->
            t.id == 1_000_000L + i && t.location.isEmpty() && t.displayName == "QA" + i.toString().padStart(5, '0') + ".flac"
        })
        var overlap = 0
        var total = 0
        val background = launch(Dispatchers.Default) {
            val search = TrackSearch(tracks, LibraryLookup())
            search.prepare()
            while (isActive) {
                val i = (total * 173) % tracks.size
                val term = "QA" + i.toString().padStart(5, '0')
                val active = UsbDirectStore.snapshot().active
                val hit = search.filter(listOf(if (i % 2 == 0) "xh" else "Delta", term))
                check(hit.single() === tracks[i])
                if (active && UsbDirectStore.snapshot().active) overlap++
                total++
                delay(16)
            }
        }
        try {
            stress()
        } finally {
            background.cancelAndJoin()
        }
        check(overlap > 0)
        report.appendLine("SEARCH_LOAD rows=$rows queries=$total active=$overlap")
        Unit
    }

    private suspend fun compare() {
        val lookup = LibraryLookup()
        val icu = Transliterator.getInstance("Han-Latin; Latin-ASCII")
        check(LibraryIcu.nativeAvailable)
        val expanded = "音乐".repeat(2100)
        check(LibraryIcu.convert(expanded) == icu.transliterate(expanded))
        val names = listOf("星河 Track", "夜曲", "東京 版", "重庆 Live", "音乐 2026", "风雨 A  B",
            "ＡＢＣ０１", "Καλημέρα Σς", "R&B", "Été", "A\u0301ccent", "😀🎧", "İzmir",
            "Iıİi", "ß", "未分类", "<unknown>", "서울", "قمر", "\u0000", "𐐀", "1".repeat(520))
        val tracks = List(512) { i ->
            TrackEntity(i + 1L, names[i % names.size] + " $i", names[i % 9],
                "Series ${i / 20}", 60000, "audio/flac", 4096L, "archive-$i.flac",
                albumArtist = if (i % 3 == 0) "合辑艺人" else "", folder = "收藏/九月 ${i % 10}")
        }
        // Use the original full-string ICU path, including its 512-char reading limit.
        for (s in names + tracks.map { it.title } + listOf("长安 1.0", "周杰伦 (Live)", "中国 a-b", "漢字  2020!",
                "重庆 1", "ABＣ 1", "Long Ⅳ", "ß 42", "中文 \u0301", "!! 1", "", "  ", "未知专辑")) {
            val source = Normalizer.normalize(s.take(512), Normalizer.Form.NFKC)
            val text = if (source.all { it.code < 128 }) source else icu.transliterate(source)
            if (source.any { it.code >= 128 }) check(LibraryIcu.convert(source) == text)
            val upper = text.uppercase(Locale.ROOT)
            val spelling = upper.filter { it.isLetterOrDigit() }
            val initials = upper.filterIndexed { i, c -> c.isLetterOrDigit() && (i == 0 || !upper[i - 1].isLetterOrDigit()) }
            val key = lookup.reading(s)
            check(key.spelling == spelling && key.initials == initials) { "Changed transliteration of synthetic $s" }
            val letter = spelling.firstOrNull()?.takeIf { it in 'A'..'Z' }?.toString() ?: "#"
            val unknown = s in setOf("", "<unknown>", "未知歌手", "未知艺术家", "未知专辑", "未分类", "未知曲目", "—")
            check(lookup.section(s) == if (unknown) "#" else letter) { "Changed letter for synthetic $s" }
        }
        val queries = (names + listOf("星", "xh", "xinghe", "xh 22", "九月 3", "shoucang", "jy", "jiuyue",
            "合辑艺人", "hjyr", "archive-29", "audio/flac", "R&B", "1", "520", "12", "012", "a",
            "A B", "ab", "r&", "İ", "ı", "ss", "Σ", "ς", "𐐨", "🎧", "0\u0000", "no-match",
            "track 44", "qing 1", "series 9", "track 1 xinghe", "9 8", "音 乐", "flac/星") +
            (0 until 512 step 7).map { "archive-$it" }).map { it.split(" ").filter(String::isNotEmpty) }
        fun exact(t: TrackEntity, terms: List<String>) = terms.all { term ->
            lookup.matches(t.title, term) || lookup.matches(t.artist, term) ||
                lookup.matches(t.album, term) || lookup.matches(t.albumArtist, term) ||
                lookup.matches(t.folder.substringAfterLast('/'), term) ||
                t.folder.contains(term, true) || t.displayName.contains(term, true) || t.mimeType.contains(term, true)
        }
        val search = TrackSearch(tracks, lookup)
        check(search.filter(listOf("xh")) == tracks.filter { exact(it, listOf("xh")) })
        search.prepare()
        for (terms in queries) {
            val expected = tracks.filter { exact(it, terms) }
            check(search.filter(terms) == expected) { "Index changed results/order for synthetic $terms" }
        }
        check(search.filter(emptyList()) === tracks)
        val revised = tracks.toMutableList().apply { this[0] = first().copy(title = "new marker") }
        val updated = TrackSearch(revised, lookup).also { it.prepare() }
        check(updated.filter(listOf("marker")) == listOf(revised[0]))
        check(search.filter(listOf("marker")).isEmpty())
        // Adjacent rows share a bit above 32k. They must never share a match.
        val filler = TrackEntity(1L, "f", "", "", 0L, "", 0L, "")
        val a = filler.copy(id = 2L, title = "odd marker")
        val b = filler.copy(id = 3L, title = "even token")
        val tail = filler.copy(id = 4L, title = "last marker")
        for (size in listOf(32768, 32769, 50000, 65536, 65537)) {
            val large = List(size) { when (it) {
                2 -> a
                3 -> b
                size - 1 -> tail
                else -> filler
            } }
            val index = TrackSearch(large, LibraryLookup())
            index.prepare()
            check(index.filter(listOf("marker")) == listOf(a, tail))
            check(index.filter(listOf("marker", "token")).isEmpty())
            check(index.filter(listOf("token")) == listOf(b))
        }
        // Publish the real index during a cold scan, at an exact row rather
        // than relying on how quickly two threads happen to run. The prefix
        // and odd tail must each match once; most intervening rows are skipped.
        for (count in listOf(513, 32769)) {
            lateinit var cold: TrackSearch
            var preparing = false
            var scans = 0
            val during = object : AbstractList<TrackEntity>() {
                override val size = count
                override fun get(index: Int): TrackEntity {
                    if (!preparing && ++scans == 9) {
                        preparing = true
                        runBlocking { cold.prepare() }
                        preparing = false
                    }
                    return when (index) {
                        2 -> a
                        3 -> b
                        count - 1 -> tail
                        else -> filler
                    }
                }
            }
            cold = TrackSearch(during, LibraryLookup())
            check(cold.filter(listOf("marker")) == listOf(a, tail))
            check(scans in 9 until count / 2)
        }
        report.appendLine("PASS search-equivalence rows=${tracks.size} queries=${queries.size}")
        report.appendLine("PASS scale-index 32768 32769 50000 65536 65537 ICU parity")
    }

    private fun latestResult() {
        val ui = ProbeUi(runner)
        val activity = ui.start()
        fun click(text: String) = ui.click(ui.await(text) {
            it.contentDescription?.toString() == text || it.text?.toString() == text
        })
        fun expect(text: String) = ui.await(text) { !it.isEditable && it.text?.toString() == text }
        fun change(field: Node, text: String) {
            val args = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            check(field.performAction(Node.ACTION_SET_TEXT, args))
        }
        try {
            expect("全部播放 · 10000")
            click("搜索")
            val field = ui.await("query editor") { it.isEditable }
            // No wait for the older broad results. Only the last request may publish.
            listOf("D", "星河", "no-such-track", "xh QA00018").forEach { change(field, it) }
            expect("星河 QA00018")
            expect("全部播放 · 1")
            SystemClock.sleep(500)
            expect("星河 QA00018")
            change(ui.await("query editor") { it.isEditable }, "no-such-track")
            expect("未找到匹配的曲目")
            change(ui.await("query editor") { it.isEditable }, "Delta QA00007")
            expect("Delta QA00007")
            click("清空搜索")
            expect("全部播放 · 10000")
            click("退出搜索")
            click("专辑")
            expect("找专辑 · 500")
            click("搜索")
            change(ui.await("query editor") { it.isEditable }, "QA00007")
            expect("1 张专辑")
            ui.await("matching album") { it.contentDescription?.startsWith("专辑：Series 0") == true }
            click("退出搜索")
            expect("找专辑 · 500")
            click("歌曲")
            expect("全部播放 · 10000")
            report.appendLine("PASS search-latest-clear-albums")
        } finally {
            runner.runOnMainSync { activity.finishAndRemoveTask() }
        }
    }
}
