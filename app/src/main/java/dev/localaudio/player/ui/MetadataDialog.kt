package dev.localaudio.player.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.*
import kotlinx.coroutines.*

@Composable
internal fun MetadataDialog(track: TrackEntity, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val corrections by EnrichmentStore.items.collectAsState()
    val progress by AutoMatch.progress.collectAsState()
    val live = corrections[track.id]
    var dirty by remember(track.id) { mutableStateOf(false) }
    var baseline by remember(track.id) { mutableStateOf(live) }
    val old = if (dirty) baseline else live
    fun markEdited() {
        if (!dirty) baseline=live
        dirty=true
    }
    val current = track.resolved(old)
    var item by remember(old,track) { mutableStateOf((old ?: TrackEnrichment(track.id))
        .copy(title=current.title, artist=current.artist, album=current.album, albumArtist=current.albumArtist)) }
    var found by remember(old) { mutableStateOf<TrackEnrichment?>(null) }
    val candidate = found ?: progress.review[track.id]
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val pickCover = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            busy=true
            scope.launch {
                try {
                    val path = withContext(Dispatchers.IO) {
                        val bytes = requireNotNull(app.contentResolver.openInputStream(uri)).use { it.readNBytes(8388609) }
                        cacheCover(java.io.File(app.filesDir, "covers"), track.id, bytes, item.coverFile)
                    }
                    markEdited()
                    item=item.copy(coverFile=path,coverUrl="")
                    note="请核对封面后保存"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { note="无法读取图片，请选择完整且不超过 8 MB 的图片" }
                finally { busy=false }
            }
        }
    }
    val valid by produceState(false,item.coverFile) {
        value = withContext(Dispatchers.IO) { validCoverFile(item.coverFile) }
    }
    @Composable fun field(label:String, local:String, saved:String?, value:String, suggestion:String?, edit:(String)->Unit) {
        val origin = when {
            value.isBlank() -> "缺失"
            value != saved.orEmpty().ifBlank { local } -> "待保存"
            saved.isNullOrBlank() || value == local -> "本地"
            else -> old?.origin(label).orEmpty().ifBlank { "已校正" }
        }
        OutlinedTextField(value, {markEdited();edit(it)}, label={Text("$label · $origin")}, enabled=!busy)
        if (local.isNotBlank() && local != value) Text("本地 · $local")
        if (!suggestion.isNullOrBlank() && suggestion != value)
            TextButton({markEdited();edit(suggestion)},enabled=!busy) { Text("采用$label · $suggestion") }
    }
    AlertDialog(onDismissRequest=close,title={Text("校正资料")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (dirty && old!=live) {
                Text("资料已更新。请先载入最新资料再保存。")
                TextButton({dirty=false;found=null}) { Text("载入最新资料") }
            }
            Text("在线仅发送标题、歌手、专辑和时长。逐项选择后保存，不改写文件。")
            progress.failures[track.id]?.let { Text(it) }
            candidate?.let { Text("待确认 · ${it.source} · 置信度 ${it.confidence}") }
            field("标题",track.title,old?.title,item.title,candidate?.title) { item=item.copy(title=it) }
            val albumArtist = item.albumArtist.trim().ifBlank { track.albumArtist }
            if (item.artist.isBlank() && albumArtist.isNotBlank()) {
                TextButton({ markEdited(); item=item.copy(artist=albumArtist) },enabled=!busy) {
                    Text("采用专辑艺人 · " + albumArtist)
                }
            }
            field("歌手",track.artist,old?.artist,item.artist,candidate?.artist) { item=item.copy(artist=it) }
            field("专辑",track.album,old?.album,item.album,candidate?.album) { item=item.copy(album=it) }
            field("专辑艺人",track.albumArtist,old?.albumArtist,item.albumArtist,candidate?.albumArtist) { item=item.copy(albumArtist=it) }
            if (valid) TrackArtwork(track.id,null,112.dp,coverFile=item.coverFile)
            TextButton({pickCover.launch("image/*")},enabled=!busy) { Text("从本机选择封面") }
            Text(if(valid) "已缓存封面 · ${if(item.coverFile==old?.coverFile) old.origin("封面") else "待保存"}" else "尚无可用补充封面 · 优先显示内嵌图")
            candidate?.let { c ->
                if (c.hasCover && c.coverFile != item.coverFile) {
                    TrackArtwork(track.id,null,112.dp,coverFile=c.coverFile)
                    TextButton({markEdited();item=item.copy(coverFile=c.coverFile,coverUrl=c.coverUrl)},enabled=!busy){ Text("采用候选封面") }
                } else if (!c.hasCover && c.coverUrl.isNotBlank()) Text("封面下载失败，请重试")
                if(c.hasLyrics && !item.hasLyrics && track.localLyrics.isBlank())
                    TextButton({markEdited();item=item.copy(lyricsPlain=c.lyricsPlain,lyricsSynced=c.lyricsSynced,lyricsSource=c.lyricsSource)}) { Text("采用歌词 · ${c.lyricsSource}") }
            }
            if(note.isNotBlank()) Text(note)
            TextButton({
                busy=true
                scope.launch {
                    try {
                        val result=OnlineMetadataService(app).enrich(
                            track.copy(title=item.title,artist=item.artist,album=item.album,albumArtist=item.albumArtist),
                            allowCover=!track.hasEmbeddedArt
                        )
                        found=result.takeIf { it.confidence>0 || it.hasLyrics || it.hasCover && !valid }
                        note=if(found==null) "无匹配结果" else "请核对候选"
                    } catch(e:CancellationException){ throw e }
                    catch(_:java.io.IOException){note="离线或查询服务不可用，请重试"}
                    catch(_:Exception){note="无法查询，请检查字段后重试"}
                    finally { busy=false }
                }
            },enabled=!busy && item.title.isNotBlank() && listOf(item.title,MatchRules.artistQuery(item.artist),item.album).all(MatchRules::safe)) {
                Text(if(busy)"查询中…" else "查询在线候选 / 重试")
            }
        }
    },confirmButton={ TextButton({
        val cleanTitle = MatchRules.cleanMetadataField(item.title)
        val cleanArtist = MatchRules.cleanOptionalField(item.artist)
        val cleanAlbum = MatchRules.cleanOptionalField(item.album)
        val cleanAlbumArtist = MatchRules.cleanOptionalField(item.albumArtist)
        if (cleanTitle == null || cleanArtist == null || cleanAlbum == null || cleanAlbumArtist == null) {
            note = if (item.title.isBlank()) "标题不能为空"
                else "标题/歌手/专辑/专辑艺人含不支持字符或超长（最多 180 字）"
        } else {
            busy=true
            fun origin(key:String, changed:Boolean) = if(changed) "人工确认" else item.origin(key)
            val edited=item.copy(title=if(item.title==current.title) old?.title.orEmpty() else cleanTitle,
                artist=if(item.artist==current.artist) old?.artist.orEmpty() else cleanArtist,
                album=if(item.album==current.album) old?.album.orEmpty() else cleanAlbum,
                albumArtist=if(item.albumArtist==current.albumArtist) old?.albumArtist.orEmpty() else cleanAlbumArtist,
                source=item.origins(origin("标题",item.title!=current.title),origin("歌手",item.artist!=current.artist),
                    origin("专辑",item.album!=current.album),origin("封面",item.coverFile!=old?.coverFile.orEmpty()),
                    albumArtist=origin("专辑艺人",item.albumArtist!=current.albumArtist)),
                confidence=0,updatedAt=System.currentTimeMillis())
            scope.launch {
                try {
                    if(EnrichmentStore.save(old,edited)) { AutoMatch.accept(track.id); close() }
                    else note="资料已变化，请重新核对"
                } catch(e:CancellationException){ throw e }
                catch(e:IllegalArgumentException){
                    note=chineseNote(e.message) ?: "保存失败：资料含不支持字符或超长（最多 180 字）"
                }
                catch(_:Exception){note="保存失败，请检查可用空间"}
                finally { busy=false }
            }
        }
    },enabled=!busy && dirty && old==live && item.title.isNotBlank()){Text("保存到本机")} },
        dismissButton={TextButton(close){Text("取消")}})
}

/** Only surface a validation message that is actually readable Chinese; never leak "Failed requirement." to the UI. */
private fun chineseNote(message: String?): String? {
    val text = message?.trim().orEmpty()
    if (text.isEmpty() || text.length > 200 || text.none { it in '\u4e00'..'\u9fff' }) return null
    return text
}
