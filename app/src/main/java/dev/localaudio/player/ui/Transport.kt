package dev.localaudio.player.ui

import android.content.Context
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.TrendingFlat
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.resolved
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.audio.UsbDirectState
import dev.localaudio.player.playback.PlayMode
import dev.localaudio.player.ui.theme.*

internal data class QueueRow(val id: String, val title: String, val artist: String,
    val album:String="", val duration:Long=0, val cover:String?=null)

internal class Transport(
    val rows: List<QueueRow>, val index: Int, val mode: PlayMode,
    val playing: Boolean, val previous: (() -> Unit)?, val next: (() -> Unit)?,
    val toggle: () -> Unit, val change: (PlayMode) -> Unit, val show: () -> Unit,
    val select: (Int) -> Unit, val remove: (Int) -> (() -> Boolean)?, val move: (Int, Int) -> Unit
)

@Composable
internal fun rememberTransport(
    controller: MediaController?, usb: UsbDirectState, metadata: Map<Long, TrackEnrichment>, tracks: List<dev.localaudio.player.data.TrackEntity>
): Transport {
    val context = LocalContext.current.applicationContext
    val prefs = remember { context.getSharedPreferences("transport", Context.MODE_PRIVATE) }
    val queue by UsbDirectPlayer.queue.collectAsStateWithLifecycle()
    var mode by remember { mutableStateOf(PlayMode.entries.find {
        it.name == prefs.getString("mode", null)
    } ?: PlayMode.ORDER) }
    fun applyMode(value: PlayMode) {
        mode = value
        prefs.edit().putString("mode", value.name).apply()
        UsbDirectPlayer.mode(value)
        controller?.apply {
            shuffleModeEnabled = value == PlayMode.SHUFFLE
            repeatMode = when (value) {
                PlayMode.ORDER -> Player.REPEAT_MODE_OFF
                PlayMode.ONE -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_ALL
            }
        }
    }
    var system by remember(controller) { mutableStateOf(emptyList<QueueRow>()) }
    var revision by remember(controller) { mutableIntStateOf(0) }
    DisposableEffect(controller) {
        applyMode(mode)
        fun readQueue() {
            val c = controller ?: return
            system = List(c.mediaItemCount) { i ->
                val item = c.getMediaItemAt(i)
                QueueRow(item.mediaId, item.mediaMetadata.title?.toString().orEmpty(),
                    item.mediaMetadata.artist?.toString().orEmpty())
            }
        }
        val listener = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) = readQueue()
            override fun onEvents(player: Player, events: Player.Events) {
                revision++
                if (events.containsAny(Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) {
                    val actual = when {
                        player.shuffleModeEnabled -> PlayMode.SHUFFLE
                        player.repeatMode == Player.REPEAT_MODE_ONE -> PlayMode.ONE
                        player.repeatMode == Player.REPEAT_MODE_ALL -> PlayMode.ALL
                        else -> PlayMode.ORDER
                    }
                    if (actual != mode) applyMode(actual)
                }
            }
        }
        readQueue()
        controller?.addListener(listener)
        onDispose { controller?.removeListener(listener) }
    }
    val direct = usb.enabled
    var visible by remember(direct) { mutableStateOf(false) }
    val c = controller
    val rawRows = if (direct) remember(queue.items) {
        queue.items.map { QueueRow(it.id.toString(), it.title, it.artist) }
    } else system
    val library = remember(tracks) { tracks.associateBy { it.id } }
    val rows = remember(rawRows, metadata, library) {
        rawRows.map { row ->
            val id = row.id.toLongOrNull()
            val info = metadata[id]
            val local = library[id]
            row.copy(title=info?.title ?: local?.title ?: row.title,
                artist=dev.localaudio.player.data.MatchRules.artistLabel(info?.artist ?: local?.artist ?: row.artist,
                    info?.albumArtist.orEmpty().ifBlank { local?.albumArtist.orEmpty() }),
                album=info?.album ?: local?.album.orEmpty(),
                duration=local?.durationMs ?: 0L,cover=info?.coverFile)
        }
    }
    val index = if (direct) remember(queue) { queue.items.indexOf(queue.selected) }
        else remember(c, revision, system) { c?.currentMediaItemIndex ?: -1 }
    fun skip(forward: Boolean): (() -> Unit)? {
        if (rows.isEmpty()) return null
        if (direct) {
            if (!queue.canStep(forward)) return null
            return { UsbDirectPlayer.step(context, forward) }
        }
        if (c == null) return null
        val wrap = mode == PlayMode.ONE
        if (!wrap && !(if (forward) c.hasNextMediaItem() else c.hasPreviousMediaItem())) return null
        return {
            if (wrap && c.mediaItemCount > 0) c.seekToDefaultPosition((c.currentMediaItemIndex + if (forward) 1 else -1).mod(c.mediaItemCount))
            else if (forward) c.seekToNextMediaItem() else c.seekToPreviousMediaItem()
        }
    }
    // Restore only the removed row. Never roll back playback, position or subsequent edits.
    fun removeRow(i: Int): (() -> Boolean)? {
        if (direct) {
            val item = UsbDirectPlayer.queue.value.items.getOrNull(i) ?: return null
            if (item.id.toString() != rows.getOrNull(i)?.id) return null
            UsbDirectPlayer.remove(context, i)
            return {
                val before = UsbDirectPlayer.queue.value.items
                if (before.any { it.id == item.id }) false else {
                    UsbDirectPlayer.append(listOf(item))
                    UsbDirectPlayer.move(before.size, i.coerceAtMost(before.size))
                    true
                }
            }
        }
        val player = c ?: return null
        if (i !in 0 until player.mediaItemCount) return null
        val item = player.getMediaItemAt(i)
        if (item.mediaId != rows.getOrNull(i)?.id) return null
        player.removeMediaItem(i)
        return {
            if (!player.isConnected || (0 until player.mediaItemCount).any { player.getMediaItemAt(it).mediaId == item.mediaId }) false
            else {
                val empty = player.mediaItemCount == 0
                if (empty) player.pause()
                player.addMediaItem(i.coerceAtMost(player.mediaItemCount), item)
                if (empty) player.prepare()
                true
            }
        }
    }
    val transport = Transport(rows, index, mode,
        if (direct) usb.active && !usb.paused else c?.playWhenReady == true && c.playbackState != Player.STATE_ENDED,
        skip(false), skip(true),
        toggle = {
            if (direct) UsbDirectPlayer.toggle(context)
            else if (c != null) {
                if (c.playbackState == Player.STATE_ENDED) { c.seekToDefaultPosition(0); c.play() }
                else if (c.playWhenReady) c.pause() else c.play()
            }
        },
        change = ::applyMode, show = { visible = true },
        select = { i ->
            if (direct) UsbDirectPlayer.select(context, i)
            else { c?.seekToDefaultPosition(i); c?.play() }
        },
        remove = ::removeRow,
        move = { a, b -> if (direct) UsbDirectPlayer.move(a, b) else c?.moveMediaItem(a, b) }
    )
    if (visible) {
        val available = remember(rows,library,metadata) {
            rows.mapNotNull { row -> row.id.toLongOrNull()?.let { library[it]?.resolved(metadata[it]) } }
        }
        fun reorder(ids: List<Long>): Boolean {
            if (direct) return UsbDirectPlayer.reorder(ids)
            val player = c ?: return false
            if (!player.isConnected || player.mediaItemCount != ids.size) return false
            val old = MutableList(ids.size) { player.getMediaItemAt(it).mediaId.toLongOrNull() }
            if (old.toSet() != ids.toSet() || ids.distinct().size != ids.size) return false
            ids.forEachIndexed { to, id ->
                val from = old.indexOf(id)
                if (from != to) {
                    player.moveMediaItem(from,to)
                    old.add(to,old.removeAt(from))
                }
            }
            return true
        }
        QueueSheet(transport,available,::reorder) { visible = false }
    }
    return transport
}

