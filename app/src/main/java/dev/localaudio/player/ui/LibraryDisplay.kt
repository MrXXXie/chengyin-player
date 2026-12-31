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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight

internal data class LibraryStyle(
    val columns:Int=1, val density:Int=1, val percent:Int=100,
    val cover:Boolean=true, val artist:Boolean=true, val album:Boolean=false,
    val duration:Boolean=true, val format:Boolean=false, val multiline:Boolean=true
) {
    fun encode() = listOf(columns,density,percent,cover,artist,album,duration,format,multiline).joinToString(",")
    companion object {
        fun default(tab:Int) = LibraryStyle(columns=if (tab==LibraryTab.ALBUMS.legacyIndex) AlbumWallLayout.MODE else 1)
        fun read(value:String?, tab:Int):LibraryStyle {
            val v=value?.split(',') ?: return default(tab)
            if(v.size!=9) return default(tab)
            return runCatching {
                LibraryStyle(v[0].toInt().coerceIn(1, if (tab==LibraryTab.ALBUMS.legacyIndex) AlbumWallLayout.MODE else 3),v[1].toInt().coerceIn(0,2),
                    v[2].toInt().coerceIn(85,130),v[3].toBooleanStrict(),v[4].toBooleanStrict(),
                    v[5].toBooleanStrict(),v[6].toBooleanStrict(),v[7].toBooleanStrict(),v[8].toBooleanStrict())
            }.getOrDefault(default(tab))
        }
    }
}

@Composable
internal fun LibraryStyle.columnsForScreen():Int {
    val width=LocalConfiguration.current.screenWidthDp
    val font=LocalDensity.current.fontScale * percent / 100
    // The adaptive wall is an album-root mode. Song grids keep their previous default.
    return minOf(if (columns == AlbumWallLayout.MODE) 2 else columns, when {
        width < 310 || font >= 1.55f -> 1
        width < 360 || font > 1.15f -> 2
        else -> 3
    })
}

@Composable
internal fun LibraryDisplayDialog(
    tab: Int,
    label: String,
    style: LibraryStyle,
    update: (LibraryStyle) -> Unit,
    onEditTabs: () -> Unit,
    albumWallAvailable: Boolean,
    close: () -> Unit,
) {
    AlertDialog(onDismissRequest=close,title={ Text("曲库显示 · $label") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("展示方式",color=TextSecondary)
                val layouts = if (albumWallAvailable) listOf("列表","双列","九宫格","封面墙")
                    else listOf("列表","双列","九宫格")
                Options(layouts,style.columns-1) {update(style.copy(columns=it+1))}
                Text("间距",color=TextSecondary)
                Options(listOf("紧凑","标准","宽松"),style.density) {update(style.copy(density=it))}
                Text("字号 · ${style.percent}%", fontSize=(16*style.percent/100f).sp)
                val scales=listOf(85,100,115,130)
                Options(scales.map{"$it%"},scales.indexOf(style.percent)) {update(style.copy(percent=scales[it]))}
                listOf("歌曲封面" to style.cover, "歌手" to style.artist, "专辑名称" to style.album,
                    "时长" to style.duration,"音频格式" to style.format,"歌名最多两行" to style.multiline
                ).forEachIndexed { i, (label, active) ->
                    Row(Modifier.fillMaxWidth().clickable {
                        update(when(i) {
                            0 -> style.copy(cover=!active)
                            1 -> style.copy(artist=!active)
                            2 -> style.copy(album=!active)
                            3 -> style.copy(duration=!active)
                            4 -> style.copy(format=!active)
                            else -> style.copy(multiline=!active)
                        })
                    }.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text(label,Modifier.weight(1f))
                        Switch(active,null)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                TextButton(
                    onClick = onEditTabs,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.SwapHoriz, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("分类栏自定义")
                }
            }
        },confirmButton={TextButton(close){Text("完成")}},
        dismissButton={TextButton({
            val default = LibraryStyle.default(tab)
            update(if (!albumWallAvailable && default.columns == AlbumWallLayout.MODE) default.copy(columns=2) else default)
        }){Text("恢复默认")}})
}

@Composable
private fun Options(labels:List<String>, selected:Int, action:(Int)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        labels.forEachIndexed { i, label ->
            TextButton({action(i)},colors=ButtonDefaults.textButtonColors(
                containerColor=if(i==selected) Amber.copy(alpha=.14f) else androidx.compose.ui.graphics.Color.Transparent
            ),contentPadding=PaddingValues(horizontal=8.dp)) { Text(label,color=if(i==selected) Amber else TextPrimary) }
        }
    }
}

