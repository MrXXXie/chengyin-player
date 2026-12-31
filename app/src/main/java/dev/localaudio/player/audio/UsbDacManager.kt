package dev.localaudio.player.audio

import android.content.Context
import dev.usbdac.AltFormat
import dev.usbdac.DacSession
import dev.usbdac.UacVersion
import dev.usbdac.DacConfig
import dev.usbdac.DacDeviceInfo
import dev.usbdac.DacQuirk
import dev.usbdac.QuirkOverride
import dev.usbdac.QuirkPolicy
import dev.usbdac.StreamFormat
import dev.usbdac.StreamEncoding
import dev.usbdac.StreamRequest
import dev.usbdac.UsbDac
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Thin wrapper over the usbdac SDK (GPL-3.0, dev.usbdac:usbdac:0.2.6) for direct
 * USB Audio Class playback that bypasses AudioFlinger/AAudio entirely.
 * All functions here block; call them from an IO thread.
 */
object UsbDacManager {
    private val protectedSessions = AttachedConsent()
    internal val protectionState get() = protectedSessions.state
    private fun key(dac: DacDeviceInfo) = "${dac.deviceName}/${dac.vendorId}/${dac.productId}"
    internal fun protectedAllowed(dac: DacDeviceInfo) = protectedSessions.allows(key(dac))
    internal fun consentTicket(dac: DacDeviceInfo) = protectedSessions.ticket(key(dac))
    internal fun grantProtected(context: Context, dac: DacDeviceInfo, ticket: AttachedConsent.Ticket): Boolean {
        if (ticket.key != key(dac) || listDacs(context).none { key(it) == ticket.key }) return false
        return protectedSessions.grant(ticket)
    }
    internal fun revokeProtected() = protectedSessions.revokeAll()
    internal fun revokeOnDetach(d: android.hardware.usb.UsbDevice) =
        protectedSessions.revoke("${d.deviceName}/${d.vendorId}/${d.productId}")

    // The bundled SDK may write hardware controls even with startupVolume=Keep (multiple units).
    // All SDK opens use this gate, including silent negotiation and synthetic test tones.
    internal class ProtectedSession(
        val session: DacSession,
        private val grant: AttachedConsent.Grant
    ) : java.io.Closeable {
        val authorized: Boolean get() = protectedSessions.allows(grant)
        fun revokeIfLost() { protectedSessions.revoke(grant) }
        fun onFailure(error: Throwable) {
            if (error is dev.usbdac.DacException && error.code == dev.usbdac.DacErrorCode.DEVICE_LOST) revokeIfLost()
        }
        override fun close() {
            try { session.close() }
            catch (e: Throwable) { onFailure(e); throw e }
            finally {
                if (session.state.value == dev.usbdac.DacState.LOST ||
                    session.usbHandBack.value is dev.usbdac.UsbHostHandBack.Detached) revokeIfLost()
            }
        }
    }

    internal fun openProtected(context: Context, dac: DacDeviceInfo, mode: DsdOutputMode): ProtectedSession {
        val attachment = key(dac)
        return protectedSessions.open(attachment) { grant ->
            if (listDacs(context).none { key(it) == attachment }) {
                protectedSessions.revoke(grant)
                error("DAC 已断开，请重新确认本次连接")
            }
            val config = config(dac, mode)
            check(protectedSessions.allows(grant)) { "本次连接授权已失效，已拒绝打开驱动" }
            val session = try { UsbDac.open(context, dac, config) }
            catch (e: Throwable) {
                if (e is dev.usbdac.DacException && e.code == dev.usbdac.DacErrorCode.DEVICE_LOST)
                    protectedSessions.revoke(grant)
                throw e
            }
            val claim = ProtectedSession(session, grant)
            try {
                val volume = session.volume
                check(volume != null && volume.available) { "无法确认 DAC 的硬件音量保护，已拒绝开流" }
                check(DirectControl.confirmVolume({ volume.refresh().db }, { volume.setDb(it) },
                    { !claim.authorized })) { "本次连接已失效，已拒绝开流" }
                claim
            } catch (e: Throwable) {
                claim.onFailure(e)
                try { claim.close() } catch (close: Exception) { e.addSuppressed(close) }
                throw e
            }
        }
    }
    internal const val START_THRESHOLD_MS = 120
    internal fun isK17(dac: DacDeviceInfo) = dac.vendorId == 0x2972 && dac.productId == 0x0107 &&
        dac.productName.trim().equals("FIIO K17", ignoreCase = true) && dac.device.version == "1.05"

