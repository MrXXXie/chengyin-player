package dev.localaudio.player.ui

import androidx.compose.foundation.layout.*
import kotlinx.coroutines.ensureActive
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.localaudio.player.data.*

@Composable
internal fun AutoMatchDialog(tracks:List<TrackEntity>,review:(TrackEntity)->Unit,close:()->Unit) {
    val prefs = rememberPrefs("matching")
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val p by AutoMatch.progress.collectAsStateWithLifecycle()
    var endpoint by remember { mutableStateOf(prefs.getString("endpoint","").orEmpty()) }
    var enabled by remember { mutableStateOf(AutoMatch.enabled(app)) }
    var inspect by remember { mutableStateOf(true) }
    val corrections by EnrichmentStore.items.collectAsStateWithLifecycle()
    val missing by produceState<List<Pair<TrackEntity,List<String>>>?>(null,inspect,tracks,corrections) {
        value=null
        if (inspect) value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            EnrichmentStore.awaitReady()
            val checked=mutableMapOf<String, Boolean>()
            tracks.mapNotNull { t ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val saved=EnrichmentStore.get(t.id)
                val info=t.resolved(saved)
                val fields=buildList {
                    if (info.artist.isBlank()) add("歌手")
                    if (info.album.isBlank()) add("专辑")
                    if (info.trackNumber <= 0) add("曲号")
                    val path=saved?.coverFile.orEmpty()
                    val cached=path.isNotBlank() && checked.getOrPut(path) { validCoverFile(path) }
                    if (!t.hasEmbeddedArt && !cached) add("封面")
                    if (path.isNotBlank() && !cached) add("缓存失效")
                }
                if (fields.isEmpty()) null else t to fields
            }
        }
    }
    val valid = endpoint.isBlank() || runCatching {
        val url = java.net.URI(endpoint)
        url.scheme=="https" && url.host!=null && url.userInfo==null && url.query==null && url.fragment==null
    }.getOrDefault(false)
    AlertDialog(onDismissRequest=close,title={Text("音乐资料管理")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            TextButton({ inspect=!inspect }) { Text(if (inspect) "收起本地检查" else "检查缺失资料 · 不联网") }
            LibraryTools(tracks,corrections,p.done)
            if (inspect) {
                val gaps=missing
                if (gaps==null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    Text("曲库 ${tracks.size} 首 · 资料齐全 ${tracks.size-gaps.size} 首")
                    var filter by remember { mutableStateOf("") }
                    listOf("歌手","专辑","封面","曲号","缓存失效").chunked(2).forEach { pair ->
                        Row {
                            pair.forEach { field ->
                                FilterChip(filter==field,{ filter=if (filter==field) "" else field },{
                                    Text((if (field=="缓存失效") field else "缺$field")+" "+gaps.count { field in it.second })
                                })
                            }
                        }
                    }
                    val filtered=if (filter.isEmpty()) gaps else gaps.filter { filter in it.second }
                    Text("按有效字段、内嵌图标记和缓存解码统计，点击曲目可校正。",style=MaterialTheme.typography.bodySmall)
                    var count by remember(filter) { mutableIntStateOf(4) }
                    filtered.take(count).forEach { (t,fields) ->
                        TextButton({review(t)}) { Text(t.resolved(corrections[t.id]).title+" · "+fields.joinToString("、")) }
                    }
                    if (filtered.size>count) TextButton({ count+=12 }) { Text("更多缺失曲目") }
                }
            }
            Text("开启后按队列查询缺失资料。仅发送标题、艺人、专辑和时长。默认使用 iTunes 和 LRCLIB。自建服务仅查询文字候选。不会修改源文件。")
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text("允许线上自动匹配",Modifier.weight(1f))
                Switch(enabled,{
                    enabled=it
                    prefs.edit().putBoolean("enabled",it).putString("endpoint",endpoint.trim()).apply()
                    if(it) AutoMatch.start(app,tracks) else AutoMatch.cancel()
                },enabled=enabled || valid)
            }
            OutlinedTextField(endpoint,{endpoint=it.trim()},label={Text("可选 HTTPS 服务根地址")},enabled=!enabled)
            Text(p.stage, maxLines=2)
            val misses = p.failures.values.count { it == "无匹配结果" }
            if (p.total > 0) Text("进度 ${p.done}/${p.total} · 已补 ${p.saved}")
            Text("待确认 ${p.review.size} · 未完成 ${p.unfinished.size}")
            Text("无结果 $misses · 失败 ${p.failures.size - misses}")
            if (p.running) TextButton({AutoMatch.cancel()}) {Text("取消本轮")}
            else {
                if (p.unfinished.isNotEmpty()) TextButton({
                    AutoMatch.start(app,tracks.filter { it.id in p.unfinished },true)
                },enabled=enabled){ Text("继续未完成的 ${p.unfinished.size} 首") }
                TextButton({AutoMatch.start(app,tracks,false)},enabled=enabled){Text("查询全库 · 只补缺失")}
                if (p.failures.isNotEmpty()) TextButton({
                    AutoMatch.start(app,tracks.filter { it.id in p.failures },true)
                },enabled=enabled){Text("重试无结果和失败项")}
            }
            p.failures.values.groupingBy { it }.eachCount().forEach { (why,n) -> Text("$why · $n") }
            var limit by remember { mutableIntStateOf(20) }
            val waiting = tracks.filter {it.id in p.review}
            waiting.take(limit).forEach { t ->
                TextButton({review(t)}) {Text(t.title+" → "+p.review[t.id]?.artist+" · "+p.review[t.id]?.album)}
            }
            if (waiting.size>limit) TextButton({limit+=20}) { Text("更多待确认曲目") }
        }
    },confirmButton={TextButton(close){Text("完成")}})
}
