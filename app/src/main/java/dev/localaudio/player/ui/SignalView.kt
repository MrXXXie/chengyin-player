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
import kotlinx.coroutines.flow.collect
import kotlin.math.*

internal data class SignalModuleUi(val open: Boolean, val pinned: Boolean, val show: () -> Unit)

@Composable
internal fun rememberSignalModule(id:Long,usb:Boolean,dsd:Boolean,active:Boolean,title:String,t:Transport): SignalModuleUi? {
    val style = LocalLook.current
    if (!PlayerModules.on(LocalPlayerModules.current,style,PlayerModule.ANALYSIS)) return null
    val prefs = rememberPrefs("signal-view")
    val pinKey = "sleeveDotsStyle$style"
    var open by rememberSaveable(style) { mutableStateOf(false) }
    var pinned by remember(style) {
        mutableStateOf(prefs.getBoolean(pinKey,style in 3..4 && prefs.getBoolean("sleeveDots",false)))
    }
    if (open) SignalView(id,usb,dsd,active,title,pinned,{
        pinned=it; prefs.edit().putBoolean(pinKey,it).apply()
    },{ TransportBar(t,compact=true) }) { open=false }
    return SignalModuleUi(open,pinned){open=true}
}

@Composable
internal fun SignalView(id:Long, usb:Boolean, dsd:Boolean, active:Boolean, title:String,
    pinned:Boolean, pin:(Boolean)->Unit, controls:@Composable ()->Unit, close:()->Unit) {
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        SyncDialogBars()
        var expanded by rememberSaveable { mutableStateOf(false) }
        val prefs=rememberPrefs("signal-view")
        var size by remember { mutableStateOf(SignalSize.from(prefs.getString("panelSize",null))) }
        androidx.activity.compose.BackHandler(expanded) { expanded=false }
        Column(Modifier.fillMaxSize().background(Obsidian).windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal=16.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("信号分析",fontSize=21.sp,fontWeight=FontWeight.Bold,color=TextPrimary)
                    Text(title,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=TextSecondary)
                }
                if(!dsd) IconToggleButton(checked=pinned,onCheckedChange=pin,
                    modifier=Modifier.background(if(pinned) Surface3 else Color.Transparent,CircleShape)) {
                    Icon(Icons.Rounded.GraphicEq,"在播放封面显示点阵频谱",
                        tint=if(pinned) TextPrimary else TextSecondary)
                }
                IconButton({expanded=!expanded}) {
                    Icon(if(expanded) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                        if(expanded) "恢复面板" else "全屏图表",tint=TextPrimary)
                }
                IconButton(close) { Icon(Icons.Rounded.Close,"收起",tint=TextPrimary) }
            }
            val scroll=rememberScrollState()
            LaunchedEffect(expanded) { scroll.scrollTo(0) }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
              val chartHeight=if(expanded) (maxHeight-64.dp).coerceAtLeast(120.dp) else minOf(size.chart.dp, maxHeight.coerceAtLeast(112.dp))
              Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                if(!expanded && !dsd) {
                    Text("图表与封面频谱大小",color=TextSecondary,fontSize=12.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        SignalSize.values().forEach { next ->
                            FilterChip(size==next,{
                                size=next; prefs.edit().putString("panelSize",next.name).apply()
                            },{Text(next.label)})
                        }
                    }
                }
                val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
                if(lifecycle.isAtLeast(Lifecycle.State.STARTED)) key(id,usb,dsd,active) {
                    when {
                        dsd -> Text("DSD 直通不解析为 PCM，无法显示频谱和电平。",Modifier.padding(vertical=30.dp),color=TextSecondary)
                        !active -> Text("开始播放 PCM 音乐后显示实时信号",Modifier.padding(vertical=30.dp),color=TextSecondary)
                        else -> ScopeReadout(usb,expanded,chartHeight)
                    }
                }
            }
            }
            if(!expanded) controls()
        }
    }
}

private enum class Plot(val title:String) {
    FFT("频谱"), DOTS("点阵"), WATER("瀑布"), WAVE("波形"), PHASE("相位"), METERS("电平")
}

@Composable
internal fun SleeveSpectrum(id:Long,usb:Boolean,tone:Color,maxWidth:Dp) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val prefs=rememberPrefs("signal-view")
    val size=remember { SignalSize.from(prefs.getString("panelSize",null)) }
    if(lifecycle.isAtLeast(Lifecycle.State.RESUMED)) key(id,usb) {
        ScopeReadout(usb,false,size.sleeveHeight.dp,tone,minOf(maxWidth,size.sleeveWidth.dp))
    }
}