    /** Explicit opt-in only. The driver's source-backed policy must still find a unique
     * UAC2 RAW_DATA alternate. Never substitute a 32-bit PCM alternate for DSD. */
    private fun config(dac: DacDeviceInfo, mode: DsdOutputMode): DacConfig {
        val k17 = mode == DsdOutputMode.K17_RAW
        if (k17) check(isK17(dac)) { "K17 兼容配置与当前 USB 设备不符" }
        // Preserve the SDK's adaptive USB bus queue. Absorb scheduling and storage
        // stalls in the bounded host ring, without modifying any payload samples.
        return DacConfig(
            requireHardwareVolume = true,
            startupVolume = dev.usbdac.StartupVolume.Attenuate(-40.0),
            handBack = dev.usbdac.HandBack.RESTORE_ORIGINAL,
            bufferTargetMs = 350, bufferCapacityMs = 700, startThresholdMs = START_THRESHOLD_MS,
            requireVerifiedRate = true, allowUnsynchronizedAsync = false,
            quirkPolicy = if (mode.experimental) QuirkPolicy.SOURCE_BACKED else QuirkPolicy.VERIFIED_ONLY,
            quirks = if (k17) listOf(QuirkOverride(vendorId = dac.vendorId, productId = dac.productId,
                quirks = listOf(DacQuirk.RawDsd32Be))) else emptyList()
        )
    }

    internal fun negotiateNative(s: DacSession, dsdRate: Int, ch: Int): StreamFormat {
        val caps = s.capabilities
        check(caps.supportsNativeDsd) { "设备未报告 Native DSD 支持（nativeDsd=false）" }
        val advertised = caps.nativeDsdBitRates
        if (advertised.isNotEmpty() && dsdRate !in advertised) {
            throw IllegalStateException("设备支持的 Native DSD 规格 [${advertised.joinToString(",")}Hz] 不含 ${dsdRate}Hz")
        }
        val request = StreamRequest.dsdNative(dsdRate, ch)
        val fmt = s.negotiate(request)
        if (fmt.encoding != StreamEncoding.DSD_NATIVE) {
            throw IllegalStateException("设备未协商为 Native DSD（${fmt.encoding}）")
        }
        if (fmt.dsdBitRate != dsdRate) {
            throw IllegalStateException("Native DSD 原始速率不匹配：要求 ${dsdRate}Hz，协商 ${fmt.dsdBitRate ?: "未知"}Hz")
        }
        if (fmt.rateDiffersFromRequest) {
            throw IllegalStateException("Native DSD 协商发生降级（${fmt.sampleRate}Hz）")
        }
        if (fmt.channels != ch) {
            throw IllegalStateException("Native DSD 声道不匹配：${fmt.channels}ch（源 ${ch}ch）")
        }
        if (fmt.subslotBytes !in setOf(1, 2, 4, 8)) {
            throw IllegalStateException("Native DSD 子槽异常：${fmt.subslotBytes}B")
        }
        if (fmt.validBits != 1) {
            throw IllegalStateException("Native DSD validBits 异常：${fmt.validBits}")
        }
        check(fmt.bytesPerFrame == ch * fmt.subslotBytes &&
            fmt.sampleRate.toLong() * fmt.subslotBytes * 8L == dsdRate.toLong() &&
            fmt.counterRateHz.toLong() * 8L == dsdRate.toLong()) { "Native DSD 帧宽或时钟异常" }
        check(caps.altSettings.any {
            it.format == AltFormat.DSD && it.interfaceNumber == fmt.interfaceNumber &&
                it.altSetting == fmt.altSetting && it.endpointAddress == fmt.endpointAddress &&
                it.endpointAddress in 1..15 && it.channels == ch && it.subslotBytes == fmt.subslotBytes
        }) { "Native DSD 协商与设备端点不一致" }
        return fmt
    }