@Composable
internal fun LibrarySong(
    t:TrackEntity, cover:String?, style:LibraryStyle, grid:Boolean, active:Boolean, playing:Boolean,
    choosing:Boolean, selected:Boolean, searching:Boolean, click:()->Unit, hold:()->Unit, more:()->Unit,
    compactSearch:Boolean = false
) {
    val gap=if (compactSearch) 0.dp else (3 + 6 * style.density).dp
    val size=if (compactSearch) 40.dp else (40 + 10 * style.density).dp
    val title = cleanText(t.title, "").ifEmpty { LocalTagReader.cleanFilename(t.displayName) }
    val sub=buildList {
        if(style.artist) add(MatchRules.artistLabel(t.artist,t.albumArtist).ifBlank{"未知歌手"})
        if(style.album && t.album.isNotBlank()) add(t.album)
        if(style.format) add(t.displayName.substringAfterLast('.',t.mimeType.substringAfter('/')).uppercase())
        if(style.duration && grid) add(formatMs(t.durationMs))
    }.joinToString(" · ")
    val base=Modifier.fillMaxWidth().background(if(selected || active) Amber.copy(alpha=.09f)
        else androidx.compose.ui.graphics.Color.Transparent)
        .combinedClickable(onClick=click,onLongClick=hold,onLongClickLabel="多选")
        .padding(vertical=gap)
    val labels:@Composable ()->Unit = {
        Text(title, color=if(active) Amber else TextPrimary,fontWeight=FontWeight.Medium,
            style=MaterialTheme.typography.bodyLarge,maxLines=if(style.multiline) 2 else 1,overflow=TextOverflow.Ellipsis)
        if (sub.isNotBlank() && !compactSearch && style.density > 0) Spacer(Modifier.height(2.dp))
        if(sub.isNotBlank()) Text(sub,color=TextSecondary,style=MaterialTheme.typography.bodySmall,
            maxLines=if(grid) 2 else 1,overflow=TextOverflow.Ellipsis)
    }
    val action:@Composable ()->Unit = {
        if(choosing) Checkbox(selected,{click()})
        else IconButton(more, Modifier.semantics { contentDescription = "更多 · $title" }) {
            Icon(Icons.Rounded.MoreVert,null,tint=TextSecondary)
        }
    }
    if(grid) Column(base) {
        Box(Modifier.fillMaxWidth()) {
            if(style.cover) BoxWithConstraints(Modifier.fillMaxWidth()) {
                TrackArtwork(t.id,LibraryRepository.trackUri(t.id),maxWidth,12.dp,coverFile=cover,deferRead=searching)
            } else Spacer(Modifier.height(48.dp))
            if(active && playing) Icon(Icons.Rounded.GraphicEq,"播放中",
                Modifier.align(Alignment.BottomStart).background(Surface1).padding(4.dp),tint=Amber)
            Box(Modifier.align(Alignment.TopEnd).background(Surface1.copy(alpha=.84f),
                androidx.compose.foundation.shape.CircleShape)) { action() }
        }
        Spacer(Modifier.height(gap))
        labels()
    } else Row(base.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
        if(style.cover) {
            TrackArtwork(t.id,LibraryRepository.trackUri(t.id),size,9.dp,coverFile=cover,deferRead=searching)
            Spacer(Modifier.width(10.dp))
        }
        if (compactSearch) Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
            Text(title, Modifier.weight(2f), color=if(active) Amber else TextPrimary,
                fontWeight=FontWeight.Medium, style=MaterialTheme.typography.bodyLarge,
                maxLines=1, overflow=TextOverflow.Ellipsis)
            if(sub.isNotBlank()) Text(sub,Modifier.weight(1f).padding(start=8.dp),color=TextSecondary,
                style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
        } else Column(Modifier.weight(1f)) { labels() }
        if(active && playing) Icon(Icons.Rounded.GraphicEq,"播放中",Modifier.size(18.dp),tint=Amber)
        if(style.duration) Text(formatMs(t.durationMs),Modifier.padding(start=4.dp),style=MaterialTheme.typography.labelSmall,color=TextSecondary)
        action()
    }
}
