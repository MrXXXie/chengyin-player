package dev.localaudio.player.data

import dev.localaudio.player.audio.DspPreset
import java.io.InputStream

/** Resolve a saved selection without conflating distinct catalogs. */
internal fun findCatalogPreset(id: String, checkActive: () -> Unit, open: (String) -> InputStream): DspPreset? {
    val canonical = CatalogPresetId.canonical(id)
    val catalog = when {
        canonical.startsWith("pq:") -> 0
        canonical.startsWith("pr:") -> 1
        else -> return null
    }
    val suffix = canonical.substringAfter(':')
    if (suffix.isBlank()) return null
    val legacy = id != canonical
    var found: DspPreset? = null
    for ((index, file) in EqCatalog.files.withIndex()) {
        if (!legacy && index != catalog) continue
        var ambiguous = false
        checkActive()
        open(file).use { input ->
            EqCatalog.read(input, index == 0, { row, _, _, _ ->
                checkActive()
                if (legacy) row.substringAfter(':') == suffix else row == canonical
            }) { preset ->
                if (preset.id != canonical || found != null) ambiguous = true else found = preset
                legacy && !ambiguous
            }
        }
        if (ambiguous) return null
    }
    return found
}