@Composable
internal fun Skip(t: Transport, forward: Boolean) {
    val action = if (forward) t.next else t.previous
    IconButton(onClick = { action?.invoke() }, enabled = action != null) {
        Icon(if (forward) Icons.Rounded.SkipNext else Icons.Rounded.SkipPrevious,
            if (forward) "下一首" else "上一首", Modifier.size(27.dp),
            tint = if (action == null) TextTertiary.copy(alpha = .4f) else TextPrimary)
    }
}

@Composable
internal fun TransportBar(t: Transport, compact: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = if (compact) 12.dp else 0.dp),
        Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(when (t.mode) {
                    PlayMode.ORDER -> Icons.AutoMirrored.Rounded.TrendingFlat
                    PlayMode.ALL -> Icons.Rounded.Repeat
                    PlayMode.ONE -> Icons.Rounded.RepeatOne
                    PlayMode.SHUFFLE -> Icons.Rounded.Shuffle
                }, "播放模式，" + t.mode.label, tint = if (t.mode == PlayMode.ORDER) TextSecondary else Amber)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = Surface2) {
                PlayMode.entries.forEach { m ->
                    DropdownMenuItem(text = { Text(m.label, color = if (m == t.mode) Amber else TextPrimary) },
                        onClick = { t.change(m); menu = false })
                }
            }
        }
        Skip(t, false)
        Box(Modifier.size(if (compact) 52.dp else if(LocalLook.current==1) 78.dp else 68.dp).clip(CircleShape)
            .background(if (t.rows.isEmpty()) Surface3 else if (LocalLook.current==1) TextPrimary else Amber)
            .clickable(enabled = t.rows.isNotEmpty(), role = Role.Button, onClick = t.toggle),
            contentAlignment = Alignment.Center) {
            Crossfade(t.playing, label = "transport") {
                Icon(if (it) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (it) "暂停" else "播放", Modifier.size(34.dp), tint = Obsidian)
            }
        }
        Skip(t, true)
        IconButton(onClick = t.show) {
            Icon(Icons.AutoMirrored.Rounded.QueueMusic, "播放队列", tint = TextPrimary)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(t: Transport, tracks:List<TrackEntity>, reorder:(List<Long>)->Boolean, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state = rememberLazyListState(initialFirstVisibleItemIndex = t.index.coerceAtLeast(0))
    val latest by rememberUpdatedState(t)
    val lightBars = lightPalette.value
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = Surface1,
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = lightBars,
            isAppearanceLightNavigationBars = lightBars
        ),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        var undo by remember { mutableStateOf<(() -> Boolean)?>(null) }
        var undoText by remember { mutableStateOf("") }
        var sorting by remember { mutableStateOf(false) }
        var saving by remember { mutableStateOf(false) }
        val ids = remember(t.rows) { t.rows.mapNotNull { it.id.toLongOrNull() } }
        if (saving) PlaylistDestination(ids) { saving=false }
        if (sorting) ReorderDialog("队列",ids,tracks,{sorting=false}) { next ->
            if (next != ids && reorder(next)) {
                undoText="已按指定顺序排列"
                undo={ reorder(ids) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("队列 · " + t.rows.size, Modifier.weight(1f), color = TextPrimary,
                style = MaterialTheme.typography.titleMedium)
            IconButton({saving=true},enabled=ids.isNotEmpty() && ids.size==t.rows.size) {
                Icon(Icons.Rounded.PlaylistAdd,"将队列保存为歌单",tint=TextPrimary)
            }
            IconButton({sorting=true},enabled=ids.size>1 && ids.size==t.rows.size && tracks.size==ids.size) {
                Icon(Icons.Rounded.Sort,"排列队列",tint=TextPrimary)
            }
            IconButton({scope.launch { state.animateScrollToItem(t.index) }},enabled=t.index in t.rows.indices) {
                Icon(Icons.Rounded.MyLocation,"定位当前",tint=Amber)
            }
        }

        fun rememberMove(id: String, origin: Int) {
            undoText="已调整队列顺序"
            undo={
                val now=latest.rows.indexOfFirst { it.id == id }
                if (now < 0 || origin !in latest.rows.indices) false else {
                    latest.move(now,origin)
                    true
                }
            }
        }
        val toastContext = LocalContext.current
        val restore = undo
        if (restore != null) Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text(undoText,Modifier.weight(1f),color=TextSecondary)
            TextButton({
                if (!restore()) android.widget.Toast.makeText(toastContext,"队列已变化，无法撤销",android.widget.Toast.LENGTH_SHORT).show()
                undo=null
            }) { Text("撤销") }
        } else Text("拖动左侧手柄排序 · 移出队列不会删除文件",
            Modifier.padding(horizontal = 20.dp, vertical = 10.dp), color = TextSecondary,
            style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.68f), state = state) {
            if (t.rows.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, null,
                            Modifier.size(44.dp), tint = TextTertiary)
                        Spacer(Modifier.height(12.dp))
                        Text("队列是空的", color = TextPrimary,
                            style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(6.dp))
                        Text("从曲库选择歌曲开始播放", color = TextSecondary,
                            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                    }
                }
            }
            itemsIndexed(t.rows, key = { _, row -> row.id }) { i, row ->
                val active = i == t.index
                Row(Modifier.fillMaxWidth().heightIn(min = 68.dp)
                    .background(if (active) RowCurrentTint else Surface1),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.DragHandle, "拖动排序", Modifier.size(48.dp)
                        .semantics {
                            customActions = listOf(
                                CustomAccessibilityAction("上移") { if (i > 0) { rememberMove(row.id,i); t.move(i, i-1) }; i > 0 },
                                CustomAccessibilityAction("下移") { if (i < t.rows.lastIndex) { rememberMove(row.id,i); t.move(i, i+1) }; i < t.rows.lastIndex }
                            )
                        }
                        .pointerInput(row.id) {
                            var distance = 0f
                            var origin = 0
                            var step = 68.dp.toPx()
                            detectDragGestures(onDragStart = {
                                distance = 0f
                                origin = latest.rows.indexOfFirst { it.id == row.id }
                                // Rows can grow past 68dp with large fonts; track the measured row height.
                                val measured = state.layoutInfo.visibleItemsInfo
                                    .firstOrNull { it.index == origin }?.size?.toFloat()
                                if (measured != null && measured > 0f) step = measured
                            }) { change, delta ->
                                change.consume()
                                distance += delta.y
                                val from = latest.rows.indexOfFirst { it.id == row.id }
                                val to = (origin + (distance / step).roundToInt())
                                    .coerceIn(0, latest.rows.lastIndex.coerceAtLeast(0))
                                if (from >= 0 && to != from && to in latest.rows.indices) {
                                    rememberMove(row.id, origin)
                                    latest.move(from, to)
                                    if (to == state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ||
                                        to == state.firstVisibleItemIndex) state.dispatchRawDelta(step * (to - from))
                                }
                            }
                        }.padding(13.dp), tint = TextTertiary)
                    row.id.toLongOrNull()?.let { id ->
                        TrackArtwork(id,dev.localaudio.player.data.LibraryRepository.trackUri(id),44.dp,coverFile=row.cover)
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f).clickable { t.select(i); dismiss() }
                            .padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.Center) {
                        Text(row.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = if (active) Amber else TextPrimary)
                        Text((if (active) "当前 · " else "") + listOf(row.artist.ifBlank { "未知歌手" },row.album).filter { it.isNotBlank() }.joinToString(" · "), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                    if (row.duration>0) Text(formatMs(row.duration),color=TextSecondary,style=TimeStyle)
                    IconButton(onClick = { undoText="已移出队列，原文件保留"; undo=t.remove(i) }) {
                        Icon(Icons.Rounded.Close, "移出队列", tint = TextSecondary)
                    }
                }
            }
        }
    }
}

