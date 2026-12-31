package dev.localaudio.player.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.localaudio.player.ui.theme.*

import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.saveable.rememberSaveable
import dev.localaudio.player.data.*
import dev.localaudio.player.data.playlist.PlaylistStore
import kotlinx.coroutines.*

private data class Shelf(val duration:Long, val recent:List<TrackEntity>, val artists:Int, val albums:Int)

@Composable
internal fun AfterglowHome(loaded: Boolean, tracks:List<TrackEntity>, index:Lazy<AlbumIndex>, artists:Lazy<List<ArtistCount>>,
    tags:Map<Long,TrackEnrichment>,
    current:TrackEntity?, t:Transport, position:Long, duration:Long,
    library:()->Unit, category:(LibraryTab)->Unit, search:()->Unit, settings:()->Unit, addMusic:()->Unit,
    player:()->Unit, lyrics:()->Unit, openAlbum:(TrackEntity)->Unit, play:(List<TrackEntity>,Int)->Unit) {
    val shelf by key(index, loaded) {
        produceState<Shelf?>(null) {
            if (loaded) value = withContext(Dispatchers.Default) {
                val albums = index.value
                Shelf(tracks.sumOf { it.durationMs.coerceAtLeast(0) },
                    tracks.asReversed().asSequence().distinctBy { albums.keyOf(it.id) }.take(14).toList(),
                    artists.value.size, albums.size)
            }
        }
    }
    val historyPrefs=rememberPrefs("recent")
    val recentIds=remember(current?.id,t.playing) {
        historyPrefs.getString("ids","").orEmpty().split(',').mapNotNull(String::toLongOrNull).distinct()
    }
    val listened by key(index, recentIds, loaded) {
        produceState<List<TrackEntity>>(emptyList()) {
            if (loaded && recentIds.isNotEmpty()) value=withContext(Dispatchers.Default) {
                val albums = index.value
                val wanted = recentIds.toHashSet()
                val byId = tracks.asSequence().filter { it.id in wanted }.associateBy { it.id }
                recentIds.mapNotNull { byId[it] }.distinctBy { albums.keyOf(it.id) }.take(14)
            }
        }
    }
    var recentMode by rememberSaveable { mutableStateOf(false) }
    // Repository order is (addedOrder, id); corrections preserve it. This is
    // exactly the first item of the reverse distinct-by-album shelf, even on
    // a tie. Show the real, actionable song without waiting for artist counts.
    val featured = current ?: tracks.lastOrNull()
    val uri = featured?.let { LibraryRepository.trackUri(it.id) }
    val art = featured?.let { tags[it.id]?.coverFile }
    val bitmap = rememberArtworkBitmap(featured?.id ?: -1,uri,coverFile=art)
    val ink = rememberSleeveInk(bitmap)
    val light = TextPrimary.luminance() < .5f
    val highlight = if (light) lerp(ink.primary,Color.Black,.5f) else lerp(ink.primary,Color.White,.18f)
    val order = LibraryTab.parseOrder(rememberPrefs("library_view").getString(LibraryTab.PREFS_KEY,null))
    val focusLabels = listOf("DSD","24 位及以上","96 kHz 及以上","本地歌词","已收藏")
    var mask by rememberSaveable { mutableIntStateOf(0) }
    val fav = playlistSnapshot()[PlaylistStore.FAVORITES].orEmpty()
    val results by produceState<Pair<Int,List<TrackEntity>>?>(null, tracks, mask, fav) {
        val selected = mask
        if (selected == 0) {
            value = null
            return@produceState
        }
        value = selected to withContext(Dispatchers.Default) {
            val favorites = if (selected and 16 == 0) emptySet() else fav.toHashSet()
            tracks.filter { song ->
                (selected and 1 == 0 || song.looksLikeDsd()) &&
                (selected and 2 == 0 || !song.looksLikeDsd() && song.bitDepth >= 24) &&
                (selected and 4 == 0 || song.sampleRate >= 96000) &&
                (selected and 8 == 0 || song.localLyrics.isNotBlank()) &&
                (selected and 16 == 0 || song.id in favorites)
            }
        }
    }
    val list = results?.takeIf { it.first == mask }?.second
    var hour by remember { mutableIntStateOf(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) }
    LaunchedEffect(Unit) {
        while (true) {
            hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            delay(60_000)
        }
    }
    val greeting = when (hour) {
        in 5..10 -> "早上好"
        in 11..13 -> "中午好"
        in 14..17 -> "下午好"
        in 18..22 -> "晚上好"
        else -> "夜深了"
    }
    Column(Modifier.fillMaxSize().background(Obsidian).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(greeting,Modifier.padding(start=6.dp).weight(1f),fontSize=26.sp,fontWeight=FontWeight.Black,
                color=TextPrimary,maxLines=1,overflow=TextOverflow.Ellipsis)
            IconButton(search) { Icon(Icons.Rounded.Search,"搜索曲库",tint=TextPrimary) }
            IconButton(settings) { Icon(Icons.Rounded.Settings,"设置",tint=TextPrimary) }
            IconButton(library) { Icon(Icons.Rounded.Close,"返回曲库",tint=TextSecondary) }
        }
        // A pending Room snapshot isn't an empty library. Keep the header
        // interactive without laying out the import card and zero totals.
        if (!loaded) {
            Text("正在读取曲库…", Modifier.padding(18.dp), color = TextSecondary)
            return@Column
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=22.dp)) {
            item {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)
                    .clip(RoundedCornerShape(23.dp)).background(lerp(Surface1,ink.primary,if(light) .12f else .145f))
                    .clickable { if (current != null) player() else if (featured != null) openAlbum(featured) else addMusic() }) {
                    val side = minOf(204.dp,maxWidth*.38f)
                    DotPrint(ink,Modifier.align(Alignment.CenterEnd).padding(end=side*.68f).size(side))
                    if (featured != null) Box(Modifier.align(Alignment.CenterEnd).padding(end=13.dp)) {
                        TrackArtwork(featured.id,uri,side,14.dp,coverFile=art)
                        if (current != null) IconButton(lyrics,Modifier.align(Alignment.BottomEnd)) {
                            Icon(Icons.Rounded.Subtitles,"沉浸歌词",
                                Modifier.background(Color.Black.copy(alpha=.64f),CircleShape).padding(7.dp),tint=Color.White)
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(start=16.dp,end=if(featured!=null)side+18.dp else 30.dp,
                        top=17.dp,bottom=13.dp)) {
                        Text(when { current == null -> "新近入库"; t.playing -> "正在播放"; else -> "继续聆听" },
                            color=highlight,fontSize=12.sp,fontWeight=FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Text(featured?.title ?: "本地音乐",color=TextPrimary,fontSize=25.sp,lineHeight=30.sp,
                            fontWeight=FontWeight.Black,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(featured?.artist?.ifBlank { featured.albumArtist }?.ifBlank { featured.album }
                            ?: "添加本地音乐目录",color=TextSecondary,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Spacer(Modifier.height(12.dp))
                        if (current != null) {
                            LinearProgressIndicator(progress={ (position.toFloat()/duration.coerceAtLeast(1)).coerceIn(0f,1f) },
                                modifier=Modifier.fillMaxWidth().height(3.dp),color=highlight,trackColor=Surface3)
                            Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.horizontalScroll(rememberScrollState())) {
                                IconButton(t.toggle,enabled=t.rows.isNotEmpty(),modifier=Modifier.size(48.dp)) {
                                    Icon(if(t.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        if(t.playing)"暂停" else "播放",Modifier.background(highlight,CircleShape).padding(7.dp),tint=Obsidian)
                                }
                                Skip(t,false)
                                Skip(t,true)
                            }
                        } else TextButton({ if(featured==null) addMusic() else openAlbum(featured) }) {
                            Text(if(featured==null)"导入音乐" else "打开专辑",color=highlight)
                        }
                    }
                }
            }
            item {
                val ms = shelf?.duration
                val time = when {
                    ms==null || ms==0L -> "—"
                    ms < 3600000 -> formatMs(ms)
                    else -> "${ms/3600000}h ${ms/60000%60}m"
                }
                BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=17.dp, vertical=10.dp)) {
                    val stats = listOf("歌曲" to tracks.size.toString(), "专辑" to (shelf?.albums?.toString() ?: "—"),
                        "歌手" to (shelf?.artists?.toString() ?: "—"), "总时长" to time)
                    val dots = listOf(ink.primary, ink.second, ink.third, highlight)
                    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                    val columns = if (maxWidth < (334 * scale).dp || time.length > 9) 2 else 4
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        repeat(stats.size / columns) { line ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                repeat(columns) { col ->
                                    val i = line * columns + col
                                    Column(Modifier.weight(if (columns == 4 && i == 3) 1.6f else 1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(Modifier.size(6.dp).background(dots[i], CircleShape))
                                            Text(stats[i].first, Modifier.padding(start=4.dp), color=TextSecondary, fontSize=11.sp)
                                        }
                                        Text(stats[i].second, color=TextPrimary, fontSize=19.sp, fontWeight=FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),Arrangement.spacedBy(7.dp)) {
                    order.forEach { tab ->
                        Text(tab.label,Modifier.clip(CircleShape).background(Surface2).clickable { category(tab) }
                            .heightIn(min=48.dp).wrapContentHeight().padding(horizontal=16.dp),
                            color=TextPrimary,fontWeight=FontWeight.Medium,fontSize=14.sp)
                    }
                }
            }
            if (shelf?.recent?.isNotEmpty()==true) item(key="sleeves") {
                val history=recentMode && listened.isNotEmpty()
                val recent = if(history) listened else shelf?.recent.orEmpty()
                Row(Modifier.fillMaxWidth().padding(start=17.dp,end=8.dp,top=8.dp).heightIn(min=48.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text(if(history) "最近听过" else "新近入库",Modifier.weight(1f),color=TextPrimary,
                        fontWeight=FontWeight.Bold,fontSize=19.sp)
                    if(listened.isNotEmpty()) TextButton({recentMode=!history}) {
                        Icon(if(history) Icons.Rounded.Album else Icons.Rounded.History,null,Modifier.size(18.dp),tint=highlight)
                        Text(if(history) "  新近入库" else "  最近听过",color=highlight)
                    }
                }
                val shelfScroll=rememberLazyListState()
                val historyScroll=rememberLazyListState()
                LazyRow(state=if(history) historyScroll else shelfScroll,
                    contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    items(recent,key={it.id}) { tr ->
                        Column(Modifier.width(126.dp).clickable { openAlbum(tr) }) {
                            TrackArtwork(tr.id,LibraryRepository.trackUri(tr.id),126.dp,12.dp,coverFile=tags[tr.id]?.coverFile)
                            Text(tr.album.ifBlank { tr.title },Modifier.padding(top=6.dp),color=TextPrimary,
                                fontWeight=FontWeight.SemiBold,fontSize=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(tr.albumArtist.ifBlank { tr.artist },color=TextSecondary,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal=17.dp).heightIn(min=50.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text("组合筛选",Modifier.weight(1f),fontSize=19.sp,fontWeight=FontWeight.Bold,color=TextPrimary)
                    if (mask != 0) TextButton({mask=0}) { Text("清除 · ${list?.size ?: "…"}",color=highlight) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),Arrangement.spacedBy(6.dp)) {
                    focusLabels.forEachIndexed { i,label ->
                        val bit = 1 shl i
                        FilterChip(selected=mask and bit != 0,onClick={ mask = mask xor bit },
                            label={Text(label)},shape=CircleShape)
                    }
                }
            }
            if (mask != 0 && list == null) {
                item {
                    Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在筛选…", color = TextSecondary)
                    }
                }
            }
            if(mask!=0 && list!=null) {
                if (list.isEmpty()) item { Text("没有同时满足这些条件的歌曲",Modifier.padding(18.dp),color=TextSecondary) }
                itemsIndexed(list,key={_,tr->tr.id}) { i,tr ->
                    Row(Modifier.fillMaxWidth().clickable { play(list,i) }.padding(horizontal=16.dp,vertical=8.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        TrackArtwork(tr.id,LibraryRepository.trackUri(tr.id),48.dp,8.dp,coverFile=tags[tr.id]?.coverFile)
                        Column(Modifier.weight(1f).padding(start=12.dp)) {
                            Text(tr.title,color=TextPrimary,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(listOf(tr.codec.ifBlank { formatLabel(tr.mimeType) },
                                if (tr.sampleRate>0) "${tr.sampleRate} Hz" else "",
                                if (tr.bitDepth>0) "${tr.bitDepth} bit" else "").filter {it.isNotBlank()}.joinToString(" · "),
                                fontSize=12.sp,color=highlight,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
