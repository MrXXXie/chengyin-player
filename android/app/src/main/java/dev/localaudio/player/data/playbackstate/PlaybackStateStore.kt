package dev.localaudio.player.data.playbackstate

import dev.localaudio.player.data.store.AtomicFiles
import java.io.File

/**
 * 播放记忆的本地持久化（纯 java.io/nio，无 Android 依赖）。
 *
 * - 原子写：经 [AtomicFiles.write] 先写临时文件并 fsync 再替换。
 * - 损坏文件不崩溃：读取/解码失败时把文件改名隔离（见 [quarantineCorrupt]）并返回 null。
 * - 所有公开方法同步，允许播放服务与界面线程并发调用。
 */
class PlaybackStateStore(private val file: File) {

    /** 读取并清洗播放记忆。文件不存在返回 null；损坏/超限文件隔离后返回 null。 */
    @Synchronized
    fun load(): PlaybackMemo? {
        val text = try {
            AtomicFiles.readLimited(file, MAX_BYTES)
        } catch (_: Exception) {
            // 超过大小上限或 IO 失败：尽量隔离损坏文件，不向调用方抛异常。
            quarantineCorrupt()
            return null
        } ?: return null
        val memo = PlaybackStateCodec.decode(text)
        if (memo == null) {
            quarantineCorrupt()
            return null
        }
        return memo
    }

    /** 清洗后原子写入；IO 失败向上抛出，由调用方决定是否重试/提示。 */
    @Synchronized
    fun save(memo: PlaybackMemo) {
        val text = PlaybackStateCodec.encode(PlaybackStateCodec.sanitize(memo))
        AtomicFiles.write(file, text)
    }

    /** 删除持久化文件（不存在也安全）。删除失败不抛异常，但可能在下一次 load 时读回旧内容。 */
    @Synchronized
    fun clear() {
        runCatching {
            if (file.exists()) file.delete()
        }
    }

    /** 把当前文件改名留作诊断（name.corrupt、name.corrupt-1 …），返回新文件或 null。 */
    @Synchronized
    fun quarantineCorrupt(): File? = try {
        AtomicFiles.quarantine(file)
    } catch (_: Exception) {
        null
    }

    private companion object {
        /** 与 [PlaybackStateCodec.MAX_CHARS] 对齐：读取超过 16MB 的文件按损坏处理。 */
        const val MAX_BYTES = 16 * 1024 * 1024
    }
}
