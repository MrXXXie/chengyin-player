package dev.localaudio.player.ui

import androidx.compose.foundation.layout.*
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
    val coversDir = remember(app) { File(app.filesDir, "covers") }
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
                                // Undo exactly the origin that was recorded, so one undo never clears a later
                                // manual replacement or another source's artwork.
                                val origins = members.mapNotNull {
                                    corrections[it.id]?.origin("封面")?.takeIf(String::isNotBlank)
                                }.distinct()
                                val scope = rememberCoroutineScope()
                                origins.forEach { origin ->
                                    var confirm by remember(origin) { mutableStateOf(false) }
                                    var error by remember(origin) { mutableStateOf(false) }
                                    val labelText = if (origin.startsWith("人工确认 iTunes "))
                                        "撤销专辑封面 · " + origin.removePrefix("人工确认 iTunes ")
                                    else "撤销专辑封面 · $origin"
                                    TextButton({ confirm = true }) { Text(labelText) }
                                    if (error) Text("撤销失败，请重试")
                                    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                                        title = { Text("撤销本专辑的这张封面？") },
                                        text = { Text("仅解除本次来源的封面关联，保留其他校正和原始文件。") },
                                        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
                                        confirmButton = { TextButton({
                                            confirm = false
                                            error = false
                                            scope.launch {
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        EnrichmentStore.removeAlbumArtByOrigin(members, origin)
                                                    }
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
                    var revision by remember { mutableIntStateOf(0) }
                    var confirm by remember { mutableStateOf(false) }
                    var message by remember { mutableStateOf("") }
                    val scope = rememberCoroutineScope()
                    val stats by produceState("统计中…", corrections, done, revision) {
                        value = withContext(Dispatchers.IO) {
                            val refs = coverReferencePaths(corrections.values.map { it.coverFile })
                            val files = coversDir.listFiles().orEmpty().filter { it.isFile && it.extension == "img" }
                            val referenced = files.count { it.absoluteFile.normalize().path in refs }
                            val unused = unusedCoverFiles(coversDir, refs)
                            val total = files.sumOf { it.length() }
                            "引用 $referenced 个 · 可清理 ${unused.size} 个 · 缓存共 ${files.size} 个 / " +
                                android.text.format.Formatter.formatFileSize(app, total)
                        }
                    }
                    Text(stats)
                    val removable by produceState(0, corrections, done, revision) {
                        value = withContext(Dispatchers.IO) {
                            unusedCoverFiles(coversDir, coverReferencePaths(corrections.values.map { it.coverFile })).size
                        }
                    }
                    if (removable > 0) TextButton({ confirm = true }) { Text("清理未引用缓存 · $removable 个") }
                    if (message.isNotBlank()) Text(message)
                    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                        title = { Text("清理未引用的封面缓存？") },
                        text = { Text("仅删除没有任何校正引用的缓存图片与残留临时文件，不删除仍被引用的封面、人工封面或原始音乐文件。") },
                        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
                        confirmButton = { TextButton({
                            confirm = false
                            scope.launch {
                                try {
                                    val result = withContext(Dispatchers.IO) {
                                        cleanupUnusedCovers(
                                            coversDir,
                                            coverReferencePaths(EnrichmentStore.items.value.values.map { it.coverFile })
                                        )
                                    }
                                    message = "已清理 ${result.first} 个文件，释放 " +
                                        android.text.format.Formatter.formatFileSize(app, result.second)
                                    revision++
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { message = "清理失败，请检查存储后重试" }
                            }
                        }) { Text("清理") } })
                    Text("仅统计本应用下载的封面。60 秒内的新文件视为正在预览/写入，不会被清理。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
