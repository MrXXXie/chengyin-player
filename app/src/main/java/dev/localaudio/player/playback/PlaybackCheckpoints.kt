package dev.localaudio.player.playback

import android.content.Context
import android.util.Log
import dev.localaudio.player.audio.UsbDirectState
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.playbackstate.PlaybackMemo
import dev.localaudio.player.data.playbackstate.PlaybackQueueItem
import dev.localaudio.player.data.playbackstate.PlaybackSource
import dev.localaudio.player.data.playbackstate.PlaybackStateStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Process lifetime, independent of Activity disposal. A single writer commits in submission order.
 * Queue snapshots are immutable. Expanding them and fsync must never run on the USB or UI thread.
 */
internal object PlaybackCheckpoints {
    private val pending = Channel<() -> PlaybackMemo?>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var store: PlaybackStateStore? = null

    @Synchronized
    fun init(context: Context) {
        if (store != null) return
        val target = PlaybackStateStore(File(context.filesDir, "state/playback_state.json"))
        store = target
        scope.launch {
            for (capture in pending) {
                try {
                    val memo = capture() ?: continue
                    target.save(memo)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w("PlaybackCheckpoints", "Checkpoint failed: " + e.javaClass.simpleName)
                }
            }
        }
    }

    fun system(memo: PlaybackMemo) {
        if (!UsbDirectStore.snapshot().enabled && memo.source == PlaybackSource.SYSTEM) {
            pending.trySend { memo }
        }
    }

    fun emptyUsbQueue() {
        val time = System.currentTimeMillis()
        pending.trySend { PlaybackMemo(source = PlaybackSource.USB, updatedAt = time) }
    }

    /** Called under the player's queue gate, never use a stale Compose position here. */
    fun usb(queue: TrackQueue<TrackEntity>, state: UsbDirectState) {
        if (!state.enabled || state.trackId != queue.selected?.id) return
        val time = System.currentTimeMillis()
        pending.trySend {
            val index = queue.items.indexOfFirst { it.id == state.trackId }
            if (index < 0) return@trySend null
            PlaybackMemo(
                source = PlaybackSource.USB,
                queue = queue.items.map { t ->
                    PlaybackQueueItem(t.id, LibraryRepository.trackUri(t.id).toString(),
                        t.title, t.artist, t.album, t.durationMs)
                },
                index = index,
                positionMs = state.positionMs,
                durationMs = state.durationMs.takeIf { it > 0 } ?: queue.items[index].durationMs,
                mode = queue.mode.name,
                shuffleHistory = queue.previousItems().map { it.id },
                shuffleUpcoming = queue.remainingItems().map { it.id },
                wasPlaying = state.active && !state.paused && !state.isError,
                updatedAt = time
            )
        }
    }
}
