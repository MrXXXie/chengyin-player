package dev.localaudio.player.data

import android.content.Context
import dev.localaudio.player.audio.DspPreset
import dev.localaudio.player.audio.EqBand
import dev.localaudio.player.audio.EqBandType
import org.json.JSONObject

/**
 * Open headphone EQ library: 736 AutoEq parametric-EQ presets from the oratory1990
 * measurement set (https://github.com/jaakkopasanen/AutoEq, MIT).
 * We intentionally do NOT ship the FiiO Control Web mirror's remote headphone data:
 * that repo only proxies FiiO's cloud API (/measurement, /target) and its page assets
 * belong to FiiO; AutoEq provides an openly licensed local database instead.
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
                    name = meta?.optString("name", "AutoEq 耳机库") ?: "AutoEq 耳机库",
                    source = meta?.optString("source", "https://github.com/jaakkopasanen/AutoEq") ?: "",
                    license = meta?.optString("license", "MIT") ?: "MIT",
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
                                note = o.optString("source", "AutoEq (oratory1990)")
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

    fun meta(context: Context): Meta? {
        if (cached == null) load(context)
        return cachedMeta
    }
}
