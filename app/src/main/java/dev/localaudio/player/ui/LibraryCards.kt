package dev.localaudio.player.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.localaudio.player.data.LocalTagReader
import dev.localaudio.player.data.MatchRules
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.OutlineSoft
import dev.localaudio.player.ui.theme.Stroke
import dev.localaudio.player.ui.theme.Surface1
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Surface3
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import dev.localaudio.player.ui.theme.TimeStyle
import java.util.Locale

/**
 * 专辑卡片：封面由调用方传入（通常为 TrackArtwork，以便复用现有封面缓存 key）。
 * 卡片自身负责标题 / 副标题与合并语义；点击目标 >= 48dp。
 */
@Composable
internal fun AlbumCard(
    title: String,
    artist: String,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    cover: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    val coverShape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(Surface1)
            .border(1.dp, Stroke, shape)
            .semantics(mergeDescendants = true) {
                contentDescription = "专辑：$title；艺人：$artist；共 $count 首"
            }
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .padding(if (compact) 2.dp else 6.dp)
                .clip(coverShape),
            contentAlignment = Alignment.Center
        ) {
            cover()
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = if (compact) 6.dp else 10.dp, end = if (compact) 6.dp else 10.dp,
                    top = if (compact) 6.dp else 5.dp, bottom = if (compact) 10.dp else 12.dp)
        ) {
            Text(
                text = title,
                color = TextPrimary,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            val large = LocalDensity.current.fontScale >= 1.4f
            val subtitle = MaterialTheme.typography.bodySmall
            if (large) {
                Text(artist, color = TextSecondary, style = subtitle,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("$count 首", color = TextSecondary, style = subtitle)
            } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(artist, Modifier.weight(1f), color = TextSecondary, style = subtitle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$count 首", Modifier.padding(start = 4.dp), color = TextSecondary, style = subtitle)
            }
        }
    }
}

/** 区块标题（可带右侧计数/说明）；语义作为 heading 合并读出。 */
@Composable
internal fun SectionHeader(
    title: String,
    trailing: String = "",
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 8.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (trailing.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 通用空态：图标 + 标题 + 说明 + 可选动作（动作按钮 >= 48dp）。 */
@Composable
internal fun LibraryEmptyState(
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(Surface2, Surface3)))
                .border(1.dp, Amber.copy(alpha = 0.22f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.LibraryMusic,
                contentDescription = null,
                tint = Amber.copy(alpha = 0.85f),
                modifier = Modifier.size(28.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            color = TextPrimary,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = body,
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(18.dp))
            OutlinedButton(
                onClick = onAction,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Amber.copy(alpha = 0.45f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Amber)
            ) {
                Text(actionLabel)
            }
        }
    }
}

/**
 * 列表行卡片：封面/序号等由 [leading] 传入，标题 + 副标题由本组件绘制，
 * 右侧可带时长文案与更多按钮（调用方应传入 48dp 的 IconButton）。
 * 当前播放行使用琥珀色标题与播放指示，行高 >= 56dp。
 */
@Composable
internal fun LibraryRowCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailingText: String = "",
    trailing: (@Composable () -> Unit)? = null
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(if (isCurrent) Amber.copy(alpha = 0.09f) else Surface1)
            .border(1.dp, if (isCurrent) Amber.copy(alpha = 0.32f) else Stroke, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(
                start = if (leading != null) 8.dp else 14.dp,
                end = if (trailing != null) 0.dp else 12.dp,
                top = 6.dp,
                bottom = 6.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (isCurrent) Amber else TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (isCurrent) {
            Spacer(Modifier.width(6.dp))
            if (isPlaying) {
                DetailPlayingBars(color = Amber)
            } else {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Amber)
                )
            }
        }
        if (trailingText.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = trailingText,
                style = TimeStyle.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = if (isCurrent) Amber else TextSecondary,
                maxLines = 1,
                softWrap = false
            )
        }
        if (trailing != null) trailing()
    }
}

/** 歌手字母/首字头像：Surface2 圆底 + Amber@38% 圆环 + 首字（拉丁名取首尾词首字母）。 */
@Composable
internal fun Monogram(
    name: String,
    size: Dp,
    modifier: Modifier = Modifier
) {
    val label = monogramLabel(name)
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(Surface3, Surface2)))
            .border(1.dp, Amber.copy(alpha = 0.38f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Amber,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.34f).sp,
            lineHeight = (size.value * 0.38f).sp,
            maxLines = 1,
            softWrap = false
        )
    }
}

