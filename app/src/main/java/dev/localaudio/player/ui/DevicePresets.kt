package dev.localaudio.player.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.localaudio.player.audio.DspPreset
import dev.localaudio.player.audio.DspStore
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.data.HeadphoneLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val mediaAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

internal fun outputRoute(context: Context, direct: Boolean = false): OutputRoute = try {
    resolveOutput(context, direct)
} catch (_: RuntimeException) {
    // Routing and USB state can disappear during enumeration.
    OutputRoute.Unknown
}

private fun resolveOutput(context: Context, direct: Boolean): OutputRoute {
    val audio = context.getSystemService(AudioManager::class.java)
    val usb = context.getSystemService(UsbManager::class.java)
    val dacs by lazy {
        usb.deviceList.values.filter { d -> (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == 1 } }
    }
    fun dacRoute(d: UsbDevice): OutputRoute {
        val serial = if (usb.hasPermission(d)) runCatching { d.serialNumber }.getOrNull() else null
        if (serial.isNullOrBlank() && dacs.count { it.vendorId == d.vendorId && it.productId == d.productId } > 1)
            return OutputRoute.Unknown
        return usbRoute(d.vendorId, d.productId, serial)
    }
    // Enabling direct mode is not selecting/authorising a particular attached DAC.
    if (direct) return selectedDirectOutput(UsbDirectPlayer.selectedDeviceName(), dacs,
        { it.deviceName }, { usb.hasPermission(it) }, ::dacRoute)

    fun routeOf(d: AudioDeviceInfo): OutputRoute = when (d.type) {
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_HEADSET -> {
            // USB addresses are not necessarily UsbDevice.deviceName on every Android build.
            val device = dacs.singleOrNull { it.deviceName == d.address } ?: dacs.singleOrNull()
            device?.let(::dacRoute) ?: OutputRoute.Unknown
        }
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID -> {
            val address = d.address.orEmpty().takeUnless { it.isBlank() || it == "02:00:00:00:00:00" || it == "00:00:00:00:00:00" }
            val name = d.productName?.toString().orEmpty()
            if (address != null) routeKey("蓝牙", address) else
                routeKey("蓝牙", name).copy(scopeLabel = if (name.isBlank()) "同类输出" else "同名设备")
        }
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_AUX_LINE -> routeKey("有线", d.address.orEmpty()).copy(scopeLabel = "同一接口")
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> routeKey("扬声器", "")
        else -> OutputRoute.Unknown
    }
    val active = runCatching { audio.getAudioDevicesForAttributes(mediaAttributes) }.getOrNull().orEmpty()
    if (active.isNotEmpty()) return chooseOutput(active.map(::routeOf), emptyList())
    // Query only the device types for the conservative speaker-only fallback.
    val available = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filterNot { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
        .map { if (it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE)
            routeKey("扬声器", "") else OutputRoute.Unknown }
    return chooseOutput(emptyList(), available)
}

internal fun outputGroup(context: Context) = outputRoute(context).group

private fun currentOutput(context: Context) = outputRoute(context, UsbDirectStore.snapshot().enabled)
private val LocalRoute = staticCompositionLocalOf { OutputRoute.Unknown }
private val LocalBinding = compositionLocalOf { RouteBinding(null, false) }

private fun SharedPreferences.binding(route: OutputRoute) = route.readBinding(
    value = { getString(it, null) },
    mute = { key -> if (contains("mute:$key")) getBoolean("mute:$key", false) else null }
)

@Composable
internal fun WithOutputRoute(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { context.getSharedPreferences("route_eq", Context.MODE_PRIVATE) }
    var route by remember(context) { mutableStateOf(OutputRoute.Unknown) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val visible = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val events = remember(context) { Channel<Unit>(Channel.CONFLATED) }
    LaunchedEffect(context, visible) {
        if (!visible) return@LaunchedEffect
        while (isActive) {
            route = withContext(Dispatchers.IO) { currentOutput(context) }
            // The public topology callback does not report every switch between
            // already-connected outputs. Check that case only while the UI is visible.
            if (withTimeoutOrNull(2500L) { events.receive() } != null) delay(150L)
        }
    }
    LaunchedEffect(context, visible) {
        if (visible) UsbDirectStore.state.map { it.enabled to it.dacName }.distinctUntilChanged()
            .collect { events.trySend(Unit) }
    }
    DisposableEffect(context, visible) {
        if (!visible) return@DisposableEffect onDispose { }
        val audio = context.getSystemService(AudioManager::class.java)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) { events.trySend(Unit) }
            override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) { events.trySend(Unit) }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { events.trySend(Unit) }
        }
        val watchingAudio = runCatching { audio.registerAudioDeviceCallback(callback, Handler(context.mainLooper)) }.isSuccess
        val watchingUsb = runCatching {
            context.registerReceiver(receiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }, Context.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        onDispose {
            if (watchingAudio) audio.unregisterAudioDeviceCallback(callback)
            if (watchingUsb) context.unregisterReceiver(receiver)
        }
    }
    var binding by remember(prefs, route) { mutableStateOf(prefs.binding(route)) }
    DisposableEffect(prefs, route) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> binding = prefs.binding(route) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        binding = prefs.binding(route)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    CompositionLocalProvider(LocalRoute provides route, LocalBinding provides binding, content = content)
}

