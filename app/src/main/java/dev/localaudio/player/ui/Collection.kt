package dev.localaudio.player.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.*
import dev.localaudio.player.playback.PlayMode
import dev.localaudio.player.ui.theme.*

private fun TrackEntity.artists() = artist.split(';','；','、','&').map { it.trim() }
    .filter { it.isNotEmpty() }.distinct().ifEmpty { listOf("未知艺术家") }
private fun TrackEntity.albumKey() = album.ifBlank { "未知专辑" } + " · " +
    albumArtist.ifBlank { artist.ifBlank { "未知艺术家" } }

@Composable
internal fun LibraryScreen(
    tracks: List<TrackEntity>, enrichments: Map<Long, TrackEnrichment>,
    currentMediaId: String?, isPlaying: Boolean, query: String, onQueryChange: (String) -> Unit,
    onAppend: (List<TrackEntity>) -> Unit,
    onScan: () -> Unit, onMatch: (TrackEntity) -> Unit, transport: Transport,
    onPlay: (List<TrackEntity>, Int) -> Unit
) {
    val prefs = rememberPrefs("playlists")
    var lists by remember { mutableStateOf(prefs.all.mapValues { (_, v) ->
        v.toString().split(',').mapNotNull(String::toLongOrNull)
    } + ("收藏" to prefs.getString("收藏","").orEmpty().split(',').mapNotNull(String::toLongOrNull))) }
    fun save(name: String, ids: List<Long>) {
        lists = lists + (name to ids.distinct())
        prefs.edit().putString(name,ids.distinct().joinToString(",")).apply()
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var group by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    var detail by remember { mutableStateOf<TrackEntity?>(null) }
    var naming by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<List<Long>?>(null) }
    val data = remember(tracks,enrichments) {
        tracks.map { t ->
            val e = enrichments[t.id]
            if (e == null) t else t.copy(title=e.title.ifBlank { t.title },artist=e.artist.ifBlank { t.artist },
                album=e.album.ifBlank { t.album })
        }
    }
    val catalog = remember(data,query,tab,group,sort,lists) {
        val matches = if(query.isBlank()) data else data.filter { t -> listOf(t.title,t.artist,t.album,t.albumArtist,t.displayName,t.folder,t.mimeType)
            .any { it.contains(query.trim(),true) } }
        val groups = linkedMapOf<String,MutableList<TrackEntity>>()
        fun put(key:String,t:TrackEntity) { groups.getOrPut(key){mutableListOf()}.add(t) }
        val songs = mutableListOf<TrackEntity>()
        if (tab == 4) {
            val byId = matches.associateBy { it.id }
            for ((name, ids) in lists) {
                val members = ids.mapNotNull { byId[it] }
                if (group == name) songs.addAll(members)
                else if (group.isEmpty() && (query.isBlank() || members.isNotEmpty() || name.contains(query,true)))
                    groups[name] = members.toMutableList()
            }
        } else for (t in matches) {
            when (tab) {
                0 -> songs.add(t)
                1 -> {
                    val path = t.folder.ifBlank { "未分类" }.trim('/')
                    val prefix = if (group.isEmpty()) "" else "$group/"
                    if (path == group) songs.add(t)
                    else if (path.startsWith(prefix)) put(prefix + path.removePrefix(prefix).substringBefore('/'), t)
                }
                2 -> if (group.isEmpty()) t.artists().forEach { put(it,t) } else if (group in t.artists()) songs.add(t)
                3 -> if (group.isEmpty()) put(t.albumKey(),t) else if (group == t.albumKey()) songs.add(t)
            }
        }
        if (tab != 4) when(sort) {
            0 -> if (tab == 3) songs.sortWith(compareBy({it.discNumber},{it.trackNumber},{it.title}))
                else songs.sortBy { it.title.lowercase() }
            1 -> songs.sortBy { it.artist }
            2 -> songs.sortByDescending { it.durationMs }
        }
        groups.toSortedMap().toList() to songs.toList()
    }
    val (groups,songs) = catalog
    fun up() { group = if (tab == 1) group.substringBeforeLast('/',"") else "" }
    BackHandler(group.isNotBlank()) { up() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("曲库 · ${tracks.size}",Modifier.weight(1f),color=TextPrimary,style=MaterialTheme.typography.titleMedium)
            IconButton({search=!search; if(!search)onQueryChange("")}) { Icon(Icons.Rounded.Search,"搜索",tint=TextPrimary) }
            TextButton(onScan) { Text("导入音乐") }
        }
        if(search) OutlinedTextField(query,onQueryChange,Modifier.fillMaxWidth().padding(horizontal=16.dp),
            placeholder={Text("歌曲、专辑、歌手或格式")},singleLine=true)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=6.dp)) {
            listOf("歌曲","文件夹","歌手","专辑","歌单").forEachIndexed { i, name ->
                TextButton({tab=i;group="";sort=0},contentPadding=PaddingValues(horizontal=9.dp)) {
                    Text(name,color=if(i==tab) Amber else TextSecondary)
                }
            }
        }
        if (group.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            IconButton({up()}) { Icon(Icons.Rounded.KeyboardArrowLeft,"上一级") }
            val parts = if(tab==1) group.split('/') else listOf(group)
            parts.forEachIndexed { i, s -> TextButton({group=parts.take(i+1).joinToString("/")}) {Text("› $s")} }
        }
        if (tab==4) Row {
            TextButton({naming=""}) { Text("新建歌单") }
            if(group.isNotBlank() && group!="收藏") TextButton({naming=group}) {Text("重命名")}
            if(group.isNotBlank() && query.isEmpty()) Text("离线 ${lists[group].orEmpty().size - songs.size} 首",Modifier.padding(12.dp))
        }
        if(songs.isNotEmpty()) Row(Modifier.padding(horizontal=8.dp).horizontalScroll(rememberScrollState()),
            verticalAlignment=Alignment.CenterVertically) {
            TextButton({onPlay(songs,0)}) {Text("播放 ${songs.size} 首")}
            IconButton({
                val pool = if (dev.localaudio.player.audio.UsbDirectPlayer.isEnabled()) songs else songs.filterNot { it.looksLikeDsd() }
                if (pool.isEmpty()) onPlay(songs,0) else {
                    transport.change(PlayMode.SHUFFLE)
                    onPlay(pool,pool.indices.random())
                }
            }) {Icon(Icons.Rounded.Shuffle,"随机播放")}
            IconButton({onAppend(songs)}) {Icon(Icons.Rounded.Add,"加入播放队列")}
            IconButton({target=songs.map { it.id }}) {Icon(Icons.Rounded.PlaylistAdd,"加入歌单")}
            if(tab!=4) TextButton({sort=(sort+1)%3}) {Text(listOf(if(tab==3)"曲序" else "标题","歌手","时长")[sort]+" ↕")}
        }
        if(groups.isEmpty() && songs.isEmpty()) Column(Modifier.fillMaxWidth().padding(20.dp).verticalScroll(rememberScrollState())) {
            Text(when {query.isNotBlank()->"未找到匹配的曲目";tab==4->"在歌曲右侧的更多菜单中加入歌单";else->"选择本机音频文件或音乐目录开始收听"},color=TextSecondary)
            TextButton(onScan){Text("导入音乐")}
        }
        key(tab,group,sort) {
            LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=12.dp)) {
                items(groups,key={it.first}) { (name, items) ->
                    Row(Modifier.fillMaxWidth().clickable {group=name}.padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                        val first = items.firstOrNull()
                        if(first != null && tab!=1) TrackArtwork(first.id,LibraryRepository.trackUri(first.id),48.dp,
                            coverFile=enrichments[first.id]?.coverFile)
                        else Icon(if(tab==1) Icons.Rounded.Folder else Icons.Rounded.LibraryMusic,null,Modifier.size(46.dp),tint=Amber)
                        Text(if(tab==1) name.substringAfterLast('/') else name,Modifier.weight(1f).padding(horizontal=12.dp),
                            maxLines=2,overflow=TextOverflow.Ellipsis,color=TextPrimary)
                        Text("${items.size} 首",color=TextSecondary)
                    }
                }
                itemsIndexed(songs,key={_,t->t.id}) { i,t ->
                    TrackRow(t,enrichments[t.id],currentMediaId==t.id.toString(),isPlaying,{detail=t}) {onPlay(songs,i)}
                }
            }
        }
    }
    detail?.let { t ->
        val meta = enrichments[t.id]
        AlertDialog(onDismissRequest={detail=null},title={Text(t.title)},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(listOf(t.artist,t.album,t.albumArtist.takeIf { it.isNotBlank() }?.let { "专辑艺人 · "+it }.orEmpty(),
                    if(t.discNumber>0 || t.trackNumber>0) "碟号 ${t.discNumber} · 曲序 ${t.trackNumber}" else "",t.folder,t.displayName,t.mimeType,formatMs(t.durationMs),"${t.sizeBytes} B",
                    if(t.sampleRate>0)"${t.sampleRate} Hz · ${t.bitDepth} bit" else "解码能力以实际协商为准",
                    meta?.let { "${it.source} · 置信度 ${it.confidence}" }.orEmpty()).filter { it.isNotBlank() }.joinToString("\n"))
                TextButton({save("收藏",lists["收藏"].orEmpty()+t.id);detail=null}) { Text("加入收藏") }
                TextButton({onAppend(listOf(t));detail=null}) {Text("加入播放队列")}
                TextButton({target=listOf(t.id);detail=null}) {Text("加入歌单")}
                if(tab==4 && group.isNotBlank()) {
                    val ids=lists[group].orEmpty()
                    val index=ids.indexOf(t.id)
                    Row {
                        for(dir in listOf(-1,1)) TextButton({
                            save(group,ids.toMutableList().apply { add(index+dir,removeAt(index)) });detail=null
                        },enabled=index+dir in ids.indices){Text(if(dir<0)"上移" else "下移")}
                        TextButton({save(group,ids-t.id);detail=null}) {Text("移出")}
                    }
                }
                TextButton({detail=null;onMatch(t)}) {Text("校正资料与在线匹配")}
            }
        },confirmButton={TextButton({detail=null}) {Text("完成")}})
    }
    target?.let { ids ->
        AlertDialog(onDismissRequest={target=null},title={Text("加入歌单")},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                lists.forEach { (name,old) -> TextButton({save(name,old+ids);target=null}){Text(name)} }
            }
        },confirmButton={TextButton({naming=""}) {Text("新建歌单")}})
    }
    naming?.let { old ->
        var name by remember {mutableStateOf(old)}
        AlertDialog(onDismissRequest={naming=null},title={Text("歌单名称")},text={
            OutlinedTextField(name,{name=it.take(48)},singleLine=true)
        },confirmButton={TextButton({
            val newName=name.trim()
            save(newName,lists[old] ?: target.orEmpty())
            if(old.isNotBlank()) { prefs.edit().remove(old).apply(); lists=lists-old;group=newName }
            naming=null;target=null
        },enabled=name.isNotBlank() && name.trim() !in lists){Text("保存")}})
    }
}

@Composable
internal fun rememberPrefs(name:String) = LocalContext.current.getSharedPreferences(name, Context.MODE_PRIVATE)
