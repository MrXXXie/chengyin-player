package dev.localaudio.player.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.localaudio.player.data.*
import kotlinx.coroutines.*

internal class AlbumControl(val order: AlbumOrder?, val message: String, val action: @Composable () -> Unit)

@Composable
internal fun rememberAlbumOrder(members: List<TrackEntity>): AlbumControl {
    val app = LocalContext.current.applicationContext
    val prefs = rememberPrefs("verified_albums")
    var order by remember { mutableStateOf<AlbumOrder?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val key = withContext(Dispatchers.Default) { AlbumRules.fingerprint(members) }
        val saved = prefs.getString(key,null)?.split(',')?.mapNotNull(String::toLongOrNull)
        if (saved != null && saved.size == members.size + 1 && saved.first() > 0 &&
            saved.drop(1).toSet() == members.map { it.id }.toSet()) {
            order = AlbumOrder(saved.first(),saved.drop(1))
        }
        fingerprint = key
    }
    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("核对在线曲序")},text={
        Text("仅将本张专辑名和专辑艺人发送至 Apple iTunes 查询。整张专辑的 ${members.size} 首歌逐一匹配后才会排列，保留原文件和播放队列。")
    },confirmButton={TextButton({confirm=false;loading=true}) {Text("查询并核对")}},
        dismissButton={TextButton({confirm=false}) {Text("取消")}})
    if (loading) LaunchedEffect(Unit) {
        failure = ""
        try {
            val result = OnlineMetadataService(app).lookupAlbum(members)
            ensureActive()
            prefs.edit().putString(fingerprint,(listOf(result.edition)+result.ids).joinToString(",")).apply()
            order = result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = when (e) {
                is IllegalStateException, is IllegalArgumentException -> e.message ?: "核对失败"
                else -> "在线曲目表暂不可用"
            } + "，顺序未变"
        } finally {
            loading = false
        }
    }
    val status = order?.let { "iTunes · ${it.edition} · 已核对 ${it.ids.size} 首" } ?: "未核对 · 保留曲库顺序"
    return AlbumControl(order,when {
        loading -> "正在核对整张专辑…"
        failure.isNotEmpty() -> failure
        else -> status
    }) {
        TextButton({ if (loading) loading=false else confirm=true },
            enabled=fingerprint.isNotEmpty() && members.isNotEmpty()) {
            Text(if (loading) "取消查询" else if (order==null) "在线曲序" else "重新核对")
        }
    }
}
