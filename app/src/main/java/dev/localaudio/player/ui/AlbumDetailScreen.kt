package dev.localaudio.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.localaudio.player.data.AlbumGrouping
import dev.localaudio.player.data.AlbumKey
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.MatchRules
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Danger
import dev.localaudio.player.ui.theme.Obsidian
import dev.localaudio.player.ui.theme.Stroke
import dev.localaudio.player.ui.theme.Surface1
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Teal
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import dev.localaudio.player.ui.theme.TimeStyle

/**
 * 沉浸式专辑详情页。
 *
 * 约定：
 * - [tracks] 是该专辑的成员曲目（已按 [albumKey] 过滤；建议传入补全后的数据）。
 * - 核对状态完全由外部传入（[albumOrder] / [albumPending] / [albumMessage] /
 *   [albumActionLabel] / [onAlbumAction]），本页不调用 rememberAlbumOrder / AlbumControl。
 * - [albumOrder] 非空时曲目按其在 albumOrder 中的相对顺序重排；为空时保持传入顺序。
 * - 本页不会自动播放；所有播放动作只在点击时回调。
 * - 页面自带 statusBarsPadding / navigationBarsPadding，按全屏详情页设计（顶部有自带返回栏）。
 */
@Composable
internal fun AlbumDetailScreen(
    albumKey: AlbumKey,
    tracks: List<TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
    albumOrder: List<Long>?,
    albumPending: Boolean,
    albumMessage: String,
    albumActionLabel: String? = null,
    onAlbumAction: (() -> Unit)? = null,
    currentMediaId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlay: (List<TrackEntity>, Int) -> Unit,
    onShuffle: (List<TrackEntity>) -> Unit,
    onOpenArtist: (String) -> Unit,
    onTrackMore: (TrackEntity) -> Unit,
    onTrackClick: (TrackEntity) -> Unit = onTrackMore
) = AlbumDetailScreen(
    albumKey, tracks, enrichments, albumOrder, albumPending, albumMessage, albumActionLabel,
    onAlbumAction, currentMediaId, isPlaying, onBack, onPlay, onShuffle, onOpenArtist,
    onTrackMore, onTrackClick, albumAction = null
)

