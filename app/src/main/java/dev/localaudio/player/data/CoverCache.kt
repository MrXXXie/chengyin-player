package dev.localaudio.player.data

import android.graphics.ImageDecoder
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Reject partial images, including a JPEG with intact dimensions but missing scan data. */
internal fun validCoverFile(path: String): Boolean {
    val file = File(path)
    if (path.isBlank() || !file.isFile || file.length() !in 257L..8388608L) return false
    return try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val size = info.size
            require(minOf(size.width, size.height) >= 64 && maxOf(size.width, size.height) <= 8192)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize((maxOf(size.width, size.height) / 256).coerceAtLeast(1))
            decoder.setOnPartialImageListener { false }
        }.recycle()
        true
    } catch (_: Exception) { false }
}

// Same-directory atomic rename. Concurrent candidates cannot mutate an accepted image.
internal suspend fun cacheCover(dir: File, id: Long, bytes: ByteArray, previousPath: String = ""): String {
    currentCoroutineContext().ensureActive()
    require(bytes.size in 257..8388608)
    dir.mkdirs()
    val tmp = File.createTempFile("cover_", ".tmp", dir)
    try {
        tmp.writeBytes(bytes)
        require(validCoverFile(tmp.path))
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        // A repaired byte-identical cover must invalidate Compose and all bitmap LRU keys.
        // Alternate between two immutable names instead of accumulating versions per retry.
        val primary = File(dir, "${id}_$digest.img")
        val dest = if (primary.absolutePath == previousPath) File(dir, "${id}_${digest}_repair.img") else primary
        // Decoding and hashing may outlive the request. Check once more at publication.
        currentCoroutineContext().ensureActive()
        android.system.Os.rename(tmp.path, dest.path)
        return dest.absolutePath
    } finally { tmp.delete() }
}
