package dev.localaudio.player.ui

import android.content.Context
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.saveable.rememberSaveable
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
    controller: MediaController?, usb: UsbDirectState, metadata: Map<Long, TrackEnrichment>, library: Map<Long, TrackEntity>,
    onBrowse: () -> Unit = {}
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
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { settings, key ->
            if (key == "mode") PlayMode.entries.find { it.name == settings.getString(key, null) }?.let { mode = it }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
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
    val rows = remember(direct, if(direct) queue.items else system, metadata, library) {
        fun display(rawId:String,title:String,artist:String):QueueRow {
            val id = rawId.toLongOrNull()
            val info = metadata[id]
            val local = library[id]
            return QueueRow(rawId,title=info?.title ?: local?.title ?: title,
                artist=dev.localaudio.player.data.MatchRules.artistLabel(info?.artist ?: local?.artist ?: artist,
                    info?.albumArtist.orEmpty().ifBlank { local?.albumArtist.orEmpty() }),
                album=info?.album ?: local?.album.orEmpty(),
                duration=local?.durationMs ?: 0L,cover=info?.coverFile)
        }
        if(direct) queue.items.map { display(it.id.toString(),it.title,it.artist) }
        else system.map { display(it.id,it.title,it.artist) }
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
                else if (!dev.localaudio.player.playback.PlaybackService.toggleMixer()) { if (c.playWhenReady) c.pause() else c.play() }
            }
        },
        change = ::applyMode, show = { visible = true },
        select = { i ->
            if (direct) UsbDirectPlayer.select(context, i)
            else { c?.seekToDefaultPosition(i); c?.play() }
        },
        remove = ::removeRow,
        move = { a, b ->
            val expected=rows.getOrNull(a)?.id
            if(expected!=null && b in rows.indices && a!=b) {
                if(direct) {
                    val snapshot=UsbDirectPlayer.queue.value.items
                    if(snapshot.size==rows.size && snapshot[a].id.toString()==expected) UsbDirectPlayer.move(a,b)
                } else if(c!=null && c.isConnected && c.mediaItemCount==rows.size &&
                    c.getMediaItemAt(a).mediaId==expected) c.moveMediaItem(a,b)
            }
        }
    )
    if (visible) {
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
        QueueSheet(transport,library,metadata,::reorder,onBrowse) { visible = false }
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
private fun QueueSheet(t: Transport, library:Map<Long,TrackEntity>, metadata:Map<Long,TrackEnrichment>,
    reorder:(List<Long>)->Boolean, onBrowse: () -> Unit, dismiss: () -> Unit) {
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
        val reduced=rememberReduceMotion()
        var saving by remember { mutableStateOf<List<Long>?>(null) }
        var finding by rememberSaveable { mutableStateOf(false) }
        var expanded by remember(t.rows) { mutableStateOf<String?>(null) }
        var marked by remember(t.rows) { mutableIntStateOf(-1) }
        LaunchedEffect(marked,finding) {
            if(marked>=0 && !finding) {
                kotlinx.coroutines.delay(1800)
                marked=-1
            }
        }
        val unique=remember(t.rows) {
            val seen=HashSet<String>()
            t.rows.all { seen.add(it.id) }
        }
        val localIds=remember(t.rows,library) {
            t.rows.all { row -> row.id.toLongOrNull()?.let { library.containsKey(it) } == true }
        }
        fun locate(i:Int) {
            if(i !in t.rows.indices) return
            expanded=null
            marked=i
            scope.launch {
                if(reduced || kotlin.math.abs(i-state.firstVisibleItemIndex)>14) state.scrollToItem(i)
                else state.animateScrollToItem(i)
            }
        }
        saving?.let { selection -> PlaylistDestination(selection) { saving=null } }
        if(sorting && (!unique || !localIds || t.rows.size<2)) LaunchedEffect(Unit) { sorting=false }
        else if (sorting) {
            val ids = remember(t.rows) { t.rows.map { it.id.toLong() } }
            val tracks = remember(ids,library,metadata) { ids.map { library.getValue(it).resolved(metadata[it]) } }
            ReorderDialog("队列",ids,tracks,{sorting=false}) { next ->
            when {
                next == ids -> true
                reorder(next) -> {
                    undoText="已按指定顺序排列"
                    undo={
                        if(latest.rows.size!=next.size || next.indices.any { latest.rows[it].id.toLongOrNull()!=next[it] }) false
                        else reorder(ids)
                    }
                    true
                }
                else -> false
            }
            }
        }
        if(finding) {
            androidx.activity.compose.BackHandler { finding=false;marked=-1 }
            QueueFinder(t.rows,::locate) { finding=false;marked=-1 }
        }
        else Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if(t.index in t.rows.indices) "${t.index+1} / ${t.rows.size}" else "队列 · ${t.rows.size}",
                    color=TextPrimary,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleMedium)
                Text(t.mode.label,color=TextSecondary,maxLines=1,overflow=TextOverflow.Ellipsis,
                    style=MaterialTheme.typography.bodySmall)
            }
            val canFind = t.rows.isNotEmpty()
            val canSave = t.rows.isNotEmpty() && localIds
            val canSort = t.rows.size > 1 && unique && localIds
            val canLocate = t.index in t.rows.indices
            val offTint = TextTertiary.copy(alpha = .38f)
            IconButton({finding=true;expanded=null},enabled=canFind) {
                Icon(Icons.Rounded.Search,"队列内查找",tint=if (canFind) TextPrimary else offTint)
            }
            IconButton({saving=t.rows.mapNotNull { it.id.toLongOrNull() }},enabled=canSave) {
                Icon(Icons.Rounded.PlaylistAdd,"将队列保存为歌单",tint=if (canSave) TextPrimary else offTint)
            }
            IconButton({sorting=true},enabled=canSort) {
                Icon(Icons.Rounded.Sort,"排列队列",tint=if (canSort) TextPrimary else offTint)
            }
            IconButton({locate(t.index)},enabled=canLocate) {
                Icon(Icons.Rounded.MyLocation,"定位当前",tint=if (canLocate) Amber else offTint)
            }
        }

        fun rememberMove(id: String, origin: Int) {
            undoText="已调整队列顺序"
            undo={
                val now=latest.rows.indexOfFirst { it.id == id }
                if (now < 0 || origin !in latest.rows.indices || latest.rows.count { it.id==id }!=1) false else {
                    latest.move(now,origin)
                    true
                }
            }
        }
        var removing by remember(t.rows) { mutableIntStateOf(-1) }
        fun removeAt(i:Int) {
            val row=latest.rows.getOrNull(i) ?: return
            if(!unique || row.id!=t.rows.getOrNull(i)?.id) return
            val reverse=latest.remove(i) ?: return
            undoText="已移出 · " + row.title.take(28)
            undo=reverse
            expanded=null
        }
        if(removing in t.rows.indices) AlertDialog(
            onDismissRequest={removing=-1},title={Text("移出当前曲目？")},
            text={Text("可能切换到其他歌曲或停止播放。原文件会保留。")},
            confirmButton={TextButton({
                val target=removing
                removing=-1
                if(target==latest.index) removeAt(target)
            }) { Text("移出队列",color=Danger) }},
            dismissButton={TextButton({removing=-1}) { Text("取消") }})
        val toastContext = LocalContext.current
        val restore = undo
        if (restore != null) Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text(undoText,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,color=TextSecondary)
            TextButton({
                if (!restore()) android.widget.Toast.makeText(toastContext,"队列已变化，无法撤销",android.widget.Toast.LENGTH_SHORT).show()
                undo=null
            }) { Text("撤销") }
        } else if(!finding) Text(when {
            !unique -> "存在重复曲目，已停用排序和移除"
            !localIds -> "队列含曲库外条目，已停用保存歌单与排列"
            else -> "左滑展开操作 · 拖动手柄排序"
        },
            Modifier.padding(horizontal = 20.dp, vertical = 10.dp), color = TextSecondary,
            style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false).heightIn(max=620.dp), state = state) {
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
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { dismiss(); onBrowse() }) { Text("去曲库选歌") }
                    }
                }
            }
            itemsIndexed(t.rows, key = { idx, row -> if(unique) row.id else "$idx|${row.id}" }) { i, row ->
                val active = i == t.index
                val identity=if(unique) row.id else "$i|${row.id}"
                val open=expanded==identity
                fun moveTo(dest:Int) {
                    if(!unique || i==dest || dest !in latest.rows.indices || latest.rows.getOrNull(i)?.id!=row.id) return
                    rememberMove(row.id,i)
                    expanded=null
                    latest.move(i,dest)
                }
                val placement=if(reduced) Modifier else Modifier.animateItem(
                    fadeInSpec=null,placementSpec=tween(160),fadeOutSpec=null)
                Column(placement.fillMaxWidth().queueSwipe(identity) { show ->
                    expanded=if(show) identity else null
                }) {
                Row(Modifier.fillMaxWidth().heightIn(min = 68.dp)
                    .background(when {
                        marked==i -> Amber.copy(alpha=.17f)
                        active -> RowCurrentTint
                        else -> Surface1
                    }),
                    verticalAlignment = Alignment.CenterVertically) {
                    if(unique) Icon(Icons.Rounded.DragHandle, "拖动排序", Modifier.size(48.dp)
                        .semantics {
                            customActions = listOf(
                                CustomAccessibilityAction("上移") { if (i > 0) { rememberMove(row.id,i); t.move(i, i-1) }; i > 0 },
                                CustomAccessibilityAction("下移") { if (i < t.rows.lastIndex) { rememberMove(row.id,i); t.move(i, i+1) }; i < t.rows.lastIndex }
                            )
                        }
                        .pointerInput(row.id) {
                            var distance = 0f
                            var origin = 0
                            var lastTarget = -1
                            var step = 68.dp.toPx()
                            detectDragGestures(onDragStart = {
                                distance = 0f
                                origin = latest.rows.indexOfFirst { it.id == row.id }
                                lastTarget=origin
                                // Rows can grow past 68dp with large fonts; track the measured row height.
                                val measured = state.layoutInfo.visibleItemsInfo
                                    .firstOrNull { it.index == origin }?.size?.toFloat()
                                if (measured != null && measured > 0f) step = measured
                            }) { change, delta ->
                                change.consume()
                                distance += delta.y
                                val to = (origin + (distance / step).roundToInt())
                                    .coerceIn(0, latest.rows.lastIndex.coerceAtLeast(0))
                                if (origin<0 || to==lastTarget) return@detectDragGestures
                                val from=if(latest.rows.getOrNull(lastTarget)?.id==row.id) lastTarget
                                    else latest.rows.indexOfFirst { it.id==row.id }
                                lastTarget=to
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
                    Column(Modifier.weight(1f).combinedClickable(
                        onClick={
                            if(open) expanded=null
                            else if(latest.rows.getOrNull(i)?.id==row.id) { latest.select(i); dismiss() }
                        },
                        onLongClickLabel="队列操作",
                        onLongClick={expanded=if(open) null else identity})
                            .padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.Center) {
                        Text(row.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = if (active) Amber else TextPrimary)
                        Text((if (active) "当前 · " else "") + listOf(row.artist.ifBlank { "未知歌手" },row.album).filter { it.isNotBlank() }.joinToString(" · "), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                    if (row.duration>0) Text(formatMs(row.duration),color=TextSecondary,style=TimeStyle)
                    IconButton(onClick = { expanded=if(open) null else identity }) {
                        Icon(if(open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.MoreVert,
                            if(open) "收起操作" else "队列操作", tint = TextSecondary)
                    }
                }
                AnimatedVisibility(open,enter=expandVertically(tween(if(reduced) 0 else 175)),
                    exit=shrinkVertically(tween(if(reduced) 0 else 135))) {
                    val after=if(i<t.index) t.index else t.index+1
                    val songId=row.id.toLongOrNull()
                    QueueCommands(
                        next=if(unique && !active && t.index>=0 && after in t.rows.indices && after!=i)
                            ({ moveTo(after) }) else null,
                        end=if(unique && i!=t.rows.lastIndex) ({moveTo(t.rows.lastIndex)}) else null,
                        save=if(songId!=null && songId in library) ({saving=listOf(songId);expanded=null}) else null,
                        remove=if(unique) ({
                            if(latest.index==i) removing=i else removeAt(i)
                        }) else null)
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
