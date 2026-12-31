package dev.localaudio.player.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.*

// Search produces positions, never a second playable queue. The user chooses when to jump.
@Composable
internal fun QueueFinder(rows:List<QueueRow>, locate:(Int)->Unit, close:()->Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus=remember { FocusRequester() }
    val keyboard=LocalFocusManager.current
    val lookup=remember { LibraryLookup() }
    val input=text.trim()
    val results=key(rows,input) {
        produceState<IntArray?>(null) {
            if(input.isEmpty()) return@produceState
            delay(75)
            value=withContext(Dispatchers.Default) {
                val terms=input.split(Regex("""\s+"""))
                val found=IntArray(rows.size)
                var n=0
                rows.forEachIndexed { index,row ->
                    ensureActive()
                    if(terms.all { term -> lookup.matches(row.title,term) ||
                        lookup.matches(row.artist,term) || lookup.matches(row.album,term) }) found[n++]=index
                }
                if(n==found.size) found else found.copyOf(n)
            }
        }.value
    }
    var cursor by remember(rows,input) { mutableIntStateOf(-1) }
    val count=results?.size ?: 0
    fun step(delta:Int) {
        if(results==null || count==0) return
        keyboard.clearFocus()
        cursor=if(cursor<0 && delta<0) count-1 else (cursor+delta).mod(count)
        locate(results[cursor])
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
        OutlinedTextField(text,{text=it.take(100)},Modifier.weight(1f).focusRequester(focus),
            singleLine=true,placeholder={Text("队列内查找",maxLines=1)},
            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions=androidx.compose.foundation.text.KeyboardActions(onSearch={step(1)}))
        IconButton(close) { Icon(Icons.Rounded.Close,"结束查找",tint=TextPrimary) }
    }
    if(input.isNotEmpty()) Row(Modifier.padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(when {
            results==null -> "查找中…"
            count==0 -> "未找到"
            cursor<0 -> "$count 项 · 点箭头定位"
            else -> "${cursor+1} / $count"
        },Modifier.weight(1f),color=TextSecondary,maxLines=1)
        IconButton({step(-1)},enabled=count>0) { Icon(Icons.Rounded.KeyboardArrowUp,"上一处") }
        IconButton({step(1)},enabled=count>0) { Icon(Icons.Rounded.KeyboardArrowDown,"下一处") }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
internal fun Modifier.queueSwipe(identity:String, reveal:(Boolean)->Unit):Modifier {
    val live by rememberUpdatedState(reveal)
    return pointerInput(identity) {
        val threshold=46.dp.toPx()
        var distance=0f
        detectHorizontalDragGestures(
            onDragStart={distance=0f},onDragCancel={distance=0f},
            onDragEnd={
                if(distance<=-threshold) live(true)
                else if(distance>=threshold) live(false)
            }
        ) { change,dx -> change.consume(); distance+=dx }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun QueueCommands(next:(()->Unit)?, end:(()->Unit)?, save:(()->Unit)?, remove:(()->Unit)?) {
    FlowRow(Modifier.fillMaxWidth().background(Surface2)
        .padding(horizontal=6.dp), verticalArrangement=Arrangement.Center) {
        if(next!=null) TextButton(next) { Text("排在当前曲后") }
        if(end!=null) TextButton(end) { Text("移至队尾") }
        if(save!=null) TextButton(save) { Text("加入歌单") }
        if(remove!=null) TextButton(remove) { Text("移出队列",color=Danger) }
    }
}
