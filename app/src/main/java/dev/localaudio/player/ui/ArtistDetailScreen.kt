package dev.localaudio.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.produceState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import dev.localaudio.player.data.BrowseOrder
import dev.localaudio.player.data.LibraryOrdering
import dev.localaudio.player.data.SortField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.AlbumGrouping
import dev.localaudio.player.data.AlbumIndex
import dev.localaudio.player.data.AlbumKey
import dev.localaudio.player.data.ArtistAlbumRef
import dev.localaudio.player.data.ArtistIndex
import dev.localaudio.player.data.ArtistSummary
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.MatchRules
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Obsidian
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Teal
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary

/** Only primitives survive activity recreation; no track list or player is retained. */
internal class ArtistBrowseState {
    var showAllAlbums by mutableStateOf(false)
    var showAllSongs by mutableStateOf(false)
    val letter = mutableStateOf<String?>(null)
    var trackId: Long? = null
    var index = 0
    var offset = 0

    companion object {
        val Saver = listSaver<ArtistBrowseState, Any?>(
            save = { listOf(it.showAllAlbums, it.showAllSongs, it.letter.value, it.trackId, it.index, it.offset) },
            restore = { values ->
                ArtistBrowseState().apply {
                    showAllAlbums = values[0] as Boolean
                    showAllSongs = values[1] as Boolean
                    letter.value = values[2] as String?
                    trackId = values[3] as Long?
                    index = values[4] as Int
                    offset = values[5] as Int
                }
            }
        )
    }
}

/**
 * 歌手详情页：Monogram 头像、统计、播放全部/随机、关联专辑网格与歌曲列表。
 *
 * - [tracks] / [albumIndex] / [enrichments] 与曲库页使用同一份补全数据。
 * - 关联专辑经 [ArtistIndex.albumsFor] 计算，两列展示（大字 fontScale >= 1.5 时单列），
 *   默认最多 6 张可展开。歌曲默认最多 5 首可展开。
 * - 本页不会自动播放。
 * - 顶部自带返回栏；侧边、底部系统栏及迷你条由外层 Scaffold 统一预留。
 */
