package dev.localaudio.player.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import dev.localaudio.player.data.*
import kotlinx.coroutines.*

internal class AlbumControl(
    val order: AlbumOrder?,
    val ready: Boolean,
    val message: String,
    val action: @Composable () -> Unit
)

/** Validate a cached verified order against the current album members. */
internal fun restoreAlbumOrder(saved: List<Long>?, members: List<TrackEntity>): AlbumOrder? {
    if (members.isEmpty() || saved == null) return null
    if (saved.size != members.size + 1) return null
    val edition = saved.first()
    if (edition <= 0) return null
    val ids = saved.drop(1)
    if (ids.size != ids.toSet().size) return null
    if (ids.toSet() != members.mapTo(hashSetOf()) { it.id }) return null
    return AlbumOrder(edition, ids)
}

/** D3: user-facing lookup error text; never leaks "Failed requirement" or English template messages. */
internal fun albumErrorMessage(error: Throwable): String {
    val detail = when (error) {
        is IllegalStateException, is IllegalArgumentException ->
            error.message?.takeIf { it.isNotBlank() && !it.contains("Failed requirement") } ?: "核对失败"
        else -> "在线曲目表暂不可用"
    }
    return detail + "，顺序未变"
}

@Composable
internal fun rememberAlbumOrder(members: List<TrackEntity>): AlbumControl {
    val app = LocalContext.current.applicationContext
    val prefs = rememberPrefs("verified_albums")
    var review by remember(members) { mutableStateOf<OnlineMetadataService.Review?>(null) }
    var order by remember(members) { mutableStateOf<AlbumOrder?>(null) }
    var ready by remember(members) { mutableStateOf(false) }
    var confirm by remember(members) { mutableStateOf(false) }
    var loading by remember(members) { mutableStateOf(false) }
    var failure by remember(members) { mutableStateOf("") }
    var fingerprint by remember(members) { mutableStateOf("") }
    var request by remember(members) { mutableIntStateOf(0) }

    // D4-R1: never expose a playable album until fingerprint + cache restore have finished.
    LaunchedEffect(members) {
        ready = false
        order = null
        failure = ""
        loading = false
        request++
        val key = try {
            withContext(Dispatchers.Default) { AlbumRules.fingerprint(members) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
        try {
            val saved = if (key.isEmpty()) null
                else prefs.getString(key, null)?.split(',')?.mapNotNull(String::toLongOrNull)
            order = restoreAlbumOrder(saved, members)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            order = null
        }
        fingerprint = key
        ready = true
    }

    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("核对在线曲序")},text={
        Text("仅将本张专辑名和专辑艺人发送至 Apple iTunes 查询。整张专辑的 ${members.size} 首歌逐一匹配后才会排列，保留原文件和播放队列。")
    },dismissButton={
        TextButton({confirm=false}) {Text("取消")}
        if (order != null) TextButton({
            request++
            prefs.edit().remove(fingerprint).apply()
            order = null
            failure = ""
            confirm = false
        }) { Text("恢复原顺序") }
    },confirmButton={TextButton({
        confirm=false
        request++
        failure=""
        loading=true
    }) {Text("查询并核对")}})

    review?.let { report ->
        AlbumReviewDialog(members, report, { review = null }) { choice ->
            val result = choice.order ?: return@AlbumReviewDialog
            if (report.complete && result.complete && choice in report.choices && fingerprint.isNotEmpty()) {
                prefs.edit().putString(fingerprint, (listOf(result.edition)+result.ids).joinToString(",")).apply()
                order = result
                review = null
                failure = ""
            }
        }
    }

    // F5: every request/cancel bumps `request`; a stale coroutine can never write prefs or order.
    if (loading) LaunchedEffect(request) {
        val token = request
        failure = ""
        try {
            val result = OnlineMetadataService(app).reviewAlbum(members)
            ensureActive()
            if (token != request) return@LaunchedEffect
            review = result
            if (!result.complete || result.choices.none { it.order != null }) {
                failure = result.message.removeSuffix("，顺序未变") + "，顺序未变"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (token == request) failure = albumErrorMessage(e)
        } finally {
            if (token == request) loading = false
        }
    }

    val status = order?.let { "iTunes · ${it.edition} · 已核对 ${it.ids.size} 首" } ?: "未核对 · 保留原顺序"
    return AlbumControl(order,ready,when {
        !ready -> "正在恢复已核对顺序…"
        loading -> "正在核对整张专辑…"
        failure.isNotEmpty() -> failure
        else -> status
    }) {
        TextButton({
            if (loading) {
                request++
                loading=false
            } else confirm=true
        }, enabled=ready && fingerprint.isNotEmpty() && members.isNotEmpty()) {
            Text(if (loading) "取消查询" else if (order==null) "在线曲序" else "重新核对")
        }
    }
}