@Composable
private fun ScopeReadout(usb:Boolean,expanded:Boolean,chartHeight:Dp,sleeve:Color?=null,sleeveWidth:Dp=142.dp) {
    val prefs=rememberPrefs("signal-view")
    val plots=remember { Plot.values() }
    var mode by remember { mutableStateOf(plots.firstOrNull { it.name==prefs.getString("plot","") } ?: Plot.FFT) }
    var fps by remember { mutableIntStateOf(prefs.getInt("fps",24).coerceIn(10,40)) }
    var gain by remember { mutableFloatStateOf(prefs.getFloat("gain",1f).coerceIn(.5f,4f)) }
    var decay by remember { mutableFloatStateOf(prefs.getFloat("decay",2f).coerceIn(.5f,6f)) }
    var settings by remember { mutableStateOf(false) }
    var latest by remember { mutableStateOf<SpectrumStore.Levels?>(null) }
    var bands by remember { mutableStateOf(emptyList<Float>()) }
    val peaks=remember { FloatArray(SpectrumStore.BAND_COUNT) }
    val history=remember { ArrayDeque<List<Float>>() }
    var highest by remember { mutableFloatStateOf(0f) }
    val ink=if(TextPrimary.luminance()>.5f) Color(0xff72eedb) else Color(0xff00685e)
    val warm=if(TextPrimary.luminance()>.5f) Color(0xffffb76a) else Color(0xff934000)
    val tap=remember { SystemScope() }
    DisposableEffect(usb) {
        if(!usb) SystemScope.visible=tap
        onDispose { if(SystemScope.visible===tap) SystemScope.visible=null }
    }
    val limit = if(sleeve==null) fps else min(fps,20)
    val waterfall = rememberUpdatedState(mode==Plot.WATER && sleeve==null)
    LaunchedEffect(mode) { history.clear() }
    LaunchedEffect(limit,usb) {
        // Collecting levels enables the bounded USB meter. Do not invalidate Compose on every producer event.
        if(usb) launch { SpectrumStore.levels.collect { } }
        var analyzer:SpectrumAnalyzer?=null
        var last:SystemScope.Block?=null
        var epoch=tap.epoch
        var previous=if(usb) SpectrumStore.levels.value else null
        var tick=android.os.SystemClock.elapsedRealtime()
        while(isActive) {
            if(!usb && epoch!=tap.epoch) {
                epoch=tap.epoch
                latest=null
                last=null
                bands=emptyList()
                history.clear()
                peaks.fill(0f)
            }
            val block=if(usb) null else tap.latest()
            val usbLevel=if(usb) SpectrumStore.levels.value else null
            val sample=when {
                usbLevel!=null && usbLevel!==previous -> {
                    previous=usbLevel
                    SpectrumStore.bands.value to usbLevel
                }
                block!=null && block.epoch==epoch && block!==last -> {
                    val old=last
                    if(old==null || old.rate!=block.rate || block.time-old.time !in 1..200000L)
                        analyzer=SpectrumAnalyzer(block.rate)
                    last=block
                    withContext(Dispatchers.Default) { tap.measure(block,requireNotNull(analyzer)) }
                }
                else -> null
            }
            val now=android.os.SystemClock.elapsedRealtime()
            if(sample!=null && (usb || tap.epoch==epoch)) {
                val (raw,next)=sample
                val prev=latest
                if(prev==null || prev.window?.rate!=next.window?.rate || next.centerFrame<=prev.centerFrame ||
                    next.centerFrame-prev.centerFrame>(next.window?.rate ?: 48000)/2) {
                    history.clear()
                    peaks.fill(0f)
                    bands=emptyList()
                    highest=0f
                }
                val fall=decay*(now-tick).coerceAtLeast(1)/1000f
                val filtered=raw.mapIndexed { i,v -> max(v,(bands.getOrNull(i) ?: 0f)-fall) }
                filtered.forEachIndexed { i,v ->
                    if(i < peaks.size) peaks[i]=max(v,peaks[i]-fall*.4f)
                }
                if(waterfall.value) {
                    if(history.size>=96) history.removeFirst()
                    history.addLast(filtered)
                }
                highest=max(highest,next.peak)
                bands=filtered
                latest=next
                tick=now
            } else if((usb && usbLevel==null) || now-tick>600) {
                latest=null
                bands=emptyList()
                history.clear()
                peaks.fill(0f)
            }
            delay((1000L/limit).coerceAtLeast(25L))
        }
    }
    if(sleeve!=null) {
        if(latest?.window!=null && bands.isNotEmpty()) {
            Canvas(Modifier.width(sleeveWidth).height(chartHeight).clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(.66f)).padding(horizontal=9.dp,vertical=6.dp)) {
                dotBands(bands,peaks,gain,sleeve,Color.White,8)
            }
        }
        return
    }
    if(!expanded) Row(verticalAlignment=Alignment.CenterVertically) {
        Text(if(usb)"USB PCM · 输入窗口" else "系统路径 · 解码 PCM",Modifier.weight(1f),color=ink)
        TextButton({settings=!settings}) { Text(if(settings)"收起" else "显示设置") }
    }
    if(settings && !expanded) {
        Text("刷新上限 $fps fps · 仅影响显示",color=TextPrimary)
        Slider(fps.toFloat(),{fps=it.roundToInt()},valueRange=10f..40f,steps=5,
            onValueChangeFinished={prefs.edit().putInt("fps",fps).apply()})
        Text("图形灵敏度 ×%.1f".format(gain),color=TextPrimary)
        Slider(gain,{gain=it},valueRange=.5f..4f,onValueChangeFinished={prefs.edit().putFloat("gain",gain).apply()})
        Text("频谱回落 %.1f / 秒".format(decay),color=TextPrimary)
        Slider(decay,{decay=it},valueRange=.5f..6f,onValueChangeFinished={prefs.edit().putFloat("decay",decay).apply()})
    }
    val strip=rememberScrollState()
    val reduced=rememberReduceMotion()
    LaunchedEffect(mode,strip.maxValue) {
        val extent=strip.maxValue
        if(extent!=Int.MAX_VALUE && extent>0) {
            val target=(extent.toFloat()*mode.ordinal/plots.lastIndex).roundToInt()
            if(reduced) strip.scrollTo(target) else strip.animateScrollTo(target)
        }
    }
    var swipe by remember { mutableFloatStateOf(0f) }
    val threshold=with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
    fun select(plot:Plot) {
        mode=plot
        prefs.edit().putString("plot",plot.name).apply()
    }
    Row(Modifier.horizontalScroll(strip),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        plots.forEach { plot ->
            FilterChip(mode==plot,{select(plot)},{Text(plot.title)})
        }
    }
    val level=latest
    val frame=level?.window
    val sheet=Surface1
    val grid=TextSecondary.copy(.19f)
    val caption=TextSecondary
    Box(Modifier.fillMaxWidth().heightIn(min=chartHeight).clip(RoundedCornerShape(15.dp)).background(sheet)
        .pointerInput(mode,threshold) {
            detectHorizontalDragGestures(onDragStart={swipe=0f},onDragCancel={swipe=0f},
                onDragEnd={
                    if(abs(swipe)>=threshold) {
                        val index=(mode.ordinal + if(swipe<0) 1 else -1).mod(plots.size)
                        select(plots[index])
                    }
                }) { change,amount -> change.consume();swipe+=amount }
        }) {
        if(frame==null || level==null) Text("等待有效 PCM 样本",Modifier.align(Alignment.Center),color=TextSecondary)
        else if(mode==Plot.METERS) ChannelReadings(frame,level,ink,warm)
        else if(mode==Plot.PHASE && frame.mono) Text("单声道没有声道间相位",Modifier.align(Alignment.Center),color=TextSecondary)
        else Canvas(Modifier.fillMaxWidth().height(chartHeight).padding(12.dp)) {
            val w=size.width
            val h=size.height
            for(i in 1..3) drawLine(grid,Offset(0f,i*h/4),Offset(w,i*h/4))
            val step=w/bands.size.coerceAtLeast(1)
            when(mode) {
                Plot.DOTS -> dotBands(bands,peaks,gain,ink,warm,22)
                Plot.FFT,Plot.WATER -> {
                    if(mode==Plot.WATER) {
                        val rh=h/96
                        history.forEachIndexed { row,values ->
                            values.forEachIndexed { i,v ->
                                val strength=(gain*v).coerceIn(0f,1f)
                                drawRect(lerp(ink,warm,strength*strength).copy(alpha=strength),
                                    Offset(i*step,(96-history.size+row)*rh),Size(step+1,rh+1))
                            }
                        }
                    } else bands.forEachIndexed { i,v ->
                        val height=h*(gain*v).coerceIn(0f,1f)
                        drawRoundRect(ink,Offset(i*step,h-height),Size(step*.78f,height),CornerRadius(3f))
                    }
                    val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        textSize=10.sp.toPx()
                        color=caption.toArgb()
                        textAlign=android.graphics.Paint.Align.CENTER
                    }
                    for(i in 1..3) {
                        val edge=i*bands.size/4
                        val hz=frame.edgesHz.getOrNull(edge) ?: continue
                        val x=edge*step
                        drawLine(grid,Offset(x,0f),Offset(x,h))
                        val label=if(hz>=1000) "%.1fk".format(hz/1000f) else hz.toString()
                        drawContext.canvas.nativeCanvas.drawText(label,x,paint.textSize,paint)
                    }
                }
                Plot.WAVE,Plot.PHASE -> {
                    val xy=frame.xy
                    val count=xy.size/2
                    val radius=min(w,h)*.47f
                    if(mode==Plot.PHASE) {
                        drawLine(grid,Offset(w/2,0f),Offset(w/2,h))
                        drawCircle(grid,radius,style=androidx.compose.ui.graphics.drawscope.Stroke(2f))
                    }
                    val lanes=if(mode==Plot.WAVE && !frame.mono) 2 else 1
                    repeat(lanes) { channel ->
                        val path=Path()
                        for(i in 0 until count) {
                            val l=(xy[i*2]*gain).coerceIn(-1f,1f)
                            val r=(xy[i*2+1]*gain).coerceIn(-1f,1f)
                            val x=if(mode==Plot.PHASE) w/2+radius*(r-l)/2 else w*i/(count-1).coerceAtLeast(1)
                            val y=if(mode==Plot.PHASE) h/2-radius*(r+l)/2
                                else h/lanes*(channel+.5f-.46f*(if(channel==0) l else r))
                            if(i==0) path.moveTo(x,y) else path.lineTo(x,y)
                        }
                        drawPath(path,if(channel==0) ink else warm,style=androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                    }
                }
                Plot.METERS -> Unit
            }
        }
    }
    if(frame!=null && level!=null) {
        val note=when(mode) {
            Plot.PHASE -> "纵轴同相 · 横轴反相"
            Plot.WAVE -> "%.2f ms / 窗 · ".format(frame.xy.size*500.0/frame.rate)+if(frame.mono)"单声道" else "上 L · 下 R"
            else -> "FFT 峰值 "+(frame.peakHz?.let { "≈ %.0f Hz".format(it) } ?: "—")+" · 分辨率 %.1f Hz".format(frame.rate/1024f)
        }
        Text(note,Modifier.padding(vertical=6.dp),color=caption,fontSize=12.sp)
        Text("声道相关度  "+(frame.correlation?.let { "%+.3f".format(it) } ?: "—"),color=TextPrimary)
        if(!expanded && mode!=Plot.METERS) ChannelReadings(frame,level,ink,warm)
        TextButton({highest=0f}) { Text("采样峰值保持  "+dbLabel(highest)+"  ·  重置",color=ink) }
    }
    if(!expanded) Text("左右滑动切换图表 · 顶栏频谱按钮可叠加到播放封面\n采样窗口 · 频谱为相对强度，电平 −72 至 0 dBFS。不能据此判断瞬态丢失、DAC 输出或实际声压。",color=caption,fontSize=12.sp)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.dotBands(
    bands:List<Float>,peaks:FloatArray,gain:Float,low:Color,high:Color,rows:Int
) {
    val dx=size.width/bands.size.coerceAtLeast(1)
    val dy=size.height/rows
    val radius=min(dx,dy)*.39f
    bands.forEachIndexed { i,level ->
        val lit=(level*gain*rows).roundToInt().coerceIn(0,rows)
        val crest=((peaks.getOrNull(i) ?: 0f)*gain*rows).roundToInt().coerceIn(0,rows)
        repeat(rows) { j ->
            val color=when {
                j==crest-1 -> high
                j<lit -> lerp(low,high,j.toFloat()/rows)
                else -> low.copy(alpha=.11f)
            }
            drawCircle(color,radius,Offset((i+.5f)*dx,size.height-(j+.5f)*dy))
        }
    }
}

