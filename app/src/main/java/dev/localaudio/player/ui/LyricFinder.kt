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
    var original by remember(id) { mutableStateOf(EnrichmentStore.get(id)) }
    val canUndo = !local && original?.lyricsSource=="LRCLIB · 手动确认" && original?.hasLyrics==true
    var confirmRemove by remember { mutableStateOf(false) }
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
            if(confirmRemove) AlertDialog(onDismissRequest={confirmRemove=false},
                title={Text("撤销本曲在线歌词？")},
                text={Text("仅移除上次从 LRCLIB 确认的歌词。保留封面、歌名和其他校正。")},
                dismissButton={ TextButton({confirmRemove=false}) { Text("取消") } },
                confirmButton={ TextButton({
                    confirmRemove=false
                    val expected=original
                    if(expected!=null && canUndo) {
                        busy=true
                        scope.launch {
                            try {
                                val next=expected.copy(lyricsPlain="",lyricsSynced="",lyricsSource="",updatedAt=System.currentTimeMillis())
                                if(EnrichmentStore.save(expected,next)) {
                                    original=next
                                    message="已撤销在线歌词，可重新选择"
                                } else message="资料已变更，请重新打开查询"
                            } catch(e:CancellationException) { throw e }
                            catch(_:Exception) { message="撤销失败，请重试" }
                            finally { busy=false }
                        }
                    }
                }) { Text("确认撤销") } })
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(message.isNotBlank()) Text(message,color=TextPrimary,modifier=Modifier.padding(vertical=6.dp))
            if(selected==null) {
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                    item {
                        if(canUndo) TextButton({confirmRemove=true},enabled=!busy) { Text("撤销已确认的在线歌词") }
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


internal fun lyricTarget(time:Long,offset:Int,duration:Long):Long =
    (time+offset).coerceIn(0L,if(duration>0) duration else Long.MAX_VALUE)

@Composable
internal fun LyricTiming(offset:Int,save:(Int)->Unit) {
    var edit by remember { mutableStateOf(false) }
    var value by remember { mutableIntStateOf(offset) }
    Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
        TextButton({value=offset;edit=true}) { Text(if(offset==0) "校准歌词" else "歌词 %+.2f 秒".format(offset/1000.0),
            color=TextPrimary) }
    }
    if(edit) AlertDialog(onDismissRequest={edit=false},title={Text("单曲歌词校准")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if(value==0) "原始时间" else if(value>0) "延后 $value ms" else "提前 ${-value} ms")
                Slider(value.toFloat(),{value=(it/50).toInt()*50},valueRange=-10000f..10000f)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton({value=(value-50).coerceAtLeast(-10000)}) { Text("提前 50 ms") }
                    TextButton({value=0}) { Text("归零") }
                    TextButton({value=(value+50).coerceAtMost(10000)}) { Text("延后 50 ms") }
                }
                Text("歌词比人声快时选延后。只调整本曲的显示与点行定位，不改文件。")
            }
        },confirmButton={TextButton({save(value);edit=false}) {Text("保存")}},
        dismissButton={TextButton({edit=false}) {Text("取消")}})
}
