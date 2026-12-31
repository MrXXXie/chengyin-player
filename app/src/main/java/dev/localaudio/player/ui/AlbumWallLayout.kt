package dev.localaudio.player.ui

import kotlin.math.ceil

/** The cover wall fills rows in playlist-independent browse order; letter stops still index albums. */
internal object AlbumWallLayout {
    const val MODE = 4
    const val START_DP = 10
    const val GAP_DP = 8
    fun endDp(hasIndex: Boolean): Int = if (hasIndex) 2 else START_DP

    /** paneDp is the measured width *after* the letter rail and window insets. */
    fun columns(paneDp: Float, fontScale: Float, hasIndex: Boolean): Int {
        val tile = ceil(120f * fontScale.coerceIn(1f, 3f))
        val available = (paneDp - START_DP - endDp(hasIndex)).coerceAtLeast(0f)
        return ((available + GAP_DP) / (tile + GAP_DP)).toInt().coerceIn(1, 8)
    }
}