    /** Probe and playback must pass the same checks before a stream may be opened. */
    internal fun negotiateK17(session: DacSession, rate: Int, channels: Int): dev.usbdac.StreamFormat {
        val caps = session.capabilities
        check(channels == 2 && caps.uacVersion == UacVersion.V2 && caps.supportsNativeDsd) {
            "K17 驱动未确认双声道 UAC2 Native DSD 端点"
        }
        check(caps.nativeDsdBitRates.isEmpty() || rate in caps.nativeDsdBitRates) {
            "K17 未声明支持 ${rate} Hz Native DSD"
        }
        val raw = caps.altSettings.filter { it.format == AltFormat.DSD }
            .distinctBy { Triple(it.interfaceNumber, it.altSetting, it.endpointAddress) }
            .singleOrNull() ?: error("K17 未找到唯一可用的 RAW 端点")
        check(raw.uacVersion == UacVersion.V2 && raw.channels == 2 && raw.subslotBytes == 4 &&
            raw.pacing != null && raw.endpointAddress in 1..15) { "K17 RAW 端点或时钟信息不完整" }
        val fmt = session.negotiate(StreamRequest.dsdNative(rate, channels))
        check(fmt.interfaceNumber == raw.interfaceNumber && fmt.altSetting == raw.altSetting &&
            fmt.endpointAddress == raw.endpointAddress && fmt.counterRateHz.toLong() * 8L == rate.toLong()) {
            "K17 Native DSD 端点或计数时钟不匹配"
        }
        check(fmt.encoding == dev.usbdac.StreamEncoding.DSD_NATIVE && fmt.dsdBitRate == rate &&
            !fmt.rateDiffersFromRequest && fmt.channels == 2 && fmt.subslotBytes == 4 &&
            fmt.validBits == 1 && fmt.bytesPerFrame == 8 && fmt.sampleRate.toLong() * 32L == rate.toLong()) {
            "K17 未确认双声道 Native DSD U32 线格式，已拒绝开流"
        }
        return fmt
    }

    fun listDacs(context: Context): List<DacDeviceInfo> = try {
        UsbDac.attachedDacs(context)
    } catch (_: Throwable) {
        emptyList()
    }

