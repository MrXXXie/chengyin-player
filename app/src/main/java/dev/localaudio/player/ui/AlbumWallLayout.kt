package dev.localaudio.player.ui

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ceil

/** A full-name hit must not be buried among track metadata witnesses.
 * Keep both partitions internally ordered by the user's sort, with no row membership change.
 */
internal fun <T> exactAlbumFirst(ordered: List<T>, query: String, title: (T) -> String): List<T> {
    val spaces = Regex("\\s+")
    fun normalized(v: String) = Normalizer.normalize(v, Normalizer.Form.NFKC)
        .trim().lowercase(Locale.ROOT).replace(spaces, " ")
    val term = normalized(query)
    if (term.isEmpty()) return ordered
    val (exact, remaining) = ordered.partition { normalized(title(it)) == term }
    if (exact.isEmpty() || remaining.isEmpty()) return ordered
    return exact + remaining
}

/** The cover wall fills rows in playlist-independent browse order; letter stops still index albums. */
internal object AlbumWallLayout {
    const val MODE = 4
    const val START_DP = 10
    const val GAP_DP = 8
    fun endDp(hasIndex: Boolean): Int = if (hasIndex) 2 else START_DP

    /** A short pane may show only the square image and hide the title below the fold.
     * Adapt the presentation, not the saved preference, order, or grid state.
     */
    fun visibleColumns(preferred: Int, widthDp: Float, heightDp: Float, fontScale: Float, hasIndex: Boolean): Int {
        if (preferred <= 1 || heightDp > 300f || widthDp <= heightDp) return preferred
        val cover = (widthDp - START_DP - endDp(hasIndex) - GAP_DP * (preferred - 1)) / preferred
        val titleAndInsets = 24f + 22f * fontScale.coerceIn(1f, 4f)
        return if (cover + titleAndInsets > heightDp) 1 else preferred
    }

    /** paneDp is the measured width *after* the letter rail and window insets. */
    fun columns(paneDp: Float, fontScale: Float, hasIndex: Boolean): Int {
        val tile = ceil(120f * fontScale.coerceIn(1f, 3f))
        val available = (paneDp - START_DP - endDp(hasIndex)).coerceAtLeast(0f)
        return ((available + GAP_DP) / (tile + GAP_DP)).toInt().coerceIn(1, 8)
    }
}