private fun monogramLabel(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (parts.isEmpty()) return "?"
    fun initial(part: String): String =
        String(Character.toChars(part.codePointAt(0))).uppercase(Locale.ROOT)
    return if (parts.size >= 2) {
        initial(parts.first()) + initial(parts.last())
    } else {
        initial(parts.first())
    }
}

/** 当前播放的三条小竖条（与 PlayerApp 的 PlayingBars 视觉一致，独立实现避免私有耦合）。 */
@Composable
internal fun DetailPlayingBars(
    color: Color = Amber,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "detailPlayingBars")
    val a by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(420, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "detailBarA"
    )
    val b by transition.animateFloat(
        initialValue = 0.65f,
        targetValue = 0.28f,
        animationSpec = infiniteRepeatable(
            animation = tween(520, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "detailBarB"
    )
    val c by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(470, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "detailBarC"
    )
    Row(
        modifier = modifier.height(12.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        listOf(a, b, c).forEach { fraction ->
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .fillMaxHeight(fraction.coerceIn(0.1f, 1f))
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
    }
}

/**
 * 播放全部 / 随机 按钮组。字体放大（fontScale >= 1.5）时改为纵向堆叠，
 * 避免两个按钮在大字下挤压截断。按钮高度 >= 48dp。
 */
@Composable
internal fun LibraryActions(
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    playLabel: String = "播放全部",
    shuffleLabel: String = "随机"
) {
    if (LocalDensity.current.fontScale >= 1.5f) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            LibraryPlayButton(playLabel, onPlay, enabled, Modifier.fillMaxWidth())
            LibraryShuffleButton(shuffleLabel, onShuffle, enabled, Modifier.fillMaxWidth())
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LibraryPlayButton(playLabel, onPlay, enabled, Modifier.weight(1f))
            LibraryShuffleButton(shuffleLabel, onShuffle, enabled, Modifier.weight(1f))
        }
    }
}

@Composable
private fun LibraryPlayButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Amber,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = Surface3,
            disabledContentColor = TextTertiary
        )
    ) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LibraryShuffleButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        border = BorderStroke(1.dp, if (enabled) Amber.copy(alpha = 0.42f) else OutlineSoft),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = Amber,
            disabledContentColor = TextTertiary
        )
    ) {
        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * 详情页固定顶栏：返回按钮 48dp；滚动折叠后显示标题与 Surface1 背景。
 * 内含 statusBarsPadding，适合作为全屏详情页 Box 顶层覆盖。
 */
@Composable
internal fun LibraryTopBar(
    title: String,
    collapsed: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null
) {
    val background by animateColorAsState(
        targetValue = if (collapsed) Surface1.copy(alpha = 0.96f) else Color.Transparent,
        label = "libraryTopBarBackground"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(background)
            .statusBarsPadding()
            .height(56.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = TextPrimary
            )
        }
        if (collapsed) {
            Text(
                text = title,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else if (trailing != null) {
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        }
        trailing?.invoke()
    }
}

/** 封面曲目挑选：优先带补全封面文件的曲目，其次内嵌封面，最后第一首。 */
internal fun pickCoverTrack(
    members: List<TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>
): TrackEntity? =
    members.firstOrNull { !enrichments[it.id]?.coverFile.isNullOrBlank() }
        ?: members.firstOrNull { it.hasEmbeddedArt }
        ?: members.firstOrNull()

/** 曲目展示标题：补全标题 > 标签标题 > 文件名清洗。 */
internal fun displayTrackTitle(track: TrackEntity, enrichment: TrackEnrichment?): String =
    cleanText(
        enrichment?.title?.takeIf { it.isNotBlank() } ?: track.title,
        LocalTagReader.cleanFilename(track.displayName)
    )

/** 曲目展示歌手：沿用 TrackRow 的 artistLabel 规则（缺 artist 时显示专辑艺人）。 */
internal fun displayTrackArtist(track: TrackEntity, enrichment: TrackEnrichment?): String =
    cleanText(
        MatchRules.artistLabel(
            enrichment?.artist?.takeIf { it.isNotBlank() } ?: track.artist,
            enrichment?.albumArtist?.takeIf { it.isNotBlank() }.orEmpty().ifBlank { track.albumArtist }
        ),
        "未知艺术家"
    )