@Composable
internal fun AlbumDetailScreen(
    albumKey: AlbumKey,
    tracks: List<TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
    albumOrder: List<Long>?,
    albumPending: Boolean,
    albumMessage: String,
    albumActionLabel: String?,
    onAlbumAction: (() -> Unit)?,
    currentMediaId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlay: (List<TrackEntity>, Int) -> Unit,
    onShuffle: (List<TrackEntity>) -> Unit,
    onOpenArtist: (String) -> Unit,
    onTrackMore: (TrackEntity) -> Unit,
    onTrackClick: ((TrackEntity) -> Unit)? = null,
    albumAction: (@Composable () -> Unit)?
) {
    BackHandler(onBack = onBack)

    val listState = key(albumKey) { rememberLazyListState() }
    val collapsed by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 240
        }
    }

    val ordered = remember(tracks, albumOrder) {
        dev.localaudio.player.data.AlbumRules.orderedMembers(tracks, albumOrder)
    }
    val entries = remember(ordered) { buildAlbumEntries(ordered) }

    val title = remember(albumKey, tracks) { AlbumGrouping.albumTitle(albumKey, tracks) }
    val artist = remember(albumKey, tracks) { albumArtistLabel(albumKey, tracks) }
    val artistClickable = artist.isNotBlank() &&
        artist != AlbumGrouping.MULTIPLE_ARTISTS &&
        artist != AlbumGrouping.UNKNOWN_ARTIST
    val year = remember(tracks) {
        tracks.firstNotNullOfOrNull { t -> t.year.takeIf { y -> y > 0 } } ?: 0
    }
    val totalMs = remember(tracks) { tracks.sumOf { it.durationMs.coerceAtLeast(0L) } }
    val sacd = tracks.isNotEmpty() && tracks.all { it.mimeType == "audio/x-dsd-iso" }
    val durationText = remember(totalMs) {
        if (totalMs <= 0) "时长未知"
        else {
            val seconds = totalMs / 1000
            if (seconds < 3600) formatMs(totalMs)
            else String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
    }
    val formats = remember(tracks) {
        tracks.map { if (it.mimeType == "audio/x-dsd-iso") "SACD · DSD64" else formatLabel(it.mimeType) }
            .filter { it.isNotBlank() && it != "—" }
            .distinct()
            .take(3)
    }

    val coverTrack = remember(tracks, enrichments) { pickCoverTrack(tracks, enrichments) }
    val coverId = coverTrack?.id ?: 0L
    val coverUri = coverTrack?.let { LibraryRepository.trackUri(it.id) }
    val coverFile = coverTrack?.let { enrichments[it.id]?.coverFile }
    val reduced=rememberReduceMotion()
    val ink=rememberSleeveInk(rememberArtworkBitmap(coverId,coverUri,coverFile=coverFile))
    val reveal = LocalAlbumReveal.current
    val accent by animateColorAsState(rememberArtworkColor(coverId, coverUri, coverFile),
        animationSpec = tween(if (reduced) 0 else 290, easing = AlbumEase), label="albumTint")
    val scope=rememberCoroutineScope()
    val activeRow=remember(entries,currentMediaId) {
        entries.indexOfFirst { it is AlbumEntry.Song && it.track.id.toString()==currentMediaId }
    }
    val located=remember(albumKey) { androidx.compose.runtime.mutableStateOf<Long?>(null) }
    androidx.compose.runtime.LaunchedEffect(located.value) {
        if(located.value!=null) {
            kotlinx.coroutines.delay(2200)
            located.value=null
        }
    }
    val inset=with(LocalDensity.current) { 104.dp.roundToPx() }

    val playable = !albumPending && ordered.isNotEmpty()
    val hasVerifyRow = !albumPending &&
        (albumMessage.isNotBlank() || (albumActionLabel != null && onAlbumAction != null))

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Obsidian)) {
        val split = (maxWidth >= 680.dp && sacd) || (maxWidth >= 580.dp && maxWidth > maxHeight)
        val side = if (split) minOf(maxWidth * 0.40f, 420.dp) else 0.dp
        // Keep the original split/tablet artwork. On short phones reserve space for tracks.
        val coverSize = if (split || maxWidth >= 600.dp) 206.dp
            else ((maxHeight - 570.dp) * 0.8f).coerceIn(96.dp, 206.dp)
        // Inline only a short action/status pair with enough room. Long failures, large type
        // and narrow layouts retain the full-width presentation; use the existing action.
        val inlineVerify = coverSize < 160.dp && maxWidth >= 340.dp &&
            LocalDensity.current.fontScale <= 1.2f && albumMessage.length in 1..12 && albumAction != null
        val hero: @Composable () -> Unit = {
                AlbumHero(
                    title = title,
                    coverSize = coverSize,
                    caption = albumEntrance(reveal, .06f),
                    sharedArt = LocalAlbumMotion.current(albumKey.encode()),
                    artist = artist,
                    artistClickable = artistClickable,
                    year = year,
                    count = tracks.size,
                    durationText = durationText,
                    formats = formats,
                    coverTrack = coverTrack,
                    enrichments = enrichments,
                    accent = accent, ink = ink,
                    artworkMotion = if(split || reduced) Modifier else Modifier.graphicsLayer {
                        val offset=if(listState.firstVisibleItemIndex==0) listState.firstVisibleItemScrollOffset else 0
                        val fraction=(offset/size.height.coerceAtLeast(1f)).coerceIn(0f,1f)
                        translationY=offset*.22f
                        scaleX=1f-fraction*.16f
                        scaleY=scaleX
                        alpha=1f-fraction*.55f
                    },
                    onOpenArtist = onOpenArtist
                )
        }
        if (split) {
            Column(Modifier.width(side).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                hero()
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(start = side).then(
                if (split) Modifier.statusBarsPadding().padding(top = 56.dp) else Modifier
            ),
            state = listState,
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (!split) item(key = "album-hero") { hero() }
            item(key = "album-actions") {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    LibraryActions(
                        onPlay = { if (playable) onPlay(ordered, 0) },
                        onShuffle = { if (playable) onShuffle(ordered) },
                        enabled = playable
                    )
                    if (activeRow>=0 && playable) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { AddSongsButton(ordered,playable) }
                            TextButton(onClick={
                                val target=activeRow+(if(split) 2 else 3)+(if(hasVerifyRow) 1 else 0)
                                scope.launch {
                                    if(reduced) listState.scrollToItem(target,-inset)
                                    else listState.animateScrollToItem(target,-inset)
                                }
                            }) { Text("定位当前曲",color=TextPrimary) }
                        }
                    } else AddSongsButton(ordered, playable)
                    if (albumPending) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = Amber,
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "正在恢复已核对顺序…",
                                color = TextSecondary,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
            if (hasVerifyRow) {
                item(key = "album-verify") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        AlbumVerifyRow(
                            message = albumMessage,
                            actionLabel = if (albumAction != null) null else albumActionLabel,
                            onAction = if (albumAction != null) null else onAlbumAction,
                            modifier = Modifier.fillMaxWidth(),
                            trailingAction = if (inlineVerify) albumAction else null
                        )
                        if (albumAction != null && !inlineVerify) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { albumAction() }
                        }
                    }
                }
            }
            if (!albumPending) {
                if (ordered.isEmpty()) {
                    item(key = "album-empty") {
                        LibraryEmptyState(
                            title = "这张专辑暂无曲目",
                            body = "曲目可能已被移出曲库，或尚未完成扫描。",
                            actionLabel = "返回",
                            onAction = onBack
                        )
                    }
                } else {
                    item(key = "album-tracks-header") {
                        SectionHeader(
                            title = "曲目",
                            trailing = "${ordered.size} 首",
                            modifier = Modifier.padding(horizontal = 20.dp).padding(top = 4.dp)
                        )
                    }
                    itemsIndexed(
                        items = entries,
                        key = { index, entry ->
                            when (entry) {
                                is AlbumEntry.DiscHeader -> "disc-$index-${entry.number}"
                                is AlbumEntry.Song -> "song-$index-${entry.track.id}"
                            }
                        }
                    ) { slot, entry ->
                        when (entry) {
                            is AlbumEntry.DiscHeader -> SectionHeader(
                                title = "碟 ${entry.number}",
                                modifier = Modifier.padding(horizontal = 20.dp).padding(top = 4.dp)
                            )
                            is AlbumEntry.Song -> {
                                val track = entry.track
                                val isCurrent = currentMediaId == track.id.toString()
                                AlbumTrackRow(
                                    modifier = if (slot < 6) albumEntrance(reveal, .16f + slot * .046f) else Modifier,
                                    track = track,
                                    enrichment = enrichments[track.id],
                                    number = entry.number,
                                    located = located.value == track.id,
                                    isCurrent = isCurrent,
                                    isPlaying = isCurrent && isPlaying,
                                    onClick = {
                                        if (playable) {
                                            if (onTrackClick != null) onTrackClick(track)
                                            else onPlay(ordered, ordered.indexOfFirst { it.id == track.id })
                                        }
                                    },
                                    onMore = { onTrackMore(track) }
                                )
                            }
                        }
                    }
                }
            }
            item(key = "album-bottom") {
                Spacer(Modifier.navigationBarsPadding().height(12.dp))
            }
        }
        LibraryTopBar(
            title = title,
            collapsed = split || collapsed,
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
            trailing = {
                if (playable) AlbumLocator(ordered,currentMediaId) { id ->
                    val row=entries.indexOfFirst { it is AlbumEntry.Song && it.track.id==id }
                    if (row>=0) {
                        located.value=id
                        val target=row+(if(split) 2 else 3)+(if(hasVerifyRow) 1 else 0)
                        scope.launch {
                            if(reduced || kotlin.math.abs(target-listState.firstVisibleItemIndex)>12)
                                listState.scrollToItem(target,-inset)
                            else listState.animateScrollToItem(target,-inset)
                        }
                    }
                }
            }
        )
    }
}

