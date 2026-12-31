package dev.localaudio.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.*
import java.io.File

internal val LocalLook = staticCompositionLocalOf { 0 }

internal val LocalPlayerModules = staticCompositionLocalOf { PlayerModules.defaults }

internal data class Look(val style:Int=4,val photo:String="",val scope:Int=2,val fit:Boolean=false,val opacity:Float=.55f,val light:Boolean=false,val themeMode:String="system", val modules:Int=PlayerModules.defaults) {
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
            .putString("themeMode", mode).putInt("preview162Style",style).putString("photo",photo)
            .putInt("playerModules1",modules).putInt("scope",scope).putBoolean("fit",fit).putFloat("opacity",opacity).apply()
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
            Look(it.getInt("preview162Style", it.getInt("preview160Style",3).let { n -> if (n == 3) 4 else n }).coerceIn(0,4),it.getString("photo","").orEmpty(),it.getInt("scope",2),
                it.getBoolean("fit",false),it.getFloat("opacity",.55f),light,mode,it.getInt("playerModules1",PlayerModules.defaults))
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

private val AppearanceMaxWidth = 640.dp
private val AppearanceCardShape = RoundedCornerShape(14.dp)
private val AppearanceSegmentShape = RoundedCornerShape(12.dp)
private val AppearanceStyleLabels = listOf("曜石黄铜", "纯净极简", "沉浸氛围", "律动", "余晖")
private val AppearanceStyleHints = listOf(
    "黄铜强调色 · 居中布局",
    "黑白极简 · 圆润控件",
    "封面氛围 · 左对齐布局",
    "律动 · 封面叠字、连续拖动进度、快捷导航",
    "余晖 · 封面三色、点阵首页和沉浸歌词"
)
private val AppearanceThemeModes = listOf(
    "system" to "跟随系统",
    "light" to "浅色",
    "dark" to "深色"
)

/**
 * 外观与壁纸独立二级页面：只包含主题、播放页外观、本地壁纸与恢复默认。
 * 不包含输出、调音台、导入、资料管理、备份、诊断、导航或关于等非外观入口。
 */
@Composable
internal fun AppearanceScreen(original: Look, apply: (Look) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf(original) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            runCatching { wallpaper(context, uri) }
                .onSuccess { draft = draft.copy(photo = it); error = "" }
                .onFailure { error = "无法读取，请重新选择本地图片" }
            busy = false
        }
    }
    val changed = draft != original
    Surface(color = Obsidian, contentColor = TextPrimary, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Row(
                    modifier = Modifier
                        .widthIn(max = AppearanceMaxWidth)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = close, modifier = Modifier.size(48.dp)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = TextPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Column(Modifier.weight(1f).padding(start = 4.dp)) {
                        Text(
                            "外观与壁纸",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            "主题 · 播放页外观 · 本地壁纸",
                            color = TextSecondary,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    TextButton(
                        onClick = { draft.save(context); apply(draft) },
                        enabled = changed && !busy
                    ) {
                        Text("应用", color = if (changed && !busy) Amber else TextTertiary)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = AppearanceMaxWidth)
                            .fillMaxWidth()
                            .align(Alignment.CenterHorizontally)
                            .padding(horizontal = 16.dp)
                    ) {
                        Spacer(Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(128.dp)
                                .clip(AppearanceCardShape)
                                .background(Obsidian),
                            contentAlignment = Alignment.Center
                        ) {
                            Wallpaper(draft)
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    Modifier.size(listOf(66, 48, 80, 84, 90)[draft.style].dp)
                                        .background(
                                            if (draft.style == 2) Teal else Surface3,
                                            RoundedCornerShape(if (draft.style == 1) 26.dp else 10.dp)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) { Text("♫", color = TextPrimary) }
                                Text("◀     ●     ▶", color = if (draft.style == 1) TextPrimary else Amber)
                            }
                        }

                        AppearanceSectionHeader("主题模式")
                        AppearanceSegmented(AppearanceThemeModes, draft.themeMode) { mode ->
                            draft = draft.copy(
                                themeMode = mode,
                                light = when (mode) {
                                    "light" -> true
                                    "dark" -> false
                                    else -> draft.light
                                }
                            )
                        }
                        AppearanceCaption("跟随系统会随系统深浅色自动切换")

                        AppearanceSectionHeader("播放页面外观")
                        AppearanceStyleLabels.mapIndexed { i, label -> i to label }.chunked(3).forEach { row ->
                            AppearanceSegmented(row, draft.style) { index -> draft = draft.copy(style = index) }
                            Spacer(Modifier.height(6.dp))
                        }
                        AppearanceCaption(
                            AppearanceStyleHints.getOrElse(draft.style) { AppearanceStyleHints[0] }
                        )
                        AppearanceCaption("播放页会随专辑封面动态取色；界面风格决定控制页与背景的呈现方式。")

                        AppearanceSectionHeader("此样式的播放器模块")
                        AppearanceCaption("只更改「" + AppearanceStyleLabels[draft.style] + "」，不会改变音频输出。")
                        PlayerModule.values().forEach { module ->
                            val on = PlayerModules.on(draft.modules,draft.style,module)
                            Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                                .toggleable(value=on,role=Role.Switch) { checked ->
                                    draft=draft.copy(modules=PlayerModules.set(draft.modules,draft.style,module,checked))
                                },verticalAlignment=Alignment.CenterVertically) {
                                Text(module.label,Modifier.weight(1f),color=TextPrimary)
                                Switch(checked=on,onCheckedChange=null)
                            }
                        }
                        AppearanceSectionHeader("本地壁纸")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = { picker.launch(arrayOf("image/*")) },
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(if (draft.photo.isEmpty()) "选择本地壁纸" else "更换本地壁纸")
                            }
                            if (draft.photo.isNotEmpty()) {
                                TextButton(
                                    onClick = { draft = draft.copy(photo = ""); error = "" },
                                    enabled = !busy,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) { Text("移除壁纸") }
                            }
                        }
                        if (busy) AppearanceCaption("正在读取图片…")
                        if (error.isNotBlank()) {
                            Text(error, color = Danger, style = MaterialTheme.typography.bodySmall)
                        }
                        if (draft.photo.isNotEmpty()) {
                            AppearanceCaption("壁纸显示范围")
                            AppearanceSegmented(
                                listOf(0 to "首页", 1 to "播放页", 2 to "两者"),
                                draft.scope.coerceIn(0, 2)
                            ) { scopeIndex -> draft = draft.copy(scope = scopeIndex) }
                            AppearanceCaption("壁纸适配方式")
                            AppearanceSegmented(
                                listOf(false to "裁切", true to "适配"),
                                draft.fit
                            ) { fit -> draft = draft.copy(fit = fit) }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "壁纸不透明度（遮罩） ${(100 * draft.opacity).toInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                            Slider(
                                value = draft.opacity,
                                onValueChange = { draft = draft.copy(opacity = it) },
                                valueRange = 0.1f..0.75f,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        HorizontalDivider(Modifier.padding(vertical = 12.dp))
                        TextButton(
                            onClick = { draft = Look(); error = "" },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text("恢复默认外观", color = Danger) }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun AppearanceSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = TextTertiary,
        letterSpacing = 0.8.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp, bottom = 8.dp)
            .semantics { heading() }
    )
}

@Composable
private fun AppearanceCaption(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 6.dp)
    )
}

@Composable
private fun <T> AppearanceSegmented(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(AppearanceSegmentShape)
                    .background(if (isSelected) SelectedTint else Surface2)
                    .then(
                        if (isSelected) Modifier.border(1.dp, Amber.copy(alpha = 0.45f), AppearanceSegmentShape)
                        else Modifier
                    )
                    .selectable(
                        selected = isSelected,
                        role = Role.RadioButton,
                        onClick = { onSelect(value) }
                    )
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) Amber else TextSecondary,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
