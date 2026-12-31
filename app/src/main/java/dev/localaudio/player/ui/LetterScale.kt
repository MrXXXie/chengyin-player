package dev.localaudio.player.ui

import kotlin.math.abs
import kotlin.math.roundToInt

/** A single adjustable control: compact its glyphs, not the transverse touch corridor. */
internal fun letterTrackHeightDp(stops: Int, available: Float, minRow: Float): Float =
    (maxOf(18f, minRow) * stops).coerceAtLeast(48f).coerceAtMost(available.coerceAtLeast(0f))

/** Compact the labels, never the set of reachable groups. */
internal class LetterScale(private val stops: Int, capacity: Int) {
    init { require(stops >= 2) }
    val rows = capacity.coerceIn(1, stops)
    private val last = stops - 1

    // In two rows there is no room for a third label. Keep both endpoints
    // visible and announce intermediate selections separately.
    fun rowFor(slot: Int): Int = when {
        rows == 1 || slot == 0 -> 0
        slot == last -> rows - 1
        rows == 2 -> -1
        else -> (slot.toFloat() * (rows - 1) / last).roundToInt().coerceIn(1, rows - 2)
    }

    fun labelAt(row: Int, selected: Int): Int =
        if (row == rowFor(selected)) selected
        else (row.toFloat() * last / (rows - 1)).roundToInt()

    fun tapAt(y: Float, height: Int, selected: Int): Int {
        val h = height.coerceAtLeast(1)
        if (rows == 1) return when {
            y < h / 3f -> 0
            y >= h * 2f / 3f -> last
            else -> selected
        }
        return labelAt((y * rows / h).toInt().coerceIn(0, rows - 1), selected)
    }

    // Anchor the entire gesture to the label actually touched. Exclude touch
    // slop from both distance and span so crossing the threshold is continuous.
    fun dragAt(y: Float, height: Int, down: Float, anchor: Int, touchSlop: Float): Int {
        val end = (height - 1).coerceAtLeast(1).toFloat()
        val origin = down.coerceIn(0f, end)
        val delta = y.coerceIn(0f, end) - origin
        if (delta == 0f) return anchor
        val target = if (delta < 0) 0 else last
        if (target == anchor) return anchor
        val span = if (delta < 0) origin else end - origin
        val deadZone = touchSlop.coerceIn(0f, span / 3f)
        val travel = (abs(delta) - deadZone).coerceAtLeast(0f)
        return (anchor + (target - anchor) * (travel / (span - deadZone))).roundToInt()
            .coerceIn(0, last)
    }
}
