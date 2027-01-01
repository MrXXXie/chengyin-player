package dev.localaudio.player

import android.app.Instrumentation
import android.icu.text.Transliterator
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.room.Room
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.data.AppDatabase
import dev.localaudio.player.data.AlbumGrouping
import dev.localaudio.player.data.ArtistIndex
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.libraryRows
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
import dev.localaudio.player.ui.browserAlbums
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Correctness only, in a separate process after collecting the unchanged UI timings. */
internal class LibrarySearchProbe(private val runner: Instrumentation, private val report: StringBuilder) {
    fun run() {
        runBlocking {
            verifyRows()
            compare()
            checkIndexDemand()
            report.appendLine("PASS foreground demand: trim / stale publication / coalescing / recovery")
            compareBrowser()
            searchProperty()
            report.appendLine("PASS scale-property seed=160048 scan/full/denied/retry both surfaces")
        }
        queueLookup()
        latestResult()
    }

    // Exercise the real Room projection, including invalidation while the same
    // collector is open. All writes are to a throwaway in-memory database.
    private suspend fun verifyRows() = withTimeout(20_000) {
        val db = Room.inMemoryDatabaseBuilder(runner.targetContext, AppDatabase::class.java).build()
        try {
            val dao = db.trackDao()
            val a = TrackEntity(81L, "原曲", "乐团", "Live", 123456L, "audio/flac", 8_765_432_109L,
                "01.flac", "合辑", 7, 2, 2009, "Jazz", 96000, 24, 6, 2800, "FLAC",
                "embedded", "source", "content://test/81", "A/Live", "text\n音", true, Long.MAX_VALUE)
            val b = a.copy(id = 82, addedOrder = 1, title = "曲 B", location = "", hasEmbeddedArt = false)
            val c = TrackEntity(80, " \u0000<UnKnown> ", "—", "  Live\u0000", 0, "audio/wav", 6,
                "02 - Third_Song.wav", folder = "A/Live", addedOrder = 1)
            val changed = b.copy(artist = "新歌手", albumArtist = "新歌手", addedOrder = 3)
            val locations = mutableMapOf<Long, String>()
            var step = 0
            db.libraryRows { id, uri -> locations[id] = uri }.onEach { rows ->
                when (step) {
                    0 -> {
                        check(rows.isEmpty())
                        step++
                        dao.upsertAll(listOf(a, b, c))
                    }
                    1 -> {
                        check(rows == listOf(c.copy(title = "Third Song", artist = "", album = ""), b, a))
                        check(locations == mapOf(a.id to a.location))
                        step++
                        dao.replaceAll(listOf(changed, a))
                    }
                    2 -> {
                        check(rows == listOf(changed, a))
                        step++
                        dao.forget(listOf(a.id, b.id))
                    }
                    3 -> check(rows.isEmpty())
                }
            }.first { step == 3 && it.isEmpty() }
            check(db.libraryRows { _, _ -> error("unexpected URI") }.first().isEmpty())
            checkObservation(db, a)
        } finally {
            db.close()
        }
        report.appendLine("PASS scale-rows projection, tags, order, updates, deletion and restart")
        Unit
    }

