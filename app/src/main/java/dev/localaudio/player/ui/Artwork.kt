package dev.localaudio.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Size
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Surface3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.io.File
import kotlin.math.max

private val NO_ART = Any()
private val artCache = LruCache<String, Any>(128)
private val bgCache = LruCache<String, Bitmap>(8)
private val colorCache = ConcurrentHashMap<String, Color>()

private fun cacheKey(trackId: Long, coverFile: String?): String =
    "$trackId|${coverFile.orEmpty()}|${
        if (!coverFile.isNullOrBlank()) {
            val f = File(coverFile)
            if (f.exists()) f.lastModified() else 0L
        } else {
            0L
        }
    }"

private fun decodeCoverFile(path: String?): Bitmap? {
    if (path.isNullOrBlank()) return null
    return try {
        val f = File(path)
        if (!f.exists() || f.length() <= 0L) null else BitmapFactory.decodeFile(f.absolutePath)
    } catch (_: Throwable) {
        null
    }
}

private suspend fun loadArtwork(context: Context, trackId: Long, uri: Uri?, coverFile: String?): Bitmap? {
    val key = cacheKey(trackId, coverFile)
    val cached = artCache.get(key)
    if (cached != null) return cached as? Bitmap
    val bmp = withContext(Dispatchers.IO) {
        decodeCoverFile(coverFile) ?: if (uri != null) {
            try {
                context.contentResolver.loadThumbnail(uri, Size(512, 512), null)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
    }
    artCache.put(key, bmp ?: NO_ART)
    return bmp
}

@Composable
fun TrackArtwork(
    trackId: Long,
    uri: Uri?,
    size: Dp,
    corner: Dp = 12.dp,
    modifier: Modifier = Modifier,
    coverFile: String? = null
) {
    val context = LocalContext.current
    val key = cacheKey(trackId, coverFile)
    var art by remember(key) { mutableStateOf(artCache.get(key) as? Bitmap) }
    LaunchedEffect(key, uri) {
        if (uri != null || !coverFile.isNullOrBlank()) {
            art = loadArtwork(context, trackId, uri, coverFile)
        }
    }
    val shape = RoundedCornerShape(corner)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(Surface3, Surface2, Color(0xFF32281A))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        val image = art
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Amber.copy(alpha = 0.78f),
                modifier = Modifier.size(size * 0.42f)
            )
        }
    }
}

/** Small album bitmap for the ambient blurred backdrop (decoded small to keep blur cheap). */
@Composable
fun rememberArtworkBitmap(trackId: Long, uri: Uri?, px: Int = 96, coverFile: String? = null): Bitmap? {
    val context = LocalContext.current
    val key = cacheKey(trackId, coverFile)
    var bmp by remember(key) {
        mutableStateOf(bgCache.get(key) ?: (artCache.get(key) as? Bitmap))
    }
    LaunchedEffect(key, uri) {
        if (uri == null && coverFile.isNullOrBlank()) {
            bmp = null
            return@LaunchedEffect
        }
        bgCache.get(key)?.let {
            bmp = it
            return@LaunchedEffect
        }
        val small = withContext(Dispatchers.IO) {
            decodeCoverFile(coverFile) ?: if (uri != null) {
                try {
                    context.contentResolver.loadThumbnail(uri, Size(px, px), null)
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
        } ?: (artCache.get(key) as? Bitmap)
        if (small != null) {
            bgCache.put(key, small)
            bmp = small
        }
    }
    return bmp
}

/** Extracts a muted accent color from the album art for the backdrop gradient. */
@Composable
fun rememberArtworkColor(trackId: Long, uri: Uri? = null, coverFile: String? = null): Color {
    val context = LocalContext.current
    val key = cacheKey(trackId, coverFile)
    var color by remember(key) { mutableStateOf(colorCache[key] ?: Amber) }
    LaunchedEffect(key, uri) {
        colorCache[key]?.let {
            color = it
            return@LaunchedEffect
        }
        val bmp = (artCache.get(key) as? Bitmap)
            ?: ((if (uri != null || !coverFile.isNullOrBlank()) loadArtwork(context, trackId, uri, coverFile) else null))
            ?: return@LaunchedEffect
        val c = withContext(Dispatchers.Default) { extractAccent(bmp) }
        colorCache[key] = c
        color = c
    }
    return color
}

fun updateArtworkColorCache(trackId: Long, bmp: Bitmap?) {
    val key = cacheKey(trackId, null)
    if (bmp != null && !colorCache.containsKey(key)) {
        colorCache[key] = extractAccent(bmp)
    }
}

private fun extractAccent(bmp: Bitmap): Color {
    val w = bmp.width
    val h = bmp.height
    if (w <= 0 || h <= 0) return Amber
    var r = 0.0
    var g = 0.0
    var b = 0.0
    var n = 0
    val stepX = max(1, w / 16)
    val stepY = max(1, h / 16)
    var y = 0
    while (y < h) {
        var x = 0
        while (x < w) {
            val p = bmp.getPixel(x, y)
            val pr = (p shr 16) and 0xFF
            val pg = (p shr 8) and 0xFF
            val pb = p and 0xFF
            val pa = (p ushr 24) and 0xFF
            if (pa > 128) {
                r += pr; g += pg; b += pb; n++
            }
            x += stepX
        }
        y += stepY
    }
    if (n == 0) return Amber
    r /= n; g /= n; b /= n
    val gray = 0.299 * r + 0.587 * g + 0.114 * b
    var cr = (gray + (r - gray) * 1.35).toInt()
    var cg = (gray + (g - gray) * 1.35).toInt()
    var cb = (gray + (b - gray) * 1.35).toInt()
    if (cr + cg + cb < 200) {
        cr = (cr + 60).coerceAtMost(255)
        cg = (cg + 50).coerceAtMost(255)
        cb = (cb + 40).coerceAtMost(255)
    }
    return Color(cr.coerceIn(0, 255), cg.coerceIn(0, 255), cb.coerceIn(0, 255))
}
