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
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.focusRequester
import dev.localaudio.player.data.*
import kotlinx.coroutines.*

private data class Hits(val songs: List<TrackEntity>, val albums: List<TrackEntity>, val artists: List<ArtistSummary>,
    val folders: Map<String,Int>)
private enum class Group(val label:String) { ALL("全部"), SONG("歌曲"), ALBUM("专辑"), ARTIST("歌手"), FOLDER("文件夹") }

@Composable
internal fun PulseBrowser(
    searching: Boolean, query: String, update: (String) -> Unit, tracks: List<TrackEntity>,
    index: AlbumIndex, lookup: LibraryLookup, trackSearch: TrackSearch, tags: Map<Long,TrackEnrichment>,
    close: () -> Unit, search: () -> Unit, category: (LibraryTab) -> Unit, queue: () -> Unit,
    player: () -> Unit, album: (TrackEntity) -> Unit, artist: (String) -> Unit,
    folder: (String) -> Unit, options:(TrackEntity)->Unit, activeId:Long, transport:Transport,
    play: (List<TrackEntity>, Int) -> Unit
) {
    LaunchedEffect(searching, trackSearch) {
        if (searching) withContext(Dispatchers.Default) { trackSearch.prepare() }
    }
    val focus = remember { FocusRequester() }
    val keyboard=LocalFocusManager.current
    var filter by rememberSaveable { mutableStateOf(Group.ALL) }
    var directory by rememberSaveable { mutableStateOf("") }
    val results=rememberLazyListState()
    val covers=rememberLazyListState()
    val chips=rememberScrollState()
    var autoFocus by rememberSaveable { mutableStateOf(true) }
    fun resetPosition() { results.requestScrollToItem(0); covers.requestScrollToItem(0) }
    fun type(text:String) {
        if(text.isBlank() && directory.isEmpty()) filter=Group.ALL
        resetPosition()
        update(text.take(100))
    }
    fun selectGroup(group:Group) {
        keyboard.clearFocus()
        filter=group
        resetPosition()
    }
    // Build secondary indexes once per search surface, not once per character.
    val directoryCounts by produceState<Map<String,Int>?>(null,tracks,searching) {
        value=null
        if(searching) value=withContext(Dispatchers.Default) {
            val counts=linkedMapOf<String,Int>()
            for(track in tracks) {
                ensureActive()
                val path=track.folder.trim('/')
                if(path.isNotBlank()) counts[path]=(counts[path] ?: 0)+1
            }
            counts
        }
    }
    val artists by produceState<List<ArtistSummary>?>(null, tracks, index) {
        value=null
        value=withContext(Dispatchers.Default) { ArtistIndex.build(tracks,index) }
    }
    val order = LibraryTab.parseOrder(rememberPrefs("library_view").getString(LibraryTab.PREFS_KEY, null))
    Column(Modifier.fillMaxSize().background(Obsidian).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Rounded.Close,"关闭", tint = TextPrimary) }
            if (searching) {
                OutlinedTextField(query, { type(it) }, Modifier.weight(1f).focusRequester(focus),
                    singleLine = true, shape = CircleShape, placeholder = { Text("歌名、拼音、文件夹", maxLines = 1) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ type(""); focus.requestFocus() }) {
                        Icon(Icons.Rounded.Backspace, "清空")
                    } })
                val playing=transport.rows.getOrNull(transport.index)
                if(playing!=null && WindowInsets.ime.getBottom(LocalDensity.current)==0) {
                    IconButton({transport.toggle()}) {
                        Icon(if(transport.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if(transport.playing) "暂停" else "继续播放",tint=TextPrimary)
                    }
                }
                LaunchedEffect(Unit) {
                    if(autoFocus || (query.isBlank() && directory.isEmpty())) focus.requestFocus()
                    autoFocus=false
                }
            } else {
                Text("曲库", Modifier.weight(1f), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                IconButton(search) { Icon(Icons.Rounded.Search, "搜索", tint = TextPrimary) }
            }
        }
        if (!searching) {
            LazyVerticalGrid(GridCells.Adaptive(142.dp), contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                items(order.size + 2) { i ->
                    val page = order.getOrNull(i)
                    val icon = when (page) {
                        LibraryTab.SONGS -> Icons.Rounded.MusicNote
                        LibraryTab.ALBUMS -> Icons.Rounded.Album
                        LibraryTab.ARTISTS -> Icons.Rounded.Person
                        LibraryTab.FOLDERS -> Icons.Rounded.Folder
                        LibraryTab.RECENT -> Icons.Rounded.History
                        LibraryTab.PLAYLISTS -> Icons.Rounded.PlaylistPlay
                        null -> if (i == order.size) Icons.Rounded.QueueMusic else Icons.Rounded.Headphones
                    }
                    val count = when (page) {
                        LibraryTab.SONGS -> tracks.size
                        LibraryTab.ALBUMS -> index.size
                        LibraryTab.ARTISTS -> artists?.size
                        else -> null
                    }
                    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Surface2)
                        .clickable { if (page != null) category(page) else if (i == order.size) queue() else player() }
                        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(17.dp)) {
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                            Icon(icon, null, Modifier.size(34.dp), tint = Amber)
                            if (count != null) Text(count.toString(), color = TextSecondary, fontSize = 14.sp)
                        }
                        Text(page?.label ?: if (i == order.size) "播放队列" else "播放界面",
                            fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = TextPrimary)
                    }
                }
            }
        } else if (query.isBlank() && directory.isEmpty()) {
            Text("快速查找", Modifier.padding(18.dp), color = TextSecondary)
            LazyColumn {
                items(order.size) { i ->
                    Text(order[i].label, Modifier.fillMaxWidth().clickable { category(order[i]) }
                        .padding(horizontal = 22.dp, vertical = 15.dp), color = TextPrimary, fontSize = 18.sp)
                }
            }
        } else {
            val within=directory
            val input=query
            if(within.isNotEmpty()) {
                Row(Modifier.padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                    IconButton({ folder(within) }) { Icon(Icons.Rounded.Folder,"打开文件夹",tint=Amber) }
                    Text(within,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,color=TextPrimary)
                    TextButton({ directory="";selectGroup(Group.ALL) }) { Text("全库") }
                }
            }
            // Keys dispose the old result and its callbacks as soon as input changes.
            key(input,within,index,directoryCounts!=null) {
                val hits by produceState<Hits?>(null,artists) {
                    if((artists==null || directoryCounts==null) && within.isEmpty()) return@produceState
                    val people=artists.orEmpty()
                    val folders=directoryCounts.orEmpty()
                    delay(55)
                    value=withContext(Dispatchers.Default) {
                        val terms=input.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
                        fun matches(vararg fields:String):Boolean {
                            ensureActive()
                            return terms.all { q -> fields.any { lookup.matches(it,q) } }
                        }
                        val needle=input.trim()
                        val songs=ArrayList<TrackEntity>()
                        val exact=ArrayList<TrackEntity>()
                        val prefix=ArrayList<TrackEntity>()
                        for(tr in trackSearch.filter(terms, browser = true)) {
                            ensureActive()
                            if(within.isNotEmpty() && tr.folder.trim('/')!=within) continue
                            when {
                                needle.isEmpty() -> songs.add(tr)
                                tr.title.equals(needle,true) -> exact.add(tr)
                                tr.title.startsWith(needle,true) -> prefix.add(tr)
                                else -> songs.add(tr)
                            }
                        }
                        // Stable partitions apply only to global search. Album and playlist orders are untouched.
                        val ranked=if(exact.isEmpty() && prefix.isEmpty()) songs else
                            ArrayList<TrackEntity>(songs.size+exact.size+prefix.size).apply {
                                addAll(exact);addAll(prefix);addAll(songs)
                            }
                        if(within.isNotEmpty()) return@withContext Hits(ranked,emptyList(),emptyList(),emptyMap())
                        val albums=index.keys.mapNotNull { k ->
                            val members=index.members(k)
                            val first=members.firstOrNull() ?: return@mapNotNull null
                            if(matches(first.album,first.albumArtist,first.artist) ||
                                members.any { it!==first && matches(it.album,it.albumArtist,it.artist) }) first else null
                        }.sortedBy {
                            when {
                                it.album.equals(needle,true) -> 0
                                it.album.startsWith(needle,true) -> 1
                                else -> 2
                            }
                        }
                        Hits(ranked,albums,people.filter { matches(it.name) },
                            folders.filterKeys { matches(it,it.substringAfterLast('/')) })
                    }
                }
                val hit=hits
                if(hit==null || (artists==null && within.isEmpty())) LinearProgressIndicator(Modifier.fillMaxWidth(),color=Amber)
                else {
                    val totals=mapOf(Group.SONG to hit.songs.size,Group.ARTIST to hit.artists.size,
                        Group.ALBUM to hit.albums.size,Group.FOLDER to hit.folders.size)
                    if(within.isEmpty()) Row(Modifier.horizontalScroll(chips).padding(horizontal=12.dp),
                        horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                        Group.entries.forEach { g ->
                            FilterChip(filter==g,{selectGroup(g)},{Text(g.label+(totals[g]?.let { " · $it" } ?: ""))},shape=CircleShape)
                        }
                    }
                    fun display(g:Group)=filter==Group.ALL || filter==g
                    val all=filter==Group.ALL
                    val folders=remember(hit) { hit.folders.entries.toList() }
                    LaunchedEffect(results.isScrollInProgress) {
                        if(results.isScrollInProgress) keyboard.clearFocus()
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=results,
                        contentPadding=PaddingValues(bottom=20.dp)) {
                        if(totals.none { display(it.key) && it.value>0 }) item {
                            Column(Modifier.padding(22.dp)) {
                                Text("没有匹配结果",color=TextSecondary)
                                TextButton({directory="";selectGroup(Group.ALL);type("");focus.requestFocus()}) { Text("清除条件") }
                            }
                        }
                        if(display(Group.ARTIST) && hit.artists.isNotEmpty()) {
                            item { SectionLabel("歌手",hit.artists.size) }
                            items(if(all) minOf(hit.artists.size,2) else hit.artists.size) { i ->
                                val person=hit.artists[i]
                                Row(Modifier.fillMaxWidth().clickable { artist(person.name) }.padding(horizontal=18.dp)
                                    .heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Person,null,tint=TextSecondary)
                                    Text(person.name,Modifier.weight(1f).padding(horizontal=12.dp),color=TextPrimary)
                                    Text("${person.trackIds.size} 首",color=TextSecondary)
                                }
                            }
                            if(all && hit.artists.size>2) item { TextButton({selectGroup(Group.ARTIST)}) { Text("全部歌手 ›") } }
                        }
                        if(display(Group.ALBUM) && hit.albums.isNotEmpty()) {
                            item { SectionLabel("专辑",hit.albums.size) }
                            if(!all) itemsIndexed(hit.albums,key={_,tr->"album-${tr.id}"}) { _,tr ->
                                val members=index.keyOf(tr.id)?.let { index.members(it) }.orEmpty()
                                val cover=remember(members,tags) { pickCoverTrack(members,tags) } ?: tr
                                Row(Modifier.fillMaxWidth().clickable { album(tr) }
                                    .padding(horizontal=16.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                                    TrackArtwork(cover.id,LibraryRepository.trackUri(cover.id),60.dp,12.dp,
                                        coverFile=tags[cover.id]?.coverFile)
                                    Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                                        Text(tr.album.ifBlank { "未知专辑" },color=TextPrimary,
                                            fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        Text(tr.albumArtist.ifBlank { tr.artist },color=TextSecondary,
                                            maxLines=1,overflow=TextOverflow.Ellipsis)
                                    }
                                    Text("${members.size} 首",color=TextSecondary)
                                }
                            } else item { LazyRow(state=covers,contentPadding=PaddingValues(horizontal=16.dp),
                                horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                items(hit.albums.size) { i ->
                                    val tr=hit.albums[i]
                                    Column(Modifier.width(126.dp).clickable { album(tr) }) {
                                        TrackArtwork(tr.id,LibraryRepository.trackUri(tr.id),126.dp,14.dp,coverFile=tags[tr.id]?.coverFile)
                                        Text(tr.album.ifBlank { "未知专辑" },Modifier.padding(top=5.dp),color=TextPrimary,
                                            fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        Text(tr.albumArtist.ifBlank { tr.artist },color=TextSecondary,fontSize=12.sp,
                                            maxLines=1,overflow=TextOverflow.Ellipsis)
                                    }
                                }
                            } }
                        }
                        if(display(Group.FOLDER) && folders.isNotEmpty()) {
                            item { SectionLabel("文件夹",folders.size) }
                            items(if(all) minOf(2,folders.size) else folders.size) { i ->
                                val (path,count)=folders[i]
                                Row(Modifier.fillMaxWidth().clickable { folder(path) }.padding(horizontal=16.dp)
                                    .heightIn(min=58.dp),verticalAlignment=Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Folder,null,tint=Amber)
                                    Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                                        Text(path.substringAfterLast('/'),color=TextPrimary,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        Text("$count 首 · $path",color=TextSecondary,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    }
                                    TextButton({directory=path;filter=Group.SONG;type("");focus.requestFocus()}) { Text("在此搜") }
                                }
                            }
                        }
                        if(all && folders.size>2) item { TextButton({selectGroup(Group.FOLDER)}) { Text("全部文件夹 ›") } }
                        if(display(Group.SONG) && hit.songs.isNotEmpty()) item { SectionLabel("歌曲",hit.songs.size) }
                        if(display(Group.SONG)) itemsIndexed(hit.songs,key={_,tr->"song-${tr.id}"}) { i,tr ->
                            Row(Modifier.fillMaxWidth().clickable { play(hit.songs,i) }
                                .padding(start=16.dp,end=4.dp,top=6.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically) {
                                TrackArtwork(tr.id,LibraryRepository.trackUri(tr.id),48.dp,coverFile=tags[tr.id]?.coverFile)
                                Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                                    Text(tr.title,color=if(activeId==tr.id) Amber else TextPrimary,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    Text(tr.artist.ifBlank { tr.albumArtist },color=TextSecondary,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                }
                                Text(formatMs(tr.durationMs),color=TextSecondary,fontSize=12.sp)
                                IconButton({options(tr)}) { Icon(Icons.Rounded.MoreVert,"曲目操作",tint=TextSecondary) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(label: String, count: Int) {
    Text("$label   $count", Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Amber)
}
