package dev.localaudio.player.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

private data class BrowserEdit(val query: String, val directory: String)
private class Directory(val path: String, val count: Int) {
    val leaf = path.substringAfterLast('/')
}
private data class Hits(val songs: List<TrackEntity>, val albums: List<TrackEntity>, val artists: List<ArtistCount>,
    val folders: List<Directory>, val complete: Boolean = true)
private class Categories(val albums: AlbumIndex, val artists: List<ArtistCount>, val folders: List<Directory>)
private val separators = Regex("""\s+""")

private suspend fun directories(tracks: List<TrackEntity>): List<Directory> {
    val ctx = currentCoroutineContext()
    val counts = linkedMapOf<String, Int>()
    for (track in tracks) {
        ctx.ensureActive()
        val path = track.folder.trim('/')
        if (path.isNotBlank()) counts[path] = (counts[path] ?: 0) + 1
    }
    return counts.map { Directory(it.key, it.value) }
}

private enum class Group(val label:String) { ALL("全部"), SONG("歌曲"), ALBUM("专辑"), ARTIST("歌手"), FOLDER("文件夹") }

// Album, artist and albumArtist are also song fields. Every matching
// album therefore has a witness in the exact (not just candidate) hits.
// Keep the first member as the card and preserve the full index's tie order.
internal suspend fun browserAlbums(index: AlbumIndex, songs: List<TrackEntity>,
                                  lookup: LibraryLookup, terms: List<String>, needle: String): List<TrackEntity> {
    if (songs.isEmpty()) return emptyList()
    val ctx = currentCoroutineContext()
    val found = hashSetOf<AlbumKey>()
    for (song in songs) {
        ctx.ensureActive()
        val key = index.keyOf(song.id) ?: continue
        if (key !in found && terms.all { term ->
                lookup.matches(song.album, term) || lookup.matches(song.albumArtist, term) ||
                    lookup.matches(song.artist, term)
            }) found.add(key)
    }
    if (found.isEmpty()) return emptyList()
    return index.keys.mapNotNull { key ->
        ctx.ensureActive()
        if (key in found) index.members(key).firstOrNull() else null
    }.sortedBy {
        when {
            it.album.equals(needle, true) -> 0
            it.album.startsWith(needle, true) -> 1
            else -> 2
        }
    }
}

