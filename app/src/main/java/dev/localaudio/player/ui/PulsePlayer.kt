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
import dev.localaudio.player.playback.PlayMode
import kotlin.math.abs

private val Ink = Color(0xE6101013)
private val Snow = Color(0xFFF5F6F8)

@Composable
internal fun PulseDock(library: () -> Unit, eq: () -> Unit, search: () -> Unit, menu: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(Color(0xF21A1A1D)),
        horizontalArrangement = Arrangement.SpaceEvenly) {
        PulseKey(Icons.Rounded.GridView, "曲库分类", library)
        PulseKey(Icons.Rounded.Equalizer, "调音台", eq)
        PulseKey(Icons.Rounded.Search, "搜索曲库", search)
        PulseKey(Icons.Rounded.Menu, "菜单与设置", menu)
    }
}

@Composable
private fun PulseKey(icon: ImageVector, label: String, action: (() -> Unit)?,
                     side: Dp = 48.dp, disc: Dp = 0.dp, selected: Boolean = false) {
    IconButton(onClick = { action?.invoke() }, enabled = action != null, modifier = Modifier.size(side)) {
        Box(Modifier.size(if (disc > 0.dp) disc else side)
            .background(if (disc > 0.dp) Color(0xF2050506) else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center) {
            Crossfade(icon, animationSpec = tween(150), label = "glyph") {
                Icon(it, label, Modifier.size(if (side > 64.dp) 48.dp else if (side > 50.dp) 30.dp else 24.dp),
                    tint = when {
                        action == null -> Snow.copy(.35f)
                        selected -> Color(0xFFFFCA70)
                        else -> Snow
                    })
            }
        }
    }
}

@Composable
internal fun PulsePlayer(
    t: Transport, id: Long, uri: Uri?, file: String?, cover: Modifier,
    title: String, artist: String, album: String, summary: String,
    position: Long, duration: Long, accent: Color, dock: @Composable () -> Unit,
    canSeek: Boolean, seek: (Long) -> Unit, back: () -> Unit, lyrics: () -> Unit,
    albumLink:(()->Unit)?, artistLinks:List<String>, artistLink:(String)->Unit, folderLink:(()->Unit)?,
    usb:Boolean, dsd:Boolean, unobscured:Boolean, advancing:Boolean, info: () -> Unit, more: () -> Unit, appearance: () -> Unit
) {
    val module=rememberSignalModule(id,usb,dsd,advancing,title,t)
    val analysis=module?.open==true
    val reduced=rememberReduceMotion()
    val tint by animateColorAsState(accent, tween(if(reduced) 0 else 500), label = "sleeveTint")
    val ink = if (LocalLook.current==4) rememberSleeveInk(rememberArtworkBitmap(id,uri,coverFile=file)) else null
    val glow = lerp(ink?.primary ?: tint, Snow,.44f)
    val low = lerp(Color(0xFF0C1017),ink?.third ?: tint,.17f)
    val high = lerp(Color(0xFF181720),ink?.second ?: tint,.39f)
    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(
        listOf(high.copy(.45f),low.copy(.76f),low.copy(.96f))))
        .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 8.dp, vertical = 5.dp)) {
        if (ink != null) {
            DotPrint(ink,Modifier.align(Alignment.BottomEnd).size(180.dp).graphicsLayer { alpha = .20f })
        }
        val wide = maxWidth > maxHeight && maxWidth >= 548.dp
        val side = if (wide) minOf(maxWidth * .49f, maxHeight)
            else minOf(maxWidth, (maxHeight - 285.dp).coerceAtLeast(148.dp), 550.dp)
        val art: @Composable () -> Unit = {
            val live by rememberUpdatedState(t)
            val goBack by rememberUpdatedState(back)
            val drag = LocalPlayerPull.current?.takeIf { !it.opening }
            val goLyrics by rememberUpdatedState(lyrics)
            var shift by remember(id) { mutableStateOf(Offset.Zero) }
            var hint by remember(id) { mutableStateOf("") }
            val dx by animateFloatAsState(if(reduced) 0f else shift.x, spring(stiffness = Spring.StiffnessMedium), label = "swipe")
            val dy by animateFloatAsState(if(reduced) 0f else shift.y, spring(stiffness = Spring.StiffnessMedium), label = "pull")
            Box(cover.size(side).graphicsLayer {
                translationX=dx
                translationY=dy
                scaleX=1f-(abs(dy)/size.height.coerceAtLeast(1f)).coerceAtMost(.09f)
                scaleY=scaleX
            }
                .clip(RoundedCornerShape(18.dp)).background(Color(0xFF252934))
                .pointerInput(id, drag) {
                    var x = 0f
                    var y = 0f
                    val threshold = 48.dp.toPx()
                    var horizontal:Boolean?=null
                    fun release() { shift=Offset.Zero; hint="" }
                    detectDragGestures(onDragStart = { x=0f; y=0f; horizontal=null; drag?.reset() },
                        onDragCancel = { release(); drag?.reset() },
                        onDragEnd = {
                            release()
                            if(horizontal==true) {
                                if(x < -threshold) live.next?.invoke()
                                else if(x > threshold) live.previous?.invoke()
                            } else if(horizontal==false) {
                                if (drag != null && y > 0f) drag.finish(goBack)
                                else if(y>threshold) goBack()
                                else if(y < -threshold && id>=0) goLyrics()
                            }
                        }) { change,delta ->
                            change.consume()
                            x+=delta.x
                            y+=delta.y
                            if(horizontal==null && maxOf(abs(x),abs(y))>viewConfiguration.touchSlop)
                                horizontal=abs(x)>abs(y)
                            val distance=if(horizontal==true) x else y
                            val travel=(distance*.28f).coerceIn(-threshold,threshold)
                            if (horizontal == false) drag?.move(change.uptimeMillis, y)
                            shift=if(horizontal==true) Offset(travel,0f)
                                else if (drag != null && y > 0) Offset.Zero else Offset(0f,travel)
                            hint=when {
                                horizontal == false && y > 0f && drag != null -> if (drag.ready()) "松开 · 返回" else ""
                                horizontal==null || abs(distance)<=threshold -> ""
                                horizontal==true && x<0 -> if(live.next!=null) "松开 · 下一首" else "已到末尾"
                                horizontal==true -> if(live.previous!=null) "松开 · 上一首" else "已到开头"
                                y>0 -> "松开 · 返回"
                                id>=0 -> "松开 · 歌词"
                                else -> ""
                            }
                        }
                }.combinedClickable(onClick = back, onClickLabel = "返回曲库",
                    onLongClick = appearance, onLongClickLabel = "播放页外观")) {
                val previousIndex=remember { mutableIntStateOf(t.index) }
                val direction=remember(id) { if(t.index<previousIndex.intValue) -1 else 1 }
                SideEffect { previousIndex.intValue=t.index }
                SleeveMotion(id,uri,file,direction,reduced,glow)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Transparent, Color.Black.copy(.35f)))))
                if(module?.pinned==true && !analysis && unobscured && t.playing && !dsd && id>=0 && !reduced && side>=228.dp) {
                    Box(Modifier.align(Alignment.TopStart).padding(12.dp)
                        .graphicsLayer { alpha=if(hint.isBlank()) 1f else 0f }) {
                        SleeveSpectrum(id,usb,glow,side*.65f)
                    }
                }
                if(hint.isNotEmpty()) Text(hint,Modifier.align(Alignment.TopCenter).padding(top=12.dp)
                    .background(Ink,CircleShape).padding(horizontal=16.dp,vertical=8.dp),
                    color=Snow,fontSize=13.sp,fontWeight=FontWeight.Bold)
                val credit = LocalPlayerReveal.current
                Column(Modifier.align(Alignment.BottomStart).padding(6.dp).then(
                    if (credit == null) Modifier else Modifier.graphicsLayer {
                        translationY = (1f - PlayerEase.transform(credit.value.coerceIn(0f, 1f))) * 12.dp.toPx()
                    }
                )) {
                    Text(title.ifBlank { "从曲库选择歌曲" },
                        Modifier.clip(CircleShape).background(Ink).padding(horizontal = 12.dp, vertical = 4.dp),
                        color = Snow, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    val creditScroll=rememberScrollState()
                    LaunchedEffect(id) { creditScroll.scrollTo(0) }
                    Row(Modifier.padding(top=3.dp).clip(RoundedCornerShape(16.dp)).background(Ink)
                        .horizontalScroll(creditScroll),verticalAlignment=Alignment.CenterVertically) {
                        if(artistLinks.isNotEmpty()) artistLinks.forEach { name ->
                            SleeveLink(name,"查看歌手") { artistLink(name) }
                        } else if(artist.isNotBlank()) SleeveLink(artist,"",null)
                        if(album.isNotBlank()) {
                            if(artistLinks.isNotEmpty() || artist.isNotBlank()) Text("·",color=Snow.copy(.7f))
                            SleeveLink(album,"查看专辑",albumLink)
                        }
                        if(folderLink!=null) IconButton(folderLink,Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.Folder,"打开所在文件夹",Modifier.size(19.dp),tint=Snow)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.clip(CircleShape).background(if (TextPrimary.luminance() > .5f) Ink else Snow.copy(.95f))) {
                            ListeningActions(id)
                        }
                        Spacer(Modifier.weight(1f))
                        Box(Modifier.background(Ink, CircleShape)) {
                            PulseKey(Icons.Rounded.MoreVert, "曲目操作", if (id >= 0) more else appearance)
                        }
                    }
                }
            }
        }
        val reveal = LocalPlayerReveal.current
        val controls: @Composable (Modifier) -> Unit = { modifier ->
            val panel = if (reveal == null) modifier else modifier.graphicsLayer {
                val t = PlayerEase.transform(((reveal.value - .10f) / .90f).coerceIn(0f, 1f))
                translationY = (1f - t) * 22.dp.toPx()
                alpha = .35f + .65f * t
            }
            Column(panel, horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(Modifier.background(Ink.copy(.42f), CircleShape)) {
                        PulseKey(Icons.Rounded.Subtitles, "歌词", if (id >= 0) lyrics else null)
                        if(module!=null) PulseKey(Icons.Rounded.GraphicEq, "信号分析", module.show)
                    }
                    Text(if (t.index in t.rows.indices) "${t.index+1} / ${t.rows.size}" else "队列",
                        Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = t.show)
                            .wrapContentSize().background(Ink.copy(.54f), CircleShape)
                            .padding(horizontal = 10.dp, vertical = 3.dp), color = Snow,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                    Row(Modifier.background(Ink.copy(.42f), CircleShape)) {
                        PulseKey(if (t.mode == PlayMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            "循环模式，" + t.mode.label, { t.change(when(t.mode) {
                                PlayMode.ALL -> PlayMode.ONE
                                PlayMode.ONE -> PlayMode.ORDER
                                else -> PlayMode.ALL
                            }) }, selected = t.mode == PlayMode.ALL || t.mode == PlayMode.ONE)
                        PulseKey(Icons.Rounded.Shuffle, "随机播放", {
                            t.change(if (t.mode == PlayMode.SHUFFLE) PlayMode.ORDER else PlayMode.SHUFFLE)
                        }, selected = t.mode == PlayMode.SHUFFLE)
                    }
                }
                PulseTimeline(Modifier.weight(1f).fillMaxWidth(), t, id, uri, position, duration, canSeek, seek, glow, advancing, unobscured && !analysis)
                Text(summary, Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = info)
                    .wrapContentSize().background(Ink.copy(.66f), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                    fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = Snow)
                dock()
            }
        }
        if (wide) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            art()
            Spacer(Modifier.width(12.dp))
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val h = maxOf(maxHeight, 300.dp)
                Column(Modifier.verticalScroll(rememberScrollState())) { controls(Modifier.height(h)) }
            }
        } else {
            val h = maxOf(300.dp, maxHeight - side)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally) {
                art()
                controls(Modifier.height(h).widthIn(max = 550.dp))
            }
        }
    }
}

