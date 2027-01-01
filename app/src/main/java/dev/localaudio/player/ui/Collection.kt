package dev.localaudio.player.ui

import android.content.Context
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import dev.localaudio.player.data.playlist.PlaylistStore
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.*
import dev.localaudio.player.playback.PlayMode
import dev.localaudio.player.ui.theme.*

private fun TrackEntity.artists() = MatchRules.artists(artist).ifEmpty { listOf("未知艺术家") }

/** One accessible node per action; label the touch target, not its decorative child. */
@Composable
private fun LibraryAction(icon: ImageVector, label: String, enabled: Boolean = true, click: () -> Unit) {
    IconButton(click, modifier = Modifier.semantics { contentDescription = label }, enabled = enabled) {
        Icon(icon, null)
    }
}

// Editing a query does not change the tab layout or selection.
@Composable
private fun LibraryCategoryBar(tabOrder: List<LibraryTab>, tab: LibraryTab,
                               select: (LibraryTab) -> Unit, edit: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Equal touch areas on phones. Only overflow when the font or viewport requires it.
        val cell = maxOf(48.dp, (48f * LocalDensity.current.fontScale).dp)
        val itemWidth = maxOf(cell, maxWidth / tabOrder.size)
        val rail=rememberScrollState()
        val anchor=tabOrder.indexOf(tab)
        val widthPx=with(LocalDensity.current) { itemWidth.roundToPx() }
        LaunchedEffect(tab,tabOrder,widthPx,rail.maxValue) {
            if(anchor>=0 && rail.maxValue>0 && rail.maxValue<Int.MAX_VALUE)
                rail.scrollTo((widthPx*anchor).coerceAtMost(rail.maxValue))
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rail)) {
            tabOrder.forEach { item ->
                val active = item == tab
                Box(
                    modifier = Modifier
                        .width(itemWidth).heightIn(min = 48.dp)
                        .combinedClickable(
                            onClick = { if (item != tab) select(item) },
                            onLongClick = edit,
                            onLongClickLabel = "自定义分类栏"
                        )
                        // Keep the click/long-click actions above and expose the
                        // label and selected state together, not the underline.
                        .clearAndSetSemantics {
                            role = Role.Tab
                            this.selected = active
                            text = AnnotatedString(item.label)
                        }
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(item.label, style=MaterialTheme.typography.labelLarge, maxLines=1, color=if(active) Amber else TextSecondary)
                        Spacer(Modifier.height(4.dp))
                        Box(Modifier.width(18.dp).height(2.dp).background(if(active) Amber else androidx.compose.ui.graphics.Color.Transparent))
                    }
                }
            }
        }
    }
}

// No floating label or decoration animation on the first edit. Keep a
// fixed slot for the trailing action even while the query is empty.
@Composable
internal fun LibraryQueryField(
    query: String, change: (String) -> Unit, modifier: Modifier, hint: String,
    shape: androidx.compose.ui.graphics.Shape = MaterialTheme.shapes.extraSmall,
    compact: Boolean = false,
    alwaysShowActions: Boolean = false,
    clear: @Composable () -> Unit
) {
    val input = remember { MutableInteractionSource() }
    val ime = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focused by input.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    BasicTextField(query, change, modifier,
        interactionSource = input,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            autoCorrectEnabled = false, imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { ime?.hide() }),
        singleLine = true
    ) { editor ->
        Row(Modifier.heightIn(min = if (compact) 48.dp else 56.dp).border(if (focused) 2.dp else 1.dp,
            if (focused) colors.primary else colors.outline, shape)
            .padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(vertical = if (compact) 0.dp else 12.dp)) {
                if (query.isEmpty()) Text(hint, color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                editor()
            }
            if (alwaysShowActions || query.isNotEmpty()) clear() else Spacer(Modifier.size(48.dp))
        }
    }
}

