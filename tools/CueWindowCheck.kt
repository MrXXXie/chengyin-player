import dev.localaudio.player.data.CueRange
import dev.localaudio.player.data.CueSheetParser
import dev.localaudio.player.data.publishInto
import java.math.BigInteger
import kotlin.random.Random

/** Offline fixtures: parser, atomic publication and the same PCM window used by direct playback. */
fun main() {
    var assertions = 0
    fun verify(ok: Boolean) { check(ok) { "check ${assertions + 1}" }; assertions++ }
    val rng = Random(62175)
    val sheetText = """
        TITLE "现场"
        PERFORMER "组合"
        FILE "盘 一.wav" WAVE
           TRACK 01 AUDIO
           TITLE "前"
           INDEX 01 00:00:00
           TRACK 02 AUDIO
           TITLE "后"
           INDEX 00 00:00:01
           INDEX 01 00:00:02
           INDEX 02 00:00:03
        FILE second.flac WAVE
           TRACK 03 AUDIO
           INDEX 01 00:00:00
    """.trimIndent().replace("TRACK ", "TRACK\t")
    val sheet = CueSheetParser.parse(sheetText)
    verify(sheet.tracks.map { it.index01Ms } == listOf(0L,26L,0L))
    verify(sheet.tracks[1].index00Ms == 13L && sheet.tracks[1].title == "后")
    verify(sheet.title == "现场" && sheet.performer == "组合")
    val utf8 = sheetText.toByteArray()
    val signatures = listOf(
        utf8, byteArrayOf(-17,-69,-65) + utf8,
        byteArrayOf(-1,-2) + sheetText.toByteArray(Charsets.UTF_16LE),
        byteArrayOf(-2,-1) + sheetText.toByteArray(Charsets.UTF_16BE))
    for (bytes in signatures) verify(CueSheetParser.parse(CueSheetParser.decode(bytes)) == sheet)
    for (chars in listOf(byteArrayOf(-1), byteArrayOf(-2,-1,0), byteArrayOf(-1,-2,0)))
        verify(runCatching { CueSheetParser.decode(chars) }.isFailure)
    fun one(index: String) = CueSheetParser.parse("FILE a.wav WAVE\nTRACK 01 AUDIO\n$index").tracks.single().index01Ms
    for (s in listOf("00:00:75","00:60:00","00:-1:00","00:00:+1","10000:00:00","12a","00:00"))
        verify(one("INDEX 01 $s") == -1L)
    verify(one("INDEX 00 00:00:00\nINDEX 02 00:00:03") == -1L)
    verify(one("INDEX 01 00:00:01\nINDEX 01 00:00:00") == -1L)
    verify(one("INDEX 02 00:00:03\nINDEX 01 00:00:01") == 13L)
    val mixed = CueSheetParser.parse(sheetText + "\nTRACK 04 MODE1/2352\nTITLE data\nINDEX 01 00:01:00")
    verify(mixed.title == sheet.title && mixed.tracks.map { it.number } == listOf(1,2))
    val switched = CueSheetParser.parse("FILE a.wav WAVE\nTRACK 1 AUDIO\nINDEX 01 00:00:00\nFILE b.wav WAVE\nINDEX 01 00:01:00")
    verify(switched.tracks.single().index01Ms == 0L)

    fun ms(t: Long) = t * 1000 / 75
    fun oracle(t: Long, r: Int) = BigInteger.valueOf(t).multiply(BigInteger.valueOf(r.toLong()))
        .divide(BigInteger.valueOf(75)).longValueExact()
    val ticks = (0L..74L) + List(1_000) { rng.nextLong(44_999_999L) } + 44_999_998L
    for (rate in listOf(8_000, 44_100, 47_999, 48_000, 96_000, 192_000, 1_000_000, Int.MAX_VALUE)) {
        for (t in ticks) {
            val current = CueRange.parse(CueRange.fragment(ms(t), ms(t+1), false))!!
            val next = CueRange.parse(CueRange.fragment(ms(t+1), ms(t+1)+1, true))!!
            verify(current.startAt(rate) == oracle(t,rate) && current.endAt(rate) == oracle(t+1,rate))
            verify(current.endAt(rate) == next.startAt(rate) && next.endAt(rate) == null)
        }
    }
    for (bad in listOf("cycue=-1,14,0","cycue=13,13,0","cycue=0,1,3","cycue=1,13,0","cycue=0,22,0","cycue=0,13,0,0"))
        verify(runCatching { CueRange.parse(bad) }.isFailure)
    val old = CueRange.parse("cycue=13,1000")!!
    verify(!old.hasCdFrameClock && old.startAt(44_100) == 573L && old.endAt(44_100) == 44_100L)
    verify(CueRange.parse("cycue=13,1000,1")!!.startAt(44_100) == 588L)
    verify(CueRange.parse(null) == null && CueRange.parse("other") == null)

    repeat(256) {
        val n = rng.nextInt(2,15)
        val bad = rng.nextInt(n)
        val tracks = (0 until n).map { i -> CueSheetParser.Track(i+1, file=i.toString()) }
        val multi = CueSheetParser.Sheet(tracks = tracks)
        val found = mutableMapOf(-1 to "whole-file")
        val baseline = found.toMap()
        fun publish(reject: Boolean) {
            multi.publishInto(found, { it.toInt() }) { file, _ ->
                if (reject && file.toInt() == bad) error("invalid group")
                listOf(file)
            }
        }
        verify(runCatching { publish(true) }.isFailure && found == baseline)
        publish(false)
        val first = found.toMap()
        publish(false)
        verify(found == first && found.size == n+1)
        verify(runCatching { multi.publishInto(found, { 0 }) { file,_ -> listOf(file) } }.isFailure && found == first)
    }
    val aliases = CueSheetParser.Sheet(tracks=listOf(
        CueSheetParser.Track(1,file="ab.flac"), CueSheetParser.Track(2,file="AB.FLAC")))
    val grouped = mutableMapOf<Int,String>()
    aliases.publishInto(grouped, { 1 }) { f,g -> listOf("$f:${g.size}") }
    verify(grouped == mapOf(1 to "ab.flac:2"))

    // Simulated PCM source is just frame indexes. These calls exercise production read/seek logic.
    for (rate in listOf(44_100,48_000,96_000,192_000)) for (stride in listOf(2,4,6,8)) repeat(12) {
        val cut = rng.nextLong(1,65)
        val total = rate + rng.nextInt(1, rate/1000)
        val start = oracle(cut,rate)
        val a = CueRange.parse(CueRange.fragment(0, ms(cut), false))!!.pcmWindow(rate, total.toLong())
        val b = CueRange.parse(CueRange.fragment(ms(cut), total*1000L/rate, true))!!.pcmWindow(rate, total.toLong())
        verify(a.first==0L && a.frameLimit==start && b.first==start && b.frameLimit==total-start)
        var nextFrame=0L
        for (window in listOf(a,b)) {
            verify(window.seek(0) { pos -> pos == nextFrame })
            while (true) {
                val n = window.read(rng.nextInt(20,800)*stride, stride) { cap ->
                    val used = minOf(rng.nextInt(10,200), cap/stride)
                    nextFrame += used
                    used*stride
                }
                if(n<0) break
            }
        }
        verify(nextFrame == total.toLong())
        val offset = b.frameLimit / 2
        verify(b.seek(offset) { it == start + offset })
        verify(!b.seek(-1) { error("invalid seek") } && !b.seek(b.frameLimit+1) { error("invalid seek") })
        verify(!b.seek(0) { false })
        verify(b.read(stride, stride) { stride } == stride)
        verify(runCatching { b.read(stride,stride) { -1 } }.isFailure)
        verify(b.seek(b.frameLimit) { true } && b.read(stride,stride) { error("read after EOF") } == -1)
    }
    val firstFrame = CueRange.parse("cycue=0,13,0")!!
    verify(runCatching { firstFrame.pcmWindow(44_100,587) }.isFailure)
    val noLength = CueRange.parse("cycue=13,1000,1")!!.pcmWindow(44_100,0)
    verify(noLength.frameLimit == 0L && noLength.first == 588L)
    verify(noLength.read(8,4) { 0 } == 0 && noLength.read(8,4) { -1 } == -1)
    verify(noLength.read(3,4) { error("sub-frame request") } == 0)
    verify(noLength.read(7,4) { cap -> check(cap == 4); cap } == 4)
    val legacy = old.pcmWindow(44_100,1_000)
    verify(legacy.read(8,4) { -1 } == -1)
    println("CUE: $assertions checks passed (synthetic JVM; no Android provider or DAC output).")
}