/** 专辑详情页列表项：多碟专辑在碟号变化处插入「碟 N」分组。 */
private sealed interface AlbumEntry {
    data class DiscHeader(val number: Int) : AlbumEntry
    data class Song(val track: TrackEntity, val number: Int) : AlbumEntry
}

private fun buildAlbumEntries(ordered: List<TrackEntity>): List<AlbumEntry> {
    if (ordered.isEmpty()) return emptyList()
    // 只有出现碟号 > 1 时才视为多碟；碟号 0 视为第 1 碟。
    val multiDisc = ordered.any { it.discNumber > 1 }
    val entries = ArrayList<AlbumEntry>(ordered.size + 4)
    var previousDisc = Int.MIN_VALUE
    var numberInDisc = 0
    ordered.forEachIndexed { index, track ->
        val disc = if (track.discNumber > 0) track.discNumber else 1
        if (multiDisc && disc != previousDisc) {
            entries += AlbumEntry.DiscHeader(disc)
            numberInDisc = 0
            previousDisc = disc
        }
        numberInDisc += 1
        val number = when {
            track.mimeType == "audio/x-dsd-iso" && track.trackNumber > 0 -> track.trackNumber
            multiDisc -> numberInDisc
            else -> index + 1
        }
        entries += AlbumEntry.Song(track, number)
    }
    return entries
}

