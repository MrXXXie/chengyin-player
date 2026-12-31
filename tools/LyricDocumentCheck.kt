package dev.localaudio.player.check

import dev.localaudio.player.ui.activeLyricAt
import dev.localaudio.player.ui.parseEnhancedLyrics
import dev.localaudio.player.ui.resolveLyricDocument

/** Offline regression and boundary checks. All text is synthetic. */
fun main() {
    var checks = 0
    fun expect(label: String, predicate: Boolean) { check(predicate) { label }; checks++ }
    fun parse(body: String) = parseEnhancedLyrics(body)
    fun doc(synced: String?, plain: String?, layered: Boolean = false) = resolveLyricDocument(synced, plain, layered)

    listOf("\n", "\r", "\r\n").forEach { sep ->
        val raw = listOf("\uFEFF[ar:test]", "[offset:+250]", "[00:03.500][00:01:25]A", "[00:00]B").joinToString(sep)
        val lines = parse(raw)
        expect("newlines and sorted repetitions/$sep", lines.map { it.text } == listOf("B", "A", "A"))
        expect("fraction and global offset/$sep", lines.map { it.timeMs } == listOf(250L, 1500L, 3750L))
        for (pos in -10L..3800L step 17L) {
            expect("active line at $pos", lines.activeLyricAt(pos) == lines.indexOfLast { it.timeMs <= pos })
        }
        expect("untimed fallback never seeks/$sep", doc(null, "A"+sep+"[al:B]"+sep+"C").let {
            it.timed.isEmpty() && it.plain == listOf("A","C") && it.timed.activeLyricAt(100) == -1 })
    }
    expect("explicit zero is timed", doc("[00:00]A", "B").timed.single().timeMs == 0L)
    expect("plain fallback if synced contains only tags", doc("[ar:A]", "B\nC").plain == listOf("B", "C"))
    expect("synced field with raw text if plain only metadata", doc("A\nB", "[ar:X]").plain == listOf("A", "B"))
    expect("metadata containing timestamp is metadata", doc("[ti:A [23:45]]", null).timed.isEmpty())
    expect("timed fallback from plain field", doc("A","[00:01]B").timed.single().text == "B")
    expect("prefer existing synced field", doc("[00:01]A","[00:02]B").timed.single().text == "A")
    expect("metadata has no display row", doc("[offset:0]", "[ar:X]").plain.isEmpty())
    expect("blank", doc(null, null).let { it.timed.isEmpty() && it.plain.isEmpty() })
    expect("negative offset with before-zero entry", parse("[00:00.1]X\n[offset:-500 ]").single().timeMs == -400L)
    expect("fraction ms", parse("[00:01.1][00:01.02][00:01.003]X").map { it.timeMs } == listOf(1003L,1020L,1100L))
    expect("metadata offset cannot be a prefix of text", parse("[00:00]X\n[offset:500]trailer").single().timeMs == 0L)
    for (offset in listOf(Long.MAX_VALUE.toString(),Long.MIN_VALUE.toString(),"922337203685477580800000")) {
        expect("extreme offset ignored",parse("[offset:$offset]\n[00:01.1]X").single().timeMs == 1100L)
    }
    for (sec in 0..99) {
        val tag = "%02d".format(java.util.Locale.ROOT,sec)
        val out = parse("[02:$tag.010]A")
        expect("valid seconds field $sec", if (sec < 60) out.single().timeMs == 120010L + 1000L * sec else out.isEmpty())
    }
    val duplicate = doc("[00:01]v1:<00:01>AB\n[00:01]description\n[00:01]description\n[00:01]alt",null,true).timed
    expect("equal timestamps remain one seek target", duplicate.size == 1)
    expect("enhanced primary and voice", duplicate.single().let { it.explicitWords && it.text == "AB" && it.voice == 1 })
    expect("ordered unique parallel lines", duplicate.single().secondary == listOf("description", "alt"))
    expect("explicit timing takes priority even in standard view",
        parse("[00:01]description\n[00:01]v2:<00:01>AB").single().let { it.explicitWords && it.voice == 2 })
    val repeated = parse("[00:01][00:08]<00:01.25>A<00:01.5>B<00:02.10>\n[offset:+75]")
    expect("repeated enhanced text", repeated.map { it.text } == listOf("AB","AB"))
    expect("repeated word starts", repeated.map { line -> line.tokens.map { it.startMs } } ==
        listOf(listOf(1325L,1575L), listOf(8325L,8575L)))
    expect("end marker repeats with words", repeated.map { it.tokens.last().endMs } == listOf(2175L,9175L))
    val reversed = parse("[00:05][00:01]<00:05.2>A<00:05.5>B").first()
    expect("earlier repeat keeps word timing", reversed.tokens.map { it.startMs } == listOf(1200L,1500L))
    val nonmonotonic = parse("[00:01]<00:03>A<00:02>B<00:01>C").single().tokens
    expect("decreasing tags do not reverse the sweep", nonmonotonic.zipWithNext().all { (a,b) -> a.startMs <= b.startMs })
    expect("every rendered token has a positive duration", nonmonotonic.all { it.endMs > it.startMs })
    for (offset in listOf(Long.MIN_VALUE+172_800_000L,Long.MAX_VALUE-172_800_000L)) {
        val lines=parse("[00:00][999:59.99]<999:59.98>A<999:59.99>B\n[offset:$offset]")
        expect("large accepted offset sorts and does not wrap", lines.first().timeMs == offset && lines.last().timeMs > offset)
        expect("large accepted offset has usable token intervals", lines.all { line ->
            line.tokens.all { it.startMs >= line.timeMs && it.endMs > it.startMs } })
    }
    expect("imported control chars stripped", doc(null, "\uFEFFA\u202EB").plain == listOf("AB"))
    val surrogate = "A".repeat(511) + String(Character.toChars(0x1F600)) + "X"
    expect("truncation keeps UTF-16 pairs intact", doc(null,surrogate).plain.single() == "A".repeat(511))
    val repeatedInput = (1..2010).joinToString("\n") { "row-$it" }
    expect("bounded plain list", doc(null,repeatedInput).plain.let { it.size == 2000 && it.last() == "row-2000" })
    println("LyricDocumentCheck: $checks/$checks PASS (synthetic JVM)")
}