private suspend fun findHits(
    input: String, within: String, trackSearch: TrackSearch, lookup: LibraryLookup,
    categories: Deferred<Categories>, publishSongs: (Hits) -> Unit
): Hits {
    val needle = input.trim()
    val terms = if (needle.isEmpty()) emptyList() else needle.split(separators).filter { it.isNotEmpty() }
    val ctx = currentCoroutineContext()
    val songs=ArrayList<TrackEntity>()
    val exact=ArrayList<TrackEntity>()
    val prefix=ArrayList<TrackEntity>()
    for(tr in trackSearch.filter(terms, browser = true)) {
        ctx.ensureActive()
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
    if (within.isNotEmpty()) return Hits(ranked, emptyList(), emptyList(), emptyList())
    if (ranked.isNotEmpty()) publishSongs(Hits(ranked, emptyList(), emptyList(), emptyList(), complete = false))
    val other = categories.await()
    val albums = browserAlbums(other.albums, ranked, lookup, terms, needle)
    // Avoid constructing an iterator per artist and folder on every edit.
    fun matches(name: String, leaf: String = name): Boolean {
        for (i in terms.indices) {
            val term = terms[i]
            if (!lookup.matches(name, term) && (leaf == name || !lookup.matches(leaf, term))) return false
        }
        return true
    }
    val artists = other.artists.filter { person ->
        ctx.ensureActive()
        matches(person.name)
    }
    val directories = other.folders.filter { folder ->
        ctx.ensureActive()
        matches(folder.path, folder.leaf)
    }
    return Hits(ranked, albums, artists, directories)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PulseBrowser(
    searching: Boolean, loaded: Boolean, query: String, update: (String) -> Unit, tracks: List<TrackEntity>,
    albumsIndex: Lazy<AlbumIndex>, artistCounts: Lazy<List<ArtistCount>>,
    lookup: LibraryLookup, trackSearch: TrackSearch, tags: Map<Long,TrackEnrichment>,
    close: () -> Unit, search: () -> Unit, category: (LibraryTab) -> Unit, queue: () -> Unit,
    player: () -> Unit, album: (TrackEntity) -> Unit, artist: (String) -> Unit,
    folder: (String) -> Unit, options:(TrackEntity)->Unit, activeId:Long, transport:Transport,
    play: (List<TrackEntity>, Int) -> Unit
) {
    val searchScope = rememberCoroutineScope()
    LaunchedEffect(searching, trackSearch) {
        if (searching) trackSearch.onOpen(this)
    }
    val focus = remember { FocusRequester() }
    val keyboard=LocalFocusManager.current
    var filter by rememberSaveable { mutableStateOf(Group.ALL) }
    var directory by rememberSaveable { mutableStateOf("") }
    val currentEdit = BrowserEdit(query, directory)
    val edits = remember { MutableStateFlow(currentEdit) }
    SideEffect { edits.value = currentEdit } // also handles clearing the directory
    val results=rememberLazyListState()
    val covers=rememberLazyListState()
    val chips=rememberScrollState()
    var autoFocus by rememberSaveable { mutableStateOf(true) }
    fun resetPosition() {
        fun LazyListState.reset() {
            if (isScrollInProgress || firstVisibleItemIndex != 0 || firstVisibleItemScrollOffset != 0)
                requestScrollToItem(0)
        }
        results.reset()
        covers.reset()
    }
    fun type(text:String) {
        if(text.isBlank() && directory.isEmpty()) filter=Group.ALL
        resetPosition()
        val next = text.take(100)
        if (next != edits.value.query && next.isNotBlank()) trackSearch.onOpen(searchScope)
        edits.value = BrowserEdit(next, directory)
        update(next)
    }
    fun selectGroup(group:Group) {
        keyboard.clearFocus()
        filter=group
        resetPosition()
    }
    val summary by key(albumsIndex, artistCounts, searching, loaded) {
        produceState<Pair<Int, Int>?>(null) {
            if (loaded && !searching) value = withContext(Dispatchers.Default) {
                albumsIndex.value.size to artistCounts.value.size
            }
        }
    }

    // The expensive secondary indexes belong to this surface, not an edit.
    // Cancelling a superseded edit must neither cancel them nor restart the song scan.
    val publication by key(trackSearch, searching, loaded) {
        produceState<Pair<BrowserEdit, Hits>?>(null) {
            if (!loaded || !searching) return@produceState
            withContext(Dispatchers.Default) {
                val categories = async {
                    Categories(albumsIndex.value, artistCounts.value, directories(tracks))
                }
                edits.collectLatest { edit ->
                    if (edit.directory.isEmpty() && edit.query.isBlank()) {
                        value = null
                        return@collectLatest
                    }
                    if (edit.query.length == 1) delay(55)
                    val ctx = currentCoroutineContext()
                    fun publish(hits: Hits) {
                        ctx.ensureActive()
                        if (edits.value == edit) value = edit to hits
                    }
                    publish(findHits(edit.query, edit.directory, trackSearch, lookup, categories, ::publish))
                }
            }
        }
    }
    val order = LibraryTab.parseOrder(rememberPrefs("library_view").getString(LibraryTab.PREFS_KEY, null))
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.imeAnimationTarget)
    Column(Modifier.fillMaxSize().background(Obsidian).windowInsetsPadding(insets)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Rounded.Close,"关闭", tint = TextPrimary) }
            if (searching) {
                LibraryQueryField(query, { type(it) }, Modifier.weight(1f).focusRequester(focus),
                    hint = "歌名、拼音、文件夹", shape = CircleShape) {
                    IconButton({ type(""); focus.requestFocus() }) {
                        Icon(Icons.Rounded.Backspace, "清空", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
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
                        LibraryTab.SONGS -> if (loaded) tracks.size else null
                        LibraryTab.ALBUMS -> summary?.first
                        LibraryTab.ARTISTS -> summary?.second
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
            if(within.isNotEmpty()) {
                Row(Modifier.padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
                    IconButton({ folder(within) }) { Icon(Icons.Rounded.Folder,"打开文件夹",tint=Amber) }
                    Text(within,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,color=TextPrimary)
                    TextButton({ directory="";selectGroup(Group.ALL) }) { Text("全库") }
                }
            }
            key(trackSearch, within) {
                val match = publication?.takeIf { it.first == currentEdit }?.second
                // Never report an empty category until the full result is ready.
                // Keep a short list of actionable songs at the same top position
                // when the other sections arrive. Large mixed lists keep their order.
                val hit = match?.takeIf { it.complete || filter == Group.SONG ||
                    (filter == Group.ALL && it.songs.size <= 4) }
                if (within.isEmpty()) Row(Modifier.horizontalScroll(chips).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Group.entries.forEach { g ->
                        val count = when {
                            match == null -> null
                            g == Group.SONG -> match.songs.size
                            !match.complete -> null
                            g == Group.ARTIST -> match.artists.size
                            g == Group.ALBUM -> match.albums.size
                            g == Group.FOLDER -> match.folders.size
                            else -> null
                        }
                        SearchFilter(g, count, filter == g) { selectGroup(g) }
                    }
                }
                fun display(g:Group)=filter==Group.ALL || filter==g
                val all=filter==Group.ALL
                @Composable
                fun songCell(hit: Hits, i: Int) {
                    val tr = hit.songs[i]
                    Row(Modifier.fillMaxWidth().clickable { play(hit.songs,i) }
                        .padding(start=16.dp,end=4.dp,top=6.dp,bottom=6.dp),verticalAlignment=Alignment.CenterVertically) {
                        TrackArtwork(tr.id,LibraryRepository.trackUri(tr.id),48.dp,coverFile=tags[tr.id]?.coverFile,deferRead=true)
                        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                            Text(tr.title,color=if(activeId==tr.id) Amber else TextPrimary,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(tr.artist.ifBlank { tr.albumArtist },color=TextSecondary,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        Text(formatMs(tr.durationMs),color=TextSecondary,fontSize=12.sp)
                        IconButton({options(tr)}) { Icon(Icons.Rounded.MoreVert,"曲目操作",tint=TextSecondary) }
                    }
                }
                LaunchedEffect(results.isScrollInProgress) {
                    if (results.isScrollInProgress) keyboard.clearFocus()
                }
                // Use the same small-result path as the library: no lazy
                // subcomposition for a few rows, preserve scrolling at 2x font.
                if (hit == null) {
                    Text("正在搜索…", Modifier.padding(18.dp), color = TextSecondary)
                } else if (hit.songs.size in 1..4 && (filter == Group.SONG ||
                        (all && hit.artists.isEmpty() && hit.albums.isEmpty() && hit.folders.isEmpty()))) {
                    val scroll = rememberScrollState()
                    LaunchedEffect(currentEdit) { scroll.scrollTo(0) }
                    LaunchedEffect(scroll.isScrollInProgress) {
                        if (scroll.isScrollInProgress) keyboard.clearFocus()
                    }
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(bottom=20.dp)) {
                        SectionLabel("歌曲", hit.songs.size)
                        for (i in hit.songs.indices) ReusableContent(hit.songs[i].id) { songCell(hit, i) }
                    }
                } else LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=results,
                    contentPadding=PaddingValues(bottom=20.dp)) {
                    val shortSongs = all && hit.songs.size in 1..4
                    if (shortSongs) {
                        item { SectionLabel("歌曲", hit.songs.size) }
                        itemsIndexed(hit.songs, key = { _, tr -> "song-${tr.id}" }) { i, _ -> songCell(hit, i) }
                    }
                    val folders=hit.folders
                    if (!(display(Group.SONG) && hit.songs.isNotEmpty() ||
                        display(Group.ALBUM) && hit.albums.isNotEmpty() ||
                        display(Group.ARTIST) && hit.artists.isNotEmpty() ||
                        display(Group.FOLDER) && folders.isNotEmpty())) item {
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
                                Text("${person.count} 首",color=TextSecondary)
                            }
                        }
                        if(all && hit.artists.size>2) item { TextButton({selectGroup(Group.ARTIST)}) { Text("全部歌手 ›") } }
                    }
                    if(display(Group.ALBUM) && hit.albums.isNotEmpty()) {
                        item { SectionLabel("专辑",hit.albums.size) }
                        if(!all) itemsIndexed(hit.albums,key={_,tr->"album-${tr.id}"}) { _,tr ->
                            val index = albumsIndex.value // populated before publishing these hits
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
                            val path = folders[i].path
                            val count = folders[i].count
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
                    if(!shortSongs && display(Group.SONG) && hit.songs.isNotEmpty()) item { SectionLabel("歌曲",hit.songs.size) }
                    if(!shortSongs && display(Group.SONG)) itemsIndexed(hit.songs,key={_,tr->"song-${tr.id}"}) { i,_ ->
                        songCell(hit, i)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchFilter(group: Group, count: Int?, selected: Boolean, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.heightIn(min = 48.dp)
        .selectable(selected, role = Role.Tab, onClick = select),
        contentAlignment = Alignment.Center) {
        Text(if (count == null) group.label else "${group.label} · $count",
            Modifier.clip(CircleShape)
                .background(if (selected) colors.secondaryContainer else Color.Transparent)
                .border(1.dp, if (selected) colors.secondaryContainer else colors.outlineVariant, CircleShape)
                .padding(horizontal = 14.dp, vertical = 7.dp),
            color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun SectionLabel(label: String, count: Int) {
    Text("$label   $count", Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Amber)
}
