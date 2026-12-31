package dev.localaudio.player.playback

import android.content.*
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import java.lang.ref.WeakReference
import dev.localaudio.player.audio.*
import dev.localaudio.player.data.HeadphoneLibrary
import dev.localaudio.player.data.playlist.PlaylistStore
import kotlinx.coroutines.*

/** Explicit, signature-protected broadcasts target only the current session. */
class CommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "dev.localaudio.player.API_COMMAND") return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                withTimeout(7000) { dispatch(app, intent) }
            } catch (_: Exception) {
                android.util.Log.w("PlayerCommand", "命令无效或处理超时")
            } finally {
                pending.finish()
            }
        }
    }

    @OptIn(UnstableApi::class) // Only the session-end gate uses the Media3 unstable API.
    private suspend fun dispatch(app: Context, i: Intent) {
        val system = PlaybackService.commandPlayer
        val p: Player? = controller?.get()?.takeIf { it.isConnected } ?: system
        val usb = UsbDirectStore.snapshot()
        val direct = usb.enabled || usb.active
        val cmd = i.getIntExtra("cmd", -1)
        // stop() cancels asynchronously; never send transport commands to a parked
        // system player while the previous USB writer is finishing its final close.
        if (!direct && UsbDirectStore.outputGate.ticket() == null && cmd in listOf(1, 2, 3, 4, 5, 15)) return
        fun number(key: String) = (i.extras?.get(key) as? Number)
        if (cmd in 50..53) DspStore.init(app)
        when (cmd) {
            1,2,3 -> if (direct) {
                if (cmd == 2) UsbDirectPlayer.pause()
                else if (cmd == 1 || !usb.active || usb.paused) UsbDirectPlayer.toggle(app)
            } else if (p != null) {
                if (cmd == 2 || (cmd == 1 && p.playWhenReady)) {
                    system?.let { MediaEndPolicy.interrupt(it) }
                    p.pause()
                } else if (p.mediaItemCount > 0) p.play()
            }
            4,5 -> if (direct) UsbDirectPlayer.step(app, cmd == 4)
                else {
                    system?.let { MediaEndPolicy.interrupt(it) }
                    if (cmd == 4) p?.seekToNextMediaItem() else p?.seekToPreviousMediaItem()
                }
            8,9 -> {
                val prefs = app.getSharedPreferences("transport",0)
                val current = PlayMode.entries.find { it.name == prefs.getString("mode", "") } ?: PlayMode.ORDER
                val mode = if (cmd == 9) {
                    if (current == PlayMode.SHUFFLE) PlayMode.ORDER else PlayMode.SHUFFLE
                } else PlayMode.entries.filter { it != PlayMode.SHUFFLE }.let { it[(it.indexOf(current)+1)%it.size] }
                prefs.edit().putString("mode",mode.name).apply()
                UsbDirectPlayer.mode(mode)
                p?.shuffleModeEnabled = mode == PlayMode.SHUFFLE
                p?.repeatMode = when(mode) {
                    PlayMode.ORDER -> Player.REPEAT_MODE_OFF
                    PlayMode.ONE -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_ALL
                }
            }
            15 -> {
                val ms = (number("pos").wholeBetween(0,864000) ?: return) * 1000
                if (direct) UsbDirectPlayer.seekTo(ms) else {
                    system?.let { MediaEndPolicy.interrupt(it) }
                    p?.seekTo(ms)
                }
            }
            17 -> {
                val seconds = number("seconds").wholeBetween(0,86400) ?: return
                val toEnd = if (i.hasExtra("play_to_end")) i.extras?.get("play_to_end") as? Boolean ?: return else false
                val owner = if (direct) DirectService.commandOwner else system
                val ticket = timer.begin(owner.takeIf { seconds > 0 }) ?: return
                val job = CoroutineScope(Dispatchers.Main).launch {
                    try {
                        delay(seconds * 1000)
                        if (direct) {
                            val track = UsbDirectPlayer.timerTrack() ?: return@launch
                            val first = UsbDirectStore.snapshot()
                            if (!timer.owns(ticket, DirectService.commandOwner) || !first.active) return@launch
                            if (toEnd) while (true) {
                                val now = UsbDirectStore.snapshot()
                                if (!timer.owns(ticket, DirectService.commandOwner) || !now.active || now.paused ||
                                    now.trackId != first.trackId || UsbDirectPlayer.timerTrack() !== track) return@launch
                                val remaining = now.durationMs - now.positionMs
                                if (now.durationMs <= 0) return@launch
                                if (remaining <= 25) break
                                delay(remaining.coerceAtMost(200))
                            }
                            UsbDirectPlayer.pause(expectedTrack = track)
                        } else {
                            val live = PlaybackService.commandPlayer ?: return@launch
                            if (!timer.owns(ticket, live) ||
                                UsbDirectStore.snapshot().let { it.enabled || it.active }) return@launch
                            if (toEnd) {
                                MediaEndPolicy.sleep(live, true)
                                ticket.releaseEndGate = { if (PlaybackService.commandPlayer === live) MediaEndPolicy.sleep(live, false) }
                                while (timer.owns(ticket, PlaybackService.commandPlayer) && live.playWhenReady &&
                                    live.playbackState != Player.STATE_IDLE && live.playbackState != Player.STATE_ENDED &&
                                    UsbDirectStore.snapshot().let { !it.enabled && !it.active }) delay(100)
                            } else { MediaEndPolicy.interrupt(live); live.pause() }
                        }
                    } finally { timer.finish(ticket) }
                }
                ticket.cancelJob = { job.cancel() }
            }
            18,19,21,24 -> {
                val id = if (i.hasExtra("id")) number("id").wholeBetween(0,Long.MAX_VALUE)
                    else if (direct) usb.trackId else p?.currentMediaItem?.mediaId?.toLongOrNull()
                if (id == null || id < 0) return
                if (cmd == 24 || cmd == 21) {
                    val ratings = app.getSharedPreferences("ratings",0)
                    val rating = if (cmd == 21) {
                        if (ratings.getInt(id.toString(),0) == 0) 5 else 0
                    } else number("rating").wholeBetween(0,5)?.toInt() ?: return
                    ratings.edit().putInt(id.toString(),rating).apply()
                } else {
                    val prefs = app.getSharedPreferences("playlists",0)
                    val old = PlaylistStore.readAll(prefs)["收藏"]
                    val list = old.orEmpty()
                    val add = cmd == 18
                    PlaylistStore.writeIfUnchanged(prefs,"收藏",if (add) (list + id).distinct() else list - id,old)
                }
            }
            50 -> {
                val key = i.getStringExtra("preset")?.takeIf { it.length in 1..256 && it.isNotBlank() } ?: return
                val before = DspStore.state.value
                val request = Any().also { pendingPreset = it }
                val preset = withContext(Dispatchers.IO) { HeadphoneLibrary.find(app,key) }
                if (pendingPreset === request) {
                    pendingPreset = null
                    if (preset != null && DspStore.state.value === before) DspStore.applyPreset(preset, before.enabled)
                }
            }
            51 -> {
                val values = i.getStringExtra("gains")?.takeIf { it.length < 256 }?.split(',')?.map { it.toDoubleOrNull().apiGain() ?: return } ?: return
                if (values.size != 10) return
                pendingPreset = null
                val state = DspStore.state.value
                DspStore.applyGraphic(values,state.preampDb,state.enabled)
            }
            52 -> {
                val s = DspStore.state.value
                val last = if (s.mode == "headphone") s.bands.lastIndex else 9
                val band = number("band").wholeBetween(0,last.toLong())?.toInt() ?: return
                val gain = number("gain").apiGain() ?: return
                pendingPreset = null
                if (s.mode == "headphone") DspStore.updateHeadphoneBandGain(band,gain)
                else DspStore.applyGraphic(s.graphicGains.toMutableList().apply { set(band,gain) },s.preampDb,s.enabled)
            }
            53 -> (i.extras?.get("enabled") as? Boolean)?.let { pendingPreset = null; DspStore.setEnabled(it) }
        }
    }
    companion object {
        private var controller: WeakReference<MediaController>? = null
        internal fun connect(value: MediaController) { controller = WeakReference(value) }
        internal fun disconnect(value: MediaController) {
            if (controller?.get() === value) controller = null
        }

        private val timer = CommandTimer()
        internal fun followMixerHandoff(old: Any, next: Any) = timer.followMixerHandoff(old, next)
        internal fun endSession(owner: Any?) = timer.invalidate(owner)
        private var pendingPreset: Any? = null
    }
}
