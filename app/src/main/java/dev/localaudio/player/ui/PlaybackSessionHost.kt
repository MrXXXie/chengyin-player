package dev.localaudio.player.ui

import android.content.Context
import dev.localaudio.player.audio.UsbDirectPlayer
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.looksLikeDsd
import dev.localaudio.player.data.playbackstate.PlaybackMemo
import dev.localaudio.player.data.playbackstate.PlaybackQueueItem
import dev.localaudio.player.data.playbackstate.PlaybackRestorePlanner
import dev.localaudio.player.data.playbackstate.PlaybackSource
import dev.localaudio.player.data.playbackstate.PlaybackStateStore
import dev.localaudio.player.data.playbackstate.ShuffleMemory
import dev.localaudio.player.data.resolved
import dev.localaudio.player.playback.PlayMode
import dev.localaudio.player.playback.PlaybackCheckpoints
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/* v1.5 播放记忆：只负责“记录”和“待播放恢复”，不修改播放核心，也绝不自动出声。 */
private fun playbackMemoFile(context: Context) = File(context.filesDir, "state/playback_state.json")

/** 读取当前播放记忆摘要（供设置页/工具页显示），IO 线程调用。 */
internal suspend fun loadPlaybackMemo(context: Context): PlaybackMemo? = withContext(Dispatchers.IO) {
    PlaybackStateStore(playbackMemoFile(context)).load()
}

internal fun playbackMemoSummary(memo: PlaybackMemo?, tracks: List<TrackEntity>): String {
    if (memo == null || memo.queue.isEmpty()) return "暂无播放记忆"
    val current = memo.queue.getOrNull(memo.index.coerceIn(0, memo.queue.lastIndex))
    val title = current?.let { item ->
        tracks.firstOrNull { it.id == item.id }?.title?.ifBlank { item.title } ?: item.title
    }.orEmpty().ifBlank { "未知曲目" }
    val source = if (memo.source == PlaybackSource.USB) "USB 直连" else "系统混音"
    val pos = memo.positionMs.coerceAtLeast(0) / 1000
    return "上次队列 ${memo.queue.size} 首 · ${memo.mode} · 第 ${memo.index + 1} 首《$title》 · ${pos / 60}:${(pos % 60).toString().padStart(2, '0')} · $source"
}

private fun PlaybackQueueItem.toMediaItem(): MediaItem? {
    if (uri.isBlank()) return null
    return MediaItem.Builder()
        .cueUri(Uri.parse(uri))
        .setMediaId(id.toString())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .build()
        )
        .build()
}

// UI thread, scoped to one immutable Room + correction snapshot. Only resolve
// metadata for IDs actually requested by a saved or active system queue.
internal class SystemQueueLookup(
    private val library: Map<Long, TrackEntity>,
    private val corrections: Map<Long, TrackEnrichment>,
) {
    private val resolved = HashMap<Long, PlaybackQueueItem>()

    operator fun get(id: Long): PlaybackQueueItem? {
        resolved[id]?.let { return it }
        val t = library[id]?.takeUnless { it.looksLikeDsd() } ?: return null
        val info = t.resolved(corrections[id])
        return PlaybackQueueItem(id, LibraryRepository.trackUri(id).toString(), info.title,
            info.artist, info.album, t.durationMs.coerceAtLeast(0L)).also { resolved[id] = it }
    }

    fun forRestore(memo: PlaybackMemo) = memo.queue.mapNotNull { get(it.id) }.associateBy { it.id }
}

/**
 * 挂在 PlayerApp 的 [rememberTransport] 之后。首次进入时如果系统播放服务队列为空且存在
 * 系统混音记忆，则把队列与进度恢复到暂停态（setMediaItems + prepare + seekTo，不调用 play）；
 * 之后每 1.5 秒保存一次队列、当前项、进度、模式与随机历史。USB 只恢复暂停队列，不自动打开 DAC。
 */