    private fun queueLookup() {
        val song = TrackEntity(51L, "Original", "Artist", "Album", 60000, "audio/flac", 2048L, "file.flac")
        val library = listOf(song, song.copy(id = 52L, displayName = "dsd.DSF"),
            song.copy(id = 53L, mimeType = "audio/x-dsd-iso"), song.copy(id = 54L, codec = "DSD128"),
            song.copy(id = 55L, durationMs = -1), song.copy(id = 56L))
        val correction = mapOf(51L to TrackEnrichment(51L, title = "Corrected"))
        val snapshot = LibrarySnapshot(library)
        val indexed = snapshot.byId
        check(indexed == library.associateBy { it.id })
        check(snapshot.updated(library.map { it.copy() }) === snapshot)
        val changed = snapshot.updated(library.map { it.copy(title = "new") })
        check(changed.byId[51L]?.title == "new" && indexed[51L]?.title == "Original")
        check(snapshot.updated(library.reversed()).rows.first().id == 56L)
        val ids = listOf(Long.MIN_VALUE, -1, 0, 1, 1L shl 32, Long.MAX_VALUE, -1)
        val edge = ids.mapIndexed { i, id -> song.copy(id = id, title = i.toString()) }
        check(LibrarySnapshot(edge).byId == edge.associateBy { it.id })
        val edgeQueue = SystemQueueLookup(LibrarySnapshot(edge).byId, emptyMap())
        for (id in ids) {
            check(edgeQueue[id]?.uri == LibraryRepository.trackUri(id).toString())
            check(edgeQueue[id] === edgeQueue[id])
        }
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
        // Same hash/slot, different readings. A cache hit must compare the key.
        check("FB".hashCode() == "Ea".hashCode())
        check(lookup.reading("FB").spelling == "FB")
        check(lookup.reading("Ea").spelling == "EA")
        check(lookup.prefixReading("FB 01", 2).spelling == "FB")
        check(lookup.prefixReading("Ea 02", 2).spelling == "EA")
        for (name in listOf("a.b c-3", "Artist 01", "A...B", "a_b/c", "word", "1".repeat(511) + "-ab")) {
            val expected = lookup.reading(name)
            for (term in listOf("abc", "bc", "a3", "ab", "art01", "a0", "01x", "word", "c3")) {
                check(lookup.matches(name, term) == (name.contains(term, true) ||
                    expected.spelling.contains(term, true) || expected.initials.startsWith(term, true)))
            }
        }
        check(lookup.reading("FB").spelling == "FB")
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
        // Shared bits must never allow matches assembled from adjacent rows.
        val filler = TrackEntity(1L, "f", "", "", 0L, "", 0L, "")
        val a = filler.copy(id = 2L, title = "odd marker")
        val b = filler.copy(id = 3L, title = "even token")
        val tail = filler.copy(id = 4L, title = "last marker")
        for (size in listOf(255, 256, 8192, 8193, 32768, 32769, 50000, 65535, 65536, 65537, 100000, 131072, 131073)) {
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
            check(index.filter(listOf("marker", "Ω")).isEmpty())
        }
        // In a four-row slot the same value can move between several fields.
        // Include folder pinyin, MIME and album artist, then cross the slot boundary.
        val group = listOf(
            filler.copy(id = 10L, artist = "星河", albumArtist = "星河", album = "夜曲", folder = "d/夜曲"),
            filler.copy(id = 11L, artist = "B", albumArtist = "星河", folder = "d/夜曲"),
            filler.copy(id = 12L, folder = "d/夜曲", mimeType = "audio/wav"),
            filler.copy(id = 13L, folder = "d/夜曲", mimeType = "audio/wav"),
            filler.copy(id = 14L, folder = "d/夜曲", mimeType = "audio/wav")
        )
        val aligned = TrackSearch(group + List(32768) { filler }, LibraryLookup())
        aligned.prepare()
        check(aligned.filter(listOf("yequ")) == group)
        check(aligned.filter(listOf("xh", "yequ")) == group.take(2))
        check(aligned.filter(listOf("yq", "wav")) == group.drop(2))
        check(aligned.filter(listOf("xh", "wav")).isEmpty())
        val split = filler.copy(title = "A--Blue.3 Film 9")
        val joined = TrackSearch(listOf(split) + List(256) { filler }, LibraryLookup())
        joined.prepare()
        check(joined.filter(listOf("aBlue3f")) == listOf(split))
        check(joined.filter(listOf("ab3f9")) == listOf(split))
        val mixed = filler.copy(title = "星河 Blue-3 Film 9")
        val edition = TrackSearch(listOf(mixed) + List(256) { filler }, LibraryLookup())
        edition.prepare()
        for (q in listOf("xingheBlue3", "xhB3f9", "heblue", "eblue", "Blue3film", "b3f", "beh")) {
            val key = lookup.reading(mixed.title)
            val expected = mixed.title.contains(q, true) || key.spelling.contains(q, true) ||
                key.initials.startsWith(q, true)
            check(lookup.matches(mixed.title, q) == expected)
            check(edition.filter(listOf(q)) == if (expected) listOf(mixed) else emptyList<TrackEntity>())
        }
        // Publish the real index during a cold scan, at an exact row rather
        // than relying on how quickly two threads happen to run. The prefix
        // and odd tail must each match once; most intervening rows are skipped.
        for (count in listOf(513, 8193, 32769)) {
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
        report.appendLine("PASS exact indexed/fallback boundaries through 131073; ICU parity")
    }

    private suspend fun compareBrowser() {
        val sample = TrackEntity(1, "01", "Alice / ALICE", "Live", 9, "audio/flac", 8, "1.flac",
            albumArtist = "群星", folder = "only/夜曲")
        val tracks = listOf(
            sample,
            sample.copy(id = 2, artist = "星河", displayName = "晨光.flac"),
            sample.copy(id = 3, artist = "Alice & 张三", album = "Live Sessions"),
            sample.copy(id = 4, artist = "Alice", album = "No Live", title = "星河"),
            sample.copy(id = 5, artist = "", album = "", albumArtist = "")
        ) + List(260) { sample.copy(id = 100L + it, album = "Other", artist = "Bob") }
        val index = AlbumGrouping.index(tracks)
        val counts = ArtistIndex.counts(tracks)
        check(ArtistIndex.counts(tracks, uniqueIds = true) == counts)
        val aliases = tracks + sample.copy(id = -77, artist = "Alice & ALICE & Alice")
        check(ArtistIndex.counts(aliases, uniqueIds = true) == ArtistIndex.counts(aliases + aliases))
        check(counts.map { it.name to it.count } == ArtistIndex.build(tracks, index).map { it.name to it.trackIds.size })
        check(counts.single { it.name == "Alice" }.count == 3)
        val lookup = LibraryLookup()
        val search = TrackSearch(tracks, lookup)
        repeat(3) { pass ->
            if (pass != 1) search.prepare() // indexed, trimmed fallback, rebuilt
            for (q in listOf("live", "星河", "xh", "qunxing", "xinghe live", "cg", "chenguang", "yq", "flac", "zzz")) {
                val terms = q.split(' ')
                fun metadata(t: TrackEntity, term: String) = lookup.matches(t.album, term) ||
                    lookup.matches(t.artist, term) || lookup.matches(t.albumArtist, term)
                val songs = search.filter(terms, browser = true)
                check(songs == tracks.filter { t -> terms.all { metadata(t, it) ||
                    lookup.matches(t.title, it) || lookup.matches(t.displayName, it) } })
                val expected = index.keys.mapNotNull { key ->
                    val members = index.members(key)
                    if (members.any { t -> terms.all { metadata(t, it) } }) members.first() else null
                }.sortedBy { when {
                    it.album.equals(q, true) -> 0
                    it.album.startsWith(q, true) -> 1
                    else -> 2
                } }
                val albums = browserAlbums(index, songs, lookup, terms, q)
                check(albums == expected)
                if (q == "星河") check(albums == listOf(sample))
            }
            search.trim()
            lookup.trim()
        }
        report.appendLine("PASS scale-browser fields, album witnesses, artist counts and trim")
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
            val field = ui.await("focused query editor") { it.isEditable && it.isFocused }
            // No wait for the older broad results. Only the last request may publish.
            listOf("D", "星河", "no-such-track", "xh QA00018").forEach { change(field, it) }
            expect("星河 QA00018")
            expect("全部播放 · 1")
            SystemClock.sleep(500)
            expect("星河 QA00018")
            val minPx = (48 * activity.resources.displayMetrics.density + 0.5f).toInt()
            // Accessibility nodes may extend behind the keyboard. A tall but
            // occluded target is not a usable touch target.
            val viewport = android.graphics.Rect()
            var imeVisible = false
            runner.runOnMainSync {
                val window = activity.windowManager.currentWindowMetrics
                val insets = window.windowInsets
                imeVisible = insets.isVisible(android.view.WindowInsets.Type.ime())
                val edge = insets.getInsets(android.view.WindowInsets.Type.ime() or android.view.WindowInsets.Type.systemBars())
                viewport.set(window.bounds)
                viewport.inset(edge.left,edge.top,edge.right,edge.bottom)
            }
            fun visibleHeight(node: Node): Int = generateSequence(node) { it.parent }.take(5)
                .firstOrNull { it.isClickable }?.let { action ->
                    val rect = android.graphics.Rect().also(action::getBoundsInScreen)
                    if (rect.intersect(viewport)) rect.height() else 0
                } ?: 0
            ui.await("visible play action at least 48dp high") { node ->
                node.text?.toString() == "全部播放 · 1" && node.isVisibleToUser &&
                    visibleHeight(node) >= minPx
            }
            val row = ui.await("visible first match at least 48dp high") { node ->
                node.text?.toString() == "星河 QA00018" && !node.isEditable && node.isVisibleToUser &&
                    visibleHeight(node) >= minPx
            }
            report.appendLine("search-target viewport=${viewport.flattenToString()} ime=$imeVisible rowVisiblePx=${visibleHeight(row)} minPx=$minPx")
            change(ui.await("query editor") { it.isEditable }, "no-such-track")
            expect("未找到匹配的曲目")
            change(ui.await("query editor") { it.isEditable }, "Delta QA00007")
            expect("Delta QA00007")
            click("清空搜索")
            expect("全部播放 · 10000")
            ui.await("clear preserves this search editor and focus") {
                it.isEditable && it.isFocused && (it.text.isNullOrEmpty() || it.isShowingHintText)
            }
            click("退出搜索")
            click("专辑")
            expect("找专辑 · 500")
            click("搜索")
            change(ui.await("query editor") { it.isEditable }, "QA00007")
            expect("1 张专辑")
            ui.await("matching album") { it.contentDescription?.startsWith("专辑：Series 0") == true }
            click("退出搜索")
            expect("找专辑 · 500")
            // At large type the selected album tab is in a horizontal viewport.
            // Reach the Songs category using the same swipe a user would, then
            // retain the original exact destination and count assertions.
            val selectedTab = ui.await("selected album category") {
                it.text?.toString() == "专辑" && it.isSelected
            }
            val categoryRail = generateSequence(selectedTab.parent) { it.parent }.firstOrNull {
                it.className?.toString() == "android.widget.HorizontalScrollView" && it.isScrollable
            }
            if (categoryRail != null) {
                val rect = android.graphics.Rect().also(categoryRail::getBoundsInScreen)
                check(rect.width() > 144 && rect.height() > 0)
                val downTime = SystemClock.uptimeMillis()
                val y = rect.exactCenterY()
                fun send(action: Int, x: Float) {
                    val motion = android.view.MotionEvent.obtain(
                        downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                    try {
                        motion.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        check(ui.automation.injectInputEvent(motion, true))
                    } finally { motion.recycle() }
                }
                val start = rect.left + rect.width() * .15f
                val end = rect.right - rect.width() * .12f
                val distance = end - start
                send(android.view.MotionEvent.ACTION_DOWN, start)
                for (step in 1..12) {
                    SystemClock.sleep(28)
                    send(android.view.MotionEvent.ACTION_MOVE, start + distance * step / 12)
                }
                send(android.view.MotionEvent.ACTION_UP, end)
                report.appendLine("category rail swipe bounds=$rect; select Songs next")
            }
            click("歌曲")
            expect("全部播放 · 10000")
            // Android can reject shell trim requests for a foreground app.
            // Exercise the registered library listener and Activity artwork
            // callback directly, without forcing a GC or faking free memory.
            click("搜索")
            val callbacks = listOf(
                android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
                android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
                android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
                android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE
            )
            callbacks.forEachIndexed { i, level ->
                runner.runOnMainSync {
                    activity.application.onTrimMemory(level)
                    activity.onTrimMemory(level)
                }
                val key = "QA00" + (102 + 2 * i)
                change(ui.await("editor after trim $level") { it.isEditable }, "xh $key")
                expect("星河 $key")
                expect("全部播放 · 1")
            }
            report.appendLine("TRIM_CALLBACKS exact rows after $callbacks")
            report.appendLine("PASS search-latest-clear-albums")
        } finally {
            runner.runOnMainSync { activity.finishAndRemoveTask() }
        }
    }
}
