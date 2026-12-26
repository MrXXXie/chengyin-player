package dev.localaudio.player.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.localaudio.player.data.*
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.delay

internal object SleepTimer {
    private val main = Handler(Looper.getMainLooper())
    var deadline by mutableLongStateOf(0L)
        private set
    var pause: (() -> Unit)? = null
    private val finish = Runnable {
        deadline = 0
        pause?.invoke()
    }
    fun schedule(minutes: Int) {
        main.removeCallbacks(finish)
        deadline = if (minutes == 0) 0 else SystemClock.elapsedRealtime() + minutes * 60000L
        if (minutes > 0) main.postDelayed(finish, minutes * 60000L)
    }
}

@Composable
internal fun SleepDialog(close: () -> Unit) {
    AlertDialog(onDismissRequest=close, title={Text("睡眠定时")}, text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("到时暂停当前播放",color=TextSecondary)
            listOf(1, 15, 30, 45, 60, 90, 0).forEach { minutes ->
                TextButton({ SleepTimer.schedule(minutes); close() },Modifier.fillMaxWidth()) {
                    Text(if(minutes==0) "关闭定时" else "$minutes 分钟")
                }
            }
        }
    }, confirmButton={TextButton(close){Text("返回")}})
}

@Composable
internal fun ListeningActions(id: Long) {
    val prefs = rememberPrefs("playlists")
    var favorite by remember(id) { mutableStateOf(id.toString() in prefs.getString("收藏","").orEmpty().split(',')) }
    var timer by remember { mutableStateOf(false) }
    var remaining by remember { mutableLongStateOf(0) }
    val deadline = SleepTimer.deadline
    LaunchedEffect(deadline) {
        do {
            remaining = (deadline-SystemClock.elapsedRealtime()).coerceAtLeast(0)
            if (remaining>0) delay(1000)
        } while(remaining>0)
    }
    IconButton({
        val ids = prefs.getString("收藏","").orEmpty().split(',').mapNotNull(String::toLongOrNull).toMutableSet()
        if (!ids.add(id)) ids.remove(id)
        favorite = id in ids
        prefs.edit().putString("收藏",ids.joinToString(",")).apply()
    },enabled=id>=0) {
        Icon(if(favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if(favorite)"取消收藏" else "收藏", tint=if(favorite)Amber else TextSecondary)
    }
    if (remaining>0) TextButton({timer=true}) {Text(formatMs(remaining))}
    else IconButton({timer=true}) {Icon(Icons.Rounded.Bedtime,"睡眠定时",tint=TextSecondary)}
    if(timer) SleepDialog {timer=false}
}

@Composable
internal fun RecordHeader(name:String, category:Int, songs:List<TrackEntity>, info:TrackEnrichment?) {
    val first=songs.first()
    val uri=LibraryRepository.trackUri(first.id)
    val accent=rememberArtworkColor(first.id,uri,info?.coverFile)
    val shape=RoundedCornerShape(20.dp)
    val title=when(category) {
        1 -> name.substringAfterLast('/')
        3 -> first.album.ifBlank{"未知专辑"}
        else -> name
    }
    val byline=when(category) {
        3 -> first.albumArtist.ifBlank {first.artist.ifBlank {"未知艺术家"}}
        2 -> "${songs.map { it.album }.distinct().size} 张专辑"
        else -> "${songs.map { it.artist }.distinct().size} 位歌手"
    }
    Row(Modifier.fillMaxWidth().padding(vertical=8.dp).clip(shape)
        .background(Brush.linearGradient(listOf(accent.copy(alpha=.32f),Surface1))).padding(14.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.width(108.dp),contentAlignment=Alignment.CenterStart) {
            Box(Modifier.align(Alignment.CenterEnd).size(88.dp).background(Color(0xff101114),CircleShape)
                .border(1.dp,Amber.copy(alpha=.38f),CircleShape),contentAlignment=Alignment.Center) {
                for(r in 1..5) Box(Modifier.size((26+r*10).dp).border(1.dp,Color.White.copy(alpha=.09f),CircleShape))
            }
            TrackArtwork(first.id,uri,88.dp,corner=if(category==2)44.dp else 10.dp,coverFile=info?.coverFile)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title,color=TextPrimary,fontSize=20.sp,lineHeight=24.sp,fontWeight=FontWeight.Bold,
                maxLines=2,overflow=TextOverflow.Ellipsis)
            Text(byline,color=TextSecondary,maxLines=1,overflow=TextOverflow.Ellipsis)
            Spacer(Modifier.height(5.dp))
            Text(songs.map {formatLabel(it.mimeType)}.distinct().take(3).joinToString("  ·  "),
                color=Amber,style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}