@Composable
internal fun LibraryScreen(
    initialPage: String, lookup: LibraryLookup, trackSearch: TrackSearch,
    tracks: List<TrackEntity>, albumIndex: Lazy<AlbumIndex>, enrichments: Map<Long, TrackEnrichment>,
    currentMediaId: String?, isPlaying: Boolean, queryState: MutableState<String>,
    onNext: (TrackEntity) -> Unit, onOnline: () -> Unit,
    onAppend: (List<TrackEntity>) -> Unit,
    onScan: () -> Unit, onMatch: (TrackEntity) -> Unit, transport: Transport,
    onPlay: (List<TrackEntity>, Int) -> Unit,
    onSettings: ()->Unit,
    request: Pair<LibraryTab,String>?, consumeRequest: ()->Unit, onPage:(LibraryTab)->Unit,
    onOpenAlbum: ((AlbumKey) -> Unit)? = null,
    onOpenArtist: ((String) -> Unit)? = null
) {
    val (query, onQueryChange) = queryState
    val prefs = rememberPrefs(PlaylistStore.PREFS)
    val lists = playlistSnapshot()
    var creating by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    var dragging by remember { mutableStateOf(false) }
    // Keep a bounded history only for this editing session. A stale snapshot
    // must never overwrite a newer edit from import, restore or another page.
    val edits = playlistEdits()
    val historyEdits = edits.entries
    LaunchedEffect(lists) {
        if (historyEdits.isNotEmpty()) edits.invalidateChanged(PlaylistStore.readAll(prefs))
    }
    val context = LocalContext.current
    fun save(name: String, ids: List<Long>, old: List<Long>? = lists[name]) {
        val next = ids.distinct()
        if (!PlaylistStore.writeIfUnchanged(prefs, name, next, old)) {
            notifyPlaylist(context,"歌单已变更或无法写入，请重新操作")
            return
        }
        if (old != null && old != next) edits.record(name, old, next)
        notifyPlaylist(context, "$name · ${next.size} 首，跳过 ${ids.size-next.size} 首重复")
    }
    val viewPrefs = rememberPrefs("library_view")
    var tabOrder by remember { mutableStateOf(LibraryTab.parseOrder(viewPrefs.getString(LibraryTab.PREFS_KEY, null))) }
    var tabName by rememberSaveable { mutableStateOf(initialPage) }
    val tab = LibraryTab.fromId(tabName) ?: tabOrder.first()
    var group by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    val scope = rememberCoroutineScope()
    val searchFocus = remember { FocusRequester() }
    var focusSearch by remember { mutableStateOf(false) }
    fun closeSearch() {
        focusSearch = false
        search = false
        onQueryChange("")
    }
    fun openSearch() {
        if (tab != LibraryTab.ALBUMS || group.isNotEmpty()) trackSearch.onOpen(scope)
        search = true
        focusSearch = true
    }
    LaunchedEffect(request) {
        request?.let { (page, target) ->
            tabName=page.id
            group=target
            onQueryChange("")
            search=false
            consumeRequest()
        }
    }
    LaunchedEffect(tab) { onPage(tab) }
    var tabEditor by remember { mutableStateOf(false) }
    if (tabEditor) {
        TabOrderDialog(tabOrder, tab, { tabEditor = false }) { order ->
            val normalized = LibraryTab.normalizeOrder(order)
            tabOrder = normalized
            viewPrefs.edit().putString(LibraryTab.PREFS_KEY, LibraryTab.encodeOrder(normalized)).apply()
            tabEditor = false
        }
    }
    val albumDetailLayout = tab == LibraryTab.ALBUMS && group.isNotBlank()
    val styleKey = when {
        albumDetailLayout -> "style_3_group"
        tab == LibraryTab.FOLDERS && group.isNotBlank() -> "style_1_group"
        tab == LibraryTab.PLAYLISTS && group.isNotBlank() -> "style_4_group"
        else -> "style_${tab.legacyIndex}"
    }
    val styleLabel = when {
        albumDetailLayout -> "专辑内"
        tab == LibraryTab.FOLDERS && group.isNotBlank() -> "文件夹内"
        tab == LibraryTab.PLAYLISTS && group.isNotBlank() -> "歌单内"
        else -> tab.label
    }
    var style by remember(styleKey) {
        val saved = viewPrefs.getString(styleKey, null)
            ?: if (albumDetailLayout) viewPrefs.getString("style_3", null) else null
        val loaded = LibraryStyle.read(saved, tab.legacyIndex)
        mutableStateOf(if (albumDetailLayout && loaded.columns == AlbumWallLayout.MODE) loaded.copy(columns=2) else loaded)
    }
    var styleOpen by remember { mutableStateOf(false) }
    if(styleOpen) LibraryDisplayDialog(tab.legacyIndex,styleLabel,style,{
        style=it
        viewPrefs.edit().putString(styleKey,it.encode()).apply()
    }, onEditTabs = { styleOpen=false; tabEditor=true },
        albumWallAvailable = tab == LibraryTab.ALBUMS && !albumDetailLayout) { styleOpen=false }
    val columns=style.columnsForScreen()
    var flat by remember { mutableStateOf(viewPrefs.getBoolean("flat",true)) }
    var recursive by remember { mutableStateOf(viewPrefs.getBoolean("recursive",false)) }
    var pins by remember { mutableStateOf(viewPrefs.getStringSet("pins",emptySet()).orEmpty().toSet()) }
    var visits by remember { mutableStateOf(viewPrefs.getString("visits","").orEmpty().split('\u0000').filter(String::isNotBlank)) }
    fun visit(path:String) {
        group=path
        visits=(listOf(path)+visits.filterNot { it==path }).take(12)
        viewPrefs.edit().putString("visits",visits.joinToString("\u0000")).apply()
    }
    var recentFolders by rememberSaveable { mutableStateOf(false) }
    var latest by rememberSaveable { mutableStateOf(false) }
    val orders = rememberPrefs("library_sort")
    val root = tab in setOf(LibraryTab.FOLDERS, LibraryTab.ARTISTS, LibraryTab.ALBUMS) && group.isEmpty()
    val orderKey = "view_${tab.legacyIndex}" + if (root) "_groups" else "_songs"
    var sort by remember(orderKey) {
        val default = if (root) SortField.GROUP else SortField.TITLE
        mutableStateOf(BrowseOrder.read(orders.getString(orderKey,null), default))
    }
    fun choose(order: BrowseOrder) {
        sort=order
        orders.edit().putString(orderKey,order.encode()).apply()
    }
    var detail by remember { mutableStateOf<TrackEntity?>(null) }
    var naming by remember { mutableStateOf<String?>(null) }
    var duplicate by remember { mutableStateOf<Pair<String,List<Long>>?>(null) }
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
    // The parent already resolves corrections and builds the same album index for detail pages.
    val data = tracks
    LaunchedEffect(albumIndex, tab, group) {
        if (tab == LibraryTab.ALBUMS && group.isNotEmpty() && !albumIndex.value.contains(group)) group = ""
    }
    // Keep the snapshot shown at confirmation time. A concurrent import must win.
    var deleting by remember(tab, group) { mutableStateOf<Pair<String, List<Long>>?>(null) }
    fun confirmRemoval(name: String) {
        lists[name]?.let { deleting = name to it }
    }
    deleting?.let { (name, previous) ->
        val favorites = name == PlaylistStore.FAVORITES
        val action = if (favorites) "清空收藏" else "删除歌单"
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("$action？") },
            text = { Text("「$name」共 ${previous.size} 首。原始音乐和当前播放队列会保留，可在歌单页撤销。") },
            confirmButton = {
                TextButton({
                    deleting = null
                    val after = if (favorites) emptyList<Long>() else null
                    val ok = if (favorites) PlaylistStore.writeIfUnchanged(prefs, name, emptyList(), previous)
                        else PlaylistStore.remove(prefs, name, previous)
                    if (ok) {
                        edits.record(name, previous, after)
                        choosing = false
                        selected = emptySet()
                        if (group == name && !favorites) group = ""
                        notifyPlaylist(context, if (favorites) "已清空收藏" else "已删除「$name」")
                    } else notifyPlaylist(context, "歌单已变更或无法保存，请重新确认")
                }) { Text(action, color = Danger) }
            }, dismissButton = { TextButton({ deleting = null }) { Text("取消") } })
    }
    var sortingList by remember(group) { mutableStateOf(false) }
    var export by remember { mutableStateOf<List<TrackEntity>>(emptyList()) }
    val createFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        val items = export
        export=emptyList()
        if (uri != null && items.isNotEmpty()) scope.launch {
            val message = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val entries = items.map { t ->
                        val meta = enrichments[t.id]
                        dev.localaudio.player.data.playlist.M3uEntry(
                            location = LibraryRepository.trackUri(t.id).toString(),
                            title = meta?.title?.takeIf { it.isNotBlank() } ?: t.title,
                            artist = meta?.artist?.takeIf { it.isNotBlank() } ?: t.artist,
                            durationSec = if (t.durationMs > 0L) t.durationMs / 1000L else -1L
                        )
                    }
                    val text = dev.localaudio.player.data.playlist.M3uCodec.encode(entries, playlistName = group)
                    requireNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter(Charsets.UTF_8).use { it.write(text) }
                }
                "已导出 ${items.size} 首 · 仅含本机引用"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { "导出失败，请检查保存位置" }
            android.widget.Toast.makeText(context,message,android.widget.Toast.LENGTH_LONG).show()
        }
    }
    creating?.let { name ->
        SongPicker(name, data, lookup, albumIndex.value, create = true, saved = {
            creating = null
            onQueryChange("")
            search = false
            group = name
        }) { creating = null }
    }
    picking?.let { name -> SongPicker(name, data, lookup, albumIndex.value) { picking = null } }
    if (dragging) PlaylistOrderDialog(lists[group].orEmpty(), data, { dragging=false }) {
        if (it != lists[group]) save(group,it)
    }
    if (sortingList) ReorderDialog("歌单",lists[group].orEmpty(),data,{ sortingList=false }) {
        if (it != lists[group]) save(group,it)
        true
    }
    val albumView = tab == LibraryTab.ALBUMS && !root
    val albumKey = remember(group) { AlbumKey.decode(group) }
    val members = remember(albumIndex,albumView,albumKey) {
        if (albumView && albumKey != null) albumIndex.value.members(albumKey) else emptyList()
    }
    val albumTitle = remember(albumKey,members) {
        albumKey?.let { AlbumGrouping.albumTitle(it,members) } ?: AlbumGrouping.UNKNOWN_ALBUM
    }
    val verified = if (albumView) key(members) { rememberAlbumOrder(members) } else null
    val albumPending = albumView && verified?.ready != true
    val historyIds = if (latest) added else recent
    val pages = remember(trackSearch, albumIndex) { RootPages() }
    val prepareTrackSearch = search && !(tab == LibraryTab.ALBUMS && group.isEmpty())
    LaunchedEffect(trackSearch, prepareTrackSearch) {
        if (prepareTrackSearch) trackSearch.onOpen(this)
    }
    val snapshot = remember(trackSearch,tab,group,sort,lists,historyIds,verified?.order,albumIndex,flat,recursive) {
        BrowseSnapshot(data,tab,group,sort,lists,historyIds,verified?.order,albumIndex,flat,recursive,lookup,trackSearch,pages)
    }
    DisposableEffect(snapshot) { onDispose { snapshot.cancel() } }
    SideEffect { snapshot.request(scope, query) }
    val current = if (albumPending) null else snapshot.result?.takeIf { it.query == query }
    val groups = remember(current,flat,tab,group,pins,visits,recentFolders) {
        val rows=current?.groups.orEmpty()
        if (tab!=LibraryTab.FOLDERS || !flat || group.isNotEmpty()) rows
        else if (recentFolders) rows.filter { it.first in visits }.sortedBy { visits.indexOf(it.first) }
        else rows.sortedByDescending { it.first in pins }
    }
    val songs = current?.songs.orEmpty()
    val stops = remember(current, groups, recentFolders, pins) {
        when {
            current == null || (tab == LibraryTab.FOLDERS && recentFolders && group.isEmpty()) -> emptyList()
            groups.isEmpty() -> current.songStops
            else -> {
                val first = linkedMapOf<String, Int>()
                groups.forEachIndexed { index, row ->
                    val letter = if (tab == LibraryTab.FOLDERS && flat && group.isEmpty() && row.first in pins)
                        "★" else current.groupLetters[row.first]
                    if (letter != null) first.putIfAbsent(letter, index)
                }
                first.map { LetterStop(it.key, it.value) }
            }
        }
    }
    LaunchedEffect(tab,group,lists) {
        if(tab==LibraryTab.PLAYLISTS && group.isNotBlank() && group !in lists && !prefs.contains(group)) {
            picking=null
            dragging=false
            group=""
        }
    }
    fun up() { group = if (tab == LibraryTab.FOLDERS && !flat) group.substringBeforeLast('/',"") else "" }
    BackHandler(group.isNotBlank()) { up() }
    BackHandler(search) { closeSearch() }
    BackHandler(choosing) { choosing=false;selected=emptySet() }
    val batch = if(choosing) songs.filter { it.id in selected } else songs
    val scroll = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var hidden by remember(tab,group,query) { mutableStateOf(false) }
    val collapse = remember(tab,group,query) {
        object : NestedScrollConnection {
            var delta=0f
            override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset {
                if (source == NestedScrollSource.UserInput) {
                    if(delta * available.y < 0) delta=0f
                    delta += available.y
                    if(delta < -54f) hidden=true
                    if(delta > 24f) hidden=false
                }
                return Offset.Zero
            }
        }
    }
    val shortConfig = androidx.compose.ui.platform.LocalConfiguration.current
    // Only visibility matters here. Recompose this screen at the edges, not
    // for every pixel of the IME animation. The layout still owns its insets.
    val keyboardSearch = if (search) {
        val imeInsets = WindowInsets.ime
        val density = LocalDensity.current
        remember(imeInsets, density) {
            derivedStateOf { imeInsets.getBottom(density) > 0 }
        }.value
    } else false
    val shortIme = keyboardSearch && shortConfig.screenHeightDp <= 420 && shortConfig.screenWidthDp >= 480
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        // Bound the toolbar independently so landscape, search and selection leave room for songs.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val controls = rememberScrollState()
            val ime = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
            val shortWindow = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp <= 420
            val inlineActions = keyboardSearch && !choosing && maxWidth >= 480.dp &&
                (maxHeight < 210.dp || shortWindow)
            LaunchedEffect(tab,group,search,choosing,keyboardSearch) { controls.scrollTo(0) }
            val railHeight=maxOf(48.dp,(26f*LocalDensity.current.fontScale+16f).dp)
            val compactRail=maxHeight*.43f < 56.dp+railHeight && maxWidth>=480.dp
            val albumSearchMaxWidth = maxWidth * .42f
            val categories: @Composable () -> Unit = {
                LibraryCategoryBar(tabOrder, tab, { item ->
                    tabName = item.id
                    group = ""
                    if (item == LibraryTab.FOLDERS) recentFolders = false
                }, { tabEditor = true })
            }
            // While typing, spend the available height on the editor, actions and results.
            val toolbarLimit=if (inlineActions) (maxHeight-48.dp).coerceAtLeast(48.dp)
                else if (keyboardSearch) (maxHeight-64.dp).coerceAtLeast(104.dp)
                else maxOf(maxHeight*.43f,if(compactRail) railHeight else 56.dp+railHeight)
                .coerceAtMost((maxHeight-48.dp).coerceAtLeast(railHeight))
            Column(Modifier.fillMaxWidth().heightIn(max=toolbarLimit).verticalScroll(controls)) {
        if (!keyboardSearch) androidx.compose.animation.AnimatedVisibility(compactRail || !hidden || search || choosing || songs.isEmpty()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            if(compactRail) {
                Box(Modifier.weight(1f)) { categories() }
            }
            if (tab == LibraryTab.ALBUMS && group.isEmpty()) {
                // A compact header keeps both its scrollable tabs and a real album-search entry.
                val searchSlot = if (compactRail) Modifier.widthIn(max = albumSearchMaxWidth) else Modifier.weight(1f)
                TextButton(onClick = { openSearch() }, modifier = searchSlot) {
                    Text(when {
                        current == null -> "查找专辑"
                        search -> "${groups.size} 张专辑"
                        else -> "找专辑 · ${groups.size}"
                    }, maxLines = 1, overflow = TextOverflow.Ellipsis, color = TextPrimary)
                }
            } else if (!compactRail) Text("曲库 · ${tracks.size}",Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,color=TextPrimary,style=MaterialTheme.typography.titleMedium)
            if (verified != null) verified.action() else if (tab in setOf(LibraryTab.SONGS, LibraryTab.FOLDERS, LibraryTab.ARTISTS, LibraryTab.ALBUMS)) {
                var sorting by remember(orderKey) { mutableStateOf(false) }
                Box {
                    LibraryAction(Icons.Rounded.Sort,
                        "排序 · " + sort.field.label + if(sort.descending)" · 降序" else " · 升序") { sorting=true }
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
            LibraryAction(if (search) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.Search,
                if (search) "退出搜索" else "搜索") { if (search) closeSearch() else openSearch() }
            LibraryAction(Icons.Rounded.GridView,"曲库显示") { styleOpen=true }
            var extra by remember { mutableStateOf(false) }
            Box {
                LibraryAction(Icons.Rounded.MoreVert,"曲库菜单") { extra=true }
                DropdownMenu(extra,{extra=false},containerColor=Surface1) {
                    DropdownMenuItem({Text("导入音乐")},{extra=false;onScan()})
                    DropdownMenuItem({Text("音乐资料管理")},{extra=false;onOnline()})
                    DropdownMenuItem({Text("设置")},{extra=false;onSettings()})
                }
            }
        }
        }
        if (search) {
            LibraryQueryField(query, { text ->
                // Start filtering during the edit, not after the next layout pass.
                if (prepareTrackSearch && text != query && text.isNotBlank()) trackSearch.onOpen(scope)
                snapshot.request(scope, text)
                onQueryChange(text)
            },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(searchFocus),
                hint = if (tab == LibraryTab.ALBUMS) "专辑、歌手、年份、拼音或首字母" else "歌曲、歌手、文件夹或拼音",
                compact = inlineActions,
                alwaysShowActions = true) {
                    Row {
                        // Short landscape: put the primary action in the editor row, not below the IME.
                        // Keep the same text field/focus throughout IME animation; other actions remain
                        // available by folding the keyboard without losing the query or results.
                        if (inlineActions && songs.isNotEmpty() && !albumPending)
                            TextButton(onClick={onPlay(batch,0)}, modifier=Modifier.heightIn(min=48.dp),
                                contentPadding=PaddingValues(horizontal=12.dp)) {
                                Text("全部播放 · ${songs.size}", maxLines=1)
                            }
                        if (keyboardSearch && tab == LibraryTab.ALBUMS && group.isEmpty() && current != null)
                            Text("${groups.size} 张专辑", maxLines = 1, modifier=Modifier.align(Alignment.CenterVertically))
                        if (query.isNotEmpty()) LibraryAction(Icons.Rounded.Clear,"清空搜索") { onQueryChange("") }
                        if (inlineActions) LibraryAction(Icons.Rounded.KeyboardArrowDown,"收起键盘，保留搜索") { ime?.hide() }
                        if (keyboardSearch) LibraryAction(Icons.AutoMirrored.Rounded.ArrowBack,"退出搜索") { closeSearch() }
                    }
            }
            LaunchedEffect(focusSearch) {
                if (focusSearch) {
                    searchFocus.requestFocus()
                    focusSearch = false
                }
            }
        }
        if (!keyboardSearch) {
        if(!compactRail) categories()
        if(tab==LibraryTab.FOLDERS && group.isBlank()) Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf("音乐文件夹","目录树","最近访问").forEachIndexed { i,label ->
                TextButton({
                    flat=i!=1
                    recentFolders=i==2
                    viewPrefs.edit().putBoolean("flat",flat).apply()
                }) { Text(label,color=if(i==when {recentFolders->2;flat->0;else->1}) Amber else TextSecondary) }
            }
            visits.firstOrNull()?.let { last ->
                if (recentFolders) TextButton({
                    visits=emptyList()
                    viewPrefs.edit().remove("visits").remove("anchorFolder").remove("anchorSong").remove("anchorOffset").remove("anchorStyle").apply()
                }) { Text("清空访问记录") }
                else if (data.any { it.folder.trim('/') == last }) TextButton({ visit(last) }) {
                    Text("继续浏览 · "+last.substringAfterLast('/'))
                }
            }
        }
        if (group.isNotEmpty() && tab!=LibraryTab.PLAYLISTS) Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            IconButton({up()}) { Icon(Icons.Rounded.KeyboardArrowLeft,"上一级") }
            if (tab==LibraryTab.FOLDERS) TextButton({
                recursive=!recursive
                viewPrefs.edit().putBoolean("recursive",recursive).apply()
            }) { Text(if(recursive) "含子目录 ✓" else "仅本层") }
            if (tab == LibraryTab.ALBUMS) {
                TextButton({ group = "" }) { Text("› $albumTitle") }
            } else {
                val parts = if(tab==LibraryTab.FOLDERS && !flat) group.split('/') else listOf(group)
                parts.forEachIndexed { i, s -> TextButton({group=parts.take(i+1).joinToString("/")}) {Text("› $s")} }
            }
        }
        verified?.let { Text(it.message, Modifier.padding(horizontal=18.dp), color=TextSecondary,
            style=MaterialTheme.typography.bodySmall) }
        if(tab==LibraryTab.RECENT) Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton({latest=false}) {Text("最近播放",color=if(!latest) Amber else TextSecondary)}
            TextButton({latest=true}) {Text("最近添加",color=if(latest) Amber else TextSecondary)}
            if(!latest && recent.isNotBlank()) TextButton({history.edit().remove("ids").apply()}) {Text("清除最近播放")}
        }
        if (tab==LibraryTab.PLAYLISTS) Row(Modifier.horizontalScroll(rememberScrollState())) {
            if(group.isEmpty()) TextButton({naming=""}) { Text("＋ 新建歌单") }
            else {
                IconButton({up()}) { Icon(Icons.Rounded.KeyboardArrowLeft,"返回歌单") }
                if (group in lists && (group != PlaylistStore.FAVORITES || lists[group].orEmpty().isNotEmpty()))
                    IconButton({ confirmRemoval(group) }) {
                        Icon(Icons.Rounded.DeleteOutline,
                            if (group == PlaylistStore.FAVORITES) "清空收藏" else "删除歌单", tint = TextSecondary)
                    }
            }
            historyEdits.lastOrNull { group.isBlank() || it.first == group }?.let { entry ->
                val (name, ids, undoExpected) = entry
                IconButton({
                    if (historyEdits.lastOrNull { it.first == name } !== entry) return@IconButton
                    val actual = PlaylistStore.readAll(prefs)[name]
                    if (actual != undoExpected || (actual == null && PlaylistStore.validName(name, prefs.all.keys, false) != null)) {
                        historyEdits.removeAll { it.first == name }
                        notifyPlaylist(context,"歌单已变更，无法撤销")
                    } else if (PlaylistStore.writeIfUnchanged(prefs, name, ids, undoExpected)) {
                        historyEdits.removeAt(historyEdits.indexOfLast { it === entry })
                        notifyPlaylist(context,"已撤销 · $name")
                    } else notifyPlaylist(context,"撤销未写入，请重试")
                }) {Icon(Icons.Rounded.Undo, "撤销对「$name」的修改")}
            }
            if (group.isNotBlank()) {
                Text(group, Modifier.widthIn(max=130.dp).align(Alignment.CenterVertically),maxLines=1,overflow=TextOverflow.Ellipsis)
                TextButton({picking=group}) { Text("添加歌曲") }
                if (query.isBlank() && !choosing && lists[group].orEmpty().size>1)
                    TextButton({dragging=true}) { Text("拖动排序") }
            }
            if(group in lists) TextButton({ duplicate=group to lists.getValue(group) }) { Text("复制歌单") }
            if(group.isNotBlank() && group!="收藏") TextButton({naming=group}) {Text("重命名")}
            if(current != null && group.isNotBlank() && query.isEmpty() && lists[group].orEmpty().size > songs.size) TextButton({ cleaning=group }, enabled=tracks.isNotEmpty()) { Text("检查失效引用 · ${lists[group].orEmpty().size - songs.size} 首") }
        }
        }
        if(!inlineActions && !albumPending && songs.isNotEmpty() && (!hidden || choosing || search || transport.rows.isEmpty())) {
            val actionScroll = rememberScrollState()
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                .then(if (keyboardSearch) Modifier.horizontalScroll(actionScroll) else Modifier)
                .padding(horizontal=12.dp), verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={onPlay(batch,0)},enabled=batch.isNotEmpty() && !albumPending,modifier=Modifier.heightIn(min=48.dp)) {
                    Icon(Icons.Rounded.PlayArrow,null)
                    Text(if(choosing) "播放 ${batch.size}" else "全部播放 · ${songs.size}")
                }
                LibraryAction(Icons.Rounded.Shuffle,"随机播放", batch.isNotEmpty() && !albumPending) {
                    val pool = if (dev.localaudio.player.audio.UsbDirectPlayer.isEnabled()) batch
                        else batch.filterNot { it.looksLikeDsd() }
                    if (pool.isEmpty()) onPlay(batch,0) else {
                        transport.change(PlayMode.SHUFFLE)
                        onPlay(pool,pool.indices.random())
                    }
                }
                Spacer(Modifier.weight(1f))
                if (choosing) TextButton({choosing=false;selected=emptySet()}) { Text("完成") }
                else LibraryAction(Icons.Rounded.PlaylistAdd,"加入歌单") { target=batch.map { it.id } }
                var menu by remember { mutableStateOf(false) }
                Box {
                    LibraryAction(Icons.Rounded.MoreVert,"列表操作") { menu=true }
                    DropdownMenu(menu,{menu=false},containerColor=Surface1) {
                        if (tab==LibraryTab.PLAYLISTS && group.isNotBlank() && query.isBlank() && !choosing) {
                            DropdownMenuItem({Text("排列歌单")},{menu=false;sortingList=true},enabled=songs.size>1)
                            DropdownMenuItem({Text("导出 M3U8 · 本机引用")},{
                                menu=false
                                export=songs
                                createFile.launch(m3uFileName(group))
                            },enabled=songs.size==lists[group]?.size)
                        }
                        DropdownMenuItem({Text("多选")},{menu=false;choosing=true})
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
                if(tab==LibraryTab.PLAYLISTS && group.isNotEmpty()) TextButton({
                    save(group,lists[group].orEmpty().filterNot { it in selected })
                    selected=emptySet(); choosing=false
                },enabled=batch.isNotEmpty()) { Text("移出所选") }
                TextButton({onAppend(batch)},enabled=batch.isNotEmpty()){Text("加入队列")}
            }
        }
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().nestedScroll(collapse)) {
        if(current == null) {
            if (albumPending) Column(Modifier.fillMaxWidth().padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Text("正在恢复已核对顺序…",color=TextSecondary)
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        else if(groups.isEmpty() && songs.isEmpty()) Column(Modifier.fillMaxWidth().padding(20.dp).verticalScroll(rememberScrollState())) {
            Text(when {tab==LibraryTab.RECENT && query.isBlank()->if(latest)"最近添加为空" else "最近播放为空";tab==LibraryTab.FOLDERS && recentFolders->"暂无最近访问的音乐文件夹";query.isNotBlank() && tab == LibraryTab.ALBUMS && group.isEmpty()->"未找到匹配的专辑，可试试专辑名、拼音或年份";query.isNotBlank()->"未找到匹配的曲目";tab==LibraryTab.PLAYLISTS->"歌单里还没有可用歌曲";else->"选择本机音频文件或音乐目录开始收听"},color=TextSecondary)
            if (query.isNotBlank()) TextButton({onQueryChange("")}) {Text("清空搜索")} else if (tab==LibraryTab.PLAYLISTS && group.isNotBlank() && tracks.isNotEmpty()) Button({ picking=group }) {Text("添加歌曲")} else TextButton(onScan){Text("导入音乐")}
        }
        val systemDensity=LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(systemDensity.density,systemDensity.fontScale*style.percent/100f)) {
        if (!albumPending && current!=null) scroll.SaveableStateProvider("${tab.id}/$group/$sort/${query.isNotBlank()}") {
            var previousQuery by rememberSaveable { mutableStateOf(query) }
            if (tab == LibraryTab.ALBUMS && group.isEmpty()) {
                val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
                LaunchedEffect(query) {
                    if (query != previousQuery && query.isNotBlank()) grid.requestScrollToItem(0)
                    previousQuery = query
                }
                val wall = style.columns == AlbumWallLayout.MODE
                IndexedPane(stops, { grid.firstVisibleItemIndex }, { grid.requestScrollToItem(it) }) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val hasIndex = stops.size >= 2
                        val scale = LocalDensity.current.fontScale
                        val preferred = if (wall) AlbumWallLayout.columns(maxWidth.value, scale, hasIndex) else columns
                        val count = AlbumWallLayout.visibleColumns(preferred, maxWidth.value, maxHeight.value, scale, hasIndex)
                        val compactRow = count == 1
                        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                            columns = GridCells.Fixed(count),
                            state = grid, modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = AlbumWallLayout.START_DP.dp, end = AlbumWallLayout.endDp(hasIndex).dp,
                                top = 8.dp, bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(if (wall) AlbumWallLayout.GAP_DP.dp else 12.dp),
                            verticalArrangement = Arrangement.spacedBy(((if (wall) 4 else 8) + 4 * style.density).dp)
                        ) {
                            items(groups.size, key={ groups[it].first }) { index ->
                                val (encoded, groupMembers) = groups[index]
                                val key = AlbumKey.decode(encoded) ?: AlbumKey.UNKNOWN
                                val title = AlbumGrouping.albumTitle(key, groupMembers)
                                val artist = AlbumGrouping.artistLabel(groupMembers, key)
                                val cover = groupMembers.firstOrNull { !enrichments[it.id]?.coverFile.isNullOrBlank() }
                                    ?: groupMembers.firstOrNull { it.hasEmbeddedArt } ?: groupMembers.first()
                                if (compactRow) {
                                    LibraryRowCard(
                                        title = title,
                                        subtitle = "$artist · ${groupMembers.size} 首",
                                        onClick = { if (onOpenAlbum != null) onOpenAlbum(key) else group = encoded },
                                        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                                            contentDescription = "专辑：$title；艺人：$artist；共 ${groupMembers.size} 首"
                                        },
                                        leading = {
                                            TrackArtwork(
                                                cover.id,
                                                LibraryRepository.trackUri(cover.id),
                                                64.dp,
                                                12.dp,
                                                modifier = LocalAlbumMotion.current(encoded),
                                                coverFile = enrichments[cover.id]?.coverFile
                                            )
                                        }
                                    )
                                } else {
                                    AlbumCard(
                                        title = title,
                                        artist = artist,
                                        count = groupMembers.size,
                                        compact = wall,
                                        onClick = { if (onOpenAlbum != null) onOpenAlbum(key) else group = encoded },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        TrackArtwork(
                                            cover.id,
                                            LibraryRepository.trackUri(cover.id),
                                            180.dp,
                                            14.dp,
                                            LocalAlbumMotion.current(encoded).fillMaxSize(),
                                            enrichments[cover.id]?.coverFile
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                return@SaveableStateProvider
            }
            @Composable
            fun songCell(i: Int) {
                val t = songs[i]
                fun toggle() {
                    selected = if (t.id in selected) selected - t.id else selected + t.id
                }
                LibrarySong(t, enrichments[t.id]?.coverFile, style, columns > 1, currentMediaId == t.id.toString(),
                    isPlaying, choosing, t.id in selected, query.isNotBlank(),
                    click = { if (choosing) toggle() else onPlay(songs, i) },
                    hold = { choosing = true; toggle() }, more = { detail = t },
                    compactSearch = shortIme && columns == 1)
            }
            // Tiny, single-section result sets don't need a lazy grid or a letter rail.
            // Keep the same cells, keys, controls, scrolling and large-font behaviour.
            if (query.isNotBlank() && columns == 1 && groups.isEmpty() && stops.size < 2 && songs.size in 1..4) {
                val offset = rememberScrollState()
                LaunchedEffect(query) {
                    if (previousQuery != query) offset.scrollTo(0)
                    previousQuery = query
                }
                Column(Modifier.fillMaxSize().verticalScroll(offset).padding(horizontal = 12.dp, vertical = if(shortIme) 0.dp else 4.dp)) {
                    // Recycle layout nodes, but reset remembered state on identity change.
                    for (i in songs.indices) ReusableContent(songs[i].id) { songCell(i) }
                }
                return@SaveableStateProvider
            }
            val layoutKey = "${style.encode()}|${columns}|${systemDensity.density}|${systemDensity.fontScale}"
            val restoreAnchor = remember(tab, group, songs, groups.size, query, layoutKey) {
                if (tab==LibraryTab.FOLDERS && query.isBlank() && group.isNotBlank() &&
                    viewPrefs.getString("anchorFolder",null)==group && viewPrefs.contains("anchorSong")) {
                    val id=viewPrefs.getLong("anchorSong",0L)
                    val anchor=songs.indexOfFirst { it.id==id }
                    val offset = if (viewPrefs.getString("anchorStyle", null) == layoutKey)
                        viewPrefs.getInt("anchorOffset", 0).coerceAtLeast(0) else 0
                    if (anchor < 0) 0 to 0 else (anchor + groups.size) to offset
                } else 0 to 0
            }
            val state = rememberLazyGridState(initialFirstVisibleItemIndex = restoreAnchor.first,
                initialFirstVisibleItemScrollOffset = restoreAnchor.second)
            if(tab==LibraryTab.FOLDERS && group.isNotBlank() && query.isBlank()) {
                LaunchedEffect(state,group,songs,groups.size,layoutKey) {
                    snapshotFlow {
                        if (state.isScrollInProgress || state.layoutInfo.totalItemsCount == 0) null
                        else state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
                    }.collect { anchor ->
                            val track = anchor?.let { songs.getOrNull(it.first - groups.size) }
                            if (track != null && anchor != null) viewPrefs.edit().putString("anchorFolder",group)
                                .putLong("anchorSong",track.id).putInt("anchorOffset",anchor.second)
                                .putString("anchorStyle",layoutKey).apply()
                        }
                }
            }
            LaunchedEffect(query) {
                if (query != previousQuery && query.isNotBlank()) state.requestScrollToItem(0)
                previousQuery = query
            }
            IndexedPane(stops, { state.firstVisibleItemIndex }, { state.requestScrollToItem(it) }) {
                LazyVerticalGrid(GridCells.Fixed(columns),Modifier.fillMaxSize(),state=state,
                    horizontalArrangement=Arrangement.spacedBy(10.dp),
                    contentPadding=PaddingValues(horizontal=12.dp,vertical=4.dp)) {
                    items(groups.size,key={ "group:"+groups[it].first },span={ GridItemSpan(maxLineSpan) }) { idx ->
                        val (name, items)=groups[idx]
                        Row(Modifier.fillMaxWidth().clickable {
                            when {
                                tab==LibraryTab.ARTISTS && onOpenArtist!=null -> onOpenArtist(name)
                                tab==LibraryTab.FOLDERS -> visit(name)
                                else -> group=name
                            }
                        }.padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
                            val first = items.firstOrNull { !enrichments[it.id]?.coverFile.isNullOrBlank() }
                                ?: items.firstOrNull { it.hasEmbeddedArt } ?: items.firstOrNull()
                            if(tab==LibraryTab.ARTISTS) Monogram(name,48.dp)
                            else if (first!=null && tab!=LibraryTab.FOLDERS) TrackArtwork(first.id,LibraryRepository.trackUri(first.id),
                                48.dp,coverFile=enrichments[first.id]?.coverFile)
                            else Icon(if(tab==LibraryTab.FOLDERS) Icons.Rounded.Folder else Icons.Rounded.LibraryMusic,null,
                                Modifier.size(44.dp),tint=Amber)
                            Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                                Text(if(tab==LibraryTab.FOLDERS) name.substringAfterLast('/') else name,maxLines=2,
                                    overflow=TextOverflow.Ellipsis,color=TextPrimary)
                                if(tab==LibraryTab.FOLDERS) Text(name,style=MaterialTheme.typography.bodySmall,
                                    color=TextSecondary,maxLines=2,overflow=TextOverflow.Ellipsis)
                                if(tab==LibraryTab.PLAYLISTS && name=="收藏") Text("内置歌单",style=MaterialTheme.typography.bodySmall,color=Amber)
                            }
                            Text("${items.size} 首",color=TextSecondary,style=MaterialTheme.typography.bodySmall)
                            if(tab==LibraryTab.PLAYLISTS && name in lists) {
                                var shortcuts by remember(name) { mutableStateOf(false) }
                                Box {
                                    IconButton({shortcuts=true}) { Icon(Icons.Rounded.MoreVert,"管理歌单 $name") }
                                    DropdownMenu(shortcuts,{shortcuts=false},containerColor=Surface1) {
                                        DropdownMenuItem({Text("添加歌曲")},{shortcuts=false;picking=name})
                                        DropdownMenuItem({Text("复制歌单")},{shortcuts=false;duplicate=name to lists.getValue(name)})
                                        if(name!="收藏") DropdownMenuItem({Text("重命名")},{shortcuts=false;naming=name})
                                        if (name != PlaylistStore.FAVORITES || lists[name].orEmpty().isNotEmpty()) {
                                            DropdownMenuItem(
                                                text = { Text(if (name == PlaylistStore.FAVORITES) "清空收藏" else "删除歌单", color = Danger) },
                                                onClick = { shortcuts = false; confirmRemoval(name) })
                                        }
                                    }
                                }
                            }
                            if(tab==LibraryTab.FOLDERS && recentFolders) IconButton({
                                visits=visits-name
                                val editor = viewPrefs.edit().putString("visits",visits.joinToString("\u0000"))
                                if (viewPrefs.getString("anchorFolder", null) == name) {
                                    editor.remove("anchorFolder").remove("anchorSong").remove("anchorOffset").remove("anchorStyle")
                                }
                                editor.apply()
                            }) { Icon(Icons.Rounded.Close,"移除最近访问 · $name") }
                            if(tab==LibraryTab.FOLDERS && flat) IconButton({
                                val pinning = name !in pins
                                pins = if (pinning) pins + name else pins - name
                                // Keep the newly pinned item visible instead of anchoring the old first row.
                                if (pinning && !recentFolders) state.requestScrollToItem(0)
                                viewPrefs.edit().putStringSet("pins",pins).apply()
                            }) {
                                Icon(if(name in pins) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    if(name in pins) "取消固定 · $name" else "固定文件夹 · $name",tint=if(name in pins) Amber else TextSecondary)
                            }
                        }
                    }
                    items(songs.size,key={songs[it].id}) { i -> songCell(i) }
                }
            }
        }
        }
        }
    }
    detail?.let { selectedTrack ->
        val t=data.firstOrNull { it.id==selectedTrack.id } ?: selectedTrack
        val meta = enrichments[t.id]
        AlertDialog(onDismissRequest={detail=null},title={Text(t.title,Modifier.heightIn(max=160.dp).verticalScroll(rememberScrollState()))},text={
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
                if(tab==LibraryTab.PLAYLISTS && group in lists) {
                    val ids=lists.getValue(group)
                    TextButton({save(group,ids-t.id);detail=null}, enabled=t.id in ids) {
                        Text(if(group==PlaylistStore.FAVORITES) "取消收藏" else "移出歌单", color=Danger)
                    }
                    val index=ids.indexOf(t.id)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({save(group,listOf(t.id)+(ids-t.id));detail=null},enabled=index>0){Text("置顶")}
                        for(dir in listOf(-1,1)) TextButton({
                            save(group,ids.toMutableList().apply { add(index+dir,removeAt(index)) });detail=null
                        },enabled=index>=0 && index+dir in ids.indices){Text(if(dir<0)"上移" else "下移")}

                    }
                }
                TextButton({detail=null;onMatch(t)}) {Text("校正资料与在线匹配")}
            }
        },confirmButton={TextButton({detail=null}) {Text("完成")}})
    }
    target?.let { ids -> PlaylistDestination(ids) { target=null } }
    duplicate?.let { (source, snapshot) ->
        PlaylistNameDialog("", {duplicate=null}, copyFrom=source) { name ->
            if(PlaylistStore.readAll(prefs)[source]!=snapshot) {
                duplicate=null
                notifyPlaylist(context,"原歌单已发生变化，请重新复制")
            } else if(appendSongs(edits,context,name,snapshot,true)) {
                duplicate=null
                notifyPlaylist(context,"已复制为「$name」")
            }
        }
    }
    naming?.let { old ->
        PlaylistNameDialog(old, {naming=null}) { name ->
            if (old.isBlank() && data.isNotEmpty()) {
                naming = null
                creating = name
                return@PlaylistNameDialog
            }
            val ok = if (old.isBlank()) appendSongs(edits,context,name,emptyList(),true)
                else PlaylistStore.rename(prefs,old,name)
            if (ok) {
                onQueryChange("")
                search=false
                group=name
                historyEdits.removeAll { it.first == name || it.first == old }
                naming=null
            } else notifyPlaylist(context,"名称已占用或保存失败")
        }
    }
}

