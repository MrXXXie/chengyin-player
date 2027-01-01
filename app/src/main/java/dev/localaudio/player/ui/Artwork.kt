package dev.localaudio.player.ui

import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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
import androidx.compose.runtime.DisposableEffect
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
import dev.localaudio.player.ui.theme.AmberDeep
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Surface3
import dev.localaudio.player.ui.theme.lightPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/*
 * Memory-bounded artwork caches (inspired by TwilightEcho Nova's low-memory image pipeline):
 * - decode to the size actually needed (192px thumbs, 320px grid cards, 512px now-playing covers);
 * - byte-bounded LRU instead of a fixed 128-bitmap count (old code could retain ~100MB of covers);
 * - the ambient backdrop and accent color use tiny 128px / 64px decodes and never pin big covers;
 * - ImageBitmap wrappers are remembered and caches can be evicted from Activity.onTrimMemory.
 */

private const val THUMB_PX = 192
private const val GRID_PX = 320
private const val COVER_PX = 512
private const val BG_PX = 128
private const val COLOR_PX = 64

private fun newBitmapLru(maxKb: Int): LruCache<String, Bitmap> =
    object : LruCache<String, Bitmap>(maxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, ((value.allocationByteCount.toLong()+1023)/1024).toInt())
    }

private val artBudgetKb = (Runtime.getRuntime().maxMemory() / 1024 / 20).toInt().coerceIn(8 * 1024, 24 * 1024)
private val artCache = newBitmapLru(artBudgetKb)
private val bgCache = newBitmapLru(2 * 1024)
private val colorCache = LruCache<String, Color>(96)

// lastModified already returns zero on a missing file. Use one stamp per
// lookup, including the fallback sizes, but detect replacements on recomposition.
private fun stamp(file: String?) = if (file.isNullOrBlank()) 0L else File(file).lastModified()

private fun cacheKey(trackId: Long, coverFile: String?, px: Int, uri: String?, modified: Long = stamp(coverFile)) =
    "$trackId|$px|$modified|${coverFile.orEmpty()}|${uri.orEmpty()}"

// Only a successful explicit-file decode is shared across tracks. Embedded fallbacks stay isolated.
private fun artKey(trackId: Long, coverFile: String?, px: Int, uri: String?, modified: Long = stamp(coverFile)): String =
    if (coverFile.isNullOrBlank()) cacheKey(trackId,null,px,uri)
    else "file|" + cacheKey(0,coverFile,px,null,modified)

private suspend fun loadDisplayBitmap(cache:LruCache<String,Bitmap>, context:Context, trackId:Long,
    uri:Uri?, file:String?, px:Int):Bitmap? {
    if (!file.isNullOrBlank()) {
        val shared = cachedArt(cache,artKey(trackId,file,px,null)) {
            withContext(Dispatchers.IO) { decodeScaledFile(file,px) }
        }
        if(shared!=null) return shared
    }
    if(uri==null) return null
    return cachedArt(cache,artKey(trackId,null,px,uri.toString())) {
        decodeArtwork(context,uri,null,px)
    }
}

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

// Coalesce same-key misses without a per-track jobs map. Waiters cancel with their composable.
private val decodeLocks=Array(32) { Mutex() }
private val decodeSlots=Semaphore(if(artBudgetKb<=10*1024) 2 else 3)

private suspend fun <T:Any> cachedArt(cache:LruCache<String,T>,key:String,load:suspend ()->T?):T? {
    cache.get(key)?.let { return it }
    return decodeLocks[key.hashCode() and 31].withLock {
        cache.get(key) ?: decodeSlots.withPermit {
            currentCoroutineContext().ensureActive()
            val value=load()
            currentCoroutineContext().ensureActive()
            if(value!=null) cache.put(key,value)
            value
        }
    }
}

// Synchronous cache hit only. An embedded fallback for a failed file is never shared.
internal fun peekSleeve(id:Long, uri:Uri?, file:String?):Bitmap? {
    if(id<0) return null
    val path=uri?.toString()
    val modified = stamp(file)
    return artCache.get(artKey(id,file,COVER_PX,path,modified))
        ?: artCache.get(artKey(id,file,GRID_PX,path,modified))
        ?: artCache.get(artKey(id,file,THUMB_PX,path,modified))
}

@Composable
internal fun rememberSleeveLoader(): suspend (Long, Uri?, String?) -> Bitmap? {
    val context = LocalContext.current
    return remember(context) {
        val loader: suspend (Long, Uri?, String?) -> Bitmap? = { id, uri, file ->
            if (id < 0 || (uri == null && file.isNullOrBlank())) null
            else loadArtwork(context, id, uri, file, COVER_PX)
        }
        loader
    }
}

private suspend fun loadArtwork(
    context: Context,
    trackId: Long,
    uri: Uri?,
    coverFile: String?,
    maxPx: Int
): Bitmap? {
    return loadDisplayBitmap(artCache,context,trackId,uri,coverFile,maxPx)
}

