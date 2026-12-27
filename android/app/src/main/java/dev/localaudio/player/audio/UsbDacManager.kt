package dev.localaudio.player.audio

import android.content.Context
import dev.usbdac.DacConfig
import dev.usbdac.DacDeviceInfo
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
    fun listDacs(context: Context): List<DacDeviceInfo> = try {
        UsbDac.attachedDacs(context)
    } catch (_: Throwable) {
        emptyList()
    }

    fun probe(context: Context, dac: DacDeviceInfo): String {
        if (!UsbDac.hasPermission(context, dac)) {
            return "尚未授予 USB 权限：请先点“授权并探测”"
        }
        return try {
            val session = UsbDac.open(context, dac, DacConfig(requireHardwareVolume = false))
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
                }
            } finally {
                session.close()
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
        var session: dev.usbdac.DacSession? = null
        return try {
            session = UsbDac.open(context, dac, DacConfig(requireHardwareVolume = false))
            val request = StreamRequest.pcm(sampleRate, channels, bits)
            val format = session.negotiate(request)
            if (format.rateDiffersFromRequest) {
                return "DAC 不支持 ${sampleRate}Hz（协商结果 ${format.sampleRate}Hz），已拒绝重采样，不播放"
            }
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
            "UAC 播放失败：${t.javaClass.simpleName}: ${t.message}"
        } finally {
            try {
                session?.close()
            } catch (_: Throwable) {
            }
        }
    }
}