private fun dbLabel(v:Float)=if(v<=0) "−∞ dBFS" else "%.1f dBFS".format(20f*log10(v))

@Composable
private fun ChannelReadings(f:StereoWindow,level:SpectrumStore.Levels,ink:Color,warm:Color) {
    Column(Modifier.fillMaxWidth().padding(12.dp)) {
        fun dbScale(v:Float)=if(v<=0) 0f else ((20f*log10(v)+72)/72).coerceIn(0f,1f)
        val rows=if(f.mono) listOf(Triple("单声道",f.leftRms,f.leftPeak)) else
            listOf(Triple("L",f.leftRms,f.leftPeak),Triple("R",f.rightRms,f.rightPeak))
        for((name,rms,peak) in rows) {
            Text("$name   RMS  "+dbLabel(rms),color=TextPrimary,fontWeight=FontWeight.Bold)
            LinearProgressIndicator(progress={dbScale(rms)},modifier=Modifier.fillMaxWidth().height(8.dp),
                color=if(name=="R") warm else ink,trackColor=Surface3)
            Text("峰值  "+dbLabel(peak),color=TextSecondary,fontSize=12.sp)
            LinearProgressIndicator(progress={dbScale(peak)},modifier=Modifier.fillMaxWidth().height(4.dp),
                color=if(peak>=1) Color.Red else ink,trackColor=Surface3)
            Spacer(Modifier.height(9.dp))
        }
        Text("整体 RMS  "+dbLabel(level.rms),color=TextPrimary)
    }
}
