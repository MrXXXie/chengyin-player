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

import android.net.Uri
import kotlin.math.abs
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity

@Composable
internal fun AfterglowLyrics(title:String, artist:String, lines:List<LyricLine>, plain:List<String>,
    id:Long, uri:Uri?, file:String?, position:Long, duration:Long, moving:Boolean,
    seek:((Long)->Unit)?, controls:@Composable ()->Unit, lookup:@Composable ()->Unit, tools:@Composable ()->Unit, offsetMs:Int, close:()->Unit) {
    val ink = rememberSleeveInk(rememberArtworkBitmap(id,uri,coverFile=file))
    val light = TextPrimary.luminance() < .5f
    val bright = lerp(ink.primary, if (light) Color.Black else Color.White, if(light) .62f else .52f)
    val prefs = rememberPrefs("lyrics")
    var drift by rememberSaveable { mutableStateOf(prefs.getBoolean("drift",true)) }
    var words by rememberSaveable { mutableStateOf(prefs.getBoolean("sweep",true)) }
    var layers by rememberSaveable { mutableStateOf(prefs.getBoolean("layers",true)) }
    val hasExtra = remember(lines) { lines.any { it.secondary.isNotEmpty() } }
    val state = rememberLazyListState()
    val reduced = rememberReduceMotion()
    val dragged by state.interactionSource.collectIsDraggedAsState()
    var following by rememberSaveable(id) { mutableStateOf(true) }
    var focus by rememberSaveable { mutableStateOf(false) }
    val focused = focus && (lines.isNotEmpty() || plain.isNotEmpty())
    androidx.activity.compose.BackHandler(focused) { focus=false }
    val total = duration.coerceAtLeast(1)
    var drag by remember(id,duration,seek!=null) { mutableStateOf<Float?>(null) }
    val shown = drag?.let { (it.toDouble()*total).toLong() } ?: position
    val lyricClock=shown-offsetMs
    val playing = lines.binarySearchBy(lyricClock) { it.timeMs }.let { if (it < 0) -it - 2 else it }
    LaunchedEffect(dragged) { if (dragged && lines.isNotEmpty()) following = false }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        FlowingLight(ink,moving && drift,Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            listOf(Obsidian.copy(.60f),Obsidian.copy(.24f),Obsidian.copy(.62f)))))
        val wide = maxWidth >= 580.dp && maxWidth > maxHeight
        val compact = maxHeight < 420.dp
        val side = if (wide) minOf(maxWidth*.32f, maxHeight*.43f) else 50.dp
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                IconButton(close) { Icon(Icons.Rounded.KeyboardArrowDown,"收起歌词",tint=TextPrimary) }
                Text(if(focused || compact) title else "沉浸歌词",Modifier.weight(1f),fontWeight=FontWeight.Bold,
                    overflow=TextOverflow.Ellipsis,color=TextPrimary,maxLines=1)
                if(lines.isNotEmpty() || plain.isNotEmpty()) IconButton({drag=null;focus=!focus}) {
                    Icon(if(focused) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                        if(focused) "显示歌词工具" else "专注阅读",tint=bright)
                }
                if(!focused) Row(Modifier.widthIn(max=190.dp).horizontalScroll(rememberScrollState()),
                    verticalAlignment=Alignment.CenterVertically) {
                if(compact && !wide) Box(Modifier.width(128.dp)) { tools() }
                lookup()
                if (hasExtra) TextButton({layers=!layers; prefs.edit().putBoolean("layers",layers).apply()}) {
                    Text(if (layers) "多行" else "单行",color=bright)
                }
                if(lines.isNotEmpty()) TextButton({words=!words; prefs.edit().putBoolean("sweep",words).apply()}) {
                    Text(if (words) "逐字" else "逐行",color=bright)
                }
            }
            }
            val heading: @Composable () -> Unit = {
                Column(Modifier.padding(horizontal=12.dp),horizontalAlignment=if(wide) Alignment.CenterHorizontally else Alignment.Start) {
                    Text(title,color=TextPrimary,fontSize=if (wide) 21.sp else 17.sp,fontWeight=FontWeight.Bold,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(artist,color=TextSecondary,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
            }
            val cover: @Composable () -> Unit = {
                TrackArtwork(id,uri,side,if(wide)16.dp else 10.dp,Modifier.clickable(onClickLabel="切换背景流动") {
                    drift=!drift
                    prefs.edit().putBoolean("drift",drift).apply()
                },file)
            }
            if(!wide && !focused && !compact) tools()
            if(!wide && !focused && !compact) Row(Modifier.fillMaxWidth().padding(horizontal=22.dp,vertical=6.dp),
                verticalAlignment=Alignment.CenterVertically) { cover(); heading() }
            Row(Modifier.weight(1f).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                if(wide && !focused) Column(Modifier.fillMaxWidth(.40f).verticalScroll(rememberScrollState()),
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    tools()
                    cover()
                    Spacer(Modifier.height(8.dp))
                    heading()
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                    val spacing = maxHeight*.36f
                    val margin = with(LocalDensity.current) { spacing.roundToPx() }
                    LaunchedEffect(playing,following,margin,layers,words,lines,reduced) {
                        if (following && lines.isNotEmpty()) {
                            val target = playing.coerceAtLeast(0)
                            if (reduced || drag!=null || abs(target-state.firstVisibleItemIndex)>5) state.scrollToItem(target)
                            else state.animateScrollToItem(target)
                        }
                    }
                    if (lines.isEmpty() && plain.isEmpty()) {
                        Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally) {
                            DotPrint(ink,Modifier.size(if(compact)64.dp else 122.dp))
                            Text("暂无歌词",color=TextPrimary,fontSize=18.sp,fontWeight=FontWeight.Bold)
                            Text("点击顶部搜索按钮在线找歌词",color=TextSecondary,fontSize=13.sp)
                        }
                    } else LazyColumn(Modifier.fillMaxSize(),state=state,
                        contentPadding=PaddingValues(start=22.dp,end=22.dp,top=if(lines.isEmpty())18.dp else spacing,
                            bottom=if(lines.isEmpty())18.dp else maxHeight*.58f),
                        verticalArrangement=Arrangement.spacedBy(if(compact) 10.dp else 19.dp)) {
                        if (lines.isEmpty()) items(plain.size) { i ->
                            Text(plain[i],Modifier.fillMaxWidth(),color=TextPrimary,textAlign=TextAlign.Center,
                                fontSize=19.sp,lineHeight=28.sp)
                        } else itemsIndexed(lines,key={_,l->l.timeMs}) { i, line ->
                            val active = i == playing
                            val distance = abs(i - playing.coerceAtLeast(0))
                            val opacity by animateFloatAsState(if(active) 1f else if(distance<2) .78f else .58f,
                                tween(if(reduced) 0 else 240), label="lyricFocus")
                            val zoom by animateFloatAsState(if(active) 1f else .89f,
                                tween(if(reduced) 0 else 270), label="lyricScale")
                            Column(Modifier.fillMaxWidth().graphicsLayer { alpha=opacity;scaleX=zoom;scaleY=zoom }
                                .then(if(seek!=null) Modifier.clickable(onClickLabel="跳转到这行歌词") {
                                    following=true
                                    seek(lyricTarget(line.timeMs,offsetMs,duration))
                                } else Modifier).heightIn(min = 48.dp).padding(vertical=6.dp)) {
                                if(active && words && line.text.length <= 64) {
                                    Box(Modifier.semantics { contentDescription = line.text }) {
                                        KaraokeLine(line,lyricClock,line.voice,highlight=bright,modifier=Modifier.fillMaxWidth())
                                    }
                                } else Text(line.text,Modifier.fillMaxWidth(),color=if(active) bright else TextPrimary,
                                    fontWeight=FontWeight.Bold,fontSize=22.sp,lineHeight=32.sp,
                                    textAlign=when(line.voice){1->TextAlign.Start;2->TextAlign.End;else->TextAlign.Center})
                                if(layers) line.secondary.forEach { caption ->
                                    Text(caption,Modifier.fillMaxWidth().padding(top=4.dp),color=TextPrimary.copy(.8f),
                                        textAlign=TextAlign.Center,fontSize=15.sp,lineHeight=22.sp)
                                }
                            }
                        }
                    }
                    if(!following && lines.isNotEmpty()) FilledTonalButton({following=true},Modifier.align(Alignment.BottomCenter)) {
                        Text("回到当前行")
                    }
                }
            }
            if(!focused) Row(Modifier.padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(formatMs(shown),color=if(drag!=null) bright else TextPrimary,fontSize=12.sp)
                Slider(value=drag ?: (position.toFloat()/total).coerceIn(0f,1f),
                    onValueChange={following=true;drag=it},modifier=Modifier.weight(1f).padding(horizontal=10.dp)
                        .pointerInput(id, duration, seek != null) {
                            // Observe before Slider handles the event. Never consume its touch or semantics.
                            val pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
                                var released = false
                                try {
                                    while (true) {
                                        val change = awaitPointerEvent(pass).changes.singleOrNull() ?: break
                                        if (change.id != down.id || change.isConsumed) break
                                        if (!change.pressed) {
                                            released = true
                                            break
                                        }
                                    }
                                } finally {
                                    if (!released) drag = null
                                }
                            }
                        },
                    enabled=seek!=null && duration>0,onValueChangeFinished={
                        drag?.let { seek?.invoke((it.toDouble()*total).toLong()) };drag=null
                    }, colors=SliderDefaults.colors(thumbColor=bright,activeTrackColor=bright))
                Text(formatMs(duration),color=TextPrimary,fontSize=12.sp)
            }
            if(!focused || !compact) controls()
        }
    }
}
