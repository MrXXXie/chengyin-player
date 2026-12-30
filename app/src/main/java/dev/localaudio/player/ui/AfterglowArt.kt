package dev.localaudio.player.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.localaudio.player.ui.theme.*

import android.graphics.Bitmap
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.translate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sin
import kotlin.math.cos

internal data class SleeveInk(val primary:Color, val second:Color, val third:Color,
                              val dots:FloatArray = FloatArray(0))

private val dusk = SleeveInk(Color(0xFFFF89BC), Color(0xFF9984FA), Color(0xFF5DDACF))

// Bin a tiny cached cover by hue. Neutral covers use the default ink with their own luminance map.
private fun sampleInk(bitmap: Bitmap): SleeveInk {
    if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return dusk
    val side = 32
    val light = FloatArray(side * side)
    val hsv = FloatArray(3)
    val weight = FloatArray(12)
    val sat = FloatArray(12)
    val hue = FloatArray(12)
    for (i in light.indices) {
        val c = bitmap.getPixel(i % side * bitmap.width / side, i / side * bitmap.height / side)
        android.graphics.Color.colorToHSV(c,hsv)
        light[i] = .18f + hsv[2] * .82f
        if (hsv[1] < .12f || hsv[2] < .12f || c ushr 24 < 128) continue
        val b = (hsv[0]/30f).toInt().coerceIn(0,11)
        val w = hsv[1]*hsv[2]
        weight[b] += w
        sat[b] += w*hsv[1]
        hue[b] += w*hsv[0]
    }
    val chosen = mutableListOf<Int>()
    for (b in weight.indices.sortedByDescending { weight[it] }) {
        if (weight[b] > 0f && chosen.none { kotlin.math.abs(it-b) in listOf(1,11) }) chosen.add(b)
        if (chosen.size == 3) break
    }
    if (chosen.isEmpty()) return dusk.copy(dots = light)
    fun tone(i:Int):Color {
        val b = chosen.getOrNull(i) ?: chosen.first()
        val shift = if (i < chosen.size) 0f else if (i == 1) 42f else 312f
        return Color.hsv((hue[b]/weight[b]+shift)%360f, (sat[b]/weight[b]).coerceIn(.35f,.64f), .98f)
    }
    return SleeveInk(tone(0), tone(1), tone(2), light)
}

@Composable
internal fun rememberSleeveInk(bitmap: Bitmap?): SleeveInk {
    val palette by produceState(dusk, bitmap) {
        value = if (bitmap == null) dusk else withContext(Dispatchers.Default) {
            try { sampleInk(bitmap) } catch (_: IllegalStateException) { dusk }
        }
    }
    val duration = if (rememberReduceMotion()) 0 else 640
    val a by animateColorAsState(palette.primary, tween(duration), label = "coverMain")
    val b by animateColorAsState(palette.second, tween(duration), label = "coverSecond")
    val c by animateColorAsState(palette.third, tween(duration), label = "coverThird")
    return SleeveInk(a,b,c,palette.dots)
}

@Composable
internal fun DotPrint(ink:SleeveInk, modifier:Modifier) {
    Canvas(modifier) {
        val pitch = size.minDimension / 32f
        for (y in 0 until 32) for (x in 0 until 32) {
            val f = x/31f
            val brightness = ink.dots.getOrNull(y*32+x) ?: (.64f + .32f * sin(x*.32f + y*.25f))
            drawCircle(lerp(ink.primary,ink.second,y/40f).copy(alpha=.16f+.84f*f),
                pitch*(.1f + .38f * brightness)*(.32f+.68f*f), Offset((x+.5f)*pitch,(y+.5f)*pitch))
        }
    }
}

@Composable
internal fun FlowingLight(ink:SleeveInk, moving:Boolean, modifier:Modifier) {
    val reduced = rememberReduceMotion()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = moving && !reduced && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val delta = now - previous
            if (delta < 32_000_000L) continue
            previous = now
            phase = (phase + delta.coerceAtMost(80_000_000L) / 19_000_000_000f) % 1f
        }
    }
    val base = Obsidian
    Spacer(modifier.drawWithCache {
        val radius = size.maxDimension.coerceAtLeast(1f)*.78f
        val origin = Offset(radius,radius)
        val area = Size(radius*2,radius*2)
        fun bloom(color:Color) = Brush.radialGradient(
            listOf(color.copy(.52f),color.copy(0f)),origin,radius)
        val a = bloom(ink.primary)
        val b = bloom(ink.second)
        val c = bloom(ink.third)
        val d = bloom(lerp(ink.primary,ink.third,.5f))
        val veil = Brush.horizontalGradient(listOf(base.copy(.12f),base.copy(.46f),base.copy(.12f)))
        onDrawBehind {
            drawRect(base)
            val t = phase*6.283185f
            fun wash(brush:Brush,x:Float,y:Float) {
                translate(size.width*x-radius,size.height*y-radius) { drawRect(brush,size=area) }
            }
            wash(a,.25f+.22f*cos(t),.12f+.21f*sin(t))
            wash(b,.86f+.19f*sin(t),.48f+.21f*cos(t))
            wash(c,.22f+.26f*sin(t),.89f+.19f*cos(t))
            wash(d,.48f+.48f*cos(t*2f),.52f+.36f*sin(t))
            drawRect(veil)
        }
    })
}