internal val LocalAlbumReveal = staticCompositionLocalOf<State<Float>?> { null }

private fun albumEntrance(progress: State<Float>?, start: Float): Modifier {
    if (progress == null) return Modifier
    return Modifier.graphicsLayer {
        val t = AlbumEase.transform(((progress.value - start) / .60f).coerceIn(0f, 1f))
        alpha = .28f + .72f * t
        translationY = 10.dp.toPx() * (1f - t)
    }
}

@Composable
private fun AlbumHero(
    caption: Modifier,
    title: String,
    coverSize: Dp,
    artist: String,
    artistClickable: Boolean,
    year: Int,
    count: Int,
    durationText: String,
    formats: List<String>,
    coverTrack: TrackEntity?,
    enrichments: Map<Long, TrackEnrichment>,
    accent: Color, ink:SleeveInk, artworkMotion:Modifier, sharedArt:Modifier,
    onOpenArtist: (String) -> Unit
) {
    val printSize = minOf(176.dp, coverSize * 0.86f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        accent.copy(alpha = 0.42f),
                        accent.copy(alpha = 0.16f),
                        accent.copy(alpha = 0.05f),
                        Obsidian
                    )
                )
            )
            .statusBarsPadding()
            .padding(top = 56.dp, start = 20.dp, end = 20.dp, bottom = if (coverSize < 160.dp) 8.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.fillMaxWidth().then(artworkMotion),contentAlignment=Alignment.Center) {
            DotPrint(ink,Modifier.align(Alignment.CenterStart).size(printSize))
            DotPrint(ink,Modifier.align(Alignment.CenterEnd).size(printSize).graphicsLayer { scaleX=-1f })
        Box(
            modifier = Modifier
                .size(coverSize)
                .shadow(
                    elevation = 24.dp,
                    shape = RoundedCornerShape(24.dp),
                    ambientColor = Color.Black.copy(alpha = 0.35f),
                    spotColor = Color.Black.copy(alpha = 0.55f)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (coverTrack != null) {
                TrackArtwork(
                    trackId = coverTrack.id,
                    uri = LibraryRepository.trackUri(coverTrack.id),
                    size = coverSize,
                    corner = 24.dp,
                    modifier = sharedArt,
                    coverFile = enrichments[coverTrack.id]?.coverFile
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(coverSize)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Surface2)
                        .border(1.dp, Amber.copy(alpha = 0.28f), RoundedCornerShape(24.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LibraryMusic,
                        contentDescription = null,
                        tint = Amber.copy(alpha = 0.8f),
                        modifier = Modifier.size(72.dp)
                    )
                }
            }
        }
        }
        Column(caption.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(if (coverSize < 160.dp) 8.dp else 16.dp))
            Text(
                text = "专辑",
                style = MaterialTheme.typography.labelMedium,
                color = Amber
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                color = TextPrimary,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(8.dp))
            val artistModifier = Modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(50))
                .then(
                    if (artistClickable) {
                        Modifier.clickable(role = Role.Button, onClick = { onOpenArtist(artist) })
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 12.dp)
            Box(modifier = artistModifier, contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = artist,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (artistClickable) Amber else TextSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (artistClickable) {
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = Amber,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            val meta = buildList {
                if (year > 0) add(year.toString())
                add("$count 首")
                if (durationText.isNotBlank()) add(durationText)
            }.joinToString(" · ")
            Text(
                text = meta,
                color = TextSecondary,
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center
            )
            if (formats.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = formats.joinToString(" · "),
                    color = Amber,
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun AlbumVerifyRow(
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null
) {
    val shape = RoundedCornerShape(14.dp)
    val verified = message.contains("已核对")
    val dotColor = when {
        verified -> Teal
        message.contains("正在") -> Amber
        message.contains("失败") ||
            message.contains("不可用") ||
            message.contains("未能") ||
            message.contains("未变") -> Danger
        else -> TextTertiary
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Surface1)
            .border(1.dp, Stroke, shape)
            .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (verified) {
            Icon(
                imageVector = Icons.Rounded.Verified,
                contentDescription = null,
                tint = Teal,
                modifier = Modifier.size(18.dp)
            )
        } else {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
        Spacer(Modifier.width(10.dp))
        if (message.isNotBlank()) {
            Text(
                text = message,
                modifier = Modifier.weight(1f),
                color = TextSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (trailingAction != null) {
            trailingAction()
        } else if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(
                    text = actionLabel,
                    color = Amber,
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
private fun AlbumTrackRow(
    modifier: Modifier,
    track: TrackEntity,
    enrichment: TrackEnrichment?,
    number: Int,
    located: Boolean,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onMore: () -> Unit
) {
    val title = displayTrackTitle(track, enrichment)
    val artist = displayTrackArtist(track, enrichment)
    val durationText = if (track.durationMs > 0L) formatMs(track.durationMs) else "—"
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .heightIn(min = 64.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(when {
                    located -> Teal.copy(alpha=.17f)
                    isCurrent -> Amber.copy(alpha=.09f)
                    else -> Color.Transparent
                })
                .then(
                    if (isCurrent) {
                        Modifier.semantics {
                            stateDescription = if (isPlaying) "正在播放" else "当前曲目"
                        }
                    } else {
                        Modifier
                    }
                )
                .clickable(role = Role.Button, onClick = onClick)
                .padding(start = 8.dp, end = 0.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = number.toString().padStart(2, '0'),
                    style = TimeStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = if (isCurrent) Amber else TextTertiary,
                    maxLines = 1
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (isCurrent) Amber else TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (artist.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isCurrent) {
                if (isPlaying) {
                    DetailPlayingBars(
                        color = Amber,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                } else {
                    Box(
                        Modifier
                            .padding(horizontal = 4.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Amber)
                    )
                }
            }
            Text(
                text = durationText,
                style = TimeStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = if (isCurrent) Amber else TextSecondary,
                maxLines = 1,
                softWrap = false
            )
            IconButton(
                onClick = onMore,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多操作：$title",
                    tint = TextSecondary
                )
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 60.dp, end = 16.dp),
            color = TextSecondary.copy(alpha = 0.08f)
        )
    }
}

/** 总时长摘要：不足 1 分钟显示秒，>=1 小时显示小时/分钟。 */
/**
 * 专辑艺人展示名：AlbumGrouping.artistLabel 在 albumArtist 由索引吸收而来、成员本身没有
 * albumArtist 标签时可能只拿到折叠后的名字；这里尽量从成员原始标签恢复大小写拼写。
 */
private fun albumArtistLabel(albumKey: AlbumKey, members: List<TrackEntity>): String {
    val label = AlbumGrouping.artistLabel(members, albumKey)
    if (albumKey.albumArtist.isNotEmpty() && label == albumKey.albumArtist) {
        val rawAlbumArtist = members.firstNotNullOfOrNull { t ->
            val raw = t.albumArtist.trim()
            raw.takeIf { it.isNotEmpty() && AlbumGrouping.fold(raw) == albumKey.albumArtist }
        }
        if (rawAlbumArtist != null) return rawAlbumArtist
        val rawSongArtist = members.firstNotNullOfOrNull { t ->
            MatchRules.artists(t.artist).firstOrNull { AlbumGrouping.fold(it) == albumKey.albumArtist }
        }
        if (rawSongArtist != null) return rawSongArtist
    }
    return label
}
