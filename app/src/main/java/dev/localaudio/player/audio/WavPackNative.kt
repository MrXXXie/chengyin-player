package dev.localaudio.player.audio

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import java.nio.ByteBuffer

/** A .wvc is auxiliary data. Never search by title, across volumes, or outside a grant. */
internal object WavPackNative {
    private val loaded by lazy {
        try { System.loadLibrary("cywv"); true } catch (_: UnsatisfiedLinkError) { false }
    }

    private external fun open(fd: Int, base: Long, size: Long, cfd: Int, cbase: Long,
                              csize: Long, info: LongArray): Long
    external fun read(handle: Long, output: ByteBuffer?, frames: Int): Int
    external fun sourceDigest(handle: Long): ByteArray?
    external fun close(handle: Long)

    private fun AssetFileDescriptor.size() =
        declaredLength.takeIf { it >= 0 } ?: (parcelFileDescriptor.statSize - startOffset)

    fun openFile(context: Context, uri: Uri, info: LongArray): Long {
        check(loaded) { "未加载 WavPack 解码库" }
        val resolver = context.contentResolver
        val main = checkNotNull(resolver.openAssetFileDescriptor(uri, "r")) { "无法读取 WavPack" }
        var companionFile: AssetFileDescriptor? = null
        try {
            fun attach(c: AssetFileDescriptor?) = open(
                main.parcelFileDescriptor.fd, main.startOffset, main.size(),
                c?.parcelFileDescriptor?.fd ?: -1, c?.startOffset ?: 0, c?.size() ?: 0, info)
            var h = attach(null)
            if (h == -2L) {
                val companion = correction(context, uri)
                    ?: error("混合 WavPack 缺少唯一可读的同目录同名 .wvc，请授权整个专辑文件夹并复扫")
                companionFile = checkNotNull(resolver.openAssetFileDescriptor(companion, "r")) { "校正文件不可读" }
                h = attach(companionFile)
                check(h !in -3L..0L) { "WavPack 校正文件不匹配或校验失败，已拒绝有损播放" }
            }
            check(h !in -3L..0L) { "WavPack 仅支持完整的单/双声道 16、24、32 位无损整数音频" }
            return h
        } finally {
            runCatching { companionFile?.close() }
            runCatching { main.close() }
        }
    }

    private fun correction(context: Context, uri: Uri): Uri? {
        val resolver = context.contentResolver
        val authority = "com.android.externalstorage.documents"
        val roots = mutableListOf<Uri>()
        val doc = when {
            uri.authority == authority && Docs.isDocumentUri(context, uri) -> {
                if (Docs.isTreeUri(uri)) roots.add(uri)
                Docs.getDocumentId(uri)
            }
            uri.authority == MediaStore.AUTHORITY -> {
                val columns = arrayOf("volume_name", "relative_path", "_display_name")
                resolver.query(uri, columns, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return null
                    val volume = c.getString(0) ?: return null
                    val path = c.getString(1) ?: return null
                    val filename = c.getString(2) ?: return null
                    val disk = if (volume == "external_primary") "primary" else volume
                    "$disk:${path.trimEnd('/')}/$filename"
                } ?: return null
            }
            else -> return null
        }
        val parent = doc.substringBeforeLast('/', "")
        val name = doc.substringAfterLast('/')
        if (parent.isEmpty() || !name.endsWith(".wv", true) || name.length <= 3) return null
        resolver.persistedUriPermissions.filter { it.isReadPermission && it.uri.authority == authority &&
            Docs.isTreeUri(it.uri) }.forEach { roots.add(it.uri) }
        for (root in roots.distinct()) {
            val tree = Docs.getTreeDocumentId(root).trimEnd('/')
            val volume = tree.substringBefore(':')
            if (!volume.equals(parent.substringBefore(':'), true)) continue
            val directory = volume + ":" + parent.substringAfter(':')
            if (tree != directory && !directory.startsWith("$tree/") && tree != "$volume:") continue
            val children = Docs.buildChildDocumentsUriUsingTree(root, directory)
            val hits = mutableSetOf<String>()
            try {
                resolver.query(children, arrayOf("document_id","_display_name","mime_type"), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        if (id.substringBeforeLast('/') != directory || c.getString(2) == Docs.Document.MIME_TYPE_DIR) continue
                        if (c.getString(1).equals(name + "c", true) && id.substringAfterLast('/').equals(name + "c", true)) {
                            hits.add(id)
                            if (hits.size > 1) return null
                        }
                    }
                }
            } catch (_: SecurityException) { continue }
            hits.singleOrNull()?.let { return Docs.buildDocumentUriUsingTree(root, it) }
        }
        return null
    }
}
