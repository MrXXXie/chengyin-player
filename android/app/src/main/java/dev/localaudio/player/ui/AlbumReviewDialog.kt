package dev.localaudio.player.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.*
import kotlinx.coroutines.*

@Composable
internal fun AlbumReviewDialog(
    members: List<TrackEntity>,
    report: OnlineMetadataService.Review,
    close: () -> Unit,
    apply: (OnlineMetadataService.Choice) -> Unit
) {
    var selected by remember(report) { mutableStateOf<OnlineMetadataService.Choice?>(null) }
    val local = remember(members) { members.associateBy { it.id } }
    val choice = selected
    AlertDialog(onDismissRequest = close, title = { Text(if (choice == null) "选择发行版本" else "曲目对照") },
        text = {
            key(choice) {
                LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(report.message, color = MaterialTheme.colorScheme.primary)
                        Text("本地 · ${members.first().album} · ${members.size} 首")
                    }
                    if (choice == null) {
                        items(report.choices) { row ->
                            val v = row.edition
                            OutlinedCard(onClick = { selected = row }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(v.album, style = MaterialTheme.typography.titleSmall)
                                    Text("${v.artist} · ${v.year.takeIf { it > 0 } ?: "年份未知"} · ${v.count} 首")
                                    Text("${row.countries} · iTunes ${v.id}", style = MaterialTheme.typography.bodySmall)
                                    Text(when {
                                        row.order != null && report.complete -> "已逐曲核对 · 查看对照"
                                        row.order != null -> "查询不完整 · 暂不可用"
                                        v.count != members.size -> "曲数不符"
                                        row.songs.isEmpty() -> "专辑信息不符或曲目表不可用"
                                        else -> "曲目未能一一对应"
                                    }, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    } else {
                        item {
                            Text("在线 · ${choice.edition.album} · ${choice.edition.artist} · ${choice.edition.count} 首")
                            AlbumCoverPreview(choice, members)
                            if (choice.order == null) Text("未核验通过，不能应用。下方保留本地顺序。")
                        }
                        if (choice.order != null) {
                            itemsIndexed(choice.songs) { i, online ->
                                val t = local.getValue(choice.order.ids[i])
                                Text("${online.disc}.${online.number}  ${online.title} · ${online.artist}")
                                Text("本地  ${t.title} · ${t.artist.ifBlank { t.albumArtist }}", style=MaterialTheme.typography.bodySmall)
                                HorizontalDivider()
                            }
                        } else {
                            items(members) { Text("本地  ${it.title} · ${it.artist}") }
                            items(choice.songs) { Text("在线  ${it.disc}.${it.number}  ${it.title} · ${it.artist}") }
                        }
                    }
                }
            }
        }, confirmButton = {
            if (choice != null && choice.order != null && report.complete) {
                TextButton({ apply(choice) }) { Text("应用此版本曲序") }
            } else TextButton(close) { Text("保留原序") }
        }, dismissButton = {
            if (choice != null) TextButton({ selected = null }) { Text("返回版本") }
        })
}

@Composable
private fun AlbumCoverPreview(choice: OnlineMetadataService.Choice, members: List<TrackEntity>) {
    if (choice.coverUrl.isBlank()) {
        Text("此版本未提供可用封面")
        return
    }
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var path by remember(choice) { mutableStateOf<String?>(null) }
    var status by remember(choice) { mutableStateOf("") }
    var retry by remember(choice) { mutableIntStateOf(0) }
    LaunchedEffect(choice, retry) {
        path = null
        path = OnlineMetadataService(app).previewCover(choice)
    }
    val file = path
    when {
        file == null -> Text("正在下载封面…")
        file.isEmpty() -> TextButton({ retry++ }) { Text("封面下载失败 · 重试") }
        else -> {
            TrackArtwork(choice.edition.id, null, 144.dp, coverFile = file)
            Text("仅补本专辑缺图歌曲，保留内嵌图和已有封面。不会改变曲序。", style = MaterialTheme.typography.bodySmall)
            if (status.isEmpty()) TextButton({
                status = "正在保存…"
                scope.launch {
                    status = try {
                        val count = withContext(Dispatchers.IO) {
                            EnrichmentStore.albumArt(members, file, choice.coverUrl, choice.edition.id)
                        }
                        if (count == 0) "没有可补的空白封面" else "已为 $count 首歌曲保存封面"
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { "保存失败，请重新打开版本重试" }
                }
            }) { Text("确认使用此封面") }
            else Text(status)
        }
    }
}