@Composable
private fun SleeveLink(name:String, label:String, action:(()->Unit)?) {
    Text(name,Modifier.then(if(action==null) Modifier else Modifier.clickable(onClickLabel=label,onClick=action))
        .heightIn(min=48.dp).wrapContentHeight().padding(horizontal=12.dp),
        color=Snow,fontWeight=FontWeight.SemiBold,fontSize=13.sp,maxLines=1)
}

@Composable
private fun PulseTimeline(modifier: Modifier, t: Transport, id: Long, uri: Uri?, position: Long,
                          duration: Long, canSeek: Boolean, seek: (Long) -> Unit, glow:Color, advancing:Boolean, visible:Boolean) {
    val enabled = canSeek && duration > 0
    Column(modifier,verticalArrangement=Arrangement.SpaceEvenly,horizontalAlignment=Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(),Arrangement.SpaceEvenly,Alignment.CenterVertically) {
            PulseKey(Icons.Rounded.Replay10, "后退十秒", if (enabled) ({ seek((position-10000).coerceAtLeast(0)) }) else null, disc=42.dp)
            PulseKey(Icons.Rounded.SkipPrevious, "上一首", t.previous, disc=48.dp)
            PulseKey(if(t.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                if(t.playing) "暂停" else "播放",t.toggle.takeIf { t.rows.isNotEmpty() },60.dp,60.dp)
            PulseKey(Icons.Rounded.SkipNext, "下一首",t.next,disc=48.dp)
            PulseKey(Icons.Rounded.Forward10, "前进十秒", if (enabled) ({ seek((position+10000).coerceAtMost(duration)) }) else null,disc=42.dp)
        }
        PlayerSeekRail(id,uri,position,duration,advancing,enabled,glow,Snow,seek,visible,t.index)
    }
}