@Composable
fun TrackArtwork(
    trackId: Long,
    uri: Uri?,
    size: Dp,
    corner: Dp = 12.dp,
    modifier: Modifier = Modifier,
    coverFile: String? = null,
    deferRead: Boolean = false
) {
    val context = LocalContext.current
    val px = when {
        size <= 64.dp -> THUMB_PX
        size <= 220.dp -> GRID_PX
        else -> COVER_PX
    }
    val modified = stamp(coverFile)
    val key = remember(trackId, coverFile, px, uri, modified) {
        artKey(trackId, coverFile, px, uri?.toString(), modified)
    }
    var art by remember(trackId,uri,key) {
        val fallback = when (px) {
            COVER_PX -> GRID_PX
            GRID_PX -> THUMB_PX
            else -> COVER_PX
        }
        mutableStateOf(artCache.get(key) ?: artCache.get(artKey(trackId,coverFile,fallback,uri?.toString(),modified)))
    }
    LaunchedEffect(key, uri, trackId) {
        if (uri != null || !coverFile.isNullOrBlank()) {
            // Let transient search cells disappear before opening providers/metadata readers.
            // Cached art is still available immediately and decode quality is unchanged.
            if (deferRead && art == null) kotlinx.coroutines.delay(120)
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
    var bmp by remember(trackId,uri,key) { mutableStateOf(bgCache.get(key)) }
    LaunchedEffect(key, uri, trackId) {
        if (uri == null && coverFile.isNullOrBlank()) {
            bmp = null
            return@LaunchedEffect
        }
        bmp=loadDisplayBitmap(bgCache,context,trackId,uri,coverFile,target)
    }
    return bmp
}

/** Extracts a muted accent color from a tiny 64px decode; never loads the full cover into the art cache. */
@Composable
fun rememberArtworkColor(trackId: Long, uri: Uri? = null, coverFile: String? = null): Color {
    val context = LocalContext.current
    val light = lightPalette.value
    // The extracted accent is clamped per palette, so light/dark results live under separate keys.
    val key = cacheKey(trackId, coverFile, COLOR_PX, uri?.toString()) + if (light) "|light" else "|dark"
    var color by remember(key) { mutableStateOf(colorCache.get(key) ?: Amber) }
    LaunchedEffect(key, uri) {
        colorCache.get(key)?.let {
            color = it
            return@LaunchedEffect
        }
        if (uri == null && coverFile.isNullOrBlank()) return@LaunchedEffect
        color=cachedArt(colorCache,key) {
            val tiny=decodeArtwork(context,uri,coverFile,COLOR_PX) ?: return@cachedArt null
            try {
                withContext(Dispatchers.Default) { extractAccent(tiny) }
            } finally { tiny.recycle() }
        } ?: Amber
    }
    return color
}

/**
 * Small helper for decorative animations: true when the system animator scale is disabled
 * (Developer options / accessibility "Remove animations"). Decorative loops can skip while this is true.
 */
@Composable
fun rememberReduceMotion(): Boolean = LocalReducedMotion.current ?: observeReducedMotion()

internal val LocalReducedMotion = androidx.compose.runtime.staticCompositionLocalOf<Boolean?> { null }

@Composable
internal fun observeReducedMotion(): Boolean {
    val context = LocalContext.current
    fun reducedNow(): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
    var reduced by remember {
        mutableStateOf(reducedNow())
    }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = reducedNow()
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        }
        onDispose {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }
    return reduced
}

/** Called from Activity.onTrimMemory to release cached artwork promptly under memory pressure. */
fun trimArtworkCaches(level: Int) {
    wallpaperCache.evictAll()
    if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
        level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
        artCache.evictAll()
        bgCache.evictAll()
        colorCache.evictAll()
    } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
        // Going home is not a pressure signal. Retain a bounded set of thumbnails.
        artCache.trimToSize(minOf(artCache.size() * 3 / 4, 8192))
        bgCache.evictAll()
    } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
        artCache.trimToSize(artCache.size() / 2)
        bgCache.evictAll()
    }
}

/** Accent pair for the current palette: the main accent plus a deeper companion tone. */
internal data class AccentColors(val accent: Color, val deep: Color)

/**
 * Extracts a muted, palette-safe accent from a tiny 64px decode (16x16 sample grid).
 * Pixels with low saturation or extreme lightness are ignored; the remaining colors are
 * bucketed into 12 hue x 3 saturation cells and the highest-weight cell wins
 * (weight = pixels * (0.5 + S)). The result is clamped per palette (dark L 0.34..0.56,
 * light L 0.30..0.44, S 0.25..0.60); deep keeps the hue with L - 0.14.
 * Falls back to Amber / AmberDeep when no candidate survives.
 */
