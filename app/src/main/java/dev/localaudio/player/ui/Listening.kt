package dev.localaudio.player.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.localaudio.player.data.playlist.PlaylistStore
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(SleepTimer.deadline) {
        while (SleepTimer.deadline > 0) {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        }
        now = SystemClock.elapsedRealtime()
    }
    val left = (SleepTimer.deadline - now).coerceAtLeast(0)
    val activeMinutes = if (left > 0) listOf(1, 15, 30, 45, 60, 90).firstOrNull {
        kotlin.math.abs(it * 60000L - left) <= 61000L
    } else null
    AlertDialog(onDismissRequest=close, title={Text("睡眠定时")}, text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                if (left > 0) "到时暂停当前播放 · 剩余 ${formatMs(left)}" else "到时暂停当前播放 · 未设置",
                color=TextSecondary
            )
            listOf(1, 15, 30, 45, 60, 90, 0).forEach { minutes ->
                val active = minutes > 0 && minutes == activeMinutes
                TextButton({ SleepTimer.schedule(minutes); close() },Modifier.fillMaxWidth()) {
                    Text(
                        (if (active) "✓ " else "") + (if(minutes==0) "关闭定时" else "$minutes 分钟"),
                        color = if (active) Amber else TextPrimary
                    )
                }
            }
        }
    }, confirmButton={TextButton(close){Text("返回")}})
}

@Composable
internal fun ListeningActions(id: Long) {
    val prefs = rememberPrefs(PlaylistStore.PREFS)
    val favorite = id in playlistSnapshot()[PlaylistStore.FAVORITES].orEmpty()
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
        val ids = PlaylistStore.readAll(prefs)[PlaylistStore.FAVORITES].orEmpty().toMutableSet()
        if (!ids.add(id)) ids.remove(id)
        PlaylistStore.write(prefs,PlaylistStore.FAVORITES,ids.toList())
    },enabled=id != -1L) {
        Icon(if(favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if(favorite)"取消收藏" else "收藏", tint=if(favorite)Amber else TextSecondary)
    }
    if (remaining>0) TextButton({timer=true}) {Text(formatMs(remaining))}
    else IconButton({timer=true}) {Icon(Icons.Rounded.Bedtime,"睡眠定时",tint=TextSecondary)}
    if(timer) SleepDialog {timer=false}
}
