import dev.localaudio.player.data.CatalogPresetId
import dev.localaudio.player.data.findCatalogPreset
import dev.localaudio.player.ui.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Host check for route decisions and the production catalog reader; no device required. */
fun main(args: Array<String>) {
    var checks = 0
    fun expect(ok: Boolean) { check(ok) { "断言失败：${checks + 1}" }; checks++ }
    val speaker = routeKey("扬声器", "")
    val a = usbRoute(17, 19, "sample-A")
    val b = usbRoute(17, 19, "sample-B")
    val model = usbRoute(17, 19, null)
    val phone = routeKey("蓝牙", "synthetic-address")
    val none = OutputRoute.Unknown
    expect(a != b && a.key != b.key && a.modelKey == b.modelKey)
    expect(a == usbRoute(17, 19, "sample-A") && a.preferenceKeys == listOf(a.key, model.key, model.group))
    expect(model.preferenceKeys == listOf(model.key, model.group))
    expect("sample-A" !in a.key && "synthetic-address" !in phone.key)
    expect(none.preferenceKeys.isEmpty())
    for (selection in listOf("", "a", "b", "stale"))
        for (permitted in listOf(false, true))
            for (attached in listOf(emptyList(), listOf("a"), listOf("b"), listOf("a", "b"), listOf("a", "a"))) {
                val got = selectedDirectOutput(selection, attached, { it }, { permitted }) { if (it == "a") a else b }
                val expected = if (!permitted || attached.count { it == selection } != 1) none
                    else if (selection == "a") a else b
                expect(got == expected)
            }
    for (active in listOf(a, b, phone, speaker, none)) {
        for (attached in listOf(emptyList(), listOf(phone), listOf(speaker, a), listOf(a, b, phone))) {
            expect(chooseOutput(listOf(active), attached) == active)
            expect(chooseOutput(listOf(active, active), attached) == active)
            if (active != a) expect(chooseOutput(listOf(a, active), attached) == none)
        }
    }
    expect(chooseOutput(emptyList(), listOf(speaker, speaker)) == speaker)
    for (list in listOf(emptyList(), listOf(phone), listOf(speaker, phone), listOf(a, speaker), listOf(none))) {
        expect(chooseOutput(emptyList(), list) == none)
    }
    val values = mutableMapOf(model.group to "group-choice", model.key to "model-choice")
    val muted = mutableMapOf(model.group to true, model.key to false)
    fun read(r: OutputRoute) = r.readBinding(values::get, muted::get)
    expect(read(a) == RouteBinding("model-choice", false))
    values[a.key] = "pq:42"; muted[a.key] = true
    expect(read(a) == RouteBinding("pq:42", true) && read(b) == RouteBinding("model-choice", false))
    expect(!mayUseSuggestion(a, a, "pq:42", read(a)))
    muted[a.key] = false
    expect(mayUseSuggestion(a, a, "pq:42", read(a)))
    expect(!mayUseSuggestion(a, b, "pq:42", read(a)))
    expect(!mayUseSuggestion(a, none, "pq:42", read(a)))
    expect(!mayUseSuggestion(a, a, "pr:42", read(a)))
    values[a.key] = ""
    expect(read(a).id == null && !mayUseSuggestion(a, a, "pq:42", read(a)))
    expect(read(none) == RouteBinding(null, false))
    expect(!CatalogPresetId.same("pq:42", "pr:42") && !CatalogPresetId.same("42", "pr:42"))
    expect(CatalogPresetId.same("old:42", "pr:42") && !CatalogPresetId.same("old:42", "pq:42"))
    expect(!CatalogPresetId.same("old:", "pr:") && !CatalogPresetId.same(null, "pr:42"))
    expect(CatalogPresetId.same("style_bass", "style_bass"))
    val dir = File(args.firstOrNull() ?: "app/src/main/assets/eq")
    val seen = HashSet<String>()
    val counts = listOf("pq" to "parametric_profiles", "pr" to "preset_library").map { (ns, name) ->
        var n = 0
        GZIPInputStream(File(dir, "$name.tsv.gz.bin").inputStream()).bufferedReader().use { r ->
            expect(r.readLine().startsWith("id\t"))
            r.lineSequence().forEach { line ->
                val row = line.substringBefore('\t')
                expect(seen.add(row))
                expect(CatalogPresetId.same("prior:$row", "$ns:$row"))
                expect(!CatalogPresetId.same("prior:$row", (if (ns == "pq") "pr:" else "pq:") + row))
                n++
            }
        }
        n
    }
    expect(counts.all { it > 0 })
    val opened = mutableListOf<String>()
    fun actual(id: String) = findCatalogPreset(id, {}) {
        opened += it
        File(dir, "$it.tsv.gz.bin").inputStream()
    }
    val numeric = checkNotNull(actual("pr:1"))
    expect(numeric.bands.isNotEmpty() && opened == listOf("preset_library"))
    opened.clear()
    expect(actual("pq:1") == null && opened == listOf("parametric_profiles"))
    opened.clear()
    expect(actual("old:1") == numeric && opened.size == 2)
    val filters = List(10) { "P,100,1,1" }.joinToString(";")
    fun compressed(row: String) = ByteArrayOutputStream().also {
        GZIPOutputStream(it).use { z -> z.write(("id\tcolumn\n$row\n").toByteArray()) }
    }.toByteArray()
    val first = compressed("42\tin-ear\tX\tFirst\t0\t10\t$filters")
    val second = compressed("42\tSecond\tX in-ear\t1\t$filters")
    fun colliding(id: String) = findCatalogPreset(id, {}) {
        (if (it == "parametric_profiles") first else second).inputStream()
    }
    expect(colliding("pq:42")?.name == "First")
    expect(colliding("pr:42")?.name == "Second")
    expect(colliding("old:42") == null)
    val cancel = java.util.concurrent.CancellationException("test")
    var openedAfterCancel = false
    val caught = runCatching {
        findCatalogPreset("old:42", { throw cancel }) { openedAfterCancel = true; first.inputStream() }
    }.exceptionOrNull()
    expect(caught === cancel && !openedAfterCancel)
    println("PASS: $checks assertions; per-catalog rows=$counts")
}
