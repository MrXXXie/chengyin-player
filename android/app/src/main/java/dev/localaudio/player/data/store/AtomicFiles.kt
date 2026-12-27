package dev.localaudio.player.data.store

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 小文件原子读写：先写同目录临时文件并 fsync，再原子替换目标文件。
 * 供播放记忆、备份与导出缓存使用；不依赖 Android，JVM 自检可直接覆盖。
 */
object AtomicFiles {
    fun read(file: File): String? {
        if (!file.isFile) return null
        return runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()
    }

    fun readLimited(file: File, maxBytes: Int): String? {
        if (!file.isFile) return null
        require(maxBytes > 0) { "maxBytes 必须大于 0" }
        if (file.length() > maxBytes) throw IllegalArgumentException("文件超过大小上限")
        val bytes = file.readBytes()
        if (bytes.size > maxBytes) throw IllegalArgumentException("文件超过大小上限")
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun write(file: File, text: String) {
        val parent = file.absoluteFile.parentFile ?: throw IllegalArgumentException("目标文件缺少父目录")
        if (!parent.exists() && !parent.mkdirs()) throw IllegalStateException("无法创建目录")
        val temp = File(parent, "${file.name}.tmp")
        try {
            FileOutputStream(temp).use { out ->
                out.write(text.toByteArray(StandardCharsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /** 把损坏文件改名留作诊断，不覆盖也不删除。 */
    fun quarantine(file: File, suffix: String = ".corrupt"): File? {
        if (!file.isFile) return null
        var target = File(file.parentFile, file.name + suffix)
        var n = 1
        while (target.exists()) {
            target = File(file.parentFile, "${file.name}$suffix-$n")
            n++
        }
        return if (file.renameTo(target)) target else null
    }
}
