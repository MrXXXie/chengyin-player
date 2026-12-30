package dev.localaudio.player.playback

enum class PlayMode(val label: String) {
    ORDER("顺序播放"), ALL("列表循环"), ONE("单曲循环"), SHUFFLE("随机播放")
}

/** The displayed order stays independent of shuffle history. Library entries are unique. */
data class TrackQueue<T>(
    val items: List<T> = emptyList(),
    val selected: T? = null,
    val mode: PlayMode = PlayMode.ORDER,
    private val history: List<T> = emptyList(),
    private val upcoming: List<T> = emptyList()
) {
    fun previousItems(): List<T> = history.toList()
    fun remainingItems(): List<T> = upcoming.toList()

    fun select(item: T) = if (item !in items) this else
        TrackQueue(items, item, mode, upcoming = if (mode == PlayMode.SHUFFLE)
            items.filterNot { it == item }.shuffled() else emptyList())

    fun changeMode(value: PlayMode): TrackQueue<T> {
        if (value == mode) return this
        val changed = copy(mode = value)
        return selected?.let { changed.select(it) } ?: changed
    }

    fun canStep(forward: Boolean): Boolean {
        val now = selected ?: return false
        return when (mode) {
            PlayMode.ORDER -> if (forward) now != items.last() else now != items.first()
            PlayMode.SHUFFLE -> forward || history.isNotEmpty()
            else -> true
        }
    }

    fun step(forward: Boolean, automatic: Boolean = false): TrackQueue<T>? {
        val now = selected ?: return null
        if (automatic && mode == PlayMode.ONE) return this
        if (mode == PlayMode.SHUFFLE) {
            if (!forward) return history.lastOrNull()?.let {
                copy(selected = it, history = history.dropLast(1), upcoming = listOf(now) + upcoming)
            }
            val rest = upcoming.ifEmpty {
                val round = items.shuffled().toMutableList()
                if (round.size > 1 && round.first() == now) round.add(round.removeAt(0))
                round
            }
            return copy(selected = rest.first(), history = (history + now).takeLast(items.size),
                upcoming = rest.drop(1))
        }
        val next = items.indexOf(now) + if (forward) 1 else -1
        if (next !in items.indices && mode == PlayMode.ORDER) return null
        return copy(selected = items[next.mod(items.size)])
    }

    fun append(extra: List<T>): TrackQueue<T> {
        val seen = items.toMutableSet()
        val fresh = extra.filter { seen.add(it) }
        if (fresh.isEmpty()) return this
        return copy(items = items + fresh, selected = selected ?: fresh.first(),
            upcoming = if (mode == PlayMode.SHUFFLE)
                (upcoming + (if (selected == null) fresh.drop(1) else fresh)).shuffled() else upcoming)
    }

    fun nextUp(item: T): TrackQueue<T> {
        val now = selected ?: return this
        if (item !in items || item == now) return this
        val rest = items.toMutableList().apply { remove(item) }
        rest.add(rest.indexOf(now)+1,item)
        return copy(items=rest, upcoming=if(mode==PlayMode.SHUFFLE) listOf(item)+(upcoming-item) else upcoming,
            mode=if(mode==PlayMode.ONE) PlayMode.ORDER else mode)
    }

    fun move(from: Int, to: Int): TrackQueue<T> {
        if (from !in items.indices || to !in items.indices) return this
        return copy(items = items.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun remove(item: T): TrackQueue<T> {
        if (item !in items) return this
        val rest = items - item
        if (rest.isEmpty()) return TrackQueue(mode = mode)
        val next = if (selected == item) step(true) ?: copy(selected = rest.last()) else this
        return next.copy(items = rest, history = next.history.filterNot { it == item },
            upcoming = next.upcoming.filterNot { it == item })
    }
}
