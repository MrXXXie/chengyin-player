package dev.localaudio.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.*
import java.io.File

internal val LocalLook = staticCompositionLocalOf { 0 }

internal data class Look(val style:Int=0,val photo:String="",val scope:Int=2,val fit:Boolean=false,val opacity:Float=.55f,val light:Boolean=false,val themeMode:String="system") {
    fun save(context:Context) {
        val mode = themeMode.takeIf { it=="light" || it=="dark" || it=="system" } ?: "system"
        // "light" is what MainActivity reads at startup; system mode is resolved by the caller.
        val effectiveLight = when (mode) {
            "light" -> true
            "dark" -> false
            else -> light
        }
        lightPalette.value=effectiveLight
        context.getSharedPreferences("appearance",0).edit().putBoolean("light", mode=="light")
            .putString("themeMode", mode).putInt("style",style).putString("photo",photo)
            .putInt("scope",scope).putBoolean("fit",fit).putFloat("opacity",opacity).apply()
    }
    companion object {
        fun load(context:Context): Look = context.getSharedPreferences("appearance",0).let {
            val light = it.getBoolean("light", false)
            val mode = when (it.getString("themeMode", null)) {
                "light" -> "light"
                "dark" -> "dark"
                "system" -> "system"
                // Legacy data has no themeMode: derive a manual mode from the old light flag.
                else -> if (light) "light" else "dark"
            }
            Look(it.getInt("style",0),it.getString("photo","").orEmpty(),it.getInt("scope",2),
                it.getBoolean("fit",false),it.getFloat("opacity",.55f),light,mode)
        }
    }
}

internal val wallpaperCache = object:android.util.LruCache<String,Bitmap>(8*1024*1024) {
    override fun sizeOf(key:String,value:Bitmap) = value.allocationByteCount
}

private suspend fun wallpaper(context:Context, uri:Uri):String = withContext(Dispatchers.IO) {
    val source = ImageDecoder.createSource(context.contentResolver,uri)
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder,info,_ ->
        val scale = (1280f / maxOf(info.size.width,info.size.height)).coerceAtMost(1f)
        decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),(info.size.height*scale).toInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val file = File.createTempFile("wallpaper-", ".jpg",context.filesDir)
    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG,88,it)) }
    wallpaperCache.put(file.name,bitmap)
    file.name
}

@Composable
internal fun Wallpaper(look: Look) {
    if (look.photo.isEmpty()) return
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null,look.photo) {
        value = wallpaperCache.get(look.photo) ?: withContext(Dispatchers.IO) {
            android.graphics.BitmapFactory.decodeFile(File(context.filesDir,look.photo).path)
                ?.also { wallpaperCache.put(look.photo,it) }
        }
    }
    bitmap?.let { Image(it.asImageBitmap(),null,Modifier.fillMaxSize(),
        contentScale=if(look.fit) ContentScale.Fit else ContentScale.Crop,alpha=look.opacity) }
}

@Composable
internal fun AppearanceDialog(sleep:()->Unit,eq:()->Unit,output:()->Unit,imports:()->Unit,auto:()->Unit,original:Look, apply:(Look)->Unit, nav:()->Unit, diagnostics:()->Unit, close:()->Unit) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf(original) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri!=null) scope.launch {
            runCatching { wallpaper(context,uri) }.onSuccess { draft=draft.copy(photo=it);error="" }
                .onFailure { error="无法读取，请重新选择本地图片" }
        }
    }
    AlertDialog(onDismissRequest=close,containerColor=Surface1,title={Text("外观与设置")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(128.dp).background(Obsidian),contentAlignment=Alignment.Center) {
                Wallpaper(draft)
                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                    Box(Modifier.size(listOf(66,48,80)[draft.style].dp)
                        .background(if(draft.style==2) Teal else Surface3,RoundedCornerShape(if(draft.style==1) 26.dp else 10.dp)),
                        contentAlignment=Alignment.Center){Text("♫",color=TextPrimary)}
                    Text("◀     ●     ▶",color=if(draft.style==1)TextPrimary else Amber)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf("曜石黄铜","纯净极简","沉浸氛围").forEachIndexed { i,label ->
                    TextButton({draft=draft.copy(style=i)}){Text(label,color=if(i==draft.style)Amber else TextSecondary)}
                }
            }
            Text("主题模式",style=MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                listOf("system" to "跟随系统","light" to "浅色","dark" to "深色").forEach { (mode,label) ->
                    TextButton({
                        draft=draft.copy(themeMode=mode, light=when(mode) {
                            "light" -> true
                            "dark" -> false
                            else -> draft.light
                        })
                    }) { Text(label,color=if(draft.themeMode==mode) Amber else TextSecondary) }
                }
            }
            TextButton({picker.launch(arrayOf("image/*"))}) {Text("选择本地壁纸")}
            if(error.isNotBlank())Text(error)
            if(draft.photo.isNotEmpty()) {
                Row {
                    TextButton({draft=draft.copy(fit=!draft.fit)}){Text(if(draft.fit)"适配" else "裁切")}
                    TextButton({draft=draft.copy(scope=(draft.scope+1)%3)}){Text(listOf("首页","播放页","两者")[draft.scope])}
                }
                Text("壁纸不透明度 ${(100*draft.opacity).toInt()}%")
                Slider(draft.opacity,{draft=draft.copy(opacity=it)},valueRange=.1f.. .75f)
            }
            TextButton({draft=Look()}) {Text("恢复默认外观")}
            HorizontalDivider()
            TextButton(nav){Text("外观 · 底部导航")}
            TextButton(sleep){Text("播放 · 睡眠定时")}
            TextButton(imports){Text("曲库 · 导入与扫描")}
            TextButton(auto){Text("曲库 · 音乐资料管理")}
            TextButton(output){Text("音频输出 · USB DAC")}
            TextButton(eq){Text("调音台 · EQ 与耳机库")}
            TextButton(diagnostics){Text("诊断 · 信号链")}
        }
    },confirmButton={TextButton({draft.save(context);apply(draft)}) {Text("应用")}},
        dismissButton={TextButton(close){Text("取消")}})
}
