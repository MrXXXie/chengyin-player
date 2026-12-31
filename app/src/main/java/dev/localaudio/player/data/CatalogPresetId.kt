package dev.localaudio.player.data

/** Current keys always retain their catalog. Historic key labels may vary; only
 * the two disjoint, validated row-id shapes of the offline catalogs can migrate. */
internal object CatalogPresetId {
    fun canonical(id: String): String {
        val colon = id.indexOf(':')
        if (colon <= 0 || colon == id.lastIndex || id.startsWith("pq:") || id.startsWith("pr:")) return id
        val row = id.substring(colon + 1)
        return when {
            row.length == 20 && row.all { it in '0'..'9' || it in 'a'..'f' } -> "pq:$row"
            row.length in 1..9 && row.first() in '1'..'9' && row.all { it in '0'..'9' } -> "pr:$row"
            else -> id
        }
    }

    fun same(a: String?, b: String): Boolean = !a.isNullOrBlank() &&
        (a == b || canonical(a) == canonical(b))
}