private fun extractAccent(bmp: Bitmap): Color = extractAccentColors(bmp).accent

internal fun extractAccentColors(bmp: Bitmap): AccentColors {
    val w = bmp.width
    val h = bmp.height
    if (w <= 0 || h <= 0) return AccentColors(Amber, AmberDeep)
    val light = lightPalette.value
    val stepX = max(1, w / 16)
    val stepY = max(1, h / 16)
    val weights = Array(12) { DoubleArray(3) }
    val sumR = Array(12) { DoubleArray(3) }
    val sumG = Array(12) { DoubleArray(3) }
    val sumB = Array(12) { DoubleArray(3) }
    var y = 0
    while (y < h) {
        var x = 0
        while (x < w) {
            val p = bmp.getPixel(x, y)
            val pa = (p ushr 24) and 0xFF
            if (pa > 128) {
                val pr = ((p shr 16) and 0xFF) / 255f
                val pg = ((p shr 8) and 0xFF) / 255f
                val pb = (p and 0xFF) / 255f
                val maxC = maxOf(pr, pg, pb)
                val minC = minOf(pr, pg, pb)
                val l = (maxC + minC) / 2f
                val delta = maxC - minC
                val s = if (delta == 0f) 0f
                    else delta / (1f - abs(2f * l - 1f)).coerceAtLeast(1e-4f)
                if (s >= 0.18f && l >= 0.12f && l <= 0.88f) {
                    val hue = hueOf(pr, pg, pb, maxC, delta)
                    val hueIdx = (hue / 30f).toInt().coerceIn(0, 11)
                    val satIdx = when {
                        s < 0.40f -> 0
                        s < 0.65f -> 1
                        else -> 2
                    }
                    val weight = (0.5f + s).toDouble()
                    weights[hueIdx][satIdx] += weight
                    sumR[hueIdx][satIdx] += pr * weight
                    sumG[hueIdx][satIdx] += pg * weight
                    sumB[hueIdx][satIdx] += pb * weight
                }
            }
            x += stepX
        }
        y += stepY
    }
    var bestHue = -1
    var bestSat = -1
    var bestWeight = 0.0
    for (hi in 0 until 12) {
        for (si in 0 until 3) {
            if (weights[hi][si] > bestWeight) {
                bestWeight = weights[hi][si]
                bestHue = hi
                bestSat = si
            }
        }
    }
    if (bestHue < 0 || bestWeight <= 0.0) return AccentColors(Amber, AmberDeep)

    val avgR = (sumR[bestHue][bestSat] / bestWeight).toFloat()
    val avgG = (sumG[bestHue][bestSat] / bestWeight).toFloat()
    val avgB = (sumB[bestHue][bestSat] / bestWeight).toFloat()
    val avgMax = maxOf(avgR, avgG, avgB)
    val avgMin = minOf(avgR, avgG, avgB)
    val avgL = (avgMax + avgMin) / 2f
    val avgDelta = avgMax - avgMin
    val avgS = if (avgDelta == 0f) 0f
        else avgDelta / (1f - abs(2f * avgL - 1f)).coerceAtLeast(1e-4f)
    val hue = if (avgDelta == 0f) (bestHue + 0.5f) * 30f
        else hueOf(avgR, avgG, avgB, avgMax, avgDelta)

    val lMin = if (light) 0.30f else 0.34f
    val lMax = if (light) 0.44f else 0.56f
    val sat = avgS.coerceIn(0.25f, 0.60f)
    val lum = avgL.coerceIn(lMin, lMax)
    val accent = hslToColor(hue, sat, lum)
    val deep = hslToColor(hue, sat, (lum - 0.14f).coerceIn(0.12f, lMax))
    return AccentColors(accent, deep)
}

private fun hueOf(r: Float, g: Float, b: Float, maxC: Float, delta: Float): Float {
    if (delta == 0f) return 0f
    val raw = when (maxC) {
        r -> 60f * (((g - b) / delta) % 6f)
        g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    return if (raw < 0f) raw + 360f else raw
}

private fun hslToColor(hueDeg: Float, saturation: Float, lightness: Float): Color {
    val h = ((hueDeg % 360f) + 360f) % 360f
    val s = saturation.coerceIn(0f, 1f)
    val l = lightness.coerceIn(0f, 1f)
    val c = (1f - abs(2f * l - 1f)) * s
    val hp = h / 60f
    val x = c * (1f - abs(hp % 2f - 1f))
    val (r1, g1, b1) = when {
        hp < 1f -> Triple(c, x, 0f)
        hp < 2f -> Triple(x, c, 0f)
        hp < 3f -> Triple(0f, c, x)
        hp < 4f -> Triple(0f, x, c)
        hp < 5f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = l - c / 2f
    fun channel(v: Float): Int = ((v + m).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
    return Color(channel(r1), channel(g1), channel(b1))
}
