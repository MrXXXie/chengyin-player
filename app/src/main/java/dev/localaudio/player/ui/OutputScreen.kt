package dev.localaudio.player.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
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
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.media3.session.SessionCommand
import dev.localaudio.player.audio.DirectPcmProbe
import dev.localaudio.player.audio.DsdOutputMode
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.audio.ExclusiveAttempt
import dev.localaudio.player.audio.OboeNative
import dev.localaudio.player.audio.OutputMode
import dev.localaudio.player.audio.OutputState
import dev.localaudio.player.audio.UsbDacManager
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.audio.UsbDirectState
import dev.localaudio.player.audio.streamReady
import dev.localaudio.player.audio.focusLabel
import dev.localaudio.player.audio.processingLabel
import dev.localaudio.player.audio.driverVerified
import dev.localaudio.player.playback.PlaybackService
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Danger
import dev.localaudio.player.ui.theme.Stroke
import dev.localaudio.player.ui.theme.Surface1
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Teal
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import dev.usbdac.DacDeviceInfo
import dev.usbdac.UsbDac
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun OutSectionTitle(text: String, subtitle: String? = null) {
    Column(modifier = Modifier.padding(top = 18.dp, bottom = 8.dp)) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = TextPrimary, fontWeight = FontWeight.Bold)
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        }
    }
}

@Composable
private fun OutChoiceCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Surface2 else Surface1.copy(alpha = 0.55f))
            .border(1.dp, if (selected) Amber.copy(alpha = 0.45f) else Color.Transparent, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(iconTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "已选择",
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun OutMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TextTertiary)
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.bodySmall, color = TextPrimary, maxLines = 1)
    }
}

private fun outIsUsb(d: AudioDeviceInfo): Boolean =
    d.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
        d.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
        d.type == AudioDeviceInfo.TYPE_USB_ACCESSORY

private fun outDeviceType(type: Int): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "内置扬声器"
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "听筒"
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> "内置麦克风"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "蓝牙 A2DP"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "蓝牙通话"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "有线耳机"
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "有线耳麦"
    AudioDeviceInfo.TYPE_USB_DEVICE -> "USB 音频"
    AudioDeviceInfo.TYPE_USB_HEADSET -> "USB 耳麦"
    AudioDeviceInfo.TYPE_TELEPHONY -> "通话路由"
    AudioDeviceInfo.TYPE_LINE_ANALOG -> "线路输出"
    AudioDeviceInfo.TYPE_HDMI -> "HDMI"
    else -> "音频输出"
}

private fun outSendAction(
    controller: MediaController?,
    action: String,
    configure: Bundle.() -> Unit = {}
) {
    // 自用输出控制动作改走 MediaController 的自定义会话命令（服务端仅接受本 App 包名）。
    // controller 未连接时不启动服务，也不发送命令。
    val c = controller ?: return
    val args = Bundle().apply(configure)
    runCatching { c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args) }
}

private fun outReadSysProp(key: String): String? = try {
    val c = Class.forName("android.os.SystemProperties")
    val m = c.getMethod("get", String::class.java, String::class.java)
    (m.invoke(null, key, "") as? String)?.takeIf { it.isNotBlank() }
} catch (_: Throwable) {
    null
}

