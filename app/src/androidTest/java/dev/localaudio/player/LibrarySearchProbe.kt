package dev.localaudio.player

import android.app.Instrumentation
import android.icu.text.Transliterator
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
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
        latestResult()
    }

    /** Extra stress pass. The original audio worker and all byte/close checks stay intact. */
    fun withSearchLoad(stress: () -> Unit) = runBlocking {
        val context = runner.targetContext
        check(File(context.filesDir, "cy-synthetic-10k-v1").isFile)
        val tracks = LibraryRepository(context).tracks.first()
        check(tracks.size == 10000 && tracks.withIndex().all { (i, t) ->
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
        report.appendLine("SEARCH_LOAD rows=10000 queries=$total active=$overlap")
        Unit
    }

    private suspend fun compare() {
        val lookup = LibraryLookup()
        val icu = Transliterator.getInstance("Han-Latin; Latin-ASCII")
        val names = listOf("星河 Track", "夜曲", "東京 版", "重庆 Live", "音乐 2026", "风雨 A  B",
            "ＡＢＣ０１", "Καλημέρα Σς", "R&B", "Été", "A\u0301ccent", "😀🎧", "İzmir",
            "Iıİi", "ß", "未分类", "<unknown>", "서울", "قمر", "\u0000", "𐐀", "1".repeat(520))
        val tracks = List(512) { i ->
            TrackEntity(i + 1L, names[i % names.size] + " $i", names[i % 9],
                "Series ${i / 20}", 60000, "audio/flac", 4096L, "archive-$i.flac",
                albumArtist = if (i % 3 == 0) "合辑艺人" else "", folder = "收藏/九月 ${i % 10}")
        }
        // Use the original full-string ICU path, including its 512-char reading limit.
        for (s in names + tracks.map { it.title } + listOf("长安 1.0", "周杰伦 (Live)", "中国 a-b", "漢字  2020!")) {
            val source = Normalizer.normalize(s.take(512), Normalizer.Form.NFKC)
            val text = if (source.all { it.code < 128 }) source else icu.transliterate(source)
            val upper = text.uppercase(Locale.ROOT)
            val spelling = upper.filter { it.isLetterOrDigit() }
            val initials = upper.filterIndexed { i, c -> c.isLetterOrDigit() && (i == 0 || !upper[i - 1].isLetterOrDigit()) }
            val key = lookup.reading(s)
            check(key.spelling == spelling && key.initials == initials) { "Changed transliteration of synthetic $s" }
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
        report.appendLine("PASS search-equivalence rows=${tracks.size} queries=${queries.size}")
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
