package dev.localaudio.player

import android.icu.text.Transliterator
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.ui.LibraryLookup
import dev.localaudio.player.ui.TrackSearch
import java.text.Normalizer
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/** Independent oracle: whole-string platform ICU, no production cache, index or grouping. */
internal suspend fun searchProperty() = coroutineScope {
    val seed = 160048
    val rng = Random(seed)
    val icu = Transliterator.getInstance("Han-Latin; Latin-ASCII")
    val names = listOf("", " ", "FB", "Ea", "a--Blue3", "Ⓐ Ｂ", "ＡＢ１２", "①-a", "Ω", "Σς", "İ",
        "音乐 🎧", "東京ライブ", "上海 A", "星河 QA01234", "星河 Q", "同名", "𐐨", "File_name!",
        "重庆 Live", "長安 XL2", "1".repeat(513), "夜曲 " + "X".repeat(509))
    val prefixes = listOf("星河", "重庆", "银行", "长安", "曾经", "東京", "夢", "森林", "音乐")
    val labels = names + List(64) { prefixes.random(rng) + " " + names.random(rng) + it }
    val rows = List(519) { i ->
        TrackEntity(i.toLong(), labels.random(rng), names[i / 8 % names.size], "V" + i / 8,
            30000L, "audio/flac", 400L, names.random(rng) + ".flac", albumArtist = "Various",
            folder = "Music/" + names[i / 8 % names.size])
    }
    val readings = HashMap<String, Pair<String, String>>()
    fun exact(name: String, term: String): Boolean {
        if (name.contains(term, true)) return true
        if (name.isBlank() || term.all { it.isDigit() } ||
            term.any { !it.isDigit() && it !in 'a'..'z' && it !in 'A'..'Z' }) return false
        val (full, initials) = readings.getOrPut(name) {
            val text = Normalizer.normalize(name.take(512), Normalizer.Form.NFKC)
            val folded = (if (text.all { it.code < 128 }) text else icu.transliterate(text)).uppercase(Locale.ROOT)
            folded.filter(Char::isLetterOrDigit) to folded.filterIndexed { i, c ->
                c.isLetterOrDigit() && (i == 0 || !folded[i - 1].isLetterOrDigit())
            }
        }
        return full.contains(term, true) || initials.startsWith(term, true)
    }
    val tokens = names + listOf("hy", "xh", "xhq", "heqa", "heq", "qA01", "xingheqa", "hq", "xq",
        "cq", "重庆", "cc", "artist", "flac", "1", "1a", "no-match", "東京", "yq", "v2", "音", "yx")
    val queries = tokens.map { listOf(it) } + List(40) { List(rng.nextInt(2, 5)) { tokens.random(rng) } } +
        listOf(List(34) { "Various" } + "V1", listOf("xh", "QA"), listOf("Audio", "Music"), emptyList())
    val lookup = LibraryLookup()
    for (name in labels) for (token in tokens) {
        check(lookup.matches(name, token) == exact(name, token)) { "seed=$seed name=$name token=$token" }
    }
    for (browser in listOf(false, true)) {
        val expected = queries.map { terms ->
            rows.filter { t ->
                terms.all { term ->
                    exact(t.title, term) || exact(t.artist, term) || exact(t.album, term) ||
                        exact(t.albumArtist, term) || if (browser) exact(t.displayName, term)
                        else exact(t.folder.substringAfterLast('/'), term) || t.folder.contains(term, true) ||
                            t.displayName.contains(term, true) || t.mimeType.contains(term, true)
                }
            }
        }
        val search = TrackSearch(rows, lookup) { false }
        suspend fun verify(mode: String) {
            for ((i, q) in queries.withIndex()) {
                val actual = search.filter(q, browser)
                check(actual == expected[i]) { "seed=$seed mode=$mode browser=$browser query=$i $q" }
            }
        }
        verify("scan")
        search.prepare()
        verify("full")
        search.trim()
        lookup.trim()
        checkNotNull(search.onOpen(this)).join()
        verify("denied")
        delay(1050)
        checkNotNull(search.onOpen(this)).join()
        verify("retry")
    }
}
