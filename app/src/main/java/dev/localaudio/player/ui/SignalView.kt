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

import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.saveable.rememberSaveable
import dev.localaudio.player.audio.*
import kotlinx.coroutines.*
import kotlin.math.*

@Composable
internal fun SignalView(id:Long, usb:Boolean, dsd:Boolean, active:Boolean, title:String,
    controls:@Composable ()->Unit, close:()->Unit) {
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        SyncDialogBars()
        Column(Modifier.fillMaxSize().background(Obsidian).windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal=16.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("信号分析",fontSize=21.sp,fontWeight=FontWeight.Bold,color=TextPrimary)
                    Text(title,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=TextSecondary)
                }
                IconButton(close) { Icon(Icons.Rounded.Close,"收起",tint=TextPrimary) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
                if(lifecycle.isAtLeast(Lifecycle.State.STARTED)) key(id,usb,dsd,active) {
                    when {
                        dsd -> Text("DSD 直通不解析为 PCM，无法显示频谱和电平。",Modifier.padding(vertical=30.dp),color=TextSecondary)
                        !active -> Text("开始播放 PCM 音乐后显示实时信号",Modifier.padding(vertical=30.dp),color=TextSecondary)
                        else -> ScopeReadout(usb)
                    }
                }
            }
            controls()
        }
    }
}

@Composable
private fun ScopeReadout(usb:Boolean) {
    var system by remember { mutableStateOf<Pair<List<Float>,SpectrumStore.Levels>?>(null) }
    if (!usb) LaunchedEffect(Unit) {
        val tap=SystemScope()
        SystemScope.visible=tap
        try {
            withContext(Dispatchers.Default) {
                var analyzer:SpectrumAnalyzer?=null
                var last:SystemScope.Block?=null
                while(isActive) {
                    val block=tap.latest()
                    if(block!=null && block!==last) {
                        if(last?.rate!=block.rate || block.time-last.time !in 1..200000L)
                            analyzer=SpectrumAnalyzer(block.rate)
                        system=tap.measure(block,analyzer!!)
                        last=block
                    }
                    delay(32)
                }
            }
        } finally { if(SystemScope.visible===tap) SystemScope.visible=null }
    }
    val bands=if(usb) SpectrumStore.bands.collectAsStateWithLifecycle().value else system?.first.orEmpty()
    val level=if(usb) SpectrumStore.levels.collectAsStateWithLifecycle().value else system?.second
    var fresh by remember { mutableStateOf(false) }
    var highest by remember { mutableFloatStateOf(0f) }
    val history=remember { ArrayDeque<List<Float>>() }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(level) {
        if(level!=null) {
            highest=max(highest,level.peak)
            if(history.size>=96) history.removeFirst()
            history.addLast(bands)
            revision++
            fresh=true
            delay(600)
            fresh=false
            history.clear()
            revision++
        }
    }
    var waterfall by rememberSaveable { mutableStateOf(false) }
    val ink=if(TextPrimary.luminance()>.5f) Color(0xff72eedb) else Color(0xff00685e)
    Text(if(usb)"USB PCM · 送出样本" else "系统路径 · 解码 PCM",Modifier.padding(top=14.dp),color=ink)
    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        FilterChip(!waterfall,{waterfall=false},{Text("实时频谱")})
        FilterChip(waterfall,{waterfall=true},{Text("频谱瀑布")})
    }
    Box(Modifier.fillMaxWidth().height(202.dp).clip(RoundedCornerShape(15.dp)).background(Surface1)) {
        Canvas(Modifier.fillMaxSize().padding(10.dp)) {
            for(i in 1..4) drawLine(TextGrid,Offset(0f,i*size.height/5),Offset(size.width,i*size.height/5))
            if(!fresh || bands.isEmpty()) return@Canvas
            val step=size.width/bands.size
            if(waterfall) {
                if(revision!=0) {
                    val h=size.height/96
                    history.forEachIndexed { row,values ->
                        values.forEachIndexed { i,v ->
                            drawRect(lerp(ink,Color(0xffffaa41),v*v).copy(alpha=v.coerceIn(0f,1f)),
                                Offset(i*step,(96-history.size+row)*h),Size(step+1,h+1))
                        }
                    }
                }
            } else bands.forEachIndexed { i,v ->
                val h=size.height*v.coerceIn(0f,1f)
                drawRoundRect(ink,Offset(i*step,size.height-h),Size(step*.78f,h),CornerRadius(3f))
            }
        }
        if(!fresh) Text("等待有效 PCM 样本",Modifier.align(Alignment.Center),color=TextSecondary)
    }
    Text("低频                     28 频带 · 相对强度                     高频",Modifier.fillMaxWidth().padding(vertical=8.dp),
        color=TextSecondary,fontSize=11.sp,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
    fun db(v:Float)=if(v>0) 20f*log10(v) else Float.NEGATIVE_INFINITY
    fun display(v:Float)=if(!fresh) "—" else if(v<=0) "−∞ dBFS" else "%.1f dBFS".format(db(v))
    for((label,v) in listOf("RMS · 有效值" to (level?.rms?:0f),"Peak · 样本峰值" to (level?.peak?:0f))) {
        Row(Modifier.fillMaxWidth().padding(vertical=9.dp)) {
            Text(label,Modifier.weight(1f),color=TextPrimary)
            Text(display(v),color=TextPrimary)
        }
        LinearProgressIndicator(progress={if(fresh)((db(v)+72)/72).coerceIn(0f,1f) else 0f},
            modifier=Modifier.fillMaxWidth().height(7.dp),color=if(v>=1) Color.Red else ink,trackColor=Surface3)
    }
    TextButton({highest=0f}) { Text("采样峰值保持  "+display(highest)+"  ·  重置",color=ink) }
    Text("电平表范围 −72 至 0 dBFS，取自采样窗口。无法据此判断 DAC 实际输出或声压。",color=TextSecondary,fontSize=12.sp)
}
private val TextGrid=Color(0x28888888)
