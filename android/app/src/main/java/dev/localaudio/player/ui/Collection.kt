package dev.localaudio.player.ui

import android.content.Context
import kotlinx.coroutines.launch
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.*
import dev.localaudio.player.playback.PlayMode
import dev.localaudio.player.ui.theme.*

private fun TrackEntity.artists() = MatchRules.artists(artist).ifEmpty { listOf("未知艺术家") }

@Composable
internal fun LibraryScreen(
    tracks: List<TrackEntity>, enrichments: Map<Long, TrackEnrichment>,
    currentMediaId: String?, isPlaying: Boolean, query: String, onQueryChange: (String) -> Unit,
    onNext: (TrackEntity) -> Unit, onOnline: () -> Unit,
    onAppend: (List<TrackEntity>) -> Unit,
    onScan: () -> Unit, onMatch: (TrackEntity) -> Unit, transport: Transport,
    onPlay: (List<TrackEntity>, Int) -> Unit,
    onOpenAlbum: ((AlbumKey) -> Unit)? = null,
    onOpenArtist: ((String) -> Unit)? = null
) {
    val prefs = rememberPrefs("playlists")
    var lists by remember { mutableStateOf(prefs.all.mapValues { (_, v) ->
        v.toString().split(',').mapNotNull(String::toLongOrNull)
    } + ("收藏" to prefs.getString("收藏","").orEmpty().split(',').mapNotNull(String::toLongOrNull))) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { store, key ->
            if (key != null) {
                val saved = store.getString(key,null)
                lists = if (saved == null) lists-key else lists+(key to saved.split(',').mapNotNull(String::toLongOrNull))
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var undo by remember { mutableStateOf<Pair<String,List<Long>>?>(null) }
    val context = LocalContext.current
    fun save(name: String, ids: List<Long>) {
        val old=lists[name]
        undo=if(old!=null && old!=ids.distinct()) name to old else null
        val duplicates=ids.size-ids.distinct().size
        android.widget.Toast.makeText(context,"$name · ${ids.distinct().size} 首" +
            if(duplicates>0) "，跳过 $duplicates 首重复曲目" else "", android.widget.Toast.LENGTH_SHORT).show()
        lists = lists + (name to ids.distinct())
        prefs.edit().putString(name,ids.distinct().joinToString(",")).apply()
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var group by rememberSaveable { mutableStateOf("") }
    val orders = rememberPrefs("library_sort")
    val root = tab in 1..3 && group.isEmpty()
    val orderKey = "view_$tab" + if (root) "_groups" else "_songs"
    var sort by remember(orderKey) {
        val default = if (root) SortField.GROUP else SortField.TITLE
        mutableStateOf(BrowseOrder.read(orders.getString(orderKey,null), default))
    }
    fun choose(order: BrowseOrder) {
        sort=order
        orders.edit().putString(orderKey,order.encode()).apply()
    }
    var search by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    var detail by remember { mutableStateOf<TrackEntity?>(null) }
    var naming by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<List<Long>?>(null) }
    val history = rememberPrefs("recent")
    var recent by remember { mutableStateOf(history.getString("ids","").orEmpty()) }
    var added by remember { mutableStateOf(history.getString("added","").orEmpty()) }
    DisposableEffect(history) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key=="added") added=prefs.getString("added","").orEmpty()
            if (key=="ids") recent=prefs.getString("ids","").orEmpty()
        }
        history.registerOnSharedPreferenceChangeListener(listener)
        onDispose { history.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var choosing by remember(tab,group,query) { mutableStateOf(false) }
    var selected by remember(tab,group,query) { mutableStateOf(emptySet<Long>()) }
    var cleaning by remember { mutableStateOf<String?>(null) }
    cleaning?.let { name ->
        val ids = lists[name].orEmpty()
        val known = tracks.mapTo(hashSetOf()) { it.id }
        val missing = ids.withIndex().filter { it.value !in known }
        AlertDialog(onDismissRequest={ cleaning=null }, title={ Text("检查失效引用") }, text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("若存储设备未连接或授权已变更，请先重新扫描。只移除歌单引用，可撤销。")
                missing.forEach { Text("第 ${it.index + 1} 首 · ID ${it.value}") }
            }
        }, confirmButton={
            TextButton({ save(name, ids.filter { it in known }); cleaning=null },
                enabled=known.isNotEmpty() && missing.isNotEmpty()) { Text("移除失效引用") }
        }, dismissButton={ TextButton({ cleaning=null }) { Text("取消") } })
    }
    val data = remember(tracks,enrichments) {
        tracks.map { t ->
            val e = enrichments[t.id]
            if (e == null) t else t.copy(title=e.title.ifBlank { t.title },artist=e.artist.ifBlank { t.artist },
                album=e.album.ifBlank { t.album },albumArtist=e.albumArtist.ifBlank { t.albumArtist })
        }
    }
    val albumIndex = remember(data) { AlbumGrouping.index(data) }
    LaunchedEffect(albumIndex, tab, group) {
        if (tab == 3 && group.isNotEmpty() && !albumIndex.contains(group)) group = ""
    }
    var deleting by remember(group) { mutableStateOf(false) }
    if (deleting) AlertDialog(onDismissRequest={deleting=false},title={Text("删除歌单？")},text={
        Text("将删除「$group」及其中的 ${lists[group].orEmpty().size} 条引用，原始音乐文件会保留。")
    },confirmButton={
        TextButton({
            val name=group
            if (name.isNotBlank() && name!="收藏") {
                undo=name to lists[name].orEmpty()
                prefs.edit().remove(name).apply()
                lists=lists-name
                deleting=false
                group=""
            }
        }) { Text("删除歌单",color=Danger) }
    },dismissButton={TextButton({deleting=false}) { Text("取消") }})
    var sortingList by remember(group) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var export by remember { mutableStateOf<List<TrackEntity>>(emptyList()) }
    val createFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        val items = export
        export=emptyList()
        if (uri != null && items.isNotEmpty()) scope.launch {
            val message = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val text = playlistText(items.map { it to LibraryRepository.trackUri(it.id).toString() })
                    requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter(Charsets.UTF_8).use { it.write(text) }
                }
                "已导出 ${items.size} 首 · 仅含本机引用"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { "导出失败，请检查保存位置" }
            android.widget.Toast.makeText(context,message,android.widget.Toast.LENGTH_LONG).show()
        }
    }
    if (sortingList) ReorderDialog("歌单",lists[group].orEmpty(),data,{ sortingList=false }) {
        if (it != lists[group]) save(group,it)
    }
    val albumView = tab == 3 && !root
    val albumKey = remember(group) { AlbumKey.decode(group) }
    val members = remember(albumIndex,albumView,albumKey) {
        if (albumView && albumKey != null) data.filter { albumIndex.keyOf(it.id) == albumKey } else emptyList()
    }
    val albumTitle = remember(albumKey,members) {
        albumKey?.let { AlbumGrouping.albumTitle(it,members) } ?: AlbumGrouping.UNKNOWN_ALBUM
    }
    val verified = if (albumView) key(members) { rememberAlbumOrder(members) } else null
    val albumPending = albumView && verified?.ready != true
    val ranks = remember(verified?.order) {
        verified?.order?.ids?.mapIndexed { i,id -> id to i+1 }?.toMap().orEmpty()
    }
    val snapshot = remember(data,query,tab,group,sort,lists,recent,verified?.order,albumIndex) {
        BrowseSnapshot(data,query,tab,group,sort,lists,recent,verified?.order,albumIndex)
    }
    val catalog by produceState<BrowseResult?>(null,snapshot) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { snapshot.build() }
    }
    val current = if (albumPending) null else catalog?.takeIf { it.owner === snapshot }
    val groups = current?.groups.orEmpty()
    val songs = current?.songs.orEmpty()
    fun up() { group = if (tab == 1) group.substringBeforeLast('/',"") else "" }
    BackHandler(group.isNotBlank()) { up() }
    BackHandler(choosing) { choosing=false;selected=emptySet() }
    val batch = if(choosing) songs.filter { it.id in selected } else songs
    val scroll = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("曲库 · ${tracks.size}",Modifier.weight(1f),color=TextPrimary,style=MaterialTheme.typography.titleMedium)
            if (verified != null) verified.action() else if (tab < 4) {
                var sorting by remember(orderKey) { mutableStateOf(false) }
                Box {
                    IconButton({sorting=true}) {
                        Icon(Icons.Rounded.Sort,"排序 · " + sort.field.label + if(sort.descending)" · 降序" else " · 升序")
                    }
                    DropdownMenu(sorting,{sorting=false},containerColor=Surface1) {
                        if (!root) SortField.entries.filter { it != SortField.GROUP }.forEach { field ->
                            DropdownMenuItem({Text(field.label,color=if(sort.field==field) Amber else TextPrimary)},
                                {choose(sort.copy(field=field));sorting=false})
                        }
                        if (!root) HorizontalDivider()
                        listOf(false,true).forEach { desc ->
                            DropdownMenuItem({Text(if(desc)"降序" else "升序",color=if(sort.descending==desc) Amber else TextPrimary)},
                                {choose(sort.copy(descending=desc));sorting=false})
                        }
                    }
                }
            }
            IconButton({search=!search; if(!search)onQueryChange("")}) { Icon(Icons.Rounded.Search,"搜索",tint=TextPrimary) }
            TextButton(onScan) { Text("导入音乐") }
        }
        if(search) OutlinedTextField(query,onQueryChange,Modifier.fillMaxWidth().padding(horizontal=16.dp),
            placeholder={Text("歌曲、专辑、歌手或格式")},singleLine=true)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=6.dp)) {
            listOf("歌曲","文件夹","歌手","专辑","歌单","最近").forEachIndexed { i, name ->
                TextButton({tab=i;group=""},contentPadding=PaddingValues(horizontal=9.dp)) {
                    Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(name,color=if(i==tab) Amber else TextSecondary)
                        Spacer(Modifier.height(4.dp))
                        Box(Modifier.width(18.dp).height(2.dp).background(if(i==tab) Amber else androidx.compose.ui.graphics.Color.Transparent))
                    }
                }
            }
        }
        if (group.isNotEmpty() && tab!=4) Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            IconButton({up()}) { Icon(Icons.Rounded.KeyboardArrowLeft,"上一级") }
            if (tab == 3) {
                TextButton({ group = "" }) { Text("› $albumTitle") }
            } else {
                val parts = if(tab==1) group.split('/') else listOf(group)
                parts.forEachIndexed { i, s -> TextButton({group=parts.take(i+1).joinToString("/")}) {Text("› $s")} }
            }
        }
        verified?.let { Text(it.message, Modifier.padding(horizontal=18.dp), color=TextSecondary,
            style=MaterialTheme.typography.bodySmall) }
        undo?.let { (name,ids) ->
            TextButton({save(name,ids);undo=null}) {Text("撤销对「$name」的修改",maxLines=1,overflow=TextOverflow.Ellipsis)}
        }
        if(tab==5 && recent.isNotBlank()) TextButton({history.edit().remove("ids").apply()}) {Text("清除最近播放")}
        if (tab==4) Row(Modifier.horizontalScroll(rememberScrollState())) {
            if(group.isEmpty()) TextButton({naming=""}) { Text("新建歌单") }
            else IconButton({up()}) { Icon(Icons.Rounded.KeyboardArrowLeft,"返回歌单") }
            if(group.isNotBlank() && group!="收藏") TextButton({naming=group}) {Text("重命名")}
            if(group.isNotBlank() && group!="收藏") IconButton({deleting=true}) {
                Icon(Icons.Rounded.DeleteOutline,"删除歌单",tint=TextSecondary)
            }
            if(current != null && group.isNotBlank() && query.isEmpty() && lists[group].orEmpty().size > songs.size) TextButton({ cleaning=group }, enabled=tracks.isNotEmpty()) { Text("检查失效引用 · ${lists[group].orEmpty().size - songs.size} 首") }
        }
        if(!albumPending && songs.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                Button(onClick={onPlay(batch,0)},enabled=batch.isNotEmpty() && !albumPending,modifier=Modifier.heightIn(min=48.dp)) {
                    Icon(Icons.Rounded.PlayArrow,null)
                    Text(if(choosing) "播放 ${batch.size}" else "播放全部")
                }
                IconButton({
                    val pool = if (dev.localaudio.player.audio.UsbDirectPlayer.isEnabled()) batch
                        else batch.filterNot { it.looksLikeDsd() }
                    if (pool.isEmpty()) onPlay(batch,0) else {
                        transport.change(PlayMode.SHUFFLE)
                        onPlay(pool,pool.indices.random())
                    }
                },enabled=batch.isNotEmpty() && !albumPending) {Icon(Icons.Rounded.Shuffle,"随机播放")}
                Spacer(Modifier.weight(1f))
                TextButton({choosing=!choosing;selected=emptySet()}) { Text(if(choosing)"完成" else "多选") }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton({menu=true}) {Icon(Icons.Rounded.MoreVert,"列表操作")}
                    DropdownMenu(menu,{menu=false},containerColor=Surface1) {
                        if (tab==4 && group.isNotBlank() && query.isBlank() && !choosing) {
                            DropdownMenuItem({Text("排列歌单")},{menu=false;sortingList=true},enabled=songs.size>1)
                            DropdownMenuItem({Text("导出 M3U8 · 本机引用")},{
                                menu=false
                                export=songs
                                createFile.launch(group.replace('/','_')+".m3u8")
                            },enabled=songs.size==lists[group]?.size)
                        }
                        DropdownMenuItem({Text("音乐资料管理")},{menu=false;onOnline()})
                        DropdownMenuItem({Text("加入播放队列")},{onAppend(batch);menu=false},enabled=batch.isNotEmpty())
                        DropdownMenuItem({Text("加入歌单")},{target=batch.map {it.id};menu=false},enabled=batch.isNotEmpty())
                        DropdownMenuItem({Text(if(choosing)"收藏所选" else "全部收藏")},{
                            save("收藏",lists["收藏"].orEmpty()+batch.map {it.id})
                            menu=false
                        },enabled=batch.isNotEmpty())
                    }
                }
            }
            if(choosing) Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton({selected=if(selected.size==songs.size) emptySet() else songs.map {it.id}.toSet()}) {
                    Text(if(selected.size==songs.size)"取消全选" else "全选")
                }
                TextButton({target=batch.map {it.id}},enabled=batch.isNotEmpty()){Text("加入歌单")}
                if(tab==4 && group.isNotEmpty()) TextButton({
                    save(group,lists[group].orEmpty().filterNot { it in selected })
                    selected=emptySet(); choosing=false
                },enabled=batch.isNotEmpty()) { Text("移出所选") }
                TextButton({onAppend(batch)},enabled=batch.isNotEmpty()){Text("加入队列")}
            }
        }
        if(current == null) {
            if (albumPending) Column(Modifier.fillMaxWidth().padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Text("正在恢复已核对顺序…",color=TextSecondary)
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        else if(groups.isEmpty() && songs.isEmpty()) Column(Modifier.fillMaxWidth().padding(20.dp).verticalScroll(rememberScrollState())) {
            Text(when {tab==5 && query.isBlank()->"最近播放为空";query.isNotBlank()->"未找到匹配的曲目";tab==4->"在歌曲右侧的更多菜单中加入歌单";else->"选择本机音频文件或音乐目录开始收听"},color=TextSecondary)
            TextButton(onScan){Text("导入音乐")}
        }
        if (!albumPending) scroll.SaveableStateProvider("$tab/$group/$sort/${query.isNotBlank()}") {
            if (tab == 3 && group.isEmpty()) {
                val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
                LaunchedEffect(query) { if (query.isNotBlank()) grid.scrollToItem(0) }
                val denseFont = LocalDensity.current.fontScale >= 1.5f
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    columns = if (denseFont) androidx.compose.foundation.lazy.grid.GridCells.Fixed(1)
                        else androidx.compose.foundation.lazy.grid.GridCells.Adaptive(140.dp),
                    state = grid, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    items(groups.size, key={ groups[it].first }) { index ->
                        val (encoded, groupMembers) = groups[index]
                        val key = AlbumKey.decode(encoded) ?: AlbumKey.UNKNOWN
                        val title = AlbumGrouping.albumTitle(key, groupMembers)
                        val artist = AlbumGrouping.artistLabel(groupMembers, key)
                        val cover = groupMembers.firstOrNull { !enrichments[it.id]?.coverFile.isNullOrBlank() }
                            ?: groupMembers.firstOrNull { it.hasEmbeddedArt } ?: groupMembers.first()
                        if (denseFont) {
                            LibraryRowCard(
                                title = title,
                                subtitle = "$artist · ${groupMembers.size} 首",
                                onClick = { if (onOpenAlbum != null) onOpenAlbum(key) else group = encoded },
                                modifier = Modifier.fillMaxWidth(),
                                leading = {
                                    TrackArtwork(
                                        cover.id,
                                        LibraryRepository.trackUri(cover.id),
                                        64.dp,
                                        12.dp,
                                        coverFile = enrichments[cover.id]?.coverFile
                                    )
                                }
                            )
                        } else {
                        AlbumCard(
                            title = title,
                            artist = artist,
                            count = groupMembers.size,
                            onClick = { if (onOpenAlbum != null) onOpenAlbum(key) else group = encoded },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TrackArtwork(
                                cover.id,
                                LibraryRepository.trackUri(cover.id),
                                if (denseFont) 240.dp else 180.dp,
                                14.dp,
                                Modifier.fillMaxSize(),
                                enrichments[cover.id]?.coverFile
                            )
                        }
                        }
                    }
                }
                return@SaveableStateProvider
            }
            val state = rememberLazyListState()
            LaunchedEffect(query) { if (query.isNotBlank()) state.scrollToItem(0) }
            LazyColumn(Modifier.fillMaxSize(),state=state,contentPadding=PaddingValues(horizontal=12.dp,vertical=8.dp)) {
                if(tab==0 && query.isBlank() && !choosing && songs.isNotEmpty()) item {
                    val played = remember(recent,songs) {
                        val byId=songs.associateBy { it.id }
                        recent.split(',').mapNotNull { byId[it.toLongOrNull()] }.take(10)
                    }
                    val latest = remember(added,songs) {
                        val byId=songs.associateBy { it.id }
                        added.split(',').mapNotNull { byId[it.toLongOrNull()] }.take(10)
                    }
                    var showAdded by rememberSaveable { mutableStateOf(false) }
                    val useAdded = latest.isNotEmpty() && (showAdded || played.isEmpty())
                    val featured = (if (useAdded) latest else played).ifEmpty {
                        songs.sortedByDescending { !enrichments[it.id]?.coverFile.isNullOrBlank() }
                            .distinctBy { it.album.ifBlank { it.id.toString() } }.take(10)
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text(when {useAdded->"最近添加";played.isNotEmpty()->"最近播放";else->"本地精选"},
                            Modifier.weight(1f).padding(8.dp),style=MaterialTheme.typography.titleMedium,color=TextPrimary)
                        if (played.isNotEmpty() && latest.isNotEmpty()) TextButton({ showAdded=!useAdded }) {
                            Text(if(useAdded)"最近播放" else "最近添加")
                        }
                    }
                    LazyRow(horizontalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(horizontal=8.dp)) {
                        items(featured,key={it.id}) { t ->
                            Column(Modifier.width(116.dp).clickable { onPlay(songs,songs.indexOf(t)) }) {
                                TrackArtwork(t.id,LibraryRepository.trackUri(t.id),116.dp,16.dp,coverFile=enrichments[t.id]?.coverFile)
                                Spacer(Modifier.height(8.dp))
                                Text(t.title,maxLines=1,overflow=TextOverflow.Ellipsis,color=TextPrimary,style=MaterialTheme.typography.titleSmall)
                                Text(MatchRules.artistLabel(t.artist,t.albumArtist).ifBlank { "未知歌手" },maxLines=1,overflow=TextOverflow.Ellipsis,color=TextSecondary,style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if(group.isNotBlank() && songs.isNotEmpty() && !choosing) item {
                    val cover=songs.firstOrNull { !enrichments[it.id]?.coverFile.isNullOrBlank() } ?: songs.firstOrNull { it.hasEmbeddedArt } ?: songs.first()
                    RecordHeader(group,tab,songs,enrichments[cover.id],cover)
                }
                if(songs.isNotEmpty()) item {
                    val duration = remember(songs) { songs.sumOf { it.durationMs.coerceAtLeast(0L) } }
                    Text("${songs.size} 首   ·   " + if(duration>0) formatMs(duration) else "时长未知",
                        Modifier.padding(horizontal=8.dp,vertical=9.dp),color=TextSecondary,
                        style=MaterialTheme.typography.labelMedium)
                }
                items(groups,key={it.first}) { (name, items) ->
                    Row(Modifier.fillMaxWidth().clickable {
                        if (tab == 2 && onOpenArtist != null) onOpenArtist(name) else group=name
                    }.padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                        val first = items.firstOrNull { !enrichments[it.id]?.coverFile.isNullOrBlank() } ?: items.firstOrNull { it.hasEmbeddedArt } ?: items.firstOrNull()
                        if (tab == 2) Monogram(name, 48.dp)
                        else if(first != null && tab!=1) TrackArtwork(first.id,LibraryRepository.trackUri(first.id),48.dp,
                            coverFile=enrichments[first.id]?.coverFile)
                        else Icon(if(tab==1) Icons.Rounded.Folder else Icons.Rounded.LibraryMusic,null,Modifier.size(46.dp),tint=Amber)
                        Text(if(tab==1) name.substringAfterLast('/') else name,Modifier.weight(1f).padding(horizontal=12.dp),
                            maxLines=2,overflow=TextOverflow.Ellipsis,color=TextPrimary)
                        Text("${items.size} 首",color=TextSecondary)
                    }
                }
                itemsIndexed(songs,key={_,t->t.id}) { i,t ->
                    fun toggle() {
                        selected=if(t.id in selected) selected-t.id else selected+t.id
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        if(choosing) Checkbox(t.id in selected,{toggle()})
                        Box(Modifier.weight(1f)) {
                            val row = if (albumView) ranks[t.id]?.let { t.copy(trackNumber=it,discNumber=0) } ?: t.copy(trackNumber=0,discNumber=0) else t
                            TrackRow(row,enrichments[t.id],currentMediaId==t.id.toString(),isPlaying,{detail=t}) {
                                if(choosing) toggle() else if(!albumPending) onPlay(songs,i)
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(start=72.dp),color=TextSecondary.copy(alpha=.09f))
                }
            }
        }
    }
    detail?.let { selectedTrack ->
        val t=data.firstOrNull { it.id==selectedTrack.id } ?: selectedTrack
        val meta = enrichments[t.id]
        AlertDialog(onDismissRequest={detail=null},title={Text(t.title,maxLines=2,overflow=TextOverflow.Ellipsis)},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val status by AutoMatch.progress.collectAsState()
                if(t.id in status.review) Text("有在线候选待确认",color=Amber)
                status.failures[t.id]?.let { Text(it,color=Danger) }
                Text(listOf(t.artist,t.album,t.albumArtist.takeIf { it.isNotBlank() }?.let { "专辑艺人 · "+it }.orEmpty(),
                    if(t.discNumber>0 || t.trackNumber>0) "碟号 ${t.discNumber} · 曲序 ${t.trackNumber}" else "",t.folder,t.displayName,t.mimeType,formatMs(t.durationMs),"${t.sizeBytes} B",
                    if(t.sampleRate>0)"${t.sampleRate} Hz · ${t.bitDepth} bit" else "解码能力以实际协商为准",
                    meta?.let { if(it.source.startsWith("字段|")) "已校正 · 查看各字段来源" else it.source }.orEmpty()).filter { it.isNotBlank() }.joinToString("\n"))
                TextButton({save("收藏",lists["收藏"].orEmpty()+t.id);detail=null}) { Text("加入收藏") }
                TextButton({onNext(t);detail=null}) {Text("下一首播放")}
                TextButton({onAppend(listOf(t));detail=null}) {Text("加入播放队列")}
                TextButton({target=listOf(t.id);detail=null}) {Text("加入歌单")}
                if(tab==4 && group.isNotBlank()) {
                    val ids=lists[group].orEmpty()
                    val index=ids.indexOf(t.id)
                    Row {
                        for(dir in listOf(-1,1)) TextButton({
                            save(group,ids.toMutableList().apply { add(index+dir,removeAt(index)) });detail=null
                        },enabled=index>=0 && index+dir in ids.indices){Text(if(dir<0)"上移" else "下移")}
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
            if(old.isBlank()) save(newName,target.orEmpty())
            else {
                val ids=lists[old].orEmpty()
                prefs.edit().remove(old).putString(newName,ids.joinToString(",")).apply()
                lists=lists-old+(newName to ids)
                group=newName
                undo=null
            }
            naming=null;target=null
        },enabled=name.isNotBlank() && name.trim() !in lists){Text("保存")}})
    }
}

@Composable
internal fun rememberPrefs(name:String) = LocalContext.current.getSharedPreferences(name, Context.MODE_PRIVATE)

private class BrowseResult(val owner: BrowseSnapshot, val groups: List<Pair<String,List<TrackEntity>>>,
    val songs: List<TrackEntity>)

private class BrowseSnapshot(val data: List<TrackEntity>, val query:String, val tab:Int, val group:String,
    val sort:BrowseOrder, val lists:Map<String,List<Long>>, val recent:String, val albumOrder:AlbumOrder?,
    val albumIndex: AlbumIndex) {
    fun build(): BrowseResult {
        val matches = if(query.isBlank()) data else data.filter { t -> listOf(t.title,t.artist,t.album,t.albumArtist,t.displayName,t.folder,t.mimeType)
            .any { it.contains(query.trim(),true) } }
        val groups = linkedMapOf<String,MutableList<TrackEntity>>()
        fun put(key:String,t:TrackEntity) { groups.getOrPut(key){mutableListOf()}.add(t) }
        val songs = mutableListOf<TrackEntity>()
        if (tab == 5) {
            val byId = matches.associateBy { it.id }
            songs.addAll(recent.split(',').mapNotNull { byId[it.toLongOrNull()] })
        } else if (tab == 4) {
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
                3 -> {
                    val key = albumIndex.keyOf(t.id) ?: AlbumKey.UNKNOWN
                    if (group.isEmpty()) put(key.encode(),t) else if (group == key.encode()) songs.add(t)
                }
            }
        }
        val ordering = LibraryOrdering(sort)
        when {
            tab == 3 -> if (albumOrder != null) {
                // Relative order inside the verified id sequence; works for search-filtered subsets too.
                val rank = HashMap<Long, Int>()
                albumOrder.ids.forEachIndexed { index, id -> if (id !in rank) rank[id] = index }
                songs.sortWith { a, b ->
                    val ra = rank[a.id] ?: Int.MAX_VALUE
                    val rb = rank[b.id] ?: Int.MAX_VALUE
                    if (ra != rb) ra.compareTo(rb) else a.id.compareTo(b.id)
                }
            }
            // 未核验专辑：保持曲库流的顺序（持久化的首次入库顺序 addedOrder），
            // 绝不按标题、拼音、文件名或本地碟/曲号推测重排。
            tab < 3 -> songs.sortWith(ordering.songs)
        }
        fun label(name: String) = when(tab) {
            1 -> name.substringAfterLast('/')
            3 -> {
                val members = groups[name].orEmpty()
                val key = AlbumKey.decode(name)
                if (key != null) AlbumGrouping.albumTitle(key, members) else AlbumGrouping.albumTitle(members)
            }
            else -> name
        }
        val ordered = groups.toList().sortedWith { a,b ->
            val c = ordering.text(label(a.first), label(b.first))
            if (c != 0) c else a.first.compareTo(b.first)
        }
        return BrowseResult(this,ordered,songs)
    }
}
