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
import androidx.compose.ui.graphics.ImageBitmap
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
import java.io.File
import kotlin.math.max

/*
 * Memory-bounded artwork caches (inspired by TwilightEcho Nova's low-memory image pipeline):
 * - decode to the size actually needed (192px list thumbs vs 512px now-playing covers);
 * - byte-bounded LRU instead of a fixed 128-bitmap count (old code could retain ~100MB of covers);
 * - the ambient backdrop and accent color use tiny 128px / 64px decodes and never pin big covers;
 * - ImageBitmap wrappers are remembered and caches can be evicted from Activity.onTrimMemory.
 */

private const val THUMB_PX = 192
private const val COVER_PX = 512
private const val BG_PX = 128
private const val COLOR_PX = 64

private fun newBitmapLru(maxKb: Int): LruCache<String, Bitmap> =
    object : LruCache<String, Bitmap>(maxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.byteCount / 1024)
    }

private val artBudgetKb = (Runtime.getRuntime().maxMemory() / 1024 / 20).toInt().coerceIn(8 * 1024, 24 * 1024)
private val artCache = newBitmapLru(artBudgetKb)
private val bgCache = newBitmapLru(2 * 1024)
private val colorCache = LruCache<String, Color>(96)

private fun cacheKey(trackId: Long, coverFile: String?, px: Int, uri: String? = null): String {
    val stamp = if (!coverFile.isNullOrBlank()) {
        val f = File(coverFile)
        if (f.exists()) f.lastModified() else 0L
    } else 0L
    return "$trackId|$px|$stamp|${coverFile.orEmpty()}|${uri.orEmpty()}"
}

// A validated cover file is shown ahead of embedded artwork, so the embedded URI
// cannot split the cache for the same displayed image.
private fun artKey(trackId: Long, coverFile: String?, px: Int, uri: String?): String =
    cacheKey(trackId, coverFile, px, if (coverFile.isNullOrBlank()) uri else null)

private fun decodeScaledFile(path: String?, maxPx: Int): Bitmap? {
    if (path.isNullOrBlank()) return null
    return try {
        val f = File(path)
        if (!dev.localaudio.player.data.validCoverFile(path)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxPx) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return null
        val w = decoded.width
        val h = decoded.height
        val longSide = max(w, h)
        if (longSide <= maxPx) {
            runCatching { decoded.prepareToDraw() }
            return decoded
        }
        val scale = maxPx.toFloat() / longSide
        val nw = (w * scale).toInt().coerceAtLeast(1)
        val nh = (h * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, nw, nh, true)
        if (scaled !== decoded) decoded.recycle()
        runCatching { scaled.prepareToDraw() }
        scaled
    } catch (_: Throwable) {
        null
    }
}

private suspend fun decodeArtwork(
    context: Context,
    uri: Uri?,
    coverFile: String?,
    maxPx: Int
): Bitmap? = withContext(Dispatchers.IO) {
    // A validated user/online cover is an explicit choice: show it before embedded tags.
    decodeScaledFile(coverFile, maxPx)?.let { return@withContext it }
    val local = if (uri != null) {
        try {
            context.contentResolver.loadThumbnail(uri, Size(maxPx, maxPx), null)?.also {
                runCatching { it.prepareToDraw() }
            }
        } catch (_: Throwable) {
            null
        }
    } else {
        null
    }
    local ?: uri?.let {
        runCatching {
            android.media.MediaMetadataRetriever().use { reader ->
                reader.setDataSource(context, it)
                reader.embeddedPicture?.takeIf { bytes -> bytes.size <= 8388608 }?.let { bytes ->
                    android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetSampleSize((max(info.size.width, info.size.height) / maxPx).coerceAtLeast(1))
                    }
                }
            }
        }.getOrNull()
    }
}

