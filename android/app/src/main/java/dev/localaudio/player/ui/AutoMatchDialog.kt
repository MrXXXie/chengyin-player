package dev.localaudio.player.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.localaudio.player.data.*
import kotlinx.coroutines.*

@Composable
internal fun AutoMatchDialog(tracks:List<TrackEntity>,review:(TrackEntity)->Unit,close:()->Unit) {
    val prefs = rememberPrefs("matching")
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val p by AutoMatch.progress.collectAsStateWithLifecycle()
    var endpoint by remember { mutableStateOf(prefs.getString("endpoint","").orEmpty()) }
    var enabled by remember { mutableStateOf(AutoMatch.enabled(app)) }
    var inspect by remember { mutableStateOf(true) }
    val corrections by EnrichmentStore.items.collectAsStateWithLifecycle()
    var localBusy by remember { mutableStateOf(false) }
    var localMsg by remember { mutableStateOf("") }

    // Local-only fallbacks: nothing leaves the device and nothing is applied without this user action.
    fun runLocalCovers() {
        if (localBusy) return
        localBusy = true
        localMsg = "正在读取本地目录封面…"
        scope.launch {
            try {
                val result = LocalArtwork.importFromLocal(app, tracks, EnrichmentStore.items.value)
                localMsg = when {
                    result == null -> "需要授予“照片和视频”权限后才能读取本地目录封面"
                    result.scannedImages == 0 -> "未找到可用的本地封面图片；请在系统权限中允许访问全部照片后重试"
                    result.appliedTracks == 0 -> "没有可补封面的曲目，或所在目录没有 cover/folder/front 图片"
                    else -> "已为 ${result.appliedTracks} 首补上本地目录封面（${result.usedImages} 张图片）"
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { localMsg = "读取本地封面失败，请确认图片权限后重试" }
            finally { localBusy = false }
        }
    }
    val imagePermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) runLocalCovers()
        else localMsg = "未授予图片读取权限，无法读取本地目录封面"
    }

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
    val artistFill = remember(tracks, corrections) {
        tracks.count { t ->
            val info = t.resolved(corrections[t.id])
            val albumArtist = info.albumArtist.trim()
            info.artist.isBlank() && albumArtist.isNotEmpty() && !albumArtist.startsWith("未知") &&
                !albumArtist.equals("<unknown>", true)
        }
    }
    val albumFill = remember(tracks, corrections) {
        tracks.count { t -> t.resolved(corrections[t.id]).album.isBlank() && LocalFallbacks.albumFromFolder(t) != null }
    }
    val invalidCovers = remember(missing) { missing?.count { "缓存失效" in it.second } ?: 0 }
    val valid = endpoint.isBlank() || runCatching {
        val url = java.net.URI(endpoint)
        url.scheme=="https" && url.host!=null && url.userInfo==null && url.query==null && url.fragment==null
    }.getOrDefault(false)
    AlertDialog(onDismissRequest={ if(!localBusy) close() },title={Text("音乐资料管理")},text={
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
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton({
                            val granted = context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) ==
                                PackageManager.PERMISSION_GRANTED
                            if (granted) runLocalCovers() else imagePermission.launch(Manifest.permission.READ_MEDIA_IMAGES)
                        }, enabled=!localBusy) { Text("从本地目录补封面") }
                        TextButton({
                            if (localBusy) return@TextButton
                            localBusy=true; localMsg="正在用专辑艺人补全缺失歌手…"
                            scope.launch {
                                try {
                                    val n=withContext(Dispatchers.IO){ EnrichmentStore.fillArtistsFromAlbumArtist(tracks) }
                                    localMsg=if(n>0) "已用专辑艺人补全 $n 首缺失歌手" else "没有可补的缺失歌手"
                                } catch(e:CancellationException){ throw e }
                                catch(_:Exception){ localMsg="补全失败，请重试" }
                                finally { localBusy=false }
                            }
                        }, enabled=!localBusy && artistFill>0) { Text("用专辑艺人补歌手 $artistFill") }
                        TextButton({
                            if (localBusy) return@TextButton
                            localBusy=true; localMsg="正在按文件夹名补全缺失专辑…"
                            scope.launch {
                                try {
                                    val n=withContext(Dispatchers.IO){ EnrichmentStore.fillAlbumsFromFolder(tracks) }
                                    localMsg=if(n>0) "已按文件夹名补全 $n 首缺失专辑" else "没有可补的缺失专辑"
                                } catch(e:CancellationException){ throw e }
                                catch(_:Exception){ localMsg="补全失败，请重试" }
                                finally { localBusy=false }
                            }
                        }, enabled=!localBusy && albumFill>0) { Text("按文件夹名补专辑 $albumFill") }
                    }
                    if (invalidCovers>0) TextButton({
                        if (localBusy) return@TextButton
                        localBusy=true; localMsg="正在清除失效封面引用…"
                        scope.launch {
                            try {
                                val n=withContext(Dispatchers.IO){ EnrichmentStore.clearInvalidCoverRefs(tracks) }
                                localMsg=if(n>0) "已清除 $n 首失效封面引用，可重新补封面" else "没有失效封面引用"
                            } catch(e:CancellationException){ throw e }
                            catch(_:Exception){ localMsg="清除失败，请重试" }
                            finally { localBusy=false }
                        }
                    }, enabled=!localBusy) { Text("清除失效封面引用 $invalidCovers") }
                    if (localMsg.isNotBlank()) Text(localMsg, color=MaterialTheme.colorScheme.primary)
                    Text("本地封面只读取曲目所在目录（或 Disc/CD 子目录的上级目录）的 cover/folder/front 图片；缓存修复或撤销后可再次补图。",style=MaterialTheme.typography.bodySmall)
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
    },confirmButton={TextButton({ if(!localBusy) close() }){Text("完成")}})
}