/** Consume only drags on the cover / mini player, leaving taps and the seek rail alone. */
@Composable
internal fun Modifier.transportGestures(t: Transport, expand: Boolean, vertical: () -> Unit): Modifier {
    val latest by rememberUpdatedState(t)
    val action by rememberUpdatedState(vertical)
    val animated=expand && LocalLook.current in 3..4 && !rememberReduceMotion()
    val track=t.rows.getOrNull(t.index)?.id
    var displacement by remember(track) { mutableStateOf(Offset.Zero) }
    val pull by animateOffsetAsState(displacement,
        animationSpec=if(displacement!=Offset.Zero) androidx.compose.animation.core.snap()
            else androidx.compose.animation.core.spring(dampingRatio=.88f,stiffness=560f),label="miniLift")
    val content=if(!animated) this else this.graphicsLayer {
        translationX=pull.x
        translationY=pull.y
        val fraction=(-pull.y/size.height.coerceAtLeast(1f)).coerceIn(0f,.4f)
        scaleX=1f+.04f*fraction
        scaleY=1f+.10f*fraction
    }
    return content.pointerInput(expand,track,animated) {
        var x = 0f
        var y = 0f
        val threshold = 42.dp.toPx()
        var horizontal:Boolean?=null
        detectDragGestures(onDragStart = { x = 0f; y = 0f; horizontal=null },
            onDragCancel = { displacement=Offset.Zero }, onDragEnd = {
            displacement=Offset.Zero
            if (horizontal==true) {
                if (x < -threshold) latest.next?.invoke() else if (x > threshold) latest.previous?.invoke()
            } else if ((if (expand) -y else y) > threshold) action()
        }) { change, delta ->
            x += delta.x
            y += delta.y
            if(horizontal==null && maxOf(kotlin.math.abs(x),kotlin.math.abs(y))>=8.dp.toPx())
                horizontal=kotlin.math.abs(x)>kotlin.math.abs(y)
            if(animated) {
                displacement=if(horizontal==true)
                    Offset((x*.22f).coerceIn(-threshold,threshold),0f)
                else Offset(0f,(y*.32f).coerceIn(-threshold*.6f,0f))
            }
            if (expand || y >= 0 || kotlin.math.abs(x) > kotlin.math.abs(y)) change.consume()
        }
    }
}