private suspend fun loadArtwork(
    context: Context,
    trackId: Long,
    uri: Uri?,
    coverFile: String?,
    maxPx: Int
): Bitmap? {
    val key = artKey(trackId, coverFile, maxPx, uri?.toString())
    artCache.get(key)?.let { return it }
    val bmp = decodeArtwork(context, uri, coverFile, maxPx)
    if (bmp != null) artCache.put(key, bmp)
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
    val px = if (size <= 64.dp) THUMB_PX else COVER_PX
    val key = artKey(trackId, coverFile, px, uri?.toString())
    var art by remember(key) {
        val fallback = if (px == COVER_PX) THUMB_PX else COVER_PX
        mutableStateOf(artCache.get(key) ?: artCache.get(artKey(trackId,coverFile,fallback,uri?.toString())))
    }
    LaunchedEffect(key, uri) {
        if (uri != null || !coverFile.isNullOrBlank()) {
            art = loadArtwork(context, trackId, uri, coverFile, px)
        } else {
            art = null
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
            val imageBitmap: ImageBitmap = remember(image) { image.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (size >= 80.dp) {
            val label = when (trackId.mod(4)) {
                1 -> Color(0xFF7EAFA5)
                2 -> Color(0xFFBD816C)
                3 -> Color(0xFF9891BD)
                else -> Amber
            }
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val radius = this.size.minDimension * .45f
                drawRect(Brush.linearGradient(listOf(label.copy(alpha=.36f),Color.Transparent)))
                drawCircle(Color(0xff090a0e),radius)
                val shine = Brush.sweepGradient(listOf(
                    Color(0xff15171B),Color(0xff424242),Color(0xff17181B),Color(0xff101115),
                    Color(0xff35373B),Color(0xff15171B)
                ))
                drawCircle(shine,radius*.98f)
                val groove = androidx.compose.ui.graphics.drawscope.Stroke(.65.dp.toPx())
                for (i in 0..34) {
                    drawCircle(Color.Black.copy(alpha=if(i%7==0) .55f else .22f),
                        radius*(.36f+i*.017f),style=groove)
                }
                drawCircle(label,radius*.32f)
                drawCircle(Color.Black.copy(alpha=.45f),radius*.28f,style=groove)
                drawCircle(Color(0xff161518),radius*.055f)
                drawCircle(Color.White.copy(alpha=.5f),radius*.055f,style=groove)
            }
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

/** Small album bitmap for the ambient blurred backdrop (decoded at 128px, never pins a full cover). */
@Composable
fun rememberArtworkBitmap(trackId: Long, uri: Uri?, px: Int = BG_PX, coverFile: String? = null): Bitmap? {
    val context = LocalContext.current
    val target = px.coerceIn(48, BG_PX)
    val key = artKey(trackId, coverFile, target, uri?.toString())
    var bmp by remember(key) { mutableStateOf(bgCache.get(key)) }
    LaunchedEffect(key, uri) {
        if (uri == null && coverFile.isNullOrBlank()) {
            bmp = null
            return@LaunchedEffect
        }
        bgCache.get(key)?.let {
            bmp = it
            return@LaunchedEffect
        }
        val small = decodeArtwork(context, uri, coverFile, target)
        if (small != null) {
            bgCache.put(key, small)
            bmp = small
        }
    }
    return bmp
}

/** Extracts a muted accent color from a tiny 64px decode; never loads the full cover into the art cache. */
@Composable
fun rememberArtworkColor(trackId: Long, uri: Uri? = null, coverFile: String? = null): Color {
    val context = LocalContext.current
    val key = artKey(trackId, coverFile, COLOR_PX, uri?.toString())
    var color by remember(key) { mutableStateOf(colorCache.get(key) ?: Amber) }
    LaunchedEffect(key, uri) {
        colorCache.get(key)?.let {
            color = it
            return@LaunchedEffect
        }
        if (uri == null && coverFile.isNullOrBlank()) return@LaunchedEffect
        val tiny = decodeArtwork(context, uri, coverFile, COLOR_PX) ?: return@LaunchedEffect
        val c = withContext(Dispatchers.Default) {
            extractAccent(tiny).also { runCatching { tiny.recycle() } }
        }
        colorCache.put(key, c)
        color = c
    }
    return color
}

/** Called from Activity.onTrimMemory to release cached artwork promptly under memory pressure. */
fun trimArtworkCaches(level: Int) {
    wallpaperCache.evictAll()
    if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
        artCache.evictAll()
        bgCache.evictAll()
        colorCache.evictAll()
    } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
        bgCache.evictAll()
    } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
        artCache.trimToSize(artCache.size() / 2)
        bgCache.evictAll()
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