@Composable
internal fun rememberPrefs(name:String) = LocalContext.current.getSharedPreferences(name, Context.MODE_PRIVATE)

private class BrowseResult(val query: String, val groups: List<Pair<String,List<TrackEntity>>>,
    val songs: List<TrackEntity>, val groupLetters: Map<String, String>, val songStops: List<LetterStop>)

// Retain only the last unfiltered order of the two data-only tabs, never history,
// playlists, folders, corrections from an earlier library or previous queries.
private class RootPages {
    private val pages = mutableMapOf<LibraryTab, Pair<BrowseOrder, BrowseResult>>()
    fun get(tab: LibraryTab, order: BrowseOrder) = pages[tab]?.takeIf { it.first == order }?.second
    fun put(tab: LibraryTab, order: BrowseOrder, page: BrowseResult) {
        if (tab == LibraryTab.SONGS || tab == LibraryTab.ALBUMS) pages[tab] = order to page
    }
}

private class BrowseSnapshot(val data: List<TrackEntity>, val tab:LibraryTab, val group:String,
    val sort:BrowseOrder, val lists:Map<String,List<Long>>, val recent:String, val albumOrder:AlbumOrder?,
    val albumIndex: Lazy<AlbumIndex>, val flat:Boolean, val recursive:Boolean, val lookup: LibraryLookup,
    val trackSearch: TrackSearch, val pages: RootPages) {
    private var unfiltered = if (group.isEmpty()) pages.get(tab, sort) else null
    private var slot by mutableStateOf(mutableStateOf(unfiltered), referentialEqualityPolicy())
    val result get() = slot.value
    private var requested: String? = null
    private var pending: Job? = null

    fun cancel() { pending?.cancel() }

    // The main thread owns the active slot and the unfiltered page cache.
    // Only the request's own slot may be written by its worker. Even A→B→A
    // cannot let a late result replace the last edit, irrespective of timing.
    fun request(scope: CoroutineScope, query: String) {
        if (query == requested) return
        requested = query
        cancel()
        val target = mutableStateOf(if (query.isEmpty()) unfiltered else null)
        slot = target
        if (target.value != null) return
        pending = scope.launch(Dispatchers.Default) {
            val next = build(query)
            ensureActive()
            if (query.isEmpty()) withContext(Dispatchers.Main.immediate) {
                if (slot === target) {
                    unfiltered = next
                    if (group.isEmpty()) pages.put(tab, sort, next)
                }
            }
            target.value = next
        }
    }

    private suspend fun build(query: String): BrowseResult {
        val context = kotlin.coroutines.coroutineContext
        val terms = searchTerms(query.trim())
        val albums = tab == LibraryTab.ALBUMS && group.isEmpty()
        // Search whole albums below, so one matching track never shrinks the card's count or artwork.
        val matches = if (albums) data else trackSearch.filter(terms)
        val byName = linkedMapOf<String,MutableList<TrackEntity>>()
        fun put(key:String,t:TrackEntity) { byName.getOrPut(key){mutableListOf()}.add(t) }
        var lastArtist: String? = null
        var credits = emptyList<String>()
        val songs = ArrayList<TrackEntity>(if (tab == LibraryTab.SONGS) matches.size else 0)
        if (tab == LibraryTab.RECENT) {
            val byId = matches.associateBy { it.id }
            songs.addAll(recent.split(',').mapNotNull { byId[it.toLongOrNull()] })
        } else if (tab == LibraryTab.PLAYLISTS) {
            val byId = matches.associateBy { it.id }
            for ((name, ids) in lists) {
                val members = ids.mapNotNullTo(ArrayList()) { byId[it] }
                if (group == name) songs.addAll(members)
                else if (group.isEmpty() && (query.isBlank() || members.isNotEmpty() || name.contains(query,true)))
                    byName[name] = members
            }
        } else if (tab != LibraryTab.SONGS && !albums) for (t in matches) {
            context.ensureActive()
            when (tab) {
                LibraryTab.FOLDERS -> {
                    val path = t.folder.ifBlank { "未分类" }.trim('/')
                    val prefix = if (group.isEmpty()) "" else "$group/"
                    when {
                        flat && group.isEmpty() -> put(path,t)
                        path == group -> songs.add(t)
                        recursive && group.isNotEmpty() && path.startsWith(prefix) -> songs.add(t)
                        !flat && path.startsWith(prefix) -> put(prefix + path.removePrefix(prefix).substringBefore('/'),t)
                    }
                }
                LibraryTab.ARTISTS -> {
                    if (lastArtist != t.artist) {
                        credits = t.artists()
                        lastArtist = t.artist
                    }
                    if (group.isEmpty()) credits.forEach { put(it,t) } else if (group in credits) songs.add(t)
                }
                LibraryTab.ALBUMS -> {
                    val key = albumIndex.value.keyOf(t.id) ?: AlbumKey.UNKNOWN
                    if (group == key.encode()) songs.add(t)
                }
            }
        }
        // The album root always uses the complete post-correction snapshot.
        // Reuse its first-appearance order and immutable members; never regroup
        // filtered hits, or encode and immediately decode a key for every track.
        val albumKeys = if (albums) albumIndex.value.keys.associateBy {
            context.ensureActive()
            it.encode()
        } else emptyMap()
        val groups = if (albums) albumKeys.mapValues { albumIndex.value.members(it.value) } else byName
        val ordering = LibraryOrdering(sort)
        val songIndex = linkedMapOf<String, Int>()
        when {
            tab == LibraryTab.ALBUMS -> if (albumOrder != null) {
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
            tab == LibraryTab.SONGS || tab == LibraryTab.FOLDERS || tab == LibraryTab.ARTISTS -> {
                var comparisons = 0
                val comparator = Comparator<TrackEntity> { left, right ->
                    if (comparisons++ % 32 == 0) context.ensureActive()
                    ordering.songs.compare(left, right)
                }
                val source = if (tab == LibraryTab.SONGS) matches else songs
                if (source.isNotEmpty() && lookup.field(source.first(), sort.field) != null) {
                    // Classify once, not twice per comparison and again for the rail.
                    // Sorting each bucket preserves the old primary key and id tie-break.
                    val buckets = mutableMapOf<String, MutableList<TrackEntity>>()
                    for ((i, t) in source.withIndex()) {
                        if (i % 32 == 0) context.ensureActive()
                        val section = lookup.section(checkNotNull(lookup.field(t, sort.field)))
                        buckets.getOrPut(section) { mutableListOf() }.add(t)
                    }
                    songs.clear()
                    for (letter in buckets.keys.sortedWith { l, r -> lookup.compareLetters(l, r, sort.descending) }) {
                        val rows = buckets.getValue(letter)
                        rows.sortWith(comparator)
                        if (groups.isEmpty()) songIndex[letter] = songs.size
                        songs.addAll(rows)
                    }
                } else {
                    if (source !== songs) songs.addAll(source)
                    songs.sortWith(comparator)
                }
                context.ensureActive()
            }
        }
        fun label(name: String) = when(tab) {
            LibraryTab.FOLDERS -> name.substringAfterLast('/')
            LibraryTab.ALBUMS -> {
                val members = groups[name].orEmpty()
                AlbumGrouping.albumTitle(albumKeys.getValue(name), members)
            }
            else -> name
        }
        val names = groups.keys.associateWith { context.ensureActive(); label(it) }
        val indexed = tab == LibraryTab.ARTISTS || tab == LibraryTab.FOLDERS || albums
        val filtered = if (!albums || terms.isEmpty()) groups.toList() else groups.toList().filter { (id, members) ->
            context.ensureActive()
            val artist = AlbumGrouping.artistLabel(members, albumKeys.getValue(id))
            terms.all { term ->
                lookup.matches(names.getValue(id), term) || lookup.matches(artist, term) ||
                    members.any { t ->
                        lookup.matches(t.artist, term) || lookup.matches(t.albumArtist, term) ||
                            (t.year > 0 && term == t.year.toString()) || lookup.matches(t.title, term) ||
                            t.displayName.contains(term, true) || t.folder.contains(term, true) || t.mimeType.contains(term, true)
                    }
            }
        }
        val ordered = filtered.sortedWith { a,b ->
            context.ensureActive()
            if (tab == LibraryTab.PLAYLISTS && (a.first == "收藏") != (b.first == "收藏"))
                return@sortedWith if (a.first == "收藏") -1 else 1
            val x = names.getValue(a.first)
            val y = names.getValue(b.first)
            val section = if (indexed) lookup.compareSections(x, y, sort.descending) else 0
            if (section != 0) return@sortedWith section
            val c = ordering.text(x, y)
            if (c != 0) c else a.first.compareTo(b.first)
        }
        // Search relevance is an explicit prefix, not a change to stored sorting or membership.
        val ranked = if (albums && terms.isNotEmpty()) exactAlbumFirst(ordered, query) { context.ensureActive(); names.getValue(it.first) } else ordered
        // A relevance-ranked prefix may no longer be contiguous in A–Z. Never show a misleading rail.
        val letters = if (indexed && ranked == ordered) ordered.associate { it.first to lookup.section(names.getValue(it.first)) }
            else emptyMap()
        return BrowseResult(query, ranked, songs, letters, songIndex.map { LetterStop(it.key, it.value) })
    }
}