@Composable internal fun rememberOutputRoute() = LocalRoute.current
@Composable internal fun rememberOutputGroup() = LocalRoute.current.group

@Composable
internal fun BindPreset(id: String) {
    val context = LocalContext.current
    val settings = context.getSharedPreferences("route_eq", Context.MODE_PRIVATE)
    val route = LocalRoute.current
    val binding = LocalBinding.current
    val bound = samePreset(binding.id, id)
    TextButton(enabled = route.isKnown, onClick = {
        if (currentOutput(context) == route && settings.binding(route) == binding) {
            settings.edit().putString(route.key, if (bound) "" else id).putBoolean("mute:${route.key}", false).apply()
        }
    }) {
        val scope = if (route.scopeLabel.isEmpty()) "" else "（${route.scopeLabel}）"
        Text(if (!route.isKnown) "待确认输出设备" else if (bound) "解绑 ${route.group}$scope" else "绑定 ${route.group}$scope")
    }
}

@Composable
internal fun DeviceSuggestion() {
    val context = LocalContext.current
    val route = LocalRoute.current
    val binding = LocalBinding.current
    val settings = context.getSharedPreferences("route_eq", Context.MODE_PRIVATE)
    var suggestion by remember(route) { mutableStateOf<Pair<String, DspPreset>?>(null) }
    LaunchedEffect(route) {
        if (!route.isKnown) return@LaunchedEffect
        val initial = settings.binding(route)
        val id = initial.id ?: return@LaunchedEffect
        if (initial.muted) return@LaunchedEffect
        delay(550L)
        val state = DspStore.state.value
        if (state.enabled && samePreset(state.presetId, id)) return@LaunchedEffect
        val found = withContext(Dispatchers.IO) {
            try { HeadphoneLibrary.find(context, id) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: java.io.IOException) { null }
            catch (_: RuntimeException) { null }
        }
        if (found != null && samePreset(id, found.id) && settings.binding(route) == initial)
            suggestion = id to found
    }
    suggestion?.let { (requested, preset) ->
        if (binding.muted || binding.id != requested) {
            LaunchedEffect(binding) { suggestion = null }
            return@let
        }
        fun stillValid() = mayUseSuggestion(route, currentOutput(context), requested, settings.binding(route))
        AlertDialog(onDismissRequest = { suggestion = null }, title = { Text("检测到 ${route.group}") },
            text = { Text("应用 ${preset.name} 并开启 PCM DSP？这会改变 PCM 样本，Native DSD 和 DoP 始终旁路。") },
            confirmButton = { TextButton(onClick = {
                if (stillValid()) DspStore.applyPreset(preset)
                suggestion = null
            }) { Text("应用") } },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        if (stillValid()) settings.edit().putBoolean("mute:${route.key}", true).apply()
                        suggestion = null
                    }) { Text("不再提示" + route.scopeLabel.ifEmpty { "该设备" }) }
                    TextButton(onClick = { suggestion = null }) { Text("稍后") }
                }
            })
    }
}
