import dev.localaudio.player.ui.LetterScale
import dev.localaudio.player.ui.letterTrackHeightDp

/** Pure JVM: the rail must stay ordered and reach every real group, even when labels are sampled. */
fun main() {
    var layouts = 0
    for (stops in 2..28) { // A-Z, pinned folders and unknowns
        for (capacity in 0..32) {
            val scale = LetterScale(stops, capacity)
            val rows = scale.rows
            check(rows in 1..stops && rows <= maxOf(1, capacity))
            val height = 317
            val drag = (0..height).map { scale.dragAt(it.toFloat(), height, 0f, 0, 16f) }
            check(drag.distinct() == (0 until stops).toList())
            check(drag.zipWithNext().all { (a, b) -> b >= a })
            for (selected in 0 until stops) {
                val labels = (0 until rows).map { scale.labelAt(it, selected) }
                check(labels.all { it in 0 until stops })
                check(labels.zipWithNext().all { (a, b) -> a < b })
                if (rows >= 2) check(labels.first() == 0 && labels.last() == stops - 1)
                if (scale.rowFor(selected) >= 0) check(labels[scale.rowFor(selected)] == selected)
                check(scale.tapAt(0f, height, selected) == 0)
                check(scale.tapAt(height - 1f, height, selected) == stops - 1)
                for ((row, label) in labels.withIndex()) {
                    if (rows == 1) {
                        check(scale.tapAt(0f, height, selected) == 0)
                        check(scale.tapAt(height.toFloat(), height, selected) == stops - 1)
                        continue
                    }
                    val y = height * (row + 0.5f) / rows
                    check(scale.dragAt(y, height, y, label, 16f) == label)
                    check(scale.dragAt(0f, height, y, label, 16f) == 0)
                    check(scale.dragAt(height.toFloat(), height, y, label, 16f) == stops - 1)
                    check(scale.tapAt(y, height, selected) == label) { "centre mismatch: $stops stops, $rows rows, row $row" }
                }
            }
            layouts++
        }
    }
    for (n in 2..28) for (space in 0..800 step 3) for (line in listOf(14f, 16f, 22f, 32f)) {
        val actual = letterTrackHeightDp(n, space.toFloat(), line)
        check(actual in 0f..space.toFloat())
        check(actual >= minOf(48f, space.toFloat()))
        if (space >= maxOf(48f, n * maxOf(18f, line))) check(actual / n >= line)
    }
    check(letterTrackHeightDp(26, 800f, 16f) == 468f) // Was 650dp; hit width is unchanged.
    val short = LetterScale(26, 6)
    check(short.tapAt(1f, 300, 1) == 0)
    check(short.tapAt(299f, 300, 24) == 25)
    check(short.dragAt(31f, 300, 25f, 0, 16f) == 0)
    check(short.dragAt(268f, 300, 274f, 25, 16f) == 25)
    println("LetterScaleCheck PASS: $layouts layouts, all selections and full drag ranges")
}
