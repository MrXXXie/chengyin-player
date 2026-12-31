package dev.localaudio.player.data

import android.content.Context
import dev.localaudio.player.audio.DspPreset
import dev.localaudio.player.audio.EqBand
import dev.localaudio.player.audio.EqBandType
import org.json.JSONObject

/**
 * Local headphone EQ library: 736 parametric-EQ presets bundled offline.
 * No network access is required.
 */
object HeadphoneLibrary {
    @Volatile
    private var cached: List<DspPreset>? = null

    data class Meta(val name: String, val source: String, val license: String, val count: Int)

    @Volatile
    private var cachedMeta: Meta? = null

    val builtinStyles: List<DspPreset> = listOf(
        DspPreset(
            id = "style_pop", name = "流行", brand = "内置风格", kind = "内置", preampDb = -2.0f,
            bands = listOf(
                EqBand(EqBandType.LOW_SHELF, 100f, 2.5f, 0.7f),
                EqBand(EqBandType.PEAKING, 250f, -1.5f, 1.0f),
                EqBand(EqBandType.PEAKING, 3000f, 1.8f, 1.0f),
                EqBand(EqBandType.HIGH_SHELF, 10000f, 1.5f, 0.7f)
            ),
            note = "轻低音 + 人声清晰"
        ),
        DspPreset(
            id = "style_bass", name = "低音", brand = "内置风格", kind = "内置", preampDb = -3.5f,
            bands = listOf(
                EqBand(EqBandType.LOW_SHELF, 80f, 4.0f, 0.7f),
                EqBand(EqBandType.PEAKING, 60f, 2.0f, 1.0f),
                EqBand(EqBandType.PEAKING, 200f, -1.0f, 1.0f),
                EqBand(EqBandType.HIGH_SHELF, 8000f, 1.0f, 0.7f)
            ),
            note = "低频氛围增强，预衰减防削波"
        ),
        DspPreset(
            id = "style_vocal", name = "人声", brand = "内置风格", kind = "内置", preampDb = -2.0f,
            bands = listOf(
                EqBand(EqBandType.PEAKING, 200f, -1.5f, 1.0f),
                EqBand(EqBandType.PEAKING, 1200f, 2.2f, 1.2f),
                EqBand(EqBandType.PEAKING, 3000f, 1.5f, 1.4f),
                EqBand(EqBandType.HIGH_SHELF, 9000f, 0.8f, 0.7f)
            ),
            note = "中频人声靠前，齿音收敛"
        ),
        DspPreset(
            id = "style_monitor", name = "监听平直", brand = "内置风格", kind = "内置", preampDb = 0f,
            bands = emptyList(),
            note = "不改变频响（关闭 DSP 效果）"
        )
    )

    fun load(context: Context): List<DspPreset> {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val list = try {
                val text = context.applicationContext.assets.open("headphones.json")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                val root = JSONObject(text)
                val meta = root.optJSONObject("meta")
                cachedMeta = Meta(
                    name = meta?.optString("name", "耳机均衡库") ?: "耳机均衡库",
                    source = meta?.optString("source", "") ?: "",
                    license = meta?.optString("license", "") ?: "",
                    count = meta?.optInt("count", 0) ?: 0
                )
                val arr = root.optJSONArray("headphones")
                val out = ArrayList<DspPreset>(arr?.length() ?: 0)
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val bandsArr = o.optJSONArray("bands") ?: continue
                        val bands = ArrayList<EqBand>(bandsArr.length())
                        for (j in 0 until bandsArr.length()) {
                            val b = bandsArr.optJSONObject(j) ?: continue
                            bands.add(
                                EqBand(
                                    type = EqBandType.fromId(b.optString("type", "PK")),
                                    freqHz = b.optDouble("f", 1000.0).toFloat(),
                                    gainDb = b.optDouble("g", 0.0).toFloat(),
                                    q = b.optDouble("q", 1.0).toFloat()
                                )
                            )
                        }
                        if (bands.isEmpty()) continue
                        out.add(
                            DspPreset(
                                id = o.optString("id"),
                                name = o.optString("name"),
                                brand = o.optString("brand"),
                                kind = o.optString("category"),
                                preampDb = o.optDouble("preamp", 0.0).toFloat(),
                                bands = bands,
                                note = o.optString("source", "内置曲线")
                            )
                        )
                    }
                }
                out
            } catch (_: Throwable) {
                emptyList()
            }
            cached = list
            return list
        }
    }

    private fun hasExtensions(context: Context): Boolean = try {
        EqCatalog.available(context.assets.list("eq").orEmpty().asList())
    } catch (_: java.io.IOException) {
        false
    }

    internal suspend fun find(context: Context, id: String): DspPreset? {
        builtinStyles.firstOrNull { it.id == id }?.let { return it }
        load(context).firstOrNull { it.id == id }?.let { return it }
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        if (!hasExtensions(context)) return null
        return findCatalogPreset(id, { if (job?.isActive == false) throw kotlinx.coroutines.CancellationException() }) {
            context.assets.open("eq/$it.tsv.gz.bin")
        }
    }

    internal suspend fun page(context: Context, legacy: List<DspPreset>, query: String, category: String,
                              page: Int, stars: Set<String>, imports: Set<String>, active: String): Pair<DspPreset?, List<DspPreset>> {
        val job = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        val matches = ArrayList<DspPreset>(61)
        var skip = page * 60
        var selected: DspPreset? = null
        var display = false
        val starKeys = stars.mapTo(HashSet(), CatalogPresetId::canonical)
        val importKeys = imports.mapTo(HashSet(), CatalogPresetId::canonical)
        val activeKey = CatalogPresetId.canonical(active)
        fun accept(id: String, name: String, brand: String, kind: String): Boolean {
            if (job?.isActive == false) throw kotlinx.coroutines.CancellationException()
            val hit = when (category) {
                "全部" -> true
                "收藏" -> id in starKeys
                "已导入" -> id in importKeys
                else -> category == kind
            } && (name.contains(query, true) || brand.contains(query, true))
            display = hit && matches.size < 61 && skip-- <= 0
            return display || id == activeKey
        }
        fun emit(p: DspPreset): Boolean {
            if (p.id == activeKey) selected = p
            if (display) matches.add(p)
            return matches.size < 61 || (selected == null && ':' in activeKey)
        }
        for (p in legacy) if (accept(p.id,p.name,p.brand,p.kind)) emit(p)
        if (!hasExtensions(context)) return selected to matches
        for ((i, file) in EqCatalog.files.withIndex()) {
            if (matches.size >= 61 && (selected != null || ':' !in activeKey)) break
            context.assets.open("eq/$file.tsv.gz.bin").use { EqCatalog.read(it, i == 0, ::accept, ::emit) }
        }
        return selected to matches
    }

    fun meta(context: Context): Meta? {
        if (cached == null) load(context)
        return cachedMeta
    }
}
