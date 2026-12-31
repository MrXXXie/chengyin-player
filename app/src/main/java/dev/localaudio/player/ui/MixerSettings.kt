package dev.localaudio.player.ui

import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun MixerSettings(canApply: Boolean, applyHere: (String) -> Unit) {
    val route = rememberOutputRoute()
    val group = route.group
    val prefs = LocalContext.current.getSharedPreferences("system_mix",0)
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }) { Text("$group · 系统混音策略") }
    if (!open) return
    if (!route.isKnown) {
        Text("当前输出设备不明确，暂不应用或修改设备策略。")
        return
    }
    key(route.key) {
        fun read(key: String) = prefs.getInt("$group:$key",0)
        fun save(key: String, value: Int) = prefs.edit().putInt("$group:$key",value).apply()
        var rate by remember { mutableIntStateOf(dev.localaudio.player.playback.systemMixRate(route.preferenceKeys) { k ->
            if (prefs.contains(k)) prefs.getInt(k, 0) else null
        }) }
        var transition by remember { mutableIntStateOf(read("transition")) }
        var rg by remember { mutableIntStateOf(read("rg")) }
        var fallback by remember { mutableIntStateOf(read("fallback")) }
        Column {
            Text("采样率按当前设备保存，点下方应用后生效。跟随表示应用不强制重采样，实际硬件速率由 Android 决定。固定 48 kHz 可能转为 16 位，不保证位精确。")
            TextButton(onClick = {
                rate = if (rate == 0) 48000 else 0
                prefs.edit().putInt("${route.key}:rate", rate).apply()
            }) { Text(if (rate == 0) "跟随曲目采样率" else "重采样至 48 kHz") }
            val modes = listOf("原始衔接","播放/暂停滑音","自动交叉淡入淡出 · 1 秒","曲间静音 · 500 ms")
            TextButton(onClick = {
                transition = (transition+1)%modes.size
                save("transition",transition)
            }) { Text(modes[transition]) }
            TextButton(onClick = {
                rg = 1-rg
                save("rg",rg)
            }) { Text("ReplayGain · " + if (rg == 1) "曲目增益（最高 0 dB）" else "关闭") }
            if (rg == 1) TextButton(onClick = {
                fallback = if (fallback <= -12) 0 else fallback-3
                save("fallback",fallback)
            }) { Text("无标签前级 $fallback dB · 重新扫描后读取标签") }
            TextButton(enabled = canApply, onClick = { applyHere(route.key) }) {
                Text("暂停并应用混音设置")
            }
        }
    }
}
