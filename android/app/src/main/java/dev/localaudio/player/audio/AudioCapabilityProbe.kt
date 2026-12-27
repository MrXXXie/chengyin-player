package dev.localaudio.player.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaCodecList
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.util.Locale

/**
 * 真机音频能力探针：输出设备、Mixer 属性、解码器与 MediaStore 统计。
 * 只做客观回读，不推断 bit-perfect。
 */
class AudioCapabilityProbe(private val context: Context) {
    private val sb = StringBuilder()

    private fun line(s: String) {
        sb.append(s).append('\n')
    }

    fun run(): String {
        sb.setLength(0)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        line("=== 音频能力探针 ===")
        line("MODEL=${Build.MODEL} BRAND=${Build.BRAND} SDK=${Build.VERSION.SDK_INT} RELEASE=${Build.VERSION.RELEASE}")
        line(
            "系统输出采样率=${am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)} " +
                "每缓冲帧=${am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)}"
        )
        line("")

        line("=== 输出设备 ===")
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        line("count=${devices.size}")
        for (d in devices) {
            line("id=${d.id} type=${typeName(d.type)} name=${d.productName} address=${d.address}")
            try {
                val attrs = am.getSupportedMixerAttributes(d)
                if (attrs.isNullOrEmpty()) {
                    line("  supportedMixerAttributes=(none)")
                } else {
                    for (a in attrs) {
                        val f = a.format
                        line(
                            "  mixer encoding=${encodingName(f.encoding)} rate=${f.sampleRate} " +
                                "channels=${f.channelCount} behavior=${behaviorName(a.mixerBehavior)}"
                        )
                    }
                }
            } catch (e: Exception) {
                line("  getSupportedMixerAttributes error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        line("")

        line("=== 音频解码器（MediaCodecList） ===")
        try {
            val mcl = MediaCodecList(MediaCodecList.ALL_CODECS)
            for (info in mcl.codecInfos) {
                if (info.isEncoder) continue
                for (t in info.supportedTypes) {
                    if (t.startsWith("audio/")) {
                        line("$t -> ${info.name}")
                    }
                }
            }
        } catch (e: Exception) {
            line("MediaCodecList error: ${e.javaClass.simpleName}: ${e.message}")
        }
        line("")

        line("=== MediaStore 曲库 ===")
        try {
            val uri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.MIME_TYPE),
                null,
                null,
                null
            )?.use { c ->
                line("audio rows=${c.count}")
                val mimeIdx = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val counts = HashMap<String, Int>()
                while (c.moveToNext()) {
                    val mime = if (mimeIdx >= 0) (c.getString(mimeIdx) ?: "unknown") else "unknown"
                    counts[mime] = (counts[mime] ?: 0) + 1
                }
                for ((k, v) in counts.entries.sortedByDescending { it.value }) {
                    line("  $k : $v")
                }
            }
        } catch (e: Exception) {
            line("MediaStore error: ${e.javaClass.simpleName}: ${e.message}")
        }
        line("")

        line("=== 音频相关已安装包 ===")
        try {
            val pkgs = context.packageManager.getInstalledPackages(0)
            for (p in pkgs) {
                val n = p.packageName.lowercase(Locale.US)
                if (n.contains("foobar") || n.contains("music") || n.contains("audio") || n.contains("usb") || n.contains("dac")) {
                    line("  ${p.packageName}")
                }
            }
        } catch (e: Exception) {
            line("packages error: ${e.message}")
        }

        dispatchProbeAction(context)

        val outFile = File(context.getExternalFilesDir(null), "audio_probe.txt")
        try {
            outFile.writeText(sb.toString())
            line("")
            line("报告已保存: ${outFile.absolutePath}")
        } catch (e: Exception) {
            line("保存报告失败: ${e.message}")
        }
        return sb.toString()
    }

    private fun dispatchProbeAction(context: Context) {
        // 预留：后续可通过广播触发外部证据采集
    }

    private fun typeName(t: Int): String = when (t) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "BUILTIN_EARPIECE"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB_ACCESSORY"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_TELEPHONY -> "TELEPHONY"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "LINE_ANALOG"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "LINE_DIGITAL"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
        else -> "TYPE_$t"
    }

    private fun encodingName(e: Int): String = when (e) {
        AudioFormat.ENCODING_DEFAULT -> "DEFAULT"
        AudioFormat.ENCODING_PCM_8BIT -> "PCM_8BIT"
        AudioFormat.ENCODING_PCM_16BIT -> "PCM_16BIT"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM_24BIT_PACKED"
        AudioFormat.ENCODING_PCM_32BIT -> "PCM_32BIT"
        AudioFormat.ENCODING_PCM_FLOAT -> "PCM_FLOAT"
        else -> "ENCODING_$e"
    }

    private fun behaviorName(b: Int): String = when (b) {
        0 -> "DEFAULT(0)"
        1 -> "BIT_PERFECT(1)"
        else -> "BEHAVIOR($b)"
    }
}
