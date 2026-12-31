package dev.localaudio.player.audio

import android.content.Context
import dev.usbdac.DacCapabilities
import dev.usbdac.DacSession
import dev.usbdac.DacState
import dev.usbdac.DacVolume
import dev.usbdac.PcmOutput
import dev.usbdac.StreamFormat
import dev.usbdac.StreamRequest
import dev.usbdac.UsbDac
import dev.usbdac.UsbHostHandBack
import java.io.Closeable
import kotlinx.coroutines.flow.StateFlow

/** The writer owns one session. Only the Android implementation can claim a USB interface. */
internal interface DirectSession : Closeable {
    val state: StateFlow<DacState>
    val detached: Boolean get() = state.value == DacState.LOST
    val volume: DacVolume?
    val capabilities: DacCapabilities
    fun negotiate(request: StreamRequest): StreamFormat
    fun nativeDsd(rate: Int, channels: Int, k17: Boolean): StreamFormat
    fun openStream(format: StreamFormat): PcmOutput
}

internal class DirectDevice(
    val deviceName: String,
    val identity: String,
    val productName: String,
    val hasPermission: () -> Boolean,
    val connect: (DsdOutputMode) -> DirectSession
)

/** Android calls at selection time, separate from the worker-owned session. */
internal interface DirectHost {
    fun find(context: Context, name: String): DirectDevice?
    fun startService(context: Context)
}

internal object AndroidDirectHost : DirectHost {
    override fun find(context: Context, name: String): DirectDevice? {
        val dac = UsbDacManager.listDacs(context).firstOrNull { it.deviceName == name } ?: return null
        return DirectDevice(dac.deviceName, "${dac.vendorId}_${dac.productId}", dac.productName,
            { UsbDac.hasPermission(context, dac) },
            { mode -> UsbSession(UsbDacManager.openProtected(context, dac, mode)) })
    }

    override fun startService(context: Context) = dev.localaudio.player.playback.DirectService.start(context)
}

private class UsbSession(private val dac: DacSession) : DirectSession {
    override val state get() = dac.state
    override val detached get() = super.detached || dac.usbHandBack.value is UsbHostHandBack.Detached
    // A retained claim cannot skip the pre-play cap if the feature unit disappears.
    override val volume get() = checkNotNull(dac.volume?.takeIf { it.available }) {
        "DAC 硬件音量回读已不可用，拒绝开流"
    }
    override val capabilities get() = dac.capabilities
    override fun negotiate(request: StreamRequest) = dac.negotiate(request)
    override fun nativeDsd(rate: Int, channels: Int, k17: Boolean) =
        if (k17) UsbDacManager.negotiateK17(dac, rate, channels)
        else UsbDacManager.negotiateNative(dac, rate, channels)
    override fun openStream(format: StreamFormat) = dac.openStream(format)
    override fun close() = dac.close()
}
