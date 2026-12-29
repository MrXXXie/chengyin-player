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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import dev.localaudio.player.data.*
import kotlinx.coroutines.*

private data class Hits(val songs: List<TrackEntity>, val albums: List<TrackEntity>, val artists: List<ArtistSummary>)

@Composable
internal fun PulseBrowser(
    searching: Boolean, query: String, update: (String) -> Unit, tracks: List<TrackEntity>,
    index: AlbumIndex, lookup: LibraryLookup, tags: Map<Long,TrackEnrichment>,
    close: () -> Unit, search: () -> Unit, category: (LibraryTab) -> Unit, queue: () -> Unit,
    player: () -> Unit, album: (TrackEntity) -> Unit, artist: (String) -> Unit,
    play: (List<TrackEntity>, Int) -> Unit
) {
    val focus = remember { FocusRequester() }
    val artists by produceState<List<ArtistSummary>?>(null, tracks, index) {
        value = withContext(Dispatchers.Default) { ArtistIndex.build(tracks, index) }
    }
    val order = LibraryTab.parseOrder(rememberPrefs("library_view").getString(LibraryTab.PREFS_KEY, null))
    Column(Modifier.fillMaxSize().background(Obsidian).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Rounded.Close,"关闭", tint = TextPrimary) }
            if (searching) {
                OutlinedTextField(query, { update(it.take(100)) }, Modifier.weight(1f).focusRequester(focus),
                    singleLine = true, shape = CircleShape, placeholder = { Text("歌曲、专辑、歌手或拼音", maxLines = 1) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ update("") }) {
                        Icon(Icons.Rounded.Backspace, "清空")
                    } })
                LaunchedEffect(Unit) { focus.requestFocus() }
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
        } else if (query.isBlank()) {
            Text("快速查找", Modifier.padding(18.dp), color = TextSecondary)
            LazyColumn {
                items(order.size) { i ->
                    Text(order[i].label, Modifier.fillMaxWidth().clickable { category(order[i]) }
                        .padding(horizontal = 22.dp, vertical = 15.dp), color = TextPrimary, fontSize = 18.sp)
                }
            }
        } else key(query, tracks, artists) {
            val hits by produceState<Hits?>(null) {
                delay(100)
                value = withContext(Dispatchers.Default) {
                    val terms = query.trim().split(Regex("\\s+"))
                    fun matches(vararg fields: String): Boolean {
                        ensureActive()
                        return terms.all { q -> fields.any { lookup.matches(it, q) } }
                    }
                    Hits(tracks.filter { matches(it.title, it.artist, it.album, it.albumArtist, it.displayName) },
                        index.keys.mapNotNull { k -> index.members(k).firstOrNull()?.takeIf {
                            matches(it.album, it.albumArtist, it.artist)
                        } }, artists.orEmpty().filter { matches(it.name) })
                }
            }
            val hit = hits
            if (hit == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Amber)
            else LazyColumn(Modifier.fillMaxSize()) {
                if (hit.artists.isEmpty() && hit.albums.isEmpty() && hit.songs.isEmpty())
                    item { Text("没有找到匹配的音乐", Modifier.padding(24.dp), color = TextSecondary) }
                if (hit.artists.isNotEmpty()) {
                    item { SectionLabel("歌手", hit.artists.size) }
                    items(hit.artists.size) { i ->
                        val person = hit.artists[i]
                        Text(person.name, Modifier.fillMaxWidth().clickable { artist(person.name) }
                            .padding(horizontal = 18.dp, vertical = 15.dp), color = TextPrimary)
                    }
                }
                if (hit.albums.isNotEmpty()) {
                    item { SectionLabel("专辑", hit.albums.size) }
                    item { LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(hit.albums.size) { i ->
                            val tr = hit.albums[i]
                            Column(Modifier.width(128.dp).clickable { album(tr) }) {
                                TrackArtwork(tr.id, LibraryRepository.trackUri(tr.id), 128.dp, coverFile = tags[tr.id]?.coverFile)
                                Text(tr.album.ifBlank { "未知专辑" }, Modifier.padding(top = 6.dp),
                                    color = TextPrimary, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } }
                }
                if (hit.songs.isNotEmpty()) item { SectionLabel("歌曲", hit.songs.size) }
                items(hit.songs.size) { i ->
                    val tr = hit.songs[i]
                    Row(Modifier.fillMaxWidth().clickable { play(hit.songs, i) }
                        .padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        TrackArtwork(tr.id, LibraryRepository.trackUri(tr.id), 48.dp, coverFile = tags[tr.id]?.coverFile)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(tr.title, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(tr.artist.ifBlank { tr.albumArtist }, color = TextSecondary, fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(formatMs(tr.durationMs), color = TextSecondary, fontSize = 12.sp)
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
