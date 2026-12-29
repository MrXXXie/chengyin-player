package dev.localaudio.player.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.localaudio.player.data.*
import dev.localaudio.player.data.playlist.PlaylistStore
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
internal fun playlistSnapshot(): Map<String, List<Long>> {
    val prefs = rememberPrefs(PlaylistStore.PREFS)
    var lists by remember(prefs) { mutableStateOf(PlaylistStore.readAll(prefs)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { store, _ ->
            lists = PlaylistStore.readAll(store)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        lists = PlaylistStore.readAll(prefs)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return lists
}

internal fun notifyPlaylist(context: android.content.Context, message: String) {
    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
}

// Activity lifetime only. Large track lists must never enter a SavedState bundle.
internal class PlaylistEdits : androidx.lifecycle.ViewModel() {
    val entries = mutableStateListOf<Triple<String, List<Long>, List<Long>?>>()

    fun record(name: String, before: List<Long>, after: List<Long>?) {
        if (before == after) return
        if (entries.size >= 10) entries.removeAt(0)
        entries.add(Triple(name, before, after))
    }

    fun invalidateChanged(current: Map<String, List<Long>>) {
        val latest = entries.associate { it.first to it.third }
        entries.removeAll { current[it.first] != latest[it.first] }
    }
}

@Composable
internal fun playlistEdits(): PlaylistEdits = androidx.lifecycle.viewmodel.compose.viewModel()

internal fun appendSongs(edits: PlaylistEdits, context: android.content.Context, name: String, ids: List<Long>, create: Boolean): Boolean {
    val prefs = context.getSharedPreferences(PlaylistStore.PREFS, 0)
    val lists = PlaylistStore.readAll(prefs)
    if (create && PlaylistStore.validName(name, prefs.all.keys, false) != null ||
        !create && name !in lists) {
        notifyPlaylist(context,"歌单已变更，请重新选择")
        return false
    }
    val old = lists[name].orEmpty()
    val next = (old + ids).distinct()
    if (!PlaylistStore.writeIfUnchanged(prefs, name, next, lists[name])) {
        notifyPlaylist(context,"歌单已变更或无法写入，请重新选择")
        return false
    }
    if (create) edits.entries.removeAll { it.first == name }
    else edits.record(name, old, next)
    val added = next.size - old.size
    if (ids.isNotEmpty()) notifyPlaylist(context,"$name · 新增 $added 首，跳过 ${ids.size - added} 首重复")
    return true
}

@Composable
internal fun PlaylistNameDialog(old: String, dismiss: () -> Unit, save: (String) -> Unit) {
    val lists = playlistSnapshot()
    var raw by rememberSaveable(old) { mutableStateOf(old) }
    val name = PlaylistStore.normalizeName(raw)
    val error = PlaylistStore.validName(raw, lists.keys - old, false)
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (old.isBlank()) "新建歌单" else "重命名歌单") },
        text = {
            OutlinedTextField(raw, { raw = it }, singleLine = true, label = { Text("歌单名称") },
                isError = raw.isNotEmpty() && error != null,
                supportingText = { if (raw.isNotEmpty() && error != null) Text(error) })
        },
        confirmButton = { TextButton({ save(name) }, enabled = error == null && name != old) { Text("保存") } },
        dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
internal fun PlaylistDestination(ids: List<Long>, dismiss: () -> Unit) {
    val edits = playlistEdits()
    val lists = playlistSnapshot()
    val context = LocalContext.current
    var create by rememberSaveable { mutableStateOf(false) }
    if (create) {
        PlaylistNameDialog("", { create = false }) {
            if (appendSongs(edits, context, it, ids, true)) dismiss()
        }
    } else AlertDialog(onDismissRequest = dismiss, title = { Text("加入歌单 · ${ids.size} 首") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(lists.keys.toList(), key = { it }) { name ->
                    Row(Modifier.fillMaxWidth().clickable {
                        if (appendSongs(edits, context, name, ids, false)) dismiss()
                    }.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f))
                        Text("${lists[name]?.size} 首", color = TextSecondary)
                    }
                }
            }
        }, confirmButton = { TextButton({ create = true }) { Text("＋ 新建歌单") } },
        dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
internal fun AddSongsButton(songs: List<TrackEntity>, enabled: Boolean) {
    var ids by remember { mutableStateOf<List<Long>?>(null) }
    TextButton({ ids = songs.map { it.id } }, enabled = enabled) {
        Icon(Icons.Rounded.PlaylistAdd, null)
        Text(" 加入歌单")
    }
    ids?.let { PlaylistDestination(it) { ids = null } }
}

@Composable
internal fun AddPlayingSong(id: Long?) {
    var target by remember { mutableStateOf<Long?>(null) }
    if (id != null && id != -1L) IconButton({ target = id }) {
        Icon(Icons.Rounded.PlaylistAdd, "加入歌单", tint = Amber)
    }
    target?.let { PlaylistDestination(listOf(it)) { target = null } }
}

private data class PickGroup(val name: String, val tracks: List<TrackEntity>, val letter: String)

private fun pickerGroups(data: List<TrackEntity>, tab: Int, search: String, lookup: LibraryLookup): List<PickGroup> {
    val terms = search.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
    val albums = if (tab == 3) AlbumGrouping.index(data) else null
    val result = linkedMapOf<String, MutableList<TrackEntity>>()
    for (t in data) {
        val labels = when (tab) {
            1 -> listOf(t.folder.trim('/').ifBlank { "未分类" })
            2 -> MatchRules.artists(t.artist).ifEmpty { listOf("未知艺术家") }
            3 -> listOf((albums?.keyOf(t.id) ?: AlbumKey.UNKNOWN).encode())
            else -> listOf(t.id.toString())
        }
        if (!terms.all { term ->
                listOf(t.title, t.album, t.artist, t.albumArtist, t.displayName, t.folder, t.folder.substringAfterLast('/'))
                    .any { lookup.matches(it, term) }
            }) continue
        for (label in labels.distinct()) result.getOrPut(label) { mutableListOf() }.add(t)
    }
    fun displayKey(label: String) = if (tab == 1) label.substringAfterLast('/') else label
    val natural = NaturalText()
    return result.map { (key, group) ->
        val label = when (tab) {
            0 -> group.first().title
            3 -> AlbumKey.decode(key)?.let { AlbumGrouping.albumTitle(it, group) } ?: "未知专辑"
            else -> key
        }
        PickGroup(label, group, lookup.section(displayKey(label)))
    }.sortedWith { a, b ->
        val x = displayKey(a.name)
        val y = displayKey(b.name)
        val section = lookup.compareSections(x, y, false)
        if (section != 0) section else natural.compare(x, y)
    }
}

@Composable
internal fun SongPicker(name: String, data: List<TrackEntity>, lookup: LibraryLookup, dismiss: () -> Unit) {
    val edits = playlistEdits()
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable(stateSaver=androidx.compose.runtime.saveable.Saver<Set<Long>,LongArray>(
        save={it.toLongArray()}, restore={it.toSet()}
    )) { mutableStateOf(emptySet<Long>()) }
    val groups by key(data, tab, query) {
        produceState<List<PickGroup>?>(null) {
            value = withContext(Dispatchers.Default) { pickerGroups(data, tab, query, lookup) }
        }
    }
    val visible = remember(groups) { groups.orEmpty().flatMap { it.tracks }.mapTo(linkedSetOf()) { it.id } }
    fun toggle(ids: Set<Long>) {
        picked = if (picked.containsAll(ids)) picked - ids else picked + ids
    }
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Surface1) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(dismiss) { Icon(Icons.Rounded.Close, "取消选歌") }
                    Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton({
                        if (appendSongs(edits, context, name, picked.toList(), false)) dismiss()
                    }, enabled = picked.isNotEmpty()) { Text("添加 (${picked.size})") }
                }
                OutlinedTextField(query,{ query=it },Modifier.fillMaxWidth(),singleLine=true,
                    placeholder={ Text("搜索歌曲、歌手、专辑或文件夹") })
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf("歌曲","文件夹","歌手","专辑").forEachIndexed { i, label ->
                        TextButton({tab=i}) { Text(label, color = if(i == tab) Amber else TextSecondary) }
                    }
                    TextButton({toggle(visible)}, enabled = visible.isNotEmpty()) {
                        Text(if (visible.isNotEmpty() && picked.containsAll(visible)) "取消全选" else "全选结果")
                    }
                }
                if (groups == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (visible.isEmpty()) Text(if (data.isEmpty()) "暂无歌曲，请先导入音乐" else "未找到匹配曲目")
                key(tab, query) {
                    val state = rememberLazyListState()
                    val stops = remember(groups) {
                        val first = linkedMapOf<String, Int>()
                        groups.orEmpty().forEachIndexed { i, item -> first.putIfAbsent(item.letter, i) }
                        first.map { LetterStop(it.key, it.value) }
                    }
                    Box(Modifier.weight(1f)) {
                        IndexedPane(stops, { state.firstVisibleItemIndex }, { state.requestScrollToItem(it) }) {
                            LazyColumn(Modifier.fillMaxSize(), state = state) {
                                items(groups.orEmpty()) { group ->
                                    val ids = remember(group) { group.tracks.mapTo(linkedSetOf()) { it.id } }
                                    val count = ids.count { it in picked }
                                    Row(Modifier.fillMaxWidth().clickable { toggle(ids) }.heightIn(min=62.dp),
                                        verticalAlignment=Alignment.CenterVertically) {
                                        TriStateCheckbox(when(count) {
                                            0 -> androidx.compose.ui.state.ToggleableState.Off
                                            ids.size -> androidx.compose.ui.state.ToggleableState.On
                                            else -> androidx.compose.ui.state.ToggleableState.Indeterminate
                                        }, null, Modifier.padding(end=14.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(group.name, maxLines=2, overflow=TextOverflow.Ellipsis)
                                            val first = group.tracks.first()
                                            Text(when(tab) {
                                                0 -> listOf(first.artist, first.album).filter { it.isNotBlank() }.joinToString(" · ")
                                                3 -> "${first.albumArtist}  $count / ${ids.size} 首"
                                                else -> "$count / ${ids.size} 首"
                                            }, color=TextSecondary, style=MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
