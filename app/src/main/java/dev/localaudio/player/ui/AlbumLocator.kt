package dev.localaudio.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.*

internal val LocalAlbumMotion = staticCompositionLocalOf<@Composable (String) -> Modifier> {
    { _ -> Modifier }
}

// This surface selects a row in the unfiltered album. It never starts playback.
@Composable
internal fun AlbumLocator(tracks: List<TrackEntity>, current: String?, jump: (Long) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton({ open = true }) {
        Icon(Icons.Rounded.Search, "专辑内定位", tint=TextPrimary)
    }
    if (!open) return
    Dialog(onDismissRequest={ open=false }, properties=DialogProperties(
        usePlatformDefaultWidth=false, decorFitsSystemWindows=false)) {
        SyncDialogBars()
        val focus=remember { FocusRequester() }
        var query by rememberSaveable { mutableStateOf("") }
        val lookup=remember { LibraryLookup() }
        val list=rememberLazyListState()
        val input=query.trim()
        val hits=key(input,tracks) {
            produceState<List<TrackEntity>?>(if(input.isEmpty()) tracks else null) {
                if(input.isEmpty()) return@produceState
                delay(55)
                value=withContext(Dispatchers.Default) {
                    val terms=input.split(Regex("""\s+"""))
                    tracks.filter { t ->
                        ensureActive()
                        terms.all { lookup.matches(t.title,it) || lookup.matches(t.artist,it) ||
                            lookup.matches(t.displayName,it) || lookup.matches(t.albumArtist,it) }
                    }
                }
            }.value
        }
        Column(Modifier.fillMaxSize().background(Obsidian)
            .windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                IconButton({open=false}) { Icon(Icons.Rounded.Close,"返回专辑",tint=TextPrimary) }
                OutlinedTextField(query,{query=it.take(100);list.requestScrollToItem(0)},
                    Modifier.weight(1f).focusRequester(focus),singleLine=true,
                    placeholder={ Text("本专辑 · 歌名、歌手、拼音",maxLines=1) })
            }
            if(hits==null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                Text(if(hits.isEmpty()) "没有匹配曲目" else "共 ${hits.size} 首 · 点按定位，不改变播放",
                    Modifier.padding(horizontal=18.dp,vertical=8.dp),color=TextSecondary)
                LazyColumn(state=list,modifier=Modifier.weight(1f)) {
                    itemsIndexed(hits,key={_,t->t.id}) { _,track ->
                        Row(Modifier.fillMaxWidth().clickable(onClickLabel="定位到曲目") {
                            open=false
                            jump(track.id)
                        }.heightIn(min=60.dp).padding(horizontal=18.dp,vertical=8.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(track.title.ifBlank { track.displayName },maxLines=1,
                                    overflow=TextOverflow.Ellipsis,color=if(track.id.toString()==current) Amber else TextPrimary)
                                Text(track.artist.ifBlank { track.albumArtist },maxLines=1,
                                    overflow=TextOverflow.Ellipsis,color=TextSecondary)
                            }
                            Text(formatMs(track.durationMs),color=TextSecondary)
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