    /** Raw UAC2 configuration descriptor summary for the diagnostic probe:
     * per-alternate AS_GENERAL bmFormats, FORMAT_TYPE subslot/bits, endpoints and CS endpoints. */
    fun rawDescriptorSummary(context: Context, dac: DacDeviceInfo): String {
        return try {
            val manager = context.getSystemService(Context.USB_SERVICE) as android.hardware.usb.UsbManager
            val device = manager.deviceList.values.firstOrNull { it.deviceName == dac.deviceName }
                ?: return "未找到 USB 设备节点"
            val conn = manager.openDevice(device) ?: return "无法打开 USB 设备（权限或占用）"
            try {
                val buf = ByteArray(4096)
                val n = conn.controlTransfer(0x80, 0x06, 0x0200, 0, buf, buf.size, 2000)
                if (n <= 0) return "读取配置描述符失败（$n）"
                fun u16(at: Int) = (buf[at].toInt() and 255) or ((buf[at + 1].toInt() and 255) shl 8)
                fun u32(at: Int) = (buf[at].toInt() and 255) or ((buf[at + 1].toInt() and 255) shl 8) or
                    ((buf[at + 2].toInt() and 255) shl 16) or ((buf[at + 3].toInt() and 255) shl 24)
                val out = StringBuilder()
                var p = 0
                while (p + 2 <= n) {
                    val len = buf[p].toInt() and 255
                    val type = buf[p + 1].toInt() and 255
                    if (len < 2 || p + len > n) break
                    when (type) {
                        4 -> if (len >= 9) out.append("\nIF").append(buf[p + 2].toInt() and 255)
                            .append(" Alt").append(buf[p + 3].toInt() and 255)
                            .append(" eps=").append(buf[p + 4].toInt() and 255)
                            .append(" class=").append(buf[p + 5].toInt() and 255)
                            .append('/').append(buf[p + 6].toInt() and 255)
                            .append('/').append(buf[p + 7].toInt() and 255)
                        0x24 -> if (len >= 3) when (buf[p + 2].toInt() and 255) {
                            0x01 -> if (len >= 10) out.append(" AS_GENERAL fmtType=")
                                .append(buf[p + 5].toInt() and 255)
                                .append(" bmFormats=0x").append(Integer.toHexString(u32(p + 6)))
                            0x02 -> if (len >= 6) out.append(" FORMAT_TYPE=")
                                .append(buf[p + 3].toInt() and 255)
                                .append(" subslot=").append(buf[p + 4].toInt() and 255)
                                .append(" bits=").append(buf[p + 5].toInt() and 255)
                        }
                        5 -> if (len >= 7) out.append(" ep=0x").append(Integer.toHexString(buf[p + 2].toInt() and 255))
                            .append(" attr=0x").append(Integer.toHexString(buf[p + 3].toInt() and 255))
                            .append(" mps=").append(u16(p + 4))
                            .append(" interval=").append(buf[p + 6].toInt() and 255)
                        0x25 -> if (len >= 4) out.append(" CS_EP attr=0x")
                            .append(Integer.toHexString(buf[p + 2].toInt() and 255))
                            .append(" ctrl=0x").append(Integer.toHexString(buf[p + 3].toInt() and 255))
                    }
                    p += len
                }
                out.toString().trim()
            } finally {
                conn.close()
            }
        } catch (t: Throwable) {
            "描述符读取失败：${t.javaClass.simpleName}: ${t.message}"
        }
    }

    fun probe(context: Context, dac: DacDeviceInfo, protectedNegotiation: Boolean = false): String {
        if (!UsbDac.hasPermission(context, dac)) {
            return "尚未授予 USB 权限：请先点“授权并探测”"
        }
        if (UsbDirectStore.snapshot().active) return "直连占用中，未进行探测"
        val raw = rawDescriptorSummary(context, dac)
        if (!protectedNegotiation) return "只读描述符 · 未调用驱动 open，未协商或开流。\n$raw"
        return try {
            val mode = UsbDirectPlayer.dsdMode(context)
            val claim = openProtected(context, dac, mode)
            val session = claim.session
            try {
                val c = session.capabilities
                buildString {
                    append("UAC=${c.uacVersion} link=${c.linkSpeed} ")
                    append("PCM bits=[${c.pcmBitDepths.joinToString(",")}] ")
                    append("channels=[${c.channelCounts.joinToString(",")}] ")
                    append("rates=[${c.pcmSampleRates.take(16).joinToString(",")}] ")
                    append("altSettings=${c.altSettings.size} ")
                    append("hardwareVolume=${c.hasHardwareVolume} ")
                    append("nativeDsd=${c.supportsNativeDsd} dop=${c.supportsDop}")
                    if (mode != DsdOutputMode.DOP) {
                        append("\nNative DSD · ").append(mode.label).append(" · 仅协商，未开流")
                        if (!c.supportsNativeDsd) append("\n驱动未确认 Native 端点")
                        else for (multiple in listOf(64, 128, 256, 512)) {
                            val rate = 44100 * multiple
                            append("\nDSD").append(multiple).append(" · ")
                            try {
                                val fmt = if (mode == DsdOutputMode.K17_RAW) negotiateK17(session, rate, 2)
                                    else negotiateNative(session, rate, 2)
                                append("协商通过 · ${fmt.sampleRate} Hz · IF ${fmt.interfaceNumber}/Alt ${fmt.altSetting}")
                            } catch (e: Exception) {
                                claim.onFailure(e)
                                append("未通过 · ").append(e.message.orEmpty().take(100))
                                if (!claim.authorized) break
                            }
                        }
                    }
                    append("\nRAW · ").append(raw)
                }
            } catch (e: Throwable) {
                claim.onFailure(e)
                throw e
            } finally {
                claim.close()
            }
        } catch (t: Throwable) {
            "DAC 打开失败：${t.javaClass.simpleName}: ${t.message}"
        }
    }

