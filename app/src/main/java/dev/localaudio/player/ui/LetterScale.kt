package dev.localaudio.player.ui

import kotlin.math.roundToInt

/** A short rail samples the labels, not the destinations. Keep both ends on screen. */
internal class LetterScale(private val stops: Int, capacity: Int) {
    val rows = capacity.coerceIn(1, stops)

    fun rowFor(slot: Int): Int =
        if (rows == 1) 0 else (slot.toFloat() * (rows - 1) / (stops - 1)).roundToInt()

    fun labelAt(row: Int, selected: Int): Int =
        if (row == rowFor(selected)) selected
        else (row.toFloat() * (stops - 1) / (rows - 1)).roundToInt()

    // Press the actual label (including a previously selected in-between letter).
    // Once dragging, use the full continuous range, even with only one row.
    fun tapAt(y: Float, height: Int, selected: Int): Int {
        if (rows == 1) return dragAt(y, height)
        val row = (y * rows / height.coerceAtLeast(1)).toInt().coerceIn(0, rows - 1)
        return labelAt(row, selected)
    }

    fun dragAt(y: Float, height: Int): Int =
        (y * stops / height.coerceAtLeast(1)).toInt().coerceIn(0, stops - 1)
}
