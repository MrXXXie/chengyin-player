package dev.localaudio.player.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.*

// Two bounded layers. A newer request cancels both the pending load and the animation.
@Composable
internal fun SleeveMotion(id:Long, uri:Uri?, file:String?, direction:Int, reduced:Boolean, tone:Color) {
    val load = rememberSleeveLoader()
    var front by remember { mutableStateOf(peekSleeve(id,uri,file)) }
    var opening by remember { mutableStateOf(true) }
    var upgrade by remember { mutableStateOf(false) }
    var back by remember { mutableStateOf<Bitmap?>(null) }
    var sign by remember { mutableIntStateOf(1) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(id,uri,file,reduced,load) {
        val initial=opening
        opening=false
        if (progress.value < .5f && back != null) front = back
        back = null
        progress.snapTo(1f)
        val pending = async { load(id,uri,file) }
        // Do not leave a previous track's image under new credits on slow SAF providers.
        if ((!initial && reduced) || id < 0) front = null
        if (!initial && front != null && withTimeoutOrNull(150L) { pending.join(); true } != true) front = null
        val next = pending.await()
        ensureActive()
        if (next === front || reduced || next == null) {
            front = next
            return@LaunchedEffect
        }
        upgrade = initial && front!=null
        sign = if(upgrade) 0 else direction
        back = front
        progress.snapTo(0f)
        front = next
        try {
            progress.animateTo(1f,tween(if(upgrade) 155 else 390,easing=FastOutSlowInEasing))
        } finally {
            if (isActive) back = null
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds(),contentAlignment=Alignment.Center) {
        if (front == null) {
            Box(Modifier.matchParentSize().background(Brush.linearGradient(
                listOf(tone.copy(alpha=.4f), Color(0xff182036),tone.copy(alpha=.16f)))))
            Icon(Icons.Rounded.GraphicEq,null,Modifier.fillMaxSize(.31f),tone)
        }
        back?.let { bitmap ->
            Image(remember(bitmap){bitmap.asImageBitmap()},null,Modifier.matchParentSize().graphicsLayer {
                val f = progress.value
                translationX = -sign * size.width * .065f * f
                scaleX = if(upgrade) 1f else 1f + .14f*f
                scaleY = scaleX
            },contentScale=ContentScale.Crop)
        }
        front?.let { bitmap ->
            Image(remember(bitmap){bitmap.asImageBitmap()},null,Modifier.matchParentSize().graphicsLayer {
                val left = 1f-progress.value
                alpha = 1f-left
                translationX = sign * size.width * .095f * left
                scaleX = if(upgrade) 1f else 1f + .20f*left
                scaleY = scaleX
            },contentScale=ContentScale.Crop)
        }
    }
}
