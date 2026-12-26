package dev.localaudio.player.ui

import androidx.compose.foundation.layout.*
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
    val valid = endpoint.isBlank() || runCatching {
        val url = java.net.URI(endpoint)
        url.scheme=="https" && url.host!=null && url.userInfo==null && url.query==null && url.fragment==null
    }.getOrDefault(false)
    AlertDialog(onDismissRequest=close,title={Text("自动匹配资料")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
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
            Text("进度 ${p.done}/${p.total} · 已补 ${p.saved} · 待选 ${p.review.size} · 未命中或失败 ${p.failed}")
            if (p.running) TextButton({AutoMatch.cancel()}) {Text("取消本轮")}
            else TextButton({AutoMatch.start(app,tracks,true)},enabled=enabled){Text("重试未保存项")}
            tracks.filter {it.id in p.review}.take(12).forEach { t ->
                TextButton({review(t)}) {Text(t.title+" → "+p.review[t.id]?.title)}
            }
        }
    },confirmButton={TextButton(close){Text("完成")}})
}