@Composable
internal fun PlaybackSessionHost(
    controller: MediaController?,
    tracks: List<TrackEntity>,
    byId: Map<Long, TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
    transport: Transport,
    positionMs: Long,
    durationMs: Long,
    wasPlaying: Boolean,
    source: PlaybackSource,
    onMessage: (String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val store = remember(context) { PlaybackStateStore(playbackMemoFile(context)) }
    var history by remember { mutableStateOf<List<Long>>(emptyList()) }
    LaunchedEffect(store) {
        history = withContext(Dispatchers.IO) { store.load()?.shuffleHistory.orEmpty() }
    }

    // 可播放项只包含非 DSD（DSD 只允许 USB 直连），避免恢复路径把 DSD 塞进系统混音。
    val available = remember(byId, enrichments) { SystemQueueLookup(byId, enrichments) }
    val latestAvailable by rememberUpdatedState(available)
    val latestHistory by rememberUpdatedState(history)
    val rows by rememberUpdatedState(transport.rows)
    val index by rememberUpdatedState(transport.index)
    val mode by rememberUpdatedState(transport.mode)
    val position by rememberUpdatedState(positionMs)
    val duration by rememberUpdatedState(durationMs)
    val playing by rememberUpdatedState(wasPlaying)
    val sourceState by rememberUpdatedState(source)

    var restoreChecked by remember { mutableStateOf(false) }
    LaunchedEffect(controller, tracks, source) {
        if (restoreChecked || tracks.isEmpty()) return@LaunchedEffect
        if (source == PlaybackSource.USB) {
            if (UsbDirectPlayer.queue.value.items.isNotEmpty()) {
                restoreChecked = true
                return@LaunchedEffect
            }
            val memo = withContext(Dispatchers.IO) { store.load() }
            restoreChecked = true
            if (memo?.source != PlaybackSource.USB || sourceState != PlaybackSource.USB) return@LaunchedEffect
            val availableUsb = tracks.associate { t ->
                t.id to PlaybackQueueItem(t.id, LibraryRepository.trackUri(t.id).toString(),
                    t.title, t.artist, t.album, t.durationMs)
            }
            val plan = PlaybackRestorePlanner.plan(memo, availableUsb) ?: return@LaunchedEffect
            if (UsbDirectPlayer.restorePaused(plan.items.map { byId.getValue(it.id) }, plan.index,
                    plan.positionMs, plan.memo.durationMs, plan.memo.shuffleHistory, plan.memo.shuffleUpcoming)) {
                onMessage("已恢复 USB 队列 · 暂停中" +
                    if (plan.missingIds.isEmpty()) "" else " · 跳过 ${plan.missingIds.size} 首不可用曲目")
            }
            return@LaunchedEffect
        }
        val c = controller ?: return@LaunchedEffect
        if (c.mediaItemCount > 0) { restoreChecked = true; return@LaunchedEffect }
        val memo = withContext(Dispatchers.IO) { store.load() }
        restoreChecked = true
        if (memo == null) return@LaunchedEffect
        if (memo.source != PlaybackSource.SYSTEM || sourceState == PlaybackSource.USB) return@LaunchedEffect
        val plan = PlaybackRestorePlanner.plan(memo, latestAvailable.forRestore(memo)) ?: return@LaunchedEffect
        val items = plan.items.mapNotNull { it.toMediaItem() }
        if (items.isEmpty() || !c.isConnected || c.mediaItemCount != 0 || c.playWhenReady ||
            sourceState != PlaybackSource.SYSTEM) return@LaunchedEffect
        val start = plan.index.coerceIn(0, items.lastIndex)
        val at = plan.positionMs.coerceAtLeast(0L)
        runCatching {
            c.pause()
            c.setMediaItems(items, start, at)
            c.prepare()
            c.seekTo(start, at)
        }.onSuccess {
            if (plan.missingIds.isNotEmpty()) {
                onMessage("已恢复上次播放队列，跳过 ${plan.missingIds.size} 首不可用的曲目 · 点播放继续")
            } else {
                onMessage("已恢复上次播放队列 · 点播放继续")
            }
        }
    }

    val activeId = transport.rows.getOrNull(transport.index)?.id?.toLongOrNull() ?: -1L
    LaunchedEffect(activeId, transport.mode, wasPlaying) {
        if (activeId > 0L && wasPlaying && transport.mode == PlayMode.SHUFFLE) {
            history = ShuffleMemory.record(history, activeId)
        }
    }

    LaunchedEffect(store, controller, tracks, wasPlaying) {
        // A pause must not wait for the next periodic snapshot. Let the controller
        // publish its final position first and never replace the USB checkpoint.
        var previousRows: List<QueueRow>? = null
        var previousLookup: SystemQueueLookup? = null
        var cachedQueue = emptyList<PlaybackQueueItem>()
        var justPaused = !wasPlaying && restoreChecked
        while (true) {
            delay(if (justPaused) 60L else 1500L)
            justPaused = false
            val currentRows = rows
            if (currentRows.isEmpty() || sourceState != PlaybackSource.SYSTEM) {
                previousRows = null
                previousLookup = null
                cachedQueue = emptyList()
                continue
            }
            val currentSource = sourceState
            // 系统混音控制器未连接时不要用空/陈旧状态覆盖已有记忆。
            // USB checkpoints belong to the direct player, including when this Activity is gone.
            if (!restoreChecked || currentSource != PlaybackSource.SYSTEM || controller == null || !controller.isConnected ||
                controller.currentMediaItem?.mediaId != currentRows.getOrNull(index)?.id) continue
            // Transport publishes immutable lists. Reuse only while both owners match.
            val lookup = latestAvailable
            val queue = if (previousRows === currentRows && previousLookup === lookup) cachedQueue
            else currentRows.mapNotNull { row ->
                val id = row.id.toLongOrNull() ?: return@mapNotNull null
                val base = lookup[id]
                if (base != null && (row.title.isBlank() || row.title == base.title) &&
                    (row.artist.isBlank() || row.artist == base.artist) &&
                    (row.album.isBlank() || row.album == base.album) &&
                    (row.duration <= 0L || row.duration == base.durationMs)) return@mapNotNull base
                PlaybackQueueItem(
                    id = id,
                    uri = base?.uri ?: runCatching { LibraryRepository.trackUri(id).toString() }.getOrDefault(""),
                    title = row.title.ifBlank { base?.title.orEmpty() },
                    artist = row.artist.ifBlank { base?.artist.orEmpty() },
                    album = row.album.ifBlank { base?.album.orEmpty() },
                    durationMs = if (row.duration > 0L) row.duration else base?.durationMs ?: 0L,
                )
            }
            cachedQueue = queue
            previousRows = currentRows
            previousLookup = lookup
            if (queue.isEmpty()) continue
            val idx = index.coerceIn(0, queue.lastIndex)
            val hist = latestHistory
            val memo = PlaybackMemo(
                source = currentSource,
                queue = queue,
                index = idx,
                positionMs = (if (!playing) controller.currentPosition else position).coerceAtLeast(0L),
                durationMs = duration.coerceAtLeast(0L),
                mode = mode.name,
                shuffleHistory = hist,
                shuffleUpcoming = if (mode == PlayMode.SHUFFLE) {
                    ShuffleMemory.upcoming(hist, queue.map { it.id })
                } else {
                    emptyList()
                },
                wasPlaying = playing,
                updatedAt = System.currentTimeMillis(),
            )
            PlaybackCheckpoints.system(memo)
        }
    }
}
