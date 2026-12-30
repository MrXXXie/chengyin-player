package dev.localaudio.player.ui

import android.content.Context
import android.content.Intent
import android.app.ActivityManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import dev.localaudio.player.audio.AudioCapabilityProbe
import dev.localaudio.player.audio.DirectPcmProbe
import dev.localaudio.player.audio.ExclusiveAttempt
import dev.localaudio.player.audio.OboeNative
import dev.localaudio.player.audio.OutputMode
import dev.localaudio.player.audio.OutputState
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.audio.UsbDirectState
import dev.localaudio.player.audio.UsbDacManager
import dev.localaudio.player.playback.PlaybackService
import dev.usbdac.DacDeviceInfo
import dev.usbdac.UsbDac
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Danger
import dev.localaudio.player.ui.theme.OutlineSoft
import dev.localaudio.player.ui.theme.Surface1
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Surface3
import dev.localaudio.player.ui.theme.Stroke
import dev.localaudio.player.ui.theme.Teal
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import dev.localaudio.player.ui.theme.Violet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun parseProbeSections(report: String): List<Pair<String, List<String>>> {
    val sections = ArrayList<Pair<String, List<String>>>()
    var title = "设备信息"
    var lines = ArrayList<String>()
    var started = false
    for (raw in report.lineSequence()) {
        val line = raw.trimEnd()
        if (line.startsWith("===") && line.endsWith("===")) {
            if (started && (lines.isNotEmpty())) {
                sections.add(title to lines)
            }
            title = line.removePrefix("===").removeSuffix("===").trim()
            lines = ArrayList()
            started = true
        } else if (line.isNotBlank()) {
            lines.add(line)
        }
    }
    if (lines.isNotEmpty()) sections.add(title to lines)
    return sections
}

@Composable
fun EvidenceScreen(context: Context, outputState: OutputState) {
    var report by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    suspend fun refresh() {
        busy = true
        try {
            report = withContext(Dispatchers.IO) {
                AudioCapabilityProbe(context.applicationContext).run()
            }
        } catch (e: Exception) {
            report = "探测失败：${e.javaClass.simpleName}: ${e.message}"
        } finally {
            busy = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val sections = remember(report) { parseProbeSections(report) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("音质与输出证据", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                Text("全部为运行时回读值，未验证项不做推断", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
            Button(onClick = { scope.launch { refresh() } }, enabled = !busy) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color(0xFF201500)
                    )
                } else {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(4.dp))
                Text(if (busy) "探测中" else "重新探测")
            }
        }

        TracePanel()

        // Live output mode summary
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Surface2.copy(alpha = 0.85f),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("当前输出档位", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (outputState.mode == OutputMode.EXCLUSIVE) Icons.Rounded.Bolt else Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = if (outputState.mode == OutputMode.EXCLUSIVE) Teal else Amber
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        outputState.mode.label +
                            if (outputState.usbDeviceName.isNotBlank()) " → ${outputState.usbDeviceName}" else " → 默认路由",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary
                    )
                }
                if (outputState.activeEvidence.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        outputState.activeEvidence,
                        style = MaterialTheme.typography.labelSmall,
                        color = Teal,
                        fontFamily = FontFamily.Monospace
                    )
                }
                if (outputState.lastMessage.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(outputState.lastMessage, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
            }
        }

        sections.forEach { (title, lines) ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Surface1.copy(alpha = 0.82f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(14.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(if (title.contains("解码")) Violet else if (title.contains("MediaStore")) Amber else Teal)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    lines.forEach { line ->
                        val color = when {
                            line.startsWith("✓") -> Teal
                            line.startsWith("✗") -> Danger
                            line.contains("supportedMixerAttributes=(none)") -> Danger
                            line.contains("48000") -> Amber
                            else -> TextSecondary
                        }
                        Text(
                            text = line,
                            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 17.sp),
                            color = color,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
