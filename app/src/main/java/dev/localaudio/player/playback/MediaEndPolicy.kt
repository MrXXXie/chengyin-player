package dev.localaudio.player.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.WeakHashMap

/** Main-looper only. Independent owners of ExoPlayer's single pause-at-item-end flag. */
@UnstableApi
internal object MediaEndPolicy {
    private val requests = WeakHashMap<ExoPlayer, Int>()
    // A sleep timer firing inside a gap can acquire AND release the flag before the next check.
    // Remember the event independently of its current ownership; the player remains only a weak key.
    private val interruptions = WeakHashMap<ExoPlayer, Any>()
    fun interruption(p: ExoPlayer) = interruptions[p]
    fun interrupt(p: ExoPlayer) { interruptions[p] = Any() }
    fun sleeping(p: ExoPlayer) = (requests[p] ?: 0) and 2 != 0
    fun gap(p: ExoPlayer, active: Boolean) = update(p, 1, active)
    fun overlap(p: ExoPlayer, active: Boolean) = update(p, 4, active)
    fun sleep(p: ExoPlayer, active: Boolean) {
        if (active) interrupt(p)
        update(p, 2, active)
    }
    private fun update(p: ExoPlayer, bit: Int, active: Boolean) {
        val before = requests[p] ?: 0
        val after = if (active) before or bit else before and bit.inv()
        if (after == before) return
        if (after == 0) requests.remove(p) else requests[p] = after
        if ((before == 0) != (after == 0)) p.pauseAtEndOfMediaItems = after != 0
    }
}
