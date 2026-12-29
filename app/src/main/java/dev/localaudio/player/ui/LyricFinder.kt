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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.localaudio.player.data.*
import dev.localaudio.player.data.OnlineMetadataService.LyricChoice
import kotlinx.coroutines.*

@Composable
internal fun LyricFinder(id:Long,title:String,artist:String,album:String,ms:Long,local:Boolean,close:()->Unit) {
    val context=LocalContext.current
    val service=remember(context) { OnlineMetadataService(context) }
    val original=remember(id) { EnrichmentStore.get(id) }
    val protected=local || original?.hasLyrics==true
    val scope=rememberCoroutineScope()
    var query by remember { mutableStateOf(title.takeIf { MatchRules.safe(it) }.orEmpty()) }
    var singer by remember { mutableStateOf(artist.takeUnless { it.startsWith("未知") || !MatchRules.safe(it) }.orEmpty()) }
    var choices by remember { mutableStateOf(emptyList<LyricChoice>()) }
    var picked by remember { mutableStateOf<LyricChoice?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun back() { if(picked!=null && !busy) {picked=null; message=""} else close() }
    Dialog(onDismissRequest={back()},properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        SyncDialogBars()
        val keyboard=LocalFocusManager.current
        val selected=picked
        Column(Modifier.fillMaxSize().background(Obsidian).windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding().padding(horizontal=18.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                IconButton({back()}) { Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回",tint=TextPrimary) }
                Text(if(selected==null) "在线找歌词" else "歌词预览",Modifier.weight(1f),color=TextPrimary,
                    fontWeight=FontWeight.Bold,fontSize=20.sp)
                Text("LRCLIB",color=TextSecondary,fontSize=13.sp)
            }
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(message.isNotBlank()) Text(message,color=TextPrimary,modifier=Modifier.padding(vertical=6.dp))
            if(selected==null) {
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                    item {
                        Text("查询时仅向 LRCLIB 发送下面的歌名和歌手。可清空歌手扩大搜索范围。",
                            color=TextSecondary,fontSize=13.sp)
                        OutlinedTextField(query,{query=it.take(180);choices=emptyList();message=""},
                            Modifier.fillMaxWidth(),enabled=!busy,label={Text("歌名")},singleLine=true)
                        OutlinedTextField(singer,{singer=it.take(180);choices=emptyList();message=""},
                            Modifier.fillMaxWidth(),enabled=!busy,label={Text("歌手")},singleLine=true)
                        Button({
                            keyboard.clearFocus()
                            busy=true; choices=emptyList(); message=""
                            scope.launch {
                                try {
                                    choices=service.lyricChoices(query,singer,title,artist,album,ms)
                                    if(choices.isEmpty()) message="没有找到歌词，请调整歌名或歌手"
                                } catch(e:CancellationException) { throw e }
                                catch(_:Exception) { message="查询失败，请检查网络后重试" }
                                finally { busy=false }
                            }
                        },Modifier.fillMaxWidth(),enabled=!busy && query.isNotBlank() &&
                            MatchRules.safe(query) && MatchRules.safe(singer)) { Text("查询歌词") }
                    }
                    items(choices) { c ->
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Surface1)
                            .clickable { picked=c }.padding(14.dp)) {
                            Text(c.title,color=TextPrimary,fontWeight=FontWeight.Bold)
                            Text(listOf(c.artist,c.album).filter { it.isNotBlank() }.joinToString(" · "),color=TextSecondary)
                            val length=if(c.ms>0) "%d:%02d".format(c.ms/60000,c.ms/1000%60) else "时长未知"
                            Text(listOf(length,if(c.synced.isNotBlank()) "同步" else "纯文本",
                                if(c.matched) "资料吻合" else "请核对版本").joinToString("  ·  "),color=TextPrimary,fontSize=13.sp)
                        }
                    }
                }
            } else {
                val lines=remember(selected) { selected.synced.ifBlank { selected.plain }.lines() }
                LazyColumn(Modifier.weight(1f)) {
                    item {
                        Text(selected.title+" · "+selected.artist,color=TextPrimary,fontWeight=FontWeight.Bold)
                        Text(selected.album,color=TextSecondary)
                        if(!selected.matched) Text("版本未核实，请对照当前歌曲再选择。",color=TextPrimary)
                    }
                    items(lines) { Text(it,Modifier.padding(vertical=5.dp),color=TextPrimary) }
                }
                if(protected) Text("已保留本地或已保存歌词，本次只预览。",Modifier.padding(vertical=12.dp),color=TextPrimary)
                else Button({
                    busy=true
                    scope.launch {
                        try {
                            val item=(original ?: TrackEnrichment(id)).copy(lyricsPlain=selected.plain,
                                lyricsSynced=selected.synced,lyricsSource="LRCLIB · 手动确认",updatedAt=System.currentTimeMillis())
                            if(EnrichmentStore.save(original,item)) close()
                            else message="资料已变更，请重新打开查询"
                        } catch(e:CancellationException) { throw e }
                        catch(_:Exception) { message="保存失败，原资料已保留" }
                        finally {busy=false}
                    }
                },Modifier.fillMaxWidth(),enabled=!busy) { Text("确认用于当前歌曲") }
            }
        }
    }
}