@Composable
internal fun ArtistDetailScreen(
    active: Boolean,
    browse: ArtistBrowseState,
    artist: ArtistSummary,
    lookup: LibraryLookup,
    tracks: List<TrackEntity>,
    albumIndex: AlbumIndex,
    enrichments: Map<Long, TrackEnrichment>,
    currentMediaId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlay: (List<TrackEntity>, Int) -> Unit,
    onShuffle: (List<TrackEntity>) -> Unit,
    onOpenAlbum: (AlbumKey) -> Unit,
    onTrackMore: (TrackEntity) -> Unit
) {
    BackHandler(enabled = active, onBack = onBack)

    // AnimatedContent keeps the outgoing list alive while the mini player disappears.
    // Its last layout can have a taller viewport than the one the user actually left.
    val listState = remember(browse) { LazyListState(browse.index, browse.offset) }
    val collapsed by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 240
        }
    }
    val originalSongs = remember(artist, tracks) { artistTrackList(artist, tracks) }
    val albums = remember(artist.name, tracks, albumIndex) {
        ArtistIndex.albumsFor(artist.name, tracks, albumIndex)
    }
    val singleColumn = LocalDensity.current.fontScale >= 1.5f
    val columns = if (singleColumn) 1 else 2
    val showAllAlbums = browse.showAllAlbums
    val showAllSongs = browse.showAllSongs
    // A–Z is an explicit browsing choice, independent of the artist's album order.
    val alphabetical by produceState<Pair<List<TrackEntity>, List<LetterStop>>?>(null, originalSongs, showAllSongs) {
        value = null
        if (showAllSongs) value = withContext(Dispatchers.Default) {
            val byTitle = LibraryOrdering(BrowseOrder(SortField.TITLE)).songs
            val sorted = originalSongs.sortedWith { a, b ->
                val section = lookup.compareSections(a.title, b.title, false)
                if (section != 0) section else byTitle.compare(a, b)
            }
            val first = linkedMapOf<String, Int>()
            sorted.forEachIndexed { i, track -> first.putIfAbsent(lookup.section(track.title), i) }
            sorted to first.map { LetterStop(it.key, it.value) }
        }
    }
    val songs = if (showAllSongs) alphabetical?.first ?: originalSongs else originalSongs
    val visibleAlbums = remember(albums, showAllAlbums) {
        if (showAllAlbums) albums else albums.take(6)
    }
    val visibleSongs = remember(songs, showAllSongs) {
        if (showAllSongs) songs else songs.take(5)
    }
    val albumRows = remember(visibleAlbums, columns) { visibleAlbums.chunked(columns) }
    val playable = songs.isNotEmpty()
    // Hero, album heading, rows (or empty state), optional expander, song heading.
    val songStart = 3 + maxOf(1, albumRows.size) + (if (albums.size > 6) 1 else 0)
    val orderReady = !showAllSongs || alphabetical != null
    LaunchedEffect(listState, active, orderReady, columns) {
        if (!active || !orderReady) return@LaunchedEffect
        // Restore after the asynchronous title sort. Recompute the prefix, too:
        // changing the font scale can switch the album grid from two columns to one.
        val song = browse.trackId?.let { id -> visibleSongs.indexOfFirst { it.id == id } } ?: -1
        val index = if (song >= 0) songStart + song else browse.index
        if (index != listState.firstVisibleItemIndex || browse.offset != listState.firstVisibleItemScrollOffset) {
            listState.scrollToItem(index, browse.offset)
        }
        snapshotFlow {
            val first = listState.firstVisibleItemIndex
            val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == first }
            item?.let { Triple(it.key as? Long, first, listState.firstVisibleItemScrollOffset) }
        }.collect { position ->
            if (position != null) {
                browse.trackId = position.first
                browse.index = position.second
                browse.offset = position.third
            }
        }
    }
    val stops = remember(alphabetical, songStart, showAllSongs) {
        if (!showAllSongs) emptyList() else alphabetical?.second.orEmpty().map { it.copy(index = it.index + songStart) }
    }
    val density = LocalDensity.current
    val topPx = WindowInsets.statusBars.getTop(density) + with(density) { 56.dp.roundToPx() }

    Box(modifier = Modifier.fillMaxSize().background(Obsidian)) {
        IndexedPane(stops, firstVisible = {
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.offset + it.size > topPx }?.index
                ?: listState.firstVisibleItemIndex
        }, jump = { listState.requestScrollToItem(it, -topPx) },
            topInset = with(density) { topPx.toDp() }, selection = browse.letter) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item(key = "artist-hero") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Amber.copy(alpha = 0.18f),
                                        Teal.copy(alpha = 0.08f),
                                        Teal.copy(alpha = 0.02f),
                                        Obsidian
                                    )
                                )
                            )
                            .statusBarsPadding()
                            .padding(top = 56.dp, start = 20.dp, end = 20.dp, bottom = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Monogram(name = artist.name, size = 96.dp)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = "歌手",
                            style = MaterialTheme.typography.labelMedium,
                            color = Amber
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = artist.name,
                            modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineMedium,
                            color = TextPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "${albums.size} 张专辑 · ${songs.size} 首歌曲",
                            color = TextSecondary,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(16.dp))
                        LibraryActions(
                            onPlay = { if (playable) onPlay(songs, 0) },
                            onShuffle = { if (playable) onShuffle(songs) },
                            enabled = playable
                        )
                        AddSongsButton(songs, playable)
                    }
                }

                item(key = "artist-albums-header") {
                    SectionHeader(
                        title = "专辑",
                        trailing = if (albums.isNotEmpty()) "${albums.size} 张" else "",
                        modifier = Modifier.padding(horizontal = 16.dp).padding(top = 10.dp)
                    )
                }
                if (albums.isEmpty()) {
                    item(key = "artist-albums-empty") {
                        LibraryEmptyState(
                            title = "暂无归属专辑",
                            body = "该歌手的曲目暂未归入可识别的专辑。"
                        )
                    }
                } else {
                    items(
                        items = albumRows,
                        key = { row -> row.firstOrNull()?.key?.encode() ?: "artist-album-row" }
                    ) { row ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            row.forEach { album ->
                                AlbumCard(
                                    title = album.title,
                                    artist = album.artist,
                                    count = album.memberIds.size,
                                    onClick = { onOpenAlbum(album.key) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    ArtistAlbumCover(
                                        album = album,
                                        albumIndex = albumIndex,
                                        enrichments = enrichments
                                    )
                                }
                            }
                            repeat(columns - row.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    if (albums.size > 6) {
                        item(key = "artist-albums-expand") {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(
                                    onClick = { browse.showAllAlbums = !showAllAlbums },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        text = if (showAllAlbums) "收起专辑" else "展开全部专辑（${albums.size} 张）",
                                        color = Amber,
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "artist-songs-header") {
                    SectionHeader(
                        title = "歌曲",
                        trailing = if (songs.isNotEmpty()) "${songs.size} 首" else "",
                        modifier = Modifier.padding(horizontal = 16.dp).padding(top = 10.dp)
                    )
                }
                if (songs.isEmpty()) {
                    item(key = "artist-songs-empty") {
                        LibraryEmptyState(
                            title = "暂无歌曲",
                            body = "该歌手名下还没有可显示的曲目。"
                        )
                    }
                } else {
                    itemsIndexed(
                        items = visibleSongs,
                        key = { _, track -> track.id }
                    ) { index, track ->
                        val enrichment = enrichments[track.id]
                        val isCurrent = currentMediaId == track.id.toString()
                        val title = displayTrackTitle(track, enrichment)
                        LibraryRowCard(
                            title = title,
                            subtitle = songSubtitle(track, enrichment),
                            onClick = { onPlay(songs, index) },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp),
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && isPlaying,
                            leading = {
                                TrackArtwork(
                                    trackId = track.id,
                                    uri = LibraryRepository.trackUri(track.id),
                                    size = 44.dp,
                                    corner = 10.dp,
                                    coverFile = enrichment?.coverFile
                                )
                            },
                            trailingText = if (track.durationMs > 0L) formatMs(track.durationMs) else "—",
                            trailing = {
                                IconButton(
                                    onClick = { onTrackMore(track) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = "更多操作：$title",
                                        tint = TextSecondary
                                    )
                                }
                            }
                        )
                    }
                    if (songs.size > 5) {
                        item(key = "artist-songs-expand") {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(
                                    onClick = {
                                        browse.letter.value = null
                                        browse.showAllSongs = !showAllSongs
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        text = if (showAllSongs) "收起歌曲" else "按歌名展开全部（${songs.size} 首）",
                                        color = Amber,
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "artist-bottom") {
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
        LibraryTopBar(
            title = artist.name,
            collapsed = collapsed,
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter)
        )
    }
}

/** 专辑卡片封面：按补全封面 > 内嵌封面 > 首曲挑封面，填满方形封面区域。 */
@Composable
private fun ArtistAlbumCover(
    album: ArtistAlbumRef,
    albumIndex: AlbumIndex,
    enrichments: Map<Long, TrackEnrichment>
) {
    val members = remember(album.key, albumIndex) { albumIndex.members(album.key) }
    val cover = remember(album.memberIds, members, enrichments) {
        val ids = album.memberIds.toSet()
        pickCoverTrack(members.filter { it.id in ids }.ifEmpty { members }, enrichments)
    }
    if (cover != null) {
        TrackArtwork(
            trackId = cover.id,
            uri = LibraryRepository.trackUri(cover.id),
            size = 160.dp,
            corner = 12.dp,
            coverFile = enrichments[cover.id]?.coverFile,
            modifier = Modifier.fillMaxSize()
        )
    } else {
        Box(
            modifier = Modifier.fillMaxSize().background(Surface2),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.LibraryMusic,
                contentDescription = null,
                tint = Amber.copy(alpha = 0.7f),
                modifier = Modifier.size(36.dp)
            )
        }
    }
}

/** 歌手的歌曲：按 ArtistSummary.trackIds 顺序解析；trackIds 为空时按歌手名兜底匹配。 */
private fun artistTrackList(artist: ArtistSummary, tracks: List<TrackEntity>): List<TrackEntity> {
    if (tracks.isEmpty()) return emptyList()
    val byId = tracks.associateBy { it.id }
    val fromIds = artist.trackIds.mapNotNull { byId[it] }.distinctBy { it.id }
    if (fromIds.isNotEmpty()) return fromIds
    val target = AlbumGrouping.fold(artist.name)
    if (target.isEmpty()) return emptyList()
    return tracks.filter { track ->
        MatchRules.artists(track.artist)
            .ifEmpty { listOf(AlbumGrouping.UNKNOWN_ARTIST) }
            .any { AlbumGrouping.fold(it) == target }
    }.distinctBy { it.id }
}

/** 歌曲副标题：展示歌手 + 专辑（占位专辑名不显示）。 */
private fun songSubtitle(track: TrackEntity, enrichment: TrackEnrichment?): String {
    val artistName = displayTrackArtist(track, enrichment)
    val albumName = cleanText(
        enrichment?.album?.takeIf { it.isNotBlank() } ?: track.album,
        ""
    )
    return if (albumName.isNotBlank() && !AlbumGrouping.isPlaceholder(albumName)) {
        "$artistName · $albumName"
    } else {
        artistName
    }
}
