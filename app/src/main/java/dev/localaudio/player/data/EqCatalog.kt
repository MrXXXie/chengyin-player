package dev.localaudio.player.data

import dev.localaudio.player.audio.*
import java.io.InputStream
import java.util.zip.GZIPInputStream

internal object EqCatalog {
    val files = listOf("parametric_profiles", "preset_library")

    fun available(names: Collection<String>): Boolean =
        files.all { "$it.tsv.gz.bin" in names }

    fun read(input: InputStream, parametricCatalog: Boolean, accept: (String, String, String, String) -> Boolean,
             emit: (DspPreset) -> Boolean) {
        GZIPInputStream(input).bufferedReader().use { reader ->
            require(reader.readLine().startsWith("id\t"))
            while (true) {
                val row = (reader.readLine() ?: break).split('\t')
                val id = (if (parametricCatalog) "pq:" else "pr:") + row[0]
                val name = if (parametricCatalog) row[3] else row[1]
                val kind = when (if (parametricCatalog) row[1] else row[2].substringAfterLast(' ')) {
                    "in-ear" -> "入耳"
                    "over-ear" -> "头戴"
                    "earbud" -> "平头/真无线"
                    else -> error("未知耳机类型")
                }
                if (!accept(id, name, row[2], kind)) continue
                val graphic = !parametricCatalog && row[3] == "0"
                val bands = row.last().split(';').map {
                    val p = it.split(',')
                    val type = when (p[0]) {
                        "L" -> EqBandType.LOW_SHELF
                        "H" -> EqBandType.HIGH_SHELF
                        "P", "G" -> EqBandType.PEAKING
                        else -> error("未知滤波器")
                    }
                    require(graphic == (p[0] == "G"))
                    EqBand(type, p[1].toFloat(), p[2].toFloat(), if (graphic) 4.5f else p[3].toFloat())
                }
                require(bands.size == if (graphic) 32 else 10)
                val preamp = if (parametricCatalog) row[4].toFloat() else -bands.maxOf { it.gainDb }.coerceAtLeast(0f)
                val note = when {
                    parametricCatalog -> "参数均衡库"
                    graphic -> "图形均衡近似 · 估算前级"
                    else -> "参数均衡 · 估算前级"
                }
                if (!emit(DspPreset(id, name, row[2], kind, preamp, bands, note))) break
            }
        }
    }
}
