package dev.localaudio.player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.localaudio.player.data.*
import kotlinx.coroutines.launch

@Composable
internal fun MetadataDialog(track: TrackEntity, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var item by remember { mutableStateOf((EnrichmentStore.get(track.id) ?: TrackEnrichment(track.id))
        .copy(title=track.title,artist=track.artist,album=track.album)) }
    val pending = AutoMatch.progress.value.review[track.id]
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("可直接修改并保存。在线查询仅发送标题、艺人、专辑和时长，不改写源文件。") }
    AlertDialog(onDismissRequest=close,title={Text("校正资料")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(track.title+" · "+track.artist+" · "+track.album)
            if (pending != null) TextButton({item=pending}) {
                Text("采用候选 · ${pending.title} / ${pending.artist} / ${pending.album} · ${pending.confidence}")
            }
            OutlinedTextField(item.title,{item=item.copy(title=it,source="手动",confidence=0)},label={Text("标题")})
            OutlinedTextField(item.artist,{item=item.copy(artist=it,source="手动",confidence=0)},label={Text("歌手")})
            OutlinedTextField(item.album,{item=item.copy(album=it,source="手动",confidence=0)},label={Text("专辑")})
            Text(note)
            if(item.source.isNotEmpty()) Text("${item.source} · 置信度 ${item.confidence}  ${item.lyricsSource}")
            TextButton({
                busy=true
                scope.launch {
                    val candidate=runCatching { OnlineMetadataService(app).enrich(track.copy(
                        title=item.title,artist=item.artist,album=item.album)) }.getOrNull()
                    if(candidate==null || candidate.confidence==0 && !candidate.hasLyrics) note="没有可靠匹配或网络不可用，本地资料不变"
                    else {
                        item=candidate.copy(title=candidate.title.ifBlank { item.title },
                            artist=candidate.artist.ifBlank { item.artist },album=candidate.album.ifBlank { item.album })
                        note="请核对候选，保存后仅在本机生效"
                    }
                    busy=false
                }
            },enabled=!busy && item.title.isNotBlank() && listOf(item.title,item.artist,item.album).none {
                it.contains("://") || it.contains("/") || it.contains('\\')
            }) { Text(if(busy)"查询中…" else "查询在线候选") }
        }
    },confirmButton={ TextButton({scope.launch { runCatching { EnrichmentStore.put(item.copy(source=if(item.source.isBlank()) "手动" else item.source,updatedAt=System.currentTimeMillis())) }
            .onSuccess { AutoMatch.accept(track.id); close() }.onFailure { note="保存失败，请检查可用空间" } }},enabled=!busy && item.title.isNotBlank()){Text("保存到本机")} },
        dismissButton={TextButton(close){Text("取消")}})
}