private fun outDeviceInfo(
    context: Context,
    devices: List<AudioDeviceInfo>,
    usbdacVersion: String
): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    out.add("机型" to "${Build.MANUFACTURER} ${Build.MODEL} · ${Build.DEVICE}")
    out.add("系统" to "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · 补丁 ${Build.VERSION.SECURITY_PATCH}")
    out.add("固件" to Build.DISPLAY)
    out.add("芯片" to "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL} · ${Build.SUPPORTED_ABIS.joinToString("/")}")
    try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val gb = mi.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val dm = context.resources.displayMetrics
        val refresh = runCatching { context.display?.refreshRate }.getOrNull()
        out.add("内存" to String.format(java.util.Locale.US, "%.1f GB", gb))
        out.add(
            "屏幕" to "${dm.widthPixels}×${dm.heightPixels} · ${dm.densityDpi}dpi" +
                (refresh?.let { String.format(java.util.Locale.US, " · %.0fHz", it) } ?: "")
        )
    } catch (_: Throwable) {
    }
    try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val sr = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
        val frames = am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
        out.add("混音属性" to "输出 ${sr ?: "?"} Hz · 每缓冲 ${frames ?: "?"} 帧")
    } catch (_: Throwable) {
    }
    val props = listOf("aaudio.mmap_policy", "aaudio.mmap_exclusive_policy", "aaudio.hw_burst_min_usec")
        .mapNotNull { k -> outReadSysProp(k)?.let { "$k=$it" } }
    if (props.isNotEmpty()) out.add("AAudio" to props.joinToString(" · "))
    val deviceLines = devices.take(6).map { d ->
        val rates = d.sampleRates.sorted().joinToString("/") { rate ->
            String.format(java.util.Locale.US, "%.1fk", rate / 1000.0).replace(".0k", "k")
        }
        "${outDeviceType(d.type)}: ${d.productName.toString().ifBlank { "音频设备" }}" +
            (if (rates.isNotBlank()) " [$rates]" else "")
    }
    if (deviceLines.isNotEmpty()) out.add("输出设备" to deviceLines.joinToString("\n"))
    out.add("原生引擎" to "$usbdacVersion · dr_flac · Oboe 1.11.2")
    return out
}

@Composable
private fun OutAttemptRow(attempt: ExclusiveAttempt) {
    val color = if (attempt.success) Teal else Danger
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            imageVector = if (attempt.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = color,
            modifier = Modifier.padding(top = 1.dp).size(15.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = attempt.summary(),
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontFamily = FontFamily.Monospace,
            lineHeight = 16.sp
        )
    }
}

