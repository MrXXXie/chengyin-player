package dev.localaudio.player.playback

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.*
import kotlin.math.pow

internal fun trackVolume(db: Float?, fallback: Int): Float =
    10.0.pow((db?.takeIf { it.isFinite() } ?: fallback.toFloat()).coerceIn(-60f,0f) / 20.0).toFloat()

/** Main-looper ownership. Only attached to the Android mixer, never to exclusive outputs. */
@UnstableApi
internal class MixerTransitions(
    private val context: Context,
    val effects: MixerEffects,
    private val scope: CoroutineScope,
    private val p: ExoPlayer,
    private val owns: () -> Boolean,
    private val create: () -> ExoPlayer,
    private val report: (String) -> Unit = {},
    private val promote: (ExoPlayer) -> Unit
) : Player.Listener {
    private val mode = effects.transition
    private val replay = effects.replay
    private val fallback = effects.fallback
    private val gains = context.getSharedPreferences("track_gain",0)
    private var ramp: Job? = null
    private var overlap: Job? = null
    // Main-looper ownership. B retains its cursor; never reconstruct it from milliseconds.
    private class Lease(val other: ExoPlayer, val index: Int, val next: Int,
        val timeline: Any, val interruption: Any?, val route: String) : Player.Listener {
        var started = false
        var ended = false
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            ended = !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
        }
    }
    private var lease: Lease? = null
    private var closed = false
    private var handoff = false // manual switch while playing, survives a buffering interval
    private var pausing = false
    private var pauseIntent = false
    val pausePending get() = pausing

    private fun settlePause(): Boolean {
        if (!pausing) return false
        pausing = false
        handoff = false
        ramp?.cancel()
        gap?.cancel()
        p.volume = 0f
        p.pause()
        return true
    }
    private var gap: Job? = null
    private val noisy = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) { gap?.cancel() }
    }
    private fun target(item: MediaItem?) = if (!replay) 1f else
        trackVolume(item?.mediaId?.let { gains.getFloat(it,Float.NaN) },fallback)

    fun attach() {
        p.addListener(this)
        if (mode == 3) {
            MediaEndPolicy.gap(p, p.repeatMode != Player.REPEAT_MODE_ONE)
            context.registerReceiver(noisy, android.content.IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                Context.RECEIVER_NOT_EXPORTED)
        }
        if (mode != 2) p.setPreloadConfiguration(ExoPlayer.PreloadConfiguration(2_000_000L))
    }

    fun close() {
        if (closed) return
        closed = true
        ramp?.cancel()
        cancelOverlap()
        gap?.cancel()
        if (mode == 3) {
            MediaEndPolicy.gap(p, false)
            context.unregisterReceiver(noisy)
        }
        p.removeListener(this)
    }

    private fun fade(from: Float, to: Float, ms: Int, end: () -> Unit = {}) {
        ramp?.cancel()
        val tail = lease?.takeIf { pausing && it.started }
        val tailGain = tail?.other?.volume ?: 0f
        p.volume = from
        val start = android.os.SystemClock.uptimeMillis()
        ramp = scope.launch {
            while (owns()) {
                val elapsed = (android.os.SystemClock.uptimeMillis() - start).coerceIn(0, ms.toLong())
                val fraction = elapsed.toFloat() / ms
                val t = fraction * fraction * (3f - 2f * fraction)
                if (tail != null && lease === tail) tail.other.volume = tailGain * (1f - t)
                p.volume = if (elapsed == ms.toLong()) to else from + (to - from) * t
                if (elapsed == ms.toLong()) { end(); return@launch }
                delay(minOf(12L, ms - elapsed))
            }
        }
    }

    fun toggle() {
        gap?.cancel()
        handoff = false
        if (!p.playWhenReady) {
            pauseIntent = false
            p.play()
        } else if (mode == 0 || !p.isPlaying) {
            pauseIntent = true
            p.pause()
        } else if (pausing) {
            pauseIntent = false
            cancelOverlap()
            pausing = false
            fade(p.volume,target(p.currentMediaItem),360)
            watch()
        } else {
            pauseIntent = true
            pausing = true
            // The ramp owns both gains until silence. Losing the route or focus
            // still retires the shadow immediately, never on a delayed timer.
            if (lease?.started != true) cancelOverlap()
            fade(p.volume,0f,360) {
                cancelOverlap()
                pausing = false
                p.pause()
            }
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        gap?.cancel()
        if (playWhenReady) pauseIntent = false
        else if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) pauseIntent = true
        if (!playWhenReady) {
            if (settlePause()) { cancelOverlap(); return }
            handoff = false
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && finishOverlap(false)) return
            cancelOverlap()
        }
        if (mode != 3 || pauseIntent || !owns() || playWhenReady || MediaEndPolicy.sleeping(p) ||
            reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM ||
            p.nextMediaItemIndex == -1 || p.repeatMode == Player.REPEAT_MODE_ONE) return
        val timeline = p.currentTimeline
        val index = p.currentMediaItemIndex
        val group = dev.localaudio.player.ui.outputRoute(context).key
        val next = p.nextMediaItemIndex
        val interruption = MediaEndPolicy.interruption(p)
        gap = scope.launch {
            delay(500)
            val usb = dev.localaudio.player.audio.UsbDirectStore.snapshot()
            if (pauseIntent || !owns() || p.playWhenReady || MediaEndPolicy.sleeping(p) || MediaEndPolicy.interruption(p) !== interruption ||
                p.playbackState == Player.STATE_IDLE ||
                usb.enabled || usb.active || p.currentTimeline !== timeline ||
                p.currentMediaItemIndex != index || p.nextMediaItemIndex != next ||
                p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
                dev.localaudio.player.ui.outputRoute(context).key != group) return@launch
            p.seekToDefaultPosition(next)
            p.play()
        }
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        if (repeatMode == Player.REPEAT_MODE_ONE) cancelOverlap()
        if (mode == 3 && owns()) {
            if (repeatMode == Player.REPEAT_MODE_ONE) gap?.cancel()
            MediaEndPolicy.gap(p, repeatMode != Player.REPEAT_MODE_ONE)
        }
    }

    private fun fadeIn() = fade(0f,target(p.currentMediaItem),if (handoff) 120 else 360) { handoff = false }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            gap?.cancel()
            cancelOverlap()
            if (owns() && p.isPlaying) watch()
        }
    }

    override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
        if (!owns()) return
        if (settlePause()) { cancelOverlap(); return }
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && finishOverlap(true)) return
        cancelOverlap()
        ramp?.cancel()
        pausing = false
        handoff = mode != 0 && p.playWhenReady && reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
        val gain = target(item)
        when {
            mode == 0 -> if (replay) p.volume = gain
            handoff && p.isPlaying -> fadeIn()
            reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && p.isPlaying -> fade(0f,gain,120)
            p.isPlaying && p.volume != gain -> fade(p.volume, gain, 80)
            else -> p.volume = if (p.isPlaying) gain else 0f
        }
        if (p.isPlaying) watch()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!owns() || closed) return
        if (isPlaying && (pausing || lease?.started == true)) return
        if (!isPlaying) {
            if (settlePause()) { cancelOverlap(); return }
            // isPlaying=false may precede the explicit END reason. Pause is handled in
            // onPlayWhenReadyChanged, whereas buffering/focus loss is handled here.
            if (p.playWhenReady || lease?.started != true) cancelOverlap()
            ramp?.cancel()
            pausing = false
        } else {
            if (mode != 0) {
                if (!handoff || ramp?.isActive != true) fadeIn()
            } else if (replay) p.volume = target(p.currentMediaItem)
            watch()
        }
    }

    fun continueOverlap() {
        if (p.isPlaying) {
            val goal = target(p.currentMediaItem)
            if (p.volume != goal) fade(p.volume, goal, 80)
            watch()
        }
    }

    private fun allowed(l: Lease, checkRoute: Boolean = false): Boolean {
        return canPrepareShadow() && MediaEndPolicy.interruption(p) === l.interruption &&
            p.currentTimeline === l.timeline && !p.shuffleModeEnabled &&
            p.repeatMode != Player.REPEAT_MODE_ONE && p.playbackParameters.speed == 1f &&
            (!checkRoute || dev.localaudio.player.ui.outputRoute(context).key == l.route)
    }

    private fun canPrepareShadow(): Boolean {
        val usb = dev.localaudio.player.audio.UsbDirectStore.snapshot()
        return !closed && owns() && !pausing && !usb.enabled && !usb.active &&
            !MediaEndPolicy.sleeping(p) &&
            p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
    }

    private fun discard(l: Lease) {
        if (lease !== l) return // stale finally must not touch a newer gate or owner
        lease = null
        if (l.started) {
            MediaEndPolicy.overlap(p, false)
            if (!closed && owns()) report("OVERLAP_CANCELLED_CURSOR_NOT_VERIFIED")
        }
        l.other.removeListener(l)
        l.other.volume = 0f
        l.other.pause()
        l.other.release()
        if (l.started && !closed && owns() && !pausing && p.isPlaying && p.currentMediaItemIndex == l.index)
            fade(p.volume, target(p.currentMediaItem), 80)
    }

    private fun cancelOverlap() {
        overlap?.cancel()
        overlap = null
        lease?.let(::discard)
    }

    private fun finishOverlap(auto: Boolean): Boolean {
        val l = lease ?: return false
        val q = l.other
        if (!l.started || !allowed(l, true) || q.playerError != null ||
            q.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE || q.currentMediaItemIndex != l.next ||
            (if (auto) p.currentMediaItemIndex != l.next else
                p.currentMediaItemIndex != l.index || p.nextMediaItemIndex != l.next)) return false
        // An explicitly paused shadow must not restart playback.
        if (!q.playWhenReady && !l.ended) return false
        lease = null
        overlap?.cancel()
        overlap = null
        // Only a terminal event or explicit AUTO transition can transfer this cursor.
        p.volume = 0f
        MediaEndPolicy.overlap(p, false)
        q.removeListener(l)
        q.pauseAtEndOfMediaItems = false
        q.repeatMode = p.repeatMode
        // Keep the live gain through promotion. The new owner completes any remaining ramp.
        report(if (auto) "AUTO_RECOVERY_CURSOR_NOT_VERIFIED" else "ITEM_END_CURSOR_NOT_VERIFIED")
        close()
        // Both natural ends can be delivered in a batch after a very long looper stall.
        // Keep the completed B cursor on the final item, or advance once without replay.
        val following = if (l.ended) q.nextMediaItemIndex else -1
        promote(q)
        if (following >= 0) { q.seekToDefaultPosition(following); q.play() }
        return true
    }

    private fun watch() {
        if (mode != 2 || closed || !owns()) return
        // A continuing owner may receive multiple observations of the same item. Keep
        // its pending watcher / prepared B, including B's cursor once it is running.
        // Explicit seek, queue transition, pause and close invalidate before watch().
        val current = lease
        if (overlap?.isActive == true && (current == null ||
                (p.currentMediaItemIndex == current.index && p.nextMediaItemIndex == current.next &&
                    allowed(current, true)))) return
        cancelOverlap()
        overlap = scope.launch {
            yield()
            val index = p.currentMediaItemIndex
            val next = index + 1
            fun eligible() = !closed && owns() && p.isPlaying && !pausing && !p.shuffleModeEnabled &&
                p.currentMediaItemIndex == index && p.nextMediaItemIndex == next &&
                p.mediaItemCount in 2..256 && p.playbackParameters.speed == 1f &&
                p.repeatMode != Player.REPEAT_MODE_ONE
            while (eligible() && !p.pauseAtEndOfMediaItems &&
                (p.duration <= 0 || p.duration - p.currentPosition > 2600)) delay(200)
            if (!eligible() || !canPrepareShadow() || p.pauseAtEndOfMediaItems || p.duration < 4000 ||
                p.duration - p.currentPosition < 1100) return@launch
            val other = create()
            val l = Lease(other, index, next, p.currentTimeline, MediaEndPolicy.interruption(p),
                dev.localaudio.player.ui.outputRoute(context).key)
            lease = l
            try {
                other.addListener(l)
                other.volume = 0f
                other.setMediaItems(List(p.mediaItemCount) { p.getMediaItemAt(it) }, next, 0L)
                // Even if the application looper stalls, a shadow cannot start a third item.
                other.pauseAtEndOfMediaItems = true
                other.prepare()
                val base = target(p.currentMediaItem)
                val gain = target(p.getMediaItemAt(next))
                while (lease === l && other.playerError == null) {
                    if (pausing && l.started && owns() && p.isPlaying) {
                        delay(12)
                        continue
                    }
                    if (!allowed(l)) break
                    // Media3 can publish the EOS state before delivering its listener callback.
                    // Hold B, the gate and its cursor; cancellation callbacks still own cleanup.
                    if (l.started && (!p.playWhenReady || p.currentMediaItemIndex != index ||
                            p.duration - p.currentPosition <= 0)) {
                        delay(100)
                        continue
                    }
                    if (!eligible()) break
                    val left = p.duration - p.currentPosition
                    if (left > 3000 || left <= 0) break
                    if (left <= 1000) {
                        if (!l.started) {
                            if (!allowed(l, true) || left < 500 || other.playbackState != Player.STATE_READY ||
                                other.duration < 3000 || other.currentMediaItemIndex != next ||
                                p.pauseAtEndOfMediaItems) {
                                report("OVERLAP_NOT_READY_SINGLE_OWNER")
                                break
                            }
                            if (ramp?.isActive == true) {
                                delay(12)
                                continue
                            }
                            MediaEndPolicy.overlap(p, true)
                            l.started = true
                            other.play()
                        }
                        val phase = (1f - left / 1000f).coerceIn(0f,1f)
                        val factor = phase * phase * (3f - 2f * phase)
                        p.volume = base * (1f - factor)
                        other.volume = gain * factor
                    }
                    delay(20)
                }
                discard(l)
            } catch (ex: Throwable) {
                discard(l)
                throw ex
            }
        }
    }
}
