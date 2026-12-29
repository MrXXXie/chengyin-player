package dev.localaudio.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import dev.localaudio.player.audio.WavPackNative
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** File grants cannot discover a sibling. Test paired descriptors separately, without a SAF grant. */
internal fun checkHybrid(context: Context, dir: File) {
    val main = File(dir, "pair.wv")
    val absent = runCatching { WavPackNative.openFile(context, Uri.fromFile(main), LongArray(5)) }
    absent.getOrNull()?.let { WavPackNative.close(it) }
    check(absent.exceptionOrNull()?.message?.contains(".wvc") == true) { "hybrid core not refused" }

    val open = WavPackNative.javaClass.declaredMethods.single { it.name == "open" }.apply { isAccessible = true }
    fun verify(name: String, goodFrames: Int, region: Boolean = false) {
        fun descriptor(file: String) = ParcelFileDescriptor.open(
            File(dir, if (region) "region-$file" else file), ParcelFileDescriptor.MODE_READ_ONLY)
        val offset = if (region) 17L else 0L
        val extra = if (region) 40L else 0L
        val info = LongArray(5)
        val h = descriptor("pair.wv").use { wv ->
            descriptor(name).use { wvc ->
                open.invoke(WavPackNative, wv.fd, offset, wv.statSize - extra, wvc.fd,
                    offset, wvc.statSize - extra, info) as Long
            }
        }
        verifyHybrid(dir, name, info, h, goodFrames)
    }
    verify("pair.wvc", 44100)
    verify("pair.wvc", 44100, region = true)
    verify("other.wvc", 0)
    verify("first.wvc", 0)
    verify("second.wvc", 4096)
    verify("cut.wvc", 4096)
}

internal fun verifyHybrid(dir: File, name: String, info: LongArray, h: Long, goodFrames: Int) {
    val reference = ByteBuffer.wrap(File(dir, "pair.ref").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    val output = ByteBuffer.allocateDirect(997 * 8).order(ByteOrder.LITTLE_ENDIAN)
    if (h in -3L..0L) {
        check(goodFrames == 0 && h != -2L) { "$name open=$h" }
        return
    }
    try {
        check(info.contentEquals(longArrayOf(44100, 2, 16, 44100, 1)))
        var frames = 0
        while (true) {
            val count = WavPackNative.read(h, output, 997)
            if (count <= 0) {
                check(frames == goodFrames && count == (if (goodFrames == 44100) 0 else -1)) {
                    "$name frames=$frames status=$count"
                }
                break
            }
            check(frames + count <= goodFrames) { "$name exposed an invalid block" }
            repeat(count * 2) { i ->
                check(output.getInt(i * 4) == reference.getShort(frames * 4 + i * 2).toInt() shl 16)
            }
            frames += count
        }
    } finally {
        WavPackNative.close(h)
    }
}

/** Only the subrange is allocated; this is not a test of a four-gigabyte recording. */
internal fun checkSparseView(dir: File) {
    val offset = (1L shl 32) + 17
    val open = WavPackNative.javaClass.declaredMethods.single { it.name == "open" }.apply { isAccessible = true }
    val sparse = File(dir, "large.tmp")
    java.io.RandomAccessFile(sparse, "rw").use { out ->
        out.seek(offset)
        out.write(File(dir, "pair.wv").readBytes())
    }
    ParcelFileDescriptor.open(sparse, ParcelFileDescriptor.MODE_READ_ONLY).use { wv ->
        ParcelFileDescriptor.open(File(dir, "pair.wvc"), ParcelFileDescriptor.MODE_READ_ONLY).use { wvc ->
            val info = LongArray(5)
            fun attach(size: Long) = open.invoke(WavPackNative, wv.fd, offset, size,
                wvc.fd, 0L, wvc.statSize, info) as Long
            check(attach(-1L) == -1L)
            verifyHybrid(dir, "sparse", info, attach(wv.statSize - offset), 44100)
        }
    }
}
