package dev.localaudio.player.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.*
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun ImportDialog(repository: LibraryRepository, dismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("sources", Context.MODE_PRIVATE) }
    var media by remember { mutableStateOf(prefs.getBoolean("media", true)) }
    var recursive by remember { mutableStateOf(prefs.getBoolean("recursive", true)) }
    var roots by remember { mutableStateOf(prefs.getStringSet("roots", emptySet()).orEmpty()) }
    var exclude by remember { mutableStateOf(prefs.getStringSet("exclude", emptySet()).orEmpty()) }
    var message by remember { mutableStateOf("仅访问授权文件。根目录受限时请选择子目录。") }
    var min by remember { mutableStateOf(prefs.getString("min","").orEmpty()) }
    var max by remember { mutableStateOf(prefs.getString("max","").orEmpty()) }
    var lo by remember { mutableIntStateOf(prefs.getInt("lo",1)) }
    var hi by remember { mutableIntStateOf(prefs.getInt("hi",1)) }
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    fun save() {
        prefs.edit().putBoolean("media",media).putBoolean("recursive",recursive)
            .putStringSet("roots",roots).putStringSet("exclude",exclude)
            .putString("min",min).putString("max",max).putInt("lo",lo).putInt("hi",hi).apply()
    }
    fun add(uri: Uri?, omit: Boolean = false) {
        if (uri == null) return
        if (uri.authority !in LibraryRepository.localProviders) {
            message = "请从系统内部存储、SD 卡或下载目录选择本地文件"
            return
        }
        try {
            if (omit) exclude = exclude + uri.toString() else {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                roots = roots + uri.toString()
            }
            save()
        } catch (_: SecurityException) { message = "授权失效，请重新选择可持久读取的本地目录或文件" }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { add(it) }
    val omit = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { add(it,true) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { it.forEach { u -> add(u) } }
    fun scan() {
        if (!media && roots.isEmpty()) { message = "请先选择来源"; return }
        val policy = runCatching { ImportPolicy(ImportPolicy.bytes(min,lo,0),
            ImportPolicy.bytes(max,hi,Long.MAX_VALUE)) }.getOrNull()
        if (policy == null) { message = "请检查大小和单位，最小值不能超过最大值"; return }
        save()
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                message = "正在扫描…"
                message = repository.scan(media,roots,exclude,recursive,policy) { message = it }
            } catch (_: CancellationException) { message = "已取消" }
            catch (_: Exception) { message = "未完成，请检查存储和权限后重试" }
            finally { job = null }
        }
        job?.start()
    }
    val imagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        message = if (granted) "已授权，开始扫描后将自动查找同目录封面" else "仍可添加专辑目录读取封面"
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) scan() else { media = false; message = "未授权全库，可单独选择文件夹或文件" }
    }
    AlertDialog(onDismissRequest = { if (job == null) dismiss() }, containerColor = Surface1,
        title = { Text("导入音乐", color = TextPrimary) },
        text = {
            Column {
                Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState())) {
                    val idle = job == null
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(media, { media = it }, enabled = idle)
                        Text("全设备媒体库",color=TextPrimary)
                    }
                    Row {
                        TextButton({folder.launch(null)},enabled=idle) { Text("添加目录") }
                        TextButton({files.launch(arrayOf("*/*"))},enabled=idle) { Text("选择文件") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(recursive,{recursive=it},enabled=idle)
                        Text("包含子目录",color=TextPrimary)
                        TextButton({omit.launch(null)},enabled=idle) { Text("排除目录") }
                    }
                    Text("扫描时自动补齐同目录封面，保留内嵌图和已选封面。", style=MaterialTheme.typography.bodySmall)
                    if (media && context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                        TextButton({ imagePermission.launch(Manifest.permission.READ_MEDIA_IMAGES) }, enabled=idle) {
                            Text("允许读取媒体库图片（可选）")
                        }
                    }
                    for (u in roots + exclude) {
                        val uri = Uri.parse(u)
                        val label = if (DocumentsContract.isTreeUri(uri)) DocumentsContract.getTreeDocumentId(uri)
                            else DocumentsContract.getDocumentId(uri)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text((if (u in exclude) "排除 · " else "") + label, Modifier.weight(1f),color=TextSecondary)
                            TextButton({
                                runCatching {
                                    context.contentResolver.releasePersistableUriPermission(
                                        Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION
                                    )
                                }
                                roots=roots-u; exclude=exclude-u; save()
                            },enabled=idle) { Text("移除") }
                        }
                    }
                    SizeField("最小 · 空为不限",min,lo,idle,{min=it},{lo=it})
                    SizeField("最大 · 空为不限",max,hi,idle,{max=it},{hi=it})
                    Text("按实际字节，含边界。重新扫描会更新曲库索引，保留歌单和源文件。ISO 支持未加密、双声道无压缩 DSD64（自动读取 TOC 分轨与时长）；DST 压缩与纯多声道 ISO 会明确拒播。识别不保证能解码。",
                        color=TextTertiary,style=MaterialTheme.typography.bodySmall)
                }
                if (job != null) LinearProgressIndicator(Modifier.fillMaxWidth(),color=Amber)
                val p by AutoMatch.progress.collectAsState()
                if (p.total>0 && job==null) {
                    Text("${p.stage}  ${p.done}/${p.total} · 已补 ${p.saved} · 待确认 ${p.review.size} · 失败 ${p.failures.size}")
                    if (p.running) TextButton({AutoMatch.cancel()}) { Text("取消匹配") }
                    else if(p.failures.isNotEmpty()) {
                        Text(p.failures.values.first())
                        TextButton({scope.launch {
                            val failed = AppDatabase.get(context).trackDao().snapshot().filter { it.id in p.failures }
                            AutoMatch.start(context,failed,true)
                        }}) {Text("重试失败项")}
                    }
                }
                Text(message,Modifier.padding(top=10.dp),color=Amber)
            }
        },
        confirmButton = { TextButton({
            if (job != null) job?.cancel()
            else if (media && context.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED)
                permission.launch(Manifest.permission.READ_MEDIA_AUDIO)
            else scan()
        }) { Text(if (job == null) "开始扫描" else "取消扫描") } },
        dismissButton = { TextButton({save();dismiss()},enabled=job==null) { Text("完成") } })
}

@Composable
private fun SizeField(label:String, value:String, unit:Int, idle:Boolean, change:(String)->Unit, set:(Int)->Unit) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        OutlinedTextField(value,change,Modifier.weight(1f),enabled=idle,singleLine=true,label={Text(label)})
        TextButton({set((unit+1)%3)},enabled=idle) { Text(listOf("KB","MB","GB")[unit]) }
    }
}