@Composable
fun OutputScreen(
    context: Context,
    outputState: OutputState,
    usbState: UsbDirectState,
    controller: MediaController?,
    onOpenDiagnostics: () -> Unit = {},
    onOpenEq: () -> Unit = {}
) {
    val audioManager = remember {
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    var devices by remember { mutableStateOf<List<AudioDeviceInfo>>(emptyList()) }
    var dacs by remember { mutableStateOf<List<DacDeviceInfo>>(emptyList()) }
    var selectedDac by remember { mutableStateOf<DacDeviceInfo?>(null) }
    var usbCaps by remember { mutableStateOf("") }
    var usbMsg by remember { mutableStateOf("") }
    var usbBusy by remember { mutableStateOf(false) }
    val probeScope = rememberCoroutineScope()
    val usbdacVersion = remember {
        try {
            "usbdac " + UsbDac.nativeVersion
        } catch (t: Throwable) {
            "usbdac 原生库加载失败"
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            devices = try {
                audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
            } catch (_: Throwable) {
                emptyList()
            }
            val found = withContext(Dispatchers.IO) {
                UsbDacManager.listDacs(context.applicationContext)
            }
            dacs = found
            val selected = UsbDirectPlayer.selectedDeviceName()
            selectedDac = found.firstOrNull { it.deviceName == selected }
                ?: found.singleOrNull()?.takeIf { !UsbDirectPlayer.isEnabled() && selected.isBlank() }
            delay(2500)
        }
    }
    val mainDevices = remember(devices) { devices.filter { !outIsUsb(it) } }
    var directMsg by remember { mutableStateOf("") }
    var directBusy by remember { mutableStateOf(false) }
    var deviceInfoOpen by remember { mutableStateOf(false) }
    var advancedOpen by remember { mutableStateOf(false) }
    var systemOpen by remember { mutableStateOf(false) }
    val deviceInfoLines = remember(devices, usbdacVersion) {
        outDeviceInfo(context, devices, usbdacVersion)
    }
    val dac = dacs.firstOrNull { it.deviceName == selectedDac?.deviceName }
    var consentTarget by remember { mutableStateOf<Pair<DacDeviceInfo, dev.localaudio.player.audio.AttachedConsent.Ticket>?>(null) }
    var grantRevision by remember { mutableStateOf(0) }
    val protectedOpen = remember(dac, grantRevision) { dac != null && UsbDacManager.protectedAllowed(dac) }
    consentTarget?.let { (target, ticket) ->
        AlertDialog(onDismissRequest = { consentTarget = null },
            title = { Text("允许本次 DAC 连接的硬件音量保护？") },
            text = { Text("设备：${target.productName}。打开驱动可能把硬件音量降至 −40 dB 或更低、对齐音控单元，并在关闭时恢复原音量或静音状态。无法回读保护时不会开流。请先取下耳机、将功放静音；仅此连接有效，确认不会自动播放。") },
            confirmButton = { TextButton(onClick = {
                if (dac?.deviceName == target.deviceName && UsbDacManager.grantProtected(context, target, ticket)) grantRevision++
                else usbMsg = "设备已变更，未授权"
                consentTarget = null
            }) { Text("允许本次连接") } },
            dismissButton = { TextButton(onClick = { consentTarget = null }) { Text("保持只读") } })
    }
    LaunchedEffect(dac?.deviceName, usbState.dsdMode) { usbCaps = "" }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(4.dp))
        Text("声音输出", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
        Text(
            "选择音乐送到哪里播放。USB DAC 直连绕过系统混音，保留原采样率与位深。",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        if (!usbState.enabled && !usbState.active && outputState.mode == OutputMode.MIXER)
            MixerSettings(canApply = controller?.isConnected == true) { routeKey ->
                outSendAction(controller, PlaybackService.ACTION_APPLY_MIXER) {
                    putString(PlaybackService.EXTRA_ROUTE_KEY, routeKey)
                }
            }
        OutSectionTitle("输出方式", "日常用系统混音；接 USB DAC 时可选直连")
        OutChoiceCard(
            icon = Icons.Rounded.Speaker,
            iconTint = Amber,
            title = "系统混音",
            subtitle = if (outputState.mode == OutputMode.EXCLUSIVE) {
                "当前请求 AAudio 独占，失败时暂停"
            } else {
                "由系统协商采样率 · 支持队列与通知栏控制"
            },
            selected = !usbState.enabled,
            onClick = {
                if (usbState.enabled) UsbDirectPlayer.setEnabled(context.applicationContext, false)
                if (outputState.mode != OutputMode.MIXER) {
                    outSendAction(controller, PlaybackService.ACTION_SET_MODE) {
                        putString(PlaybackService.EXTRA_MODE, OutputMode.MIXER.key)
                    }
                }
            }
        )
        OutChoiceCard(
            icon = Icons.Rounded.Usb,
            iconTint = Teal,
            title = "USB DAC 直连",
            subtitle = "绕过系统混音 · 原采样率与位深直写 DAC · DSD Native/DoP · 支持进度拖动",
            selected = usbState.enabled,
            onClick = {
                if (!usbState.enabled) {
                    val target = selectedDac ?: dacs.singleOrNull()
                    if (target == null) {
                        usbMsg = if (dacs.isEmpty()) "未检测到 USB DAC，请连接后再启用" else "请先在下方选择一台 USB DAC"
                    } else if (!UsbDacManager.protectedAllowed(target)) {
                        consentTarget = target to UsbDacManager.consentTicket(target)
                    } else {
                        selectedDac = target
                        UsbDirectPlayer.setDevice(context.applicationContext, target)
                        if (!UsbDac.hasPermission(context.applicationContext, target)) {
                            usbMsg = "等待 USB 权限弹窗…"
                            UsbDac.requestPermission(context.applicationContext, target) { granted ->
                                if (granted && UsbDirectPlayer.selectedDeviceName() == target.deviceName) {
                                    usbMsg = ""
                                    controller?.pause()
                                    UsbDirectPlayer.setEnabled(context.applicationContext, true)
                                } else {
                                    usbMsg = "USB 权限被拒绝"
                                }
                            }
                        } else {
                            usbMsg = ""
                            controller?.pause()
                            UsbDirectPlayer.setEnabled(context.applicationContext, true)
                        }
                    }
                }
            }
        )
        if (dac != null) {
            Text(if (protectedOpen) "本次已允许保护性硬件写入；断开设备或进程结束即失效。" else
                "默认只读，不打开 USB 音频驱动；安全确认与系统 USB 权限相互独立。",
                style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            OutlinedButton(enabled = !usbBusy && !usbState.active, onClick = {
                if (protectedOpen) { UsbDacManager.revokeProtected(); grantRevision++ } else consentTarget = dac to UsbDacManager.consentTicket(dac)
            }) { Text(if (protectedOpen) "恢复只读（禁止再次打开）" else "设置本次连接的音量保护") }
        }
        OutSectionTitle("DSD 输出模式", "按 DAC 独立保存 · 不自动转为 PCM")
        DsdOutputMode.entries.forEach { mode ->
            if (mode == DsdOutputMode.K17_RAW && (dac == null || !UsbDacManager.isK17(dac))) return@forEach
            if (mode == DsdOutputMode.SOURCE_NATIVE && (dac == null || UsbDacManager.isK17(dac))) return@forEach
            OutChoiceCard(
                icon = Icons.Rounded.GraphicEq,
                iconTint = if (usbState.dsdMode == mode.key) Teal else TextSecondary,
                title = mode.label,
                subtitle = mode.description,
                selected = usbState.dsdMode == mode.key,
                onClick = {
                    when {
                        usbBusy || usbState.active -> usbMsg = "请先停止直连或等待探测完成"
                        dac == null -> usbMsg = "请先选择 USB DAC"
                        else -> {
                            UsbDirectPlayer.setDevice(context.applicationContext, dac)
                            UsbDirectPlayer.setDsdMode(context.applicationContext, mode)
                            usbMsg = if (mode.experimental) "请先授权并探测 DAC，确认可用端点" else ""
                        }
                    }
                }
            )
        }
        val ready = usbState.streamReady
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Surface2,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("音频信号路径", style = MaterialTheme.typography.labelSmall, color = TextTertiary, letterSpacing = 1.2.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            when {
                                usbState.enabled && usbState.dacName.isNotBlank() -> "USB DAC · ${usbState.dacName}"
                                usbState.enabled -> "USB DAC 直连"
                                outputState.mode == OutputMode.EXCLUSIVE -> "AAudio 独占请求"
                                else -> "系统混音"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    val dotColor = if (usbState.isError) Danger else if (usbState.enabled) Amber else Teal
                    Box(modifier = Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(dotColor))
                }
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    OutMetric("采样率", if (ready) "${usbState.outputRate} Hz" else "待回读", Modifier.weight(1f))
                    OutMetric(
                        "格式",
                        when {
                            !ready -> "待回读"
                            usbState.dsd -> usbState.dsdTransport
                            else -> "${usbState.outputBits} bit PCM"
                        },
                        Modifier.weight(1f)
                    )
                    OutMetric("通道", if (ready) "${usbState.outputChannels} ch" else "待回读", Modifier.weight(1f))
                }
                if (usbState.enabled) {
                    Spacer(Modifier.height(10.dp))
                    Text(usbState.focusLabel + " · " + usbState.processingLabel,
                        style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    if (ready) {
                        Text("USB 直连 · " + (if (usbState.paused) "暂停前 · " else "") +
                            (usbState.health?.clockLabel ?: "暂无反馈数据"),
                            style = MaterialTheme.typography.bodySmall, color = if (usbState.driverVerified) Teal else Amber)
                    }
                } else {
                    Text(outputState.activeEvidence.ifBlank { "系统输出参数尚未回读" },
                        style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenEq)
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "调音台 · 耳机库",
                        style = MaterialTheme.typography.labelMedium,
                        color = Amber,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "PEQ / DSP / 736 款耳机曲线",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextTertiary
                    )
                }
            }
        }
        if (usbState.enabled || usbState.isError) {
            val status = when {
                usbState.isError && usbState.message.isNotBlank() -> usbState.message
                usbState.active && !usbState.paused && !ready -> "正在协商 USB 格式"
                usbState.active && !usbState.paused ->
                    "直连播放中" + if (usbState.dacName.isNotBlank()) " · ${usbState.dacName}" else ""
                usbState.paused -> usbState.message.ifBlank { "已暂停 · USB 直连" }
                else -> usbState.message.ifBlank { "USB DAC 直连已启用" }
            }
            if (status.isNotBlank()) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (usbState.isError) Danger else Teal,
                    modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                )
            }
        }

        if (usbState.enabled && (usbState.dsd || usbState.dsdTransport.isNotBlank())) {
            val decoded = usbState.decoded
            val mime = usbState.mimeType.lowercase()
            val container = when {
                mime.contains("iso") -> "SACD ISO"
                mime.contains("dff") || usbState.sourceInfo.contains("DFF") -> "DFF"
                mime.contains("dsf") || usbState.sourceInfo.contains("DSF") -> "DSF"
                else -> "—"
            }
            val rateName = when (decoded?.rateHz) {
                2822400 -> "DSD64"
                5644800 -> "DSD128"
                11289600 -> "DSD256"
                22579200 -> "DSD512"
                else -> "DSD"
            }
            val h = usbState.health
            val rows = listOf(
                Triple("源文件", container, TextSecondary),
                Triple("源格式", rateName + (decoded?.let { " · ${it.channels} ch" } ?: ""), TextSecondary),
                Triple("原始采样率", decoded?.let { "${it.rateHz} Hz" } ?: "—", TextSecondary),
                Triple("传输模式", usbState.dsdTransport.ifBlank { "—" },
                    if (usbState.dsdTransport.isNotBlank()) Teal else Amber),
                Triple("USB 格式", usbState.dsdWireFormat.ifBlank { usbState.wireInfo.ifBlank { "—" } }, Teal),
                Triple("DSP 状态", if (usbState.dsp) "启用（非源码位精确）" else "旁路", TextSecondary),
                Triple("USB 独占", if (usbState.active && !usbState.isError) "已占用（UAC 直连）" else "未占用", TextSecondary),
                Triple("DAC 型号", usbState.dacName.ifBlank { "—" }, TextSecondary),
                Triple("反馈锁定", h?.clockLabel ?: "暂无驱动统计", if (h?.lockConfirmed == true) Teal else Amber),
                Triple("驱动记录", h?.streamEvidence ?: "暂无开流记录", TextSecondary),
                Triple("最近异常", h?.lastEvent?.ifBlank { "本段未记录" } ?: "暂无统计", TextSecondary),
                Triple("读取与解码", h?.let { "最长 ${it.maxReadMs} ms · ≥20 ms 共 ${it.slowReads} 次" } ?: "暂无统计", TextSecondary),
                Triple("欠载 / 丢帧", if (h != null) "${h.underruns} / ${h.lostFrames}" else "暂无驱动统计", TextSecondary),
                Triple("数据完整性",
                    if (usbState.pcmCrc32.isNotBlank()) "CRC32=${usbState.pcmCrc32}（写入队列，非环回）"
                    else usbState.bitPerfect.ifBlank { "未测量" }, TextSecondary),
                Triple("物理输出", "未测量（无外部环回）", Amber),
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Surface1.copy(alpha = 0.85f),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text("DSD 信号路径诊断", style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    rows.forEach { (label, value, color) ->
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                            Text(label, style = MaterialTheme.typography.labelSmall, color = TextTertiary,
                                modifier = Modifier.width(82.dp))
                            Text(value, style = MaterialTheme.typography.labelSmall.copy(lineHeight = 16.sp),
                                color = color, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        OutSectionTitle("USB DAC", if (dacs.isEmpty()) "未连接" else "点击选择直连设备")
        if (dacs.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Surface1.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, Stroke),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Usb, contentDescription = null, tint = TextTertiary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("未检测到 USB DAC", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Text(
                            "请断开与电脑的 USB 连接，用 OTG 直连 DAC。",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        } else {
            if (usbState.enabled && (dac == null || usbState.reselect)) {
                Text("请选择设备并确认 USB 授权。连接后不会自动播放。", color = Amber)
            }
            dacs.forEach { item ->
                val sel = item.deviceName == dac?.deviceName
                OutChoiceCard(
                    icon = Icons.Rounded.Usb,
                    iconTint = Teal,
                    title = item.productName.ifBlank { "USB DAC" },
                    subtitle = if (sel && usbState.enabled) "已选择 · 切换设备将停止当前直连" else "点击选择",
                    selected = sel,
                    onClick = {
                        selectedDac = item
                        UsbDirectPlayer.setDevice(context.applicationContext, item)
                        usbCaps = ""
                        usbMsg = ""
                    }
                )
            }
            if (dac != null && !runCatching { UsbDac.hasPermission(context.applicationContext, dac) }.getOrDefault(false)) {
                OutlinedButton(
                    onClick = {
                        UsbDac.requestPermission(context.applicationContext, dac) { granted ->
                            usbMsg = if (granted) "已获得 USB 权限" else "USB 权限被拒绝"
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Stroke),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                ) { Text("授权 USB DAC") }
            }
            androidx.compose.material3.TextButton(onClick = {
                runCatching {
                    context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", context.packageName, null)))
                }.onFailure { usbMsg="请在系统应用设置中查看后台耗电管理" }
            }) { Text("熄屏中断？检查系统后台耗电管理") }
            if (Build.MANUFACTURER.equals("OPPO",true)) {
                Text("若直连播放在熄屏后暂停，可在应用详情的耗电管理中选择「完全允许后台行为」。这会增加耗电。",
                    style=MaterialTheme.typography.bodySmall,color=TextSecondary)
            }
        }
        if (usbMsg.isNotBlank()) {
            Text(
                usbMsg,
                style = MaterialTheme.typography.labelSmall,
                color = if (usbMsg.contains("失败") || usbMsg.contains("拒绝")) Danger else TextSecondary,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        val currentDeviceLabel = if (outputState.usbDeviceId == -1) {
            "默认路由"
        } else {
            mainDevices.firstOrNull { it.id == outputState.usbDeviceId }?.let {
                it.productName.toString().ifBlank { "音频设备" } + " · " + outDeviceType(it.type)
            } ?: outputState.usbDeviceName.ifBlank { "默认路由" }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 18.dp, bottom = if (systemOpen) 6.dp else 0.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable { systemOpen = !systemOpen }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "系统输出设备",
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    if (systemOpen) "系统混音模式使用；点击选择" else "当前：$currentDeviceLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }
            Text(
                if (systemOpen) "收起" else "展开",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = TextTertiary,
                modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = if (systemOpen) 180f else 0f }
            )
        }
        if (systemOpen) {
            OutChoiceCard(
                icon = Icons.Rounded.Speaker,
                iconTint = TextSecondary,
                title = "默认路由（跟随系统）",
                subtitle = "不指定设备；由系统决定",
                selected = outputState.usbDeviceId == -1,
                onClick = {
                    outSendAction(controller, PlaybackService.ACTION_SET_DEVICE) {
                        putInt(PlaybackService.EXTRA_DEVICE_ID, -1)
                        putString(PlaybackService.EXTRA_DEVICE_NAME, "默认路由")
                    }
                }
            )
            mainDevices.forEach { d ->
                val selected = outputState.usbDeviceId == d.id
                OutChoiceCard(
                    icon = Icons.Rounded.Speaker,
                    iconTint = if (selected) Amber else TextSecondary,
                    title = d.productName.toString().ifBlank { "音频设备" } + " · " + outDeviceType(d.type),
                    subtitle = if (selected) "当前使用" else "点击选择",
                    selected = selected,
                    onClick = {
                        outSendAction(controller, PlaybackService.ACTION_SET_DEVICE) {
                            putInt(PlaybackService.EXTRA_DEVICE_ID, d.id)
                            putString(PlaybackService.EXTRA_DEVICE_NAME, d.productName.toString().ifBlank { outDeviceType(d.type) })
                        }
                    }
                )
            }
        }

        OutSectionTitle("设备信息")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Surface1.copy(alpha = 0.75f))
                .clickable { deviceInfoOpen = !deviceInfoOpen }
                .animateContentSize()
                .padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Teal.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = Teal, modifier = Modifier.size(17.dp))
                }
                Spacer(Modifier.width(9.dp))
                Text("本机与音频能力", style = MaterialTheme.typography.titleSmall, color = TextPrimary, modifier = Modifier.weight(1f))
                Text(if (deviceInfoOpen) "收起" else "展开", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = TextTertiary,
                    modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = if (deviceInfoOpen) 180f else 0f }
                )
            }
            if (!deviceInfoOpen) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            } else {
                Spacer(Modifier.height(10.dp))
                deviceInfoLines.forEach { (label, value) ->
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(label, style = MaterialTheme.typography.labelSmall, color = TextTertiary, modifier = Modifier.width(62.dp))
                        Text(
                            value,
                            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 16.sp),
                            color = TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        OutSectionTitle("高级与诊断", "探针、底层参数与完整证据；日常无需展开")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Surface1.copy(alpha = 0.6f))
                .clickable { advancedOpen = !advancedOpen }
                .animateContentSize()
                .padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Settings, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("高级与诊断", style = MaterialTheme.typography.titleSmall, color = TextPrimary, modifier = Modifier.weight(1f))
                Text(if (advancedOpen) "收起" else "展开", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = TextTertiary,
                    modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = if (advancedOpen) 180f else 0f }
                )
            }
            if (advancedOpen) {
                Spacer(Modifier.height(10.dp))
                Text("以下为排障与验证用途，不影响日常播放。", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
                Spacer(Modifier.height(8.dp))
                OutChoiceCard(
                    icon = Icons.Rounded.Bolt,
                    iconTint = TextSecondary,
                    title = "AAudio 独占请求（实验）",
                    subtitle = "当前仅支持单/双声道 16 位原始 PCM；未做物理位精确验证，不符即暂停",
                    selected = outputState.mode == OutputMode.EXCLUSIVE,
                    onClick = {
                        outSendAction(controller, PlaybackService.ACTION_SET_MODE) {
                            putString(PlaybackService.EXTRA_MODE, OutputMode.EXCLUSIVE.key)
                        }
                    }
                )
                Text("AAudio 探测", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                if (!OboeNative.available) {
                    Text(
                        "原生独占引擎加载失败：${OboeNative.loadError}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Danger,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }
                FilledTonalButton(
                    onClick = {
                        outSendAction(controller, PlaybackService.ACTION_TEST_EXCLUSIVE) {
                            putInt(PlaybackService.EXTRA_DEVICE_ID, outputState.usbDeviceId)
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
                ) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("探测所选设备的独占能力")
                }
                OutlinedButton(
                    onClick = {
                        probeScope.launch {
                            directBusy = true
                            directMsg = "正在通过 AudioTrack 播放 96kHz/24bit 测试音（约 8 秒）…"
                            directMsg = withContext(Dispatchers.IO) { DirectPcmProbe.playTone() }
                            directBusy = false
                        }
                    },
                    enabled = !directBusy && !usbState.enabled && !usbState.active,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Stroke),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                ) { Text(if (directBusy) "AudioTrack 测试中…" else "AudioTrack 直通探测（96kHz/24bit · 8s）") }
                if (directMsg.isNotBlank()) {
                    Text(
                        "AudioTrack 探测：$directMsg",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                val allShared = outputState.attempts.isNotEmpty() &&
                    outputState.attempts.all { it.actualSharingMode == 1 }
                if (allShared) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Danger.copy(alpha = 0.10f),
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("系统策略限制：独占请求被降级为 SHARED", style = MaterialTheme.typography.labelLarge, color = Danger)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "当前系统只授予共享流。请检查其他应用占用情况，或手动选择其他输出。",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
                if (outputState.attempts.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Surface1.copy(alpha = 0.85f),
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("回读结果（真实 AAudio 参数）", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                            Spacer(Modifier.height(8.dp))
                            outputState.attempts.forEach { attempt ->
                                OutAttemptRow(attempt)
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text("DAC 探针", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                if (dac == null) {
                    Text(
                        "未检测到 USB DAC。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val target = dac
                                UsbDirectPlayer.setDevice(context.applicationContext, target)
                                val mode = UsbDirectPlayer.dsdMode(context)
                                usbBusy = true
                                usbMsg = "等待 USB 权限弹窗…"
                                UsbDac.requestPermission(context.applicationContext, target) { granted ->
                                    probeScope.launch {
                                        fun stillSelected() = UsbDirectPlayer.selectedDeviceName() == target.deviceName &&
                                            UsbDirectPlayer.dsdMode(context) == mode && !UsbDirectStore.snapshot().active
                                        try {
                                            if (!granted) usbMsg = "USB 权限被拒绝"
                                            else if (stillSelected()) {
                                                usbMsg = "正在读取 DAC 能力…"
                                                val result = withContext(Dispatchers.IO) {
                                                    UsbDacManager.probe(context.applicationContext, target, protectedNegotiation = protectedOpen)
                                                }
                                                if (stillSelected()) {
                                                    usbCaps = result
                                                    usbMsg = "探测完成"
                                                } else usbMsg = ""
                                            } else usbMsg = ""
                                        } finally { usbBusy = false }
                                    }
                                }
                            },
                            enabled = !usbBusy && !usbState.active,
                            modifier = Modifier.weight(1f)
                        ) { Text(if (protectedOpen) "授权并协商（硬件保护）" else "授权并仅读取描述符") }
                        OutlinedButton(
                            onClick = {
                                val target = dac
                                UsbDac.requestPermission(context.applicationContext, target) { granted ->
                                    if (!granted) {
                                        usbMsg = "USB 权限被拒绝"
                                    } else {
                                        probeScope.launch {
                                            usbBusy = true
                                            usbMsg = "正在通过 UAC 直连播放 48kHz/16bit 测试音（约 4 秒）…"
                                            usbMsg = withContext(Dispatchers.IO) {
                                                UsbDacManager.playTone(context.applicationContext, target)
                                            }
                                            usbBusy = false
                                        }
                                    }
                                }
                            },
                            enabled = protectedOpen && !usbBusy && !usbState.enabled && !usbState.active,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, Amber.copy(alpha = 0.4f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Amber),
                            modifier = Modifier.weight(1f)
                        ) { Text("UAC 48k/16 测试音") }
                    }
                    OutlinedButton(
                        onClick = {
                            val target = dac
                            UsbDac.requestPermission(context.applicationContext, target) { granted ->
                                if (!granted) {
                                    usbMsg = "USB 权限被拒绝"
                                } else {
                                    probeScope.launch {
                                        usbBusy = true
                                        usbMsg = "正在通过 UAC 直连播放 96kHz/24bit 测试音（约 4 秒）…"
                                        usbMsg = withContext(Dispatchers.IO) {
                                            UsbDacManager.playTone(
                                                context.applicationContext,
                                                target,
                                                sampleRate = 96000,
                                                bits = 24
                                            )
                                        }
                                        usbBusy = false
                                    }
                                }
                            }
                        },
                        enabled = protectedOpen && !usbBusy && !usbState.enabled && !usbState.active,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Teal.copy(alpha = 0.4f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Teal),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    ) { Text("UAC 96k/24 测试音（约 4 秒）") }
                }
                if (usbMsg.isNotBlank()) {
                    Text(
                        usbMsg,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (usbMsg.contains("失败") || usbMsg.contains("拒绝")) Danger else TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (usbCaps.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Surface2.copy(alpha = 0.8f),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("DAC 能力回读", style = MaterialTheme.typography.labelMedium, color = Teal)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                usbCaps,
                                style = MaterialTheme.typography.labelSmall,
                                color = TextPrimary,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onOpenDiagnostics,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Stroke),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("打开完整诊断报告") }
                Spacer(Modifier.height(8.dp))
                Text(
                    "说明：AAudio EXCLUSIVE 仅表示独占流打开并回读参数，不等于逐位 bit-perfect；系统混音的硬件采样率由 Android 协商。USB 直连的流状态 Verified 来自 usbdac 驱动回读，CRC 为写入 usbdac 队列的 PCM 校验，未做外部环回前不宣称整机 bit-perfect。",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "底层引擎：$usbdacVersion · dr_flac",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextTertiary,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
