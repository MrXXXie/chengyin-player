import dev.localaudio.player.ui.LetterScale

/** Pure JVM: the rail must stay ordered and reach every real group, even when labels are sampled. */
fun main() {
    var layouts = 0
    for (stops in 2..28) { // A-Z, pinned folders and unknowns
        for (capacity in 0..32) {
            val scale = LetterScale(stops, capacity)
            val rows = scale.rows
            check(rows in 1..stops && rows <= maxOf(1, capacity))
            val height = 317
            check(scale.dragAt(-100f, height) == 0)
            check(scale.dragAt(height + 100f, height) == stops - 1)
            val drag = (0..height).map { scale.dragAt(it.toFloat(), height) }
            check(drag.distinct() == (0 until stops).toList())
            check(drag.zipWithNext().all { (a, b) -> b >= a })
            for (selected in 0 until stops) {
                val labels = (0 until rows).map { scale.labelAt(it, selected) }
                check(labels.all { it in 0 until stops })
                check(labels.zipWithNext().all { (a, b) -> a < b })
                check(labels[scale.rowFor(selected)] == selected)
                for ((row, label) in labels.withIndex()) {
                    if (rows == 1) {
                        check(scale.tapAt(0f, height, selected) == 0)
                        check(scale.tapAt(height.toFloat(), height, selected) == stops - 1)
                        continue
                    }
                    val y = height * (row + 0.5f) / rows
                    check(scale.tapAt(y, height, selected) == label) { "centre mismatch: $stops stops, $rows rows, row $row" }
                }
            }
            layouts++
        }
    }
    println("LetterScaleCheck PASS: $layouts layouts, all selections and full drag ranges")
}
