package dev.localaudio.player.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.localaudio.player.audio.AudioTrace
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun TraceMarkers(sync: Boolean = false) {
    val phase by AudioTrace.phase.collectAsState()
    if (phase != AudioTrace.Phase.RECORDING) return
    val context = LocalContext.current
    fun mark(event: AudioTrace.Event, label: String) {
        AudioTrace.record(event)
        Toast.makeText(context, "已标记" + label, Toast.LENGTH_SHORT).show()
    }
    val layout = if (sync) Modifier.horizontalScroll(rememberScrollState()) else Modifier
    Row(layout, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { mark(AudioTrace.Event.POP, "爆音") }) { Text("标记爆音") }
        OutlinedButton(onClick = { mark(AudioTrace.Event.INTERRUPTION, "中断") }) { Text("标记中断") }
        if (sync) TextButton(onClick = { mark(AudioTrace.Event.SYNC, "对时点") }) { Text("对时标记") }
    }
}

@Composable
internal fun TracePanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val phase by AudioTrace.phase.collectAsState()
    var count by remember { mutableIntStateOf(AudioTrace.count) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val file = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                        file.use { AudioTrace.export(it) }
                    }
                    message = "已导出。可在电脑上与 C2 Pro 数据合并。"
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    message = "导出失败，记录仍保留。请更换保存位置后重试。"
                } finally {
                    busy = false
                }
            }
        }
    }
    LaunchedEffect(phase) {
        count = AudioTrace.count
        while (phase == AudioTrace.Phase.RECORDING) {
            delay(1000)
            count = AudioTrace.count
        }
    }
    Surface(Modifier.fillMaxWidth().padding(top = 12.dp), shape = RoundedCornerShape(16.dp), color = Surface2) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("专业音频诊断 · C2 Pro 对时", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            Text("只记事件与运行指标，不录音。USB 直连提供详细采样，系统播放只记状态。最多保留最近 18,000 条，退出进程前请导出。",
                style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            if (phase != AudioTrace.Phase.EMPTY) {
                val clock = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS XXX")
                    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(AudioTrace.startMs))
                Text("开始 $clock · 已记 $count 条", color = TextPrimary, style = MaterialTheme.typography.bodySmall)
                if (count > AudioTrace.capacity) Text("已覆盖最早 ${count - AudioTrace.capacity} 条", color = Amber)
            }
            when (phase) {
                AudioTrace.Phase.EMPTY -> Button(onClick = { message = ""; AudioTrace.start() }) { Text("开始记录") }
                AudioTrace.Phase.RECORDING -> {
                    TraceMarkers(sync = true)
                    Button(onClick = { AudioTrace.stop() }) { Text("停止记录") }
                }
                AudioTrace.Phase.STOPPED -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { picker.launch("chengyin-${AudioTrace.startMs}.csv") }, enabled = !busy) {
                        Text(if (busy) "导出中…" else "导出 CSV")
                    }
                    TextButton(onClick = { confirm = true }, enabled = !busy) { Text("清除本次") }
                }
            }
            if (message.isNotEmpty()) Text(message, color = TextSecondary)
            Text("先开启上位机记录。用电脑端 c2_align.py 校时和合并。对时标记只写入手机日志，不能触发测试仪。",
                style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("清除本次诊断？") },
        text = { Text("未导出的记录会丢失。已保存的 CSV 不受影响。") },
        confirmButton = { TextButton(onClick = {
            AudioTrace.discard()
            confirm = false
            message = ""
        }) { Text("清除") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
    )
}
