package dev.localaudio.player.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.localaudio.player.data.*
import kotlinx.coroutines.*
import java.io.File

@Composable
internal fun LibraryTools(tracks: List<TrackEntity>, corrections: Map<Long, TrackEnrichment>, done: Int) {
    val app = LocalContext.current.applicationContext
    var panel by remember { mutableStateOf("") }
    listOf("专辑版本核对", "匹配记录", "封面缓存").forEach { label ->
        TextButton({ panel = if (panel == label) "" else label }) {
            Text(if (panel == label) "收起$label" else label)
        }
        if (panel == label) {
            var limit by remember { mutableIntStateOf(10) }
            when (label) {
                "专辑版本核对" -> {
                    val index by produceState<AlbumIndex?>(null, tracks, corrections) {
                        value = withContext(Dispatchers.Default) {
                            AlbumGrouping.index(tracks.map { it.resolved(corrections[it.id]) })
                        }
                    }
                    var selected by remember(tracks) { mutableStateOf<AlbumKey?>(null) }
                    index?.let { albums ->
                        val keys = albums.keys.filterNot { it == AlbumKey.UNKNOWN }
                        if (keys.isEmpty()) Text("暂无具名专辑")
                        keys.take(limit).forEach { k ->
                            val members = albums.members(k)
                            TextButton({ selected = if (selected == k) null else k }) {
                                Text(albums.albumTitle(k) + " · " + albums.artistLabel(k) + " · " + members.size + " 首")
                            }
                            if (selected == k) key(k) {
                                val control = rememberAlbumOrder(members)
                                Text(control.message)
                                control.action()
                                val editions = members.mapNotNull {
                                    corrections[it.id]?.origin("封面")?.removePrefix("人工确认 iTunes ")?.toLongOrNull()
                                }.distinct()
                                val scope = rememberCoroutineScope()
                                editions.forEach { edition ->
                                    var confirm by remember(edition) { mutableStateOf(false) }
                                    var error by remember(edition) { mutableStateOf(false) }
                                    TextButton({ confirm = true }) { Text("撤销专辑封面 · $edition") }
                                    if (error) Text("撤销失败，请重试")
                                    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                                        title = { Text("撤销本专辑的这张封面？") },
                                        text = { Text("仅解除本次来源的封面关联，保留其他校正和原始文件。") },
                                        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
                                        confirmButton = { TextButton({
                                            confirm = false
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) { EnrichmentStore.removeAlbumArt(members, edition) }
                                                } catch (e: CancellationException) { throw e }
                                                catch (_: Exception) { error = true }
                                            }
                                        }) { Text("撤销") } })
                                }
                            }
                        }
                        if (keys.size > limit) TextButton({ limit += 10 }) { Text("更多专辑") }
                    }
                }
                "匹配记录" -> {
                    var confirm by remember { mutableStateOf(false) }
                    var revision by remember { mutableIntStateOf(0) }
                    val rows by produceState(emptyList<MatchHistory.Entry>(), done, revision) {
                        value = withContext(Dispatchers.IO) { MatchHistory.read(app) }
                    }
                    val names = remember(tracks, corrections) { tracks.associate { it.id to it.resolved(corrections[it.id]).title } }
                    Text("自动补全 · 近 90 天最多 500 条")
                    if (rows.isEmpty()) Text("暂无记录")
                    rows.take(limit).forEach {
                        Text(it.label() + " · " + (names[it.id] ?: "曲目已移出") + " · " + it.result)
                    }
                    if (rows.size > limit) TextButton({ limit += 10 }) { Text("更多记录") }
                    val scope = rememberCoroutineScope()
                    if (rows.isNotEmpty()) TextButton({ confirm = true }) { Text("清空记录") }
                    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                        title = { Text("仅清空匹配记录？") }, text = { Text("保留所有资料和封面。") },
                        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
                        confirmButton = { TextButton({
                            confirm = false
                            scope.launch {
                                withContext(Dispatchers.IO) { MatchHistory.clear(app) }
                                revision++
                            }
                        }) { Text("清空") } })
                }
                else -> {
                    val size by produceState("统计中…", corrections, done) {
                        value = withContext(Dispatchers.IO) {
                            val files = File(app.filesDir, "covers").listFiles().orEmpty().filter { it.isFile && it.extension == "img" }
                            files.size.toString() + " 个缓存文件 · " + android.text.format.Formatter.formatFileSize(app, files.sumOf { it.length() })
                        }
                    }
                    Text(size)
                    Text("仅统计本应用下载的封面。下方失效项可逐首校正，不自动删除。")
                }
            }
        }
    }
}