    fun playTone(
        context: Context,
        dac: DacDeviceInfo,
        sampleRate: Int = 48000,
        channels: Int = 2,
        bits: Int = 16,
        seconds: Int = 4
    ): String {
        if (!UsbDac.hasPermission(context, dac)) {
            return "尚未授予 USB 权限：请先点“授权并探测”"
        }
        if (UsbDirectStore.snapshot().let { it.active || it.enabled }) return "请先退出 USB 直连播放模式，再进行独立测试音检查"
        var claim: ProtectedSession? = null
        return try {
            val activeClaim = openProtected(context, dac, DsdOutputMode.AUTO)
            claim = activeClaim
            val session = activeClaim.session
            val request = StreamRequest.pcm(sampleRate, channels, bits)
            val format = session.negotiate(request)
            if (format.rateDiffersFromRequest) {
                return "DAC 不支持 ${sampleRate}Hz（协商结果 ${format.sampleRate}Hz），已拒绝重采样，不播放"
            }
            check(activeClaim.authorized) { "当前 DAC 连接授权已失效" }
            val stream = session.openStream(format)
            val ch = format.channels
            val subslot = format.subslotBytes
            val validBits = format.validBits
            val frameBytes = ch * subslot
            val chunkFrames = min(format.sampleRate / 100, 4800) // ~10 ms
            val chunk = ByteBuffer.allocateDirect(chunkFrames * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
            val fullScale = (1L shl (validBits - 1)) - 1
            val shift = subslot * 8 - validBits
            val totalFrames = format.sampleRate.toLong() * seconds
            var framesRendered = 0L
            val startNs = System.nanoTime()
            while (framesRendered < totalFrames) {
                chunk.clear()
                val n = min(chunkFrames.toLong(), totalFrames - framesRendered).toInt()
                for (i in 0 until n) {
                    val idx = framesRendered + i
                    val v = sin(2.0 * PI * 440.0 * idx / format.sampleRate) * 0.2
                    val sample = ((v * fullScale).roundToLong().toInt() shl shift)
                    repeat(ch) {
                        for (byte in 0 until subslot) {
                            chunk.put(((sample shr (8 * byte)) and 0xFF).toByte())
                        }
                    }
                }
                chunk.flip()
                while (chunk.hasRemaining()) {
                    check(activeClaim.authorized) { "当前 DAC 连接授权已失效" }
                    val accepted = stream.write(chunk)
                    if (accepted == 0) Thread.sleep(2)
                }
                framesRendered += n
                val targetNs = startNs + framesRendered * 1_000_000_000L / format.sampleRate
                val sleepMs = (targetNs - System.nanoTime()) / 1_000_000L
                if (sleepMs > 0) Thread.sleep(min(sleepMs, 50L))
            }
            stream.drain()
            val deadline = System.currentTimeMillis() + 1500
            while (!stream.isDrained && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            val bp = stream.bitPerfect.value
            "测试音已发送：wire=${format.sampleRate}Hz/${format.channels}ch/${format.validBits}bit " +
                "subslot=${format.subslotBytes}B interface=${format.interfaceNumber}/alt=${format.altSetting} " +
                "bitPerfect=$bp"
        } catch (t: Throwable) {
            claim?.onFailure(t)
            "UAC 播放失败：${t.javaClass.simpleName}: ${t.message}"
        } finally {
            try {
                claim?.close()
            } catch (_: Throwable) {
            }
        }
    }
}
