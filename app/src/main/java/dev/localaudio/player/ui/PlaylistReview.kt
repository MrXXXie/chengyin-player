package dev.localaudio.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun SelectionReview(data:List<TrackEntity>,picked:Set<Long>,remove:(Long)->Unit,back:()->Unit) {
    BackHandler(onBack=back)
    // Snapshot only selected references on entry. A removal never rebuilds the library index.
    val songs by key(data) {
        produceState<Map<Long,TrackEntity>?>(null) {
            val initial=picked
            value=withContext(Dispatchers.Default) {
                val map=HashMap<Long,TrackEntity>()
                for(t in data) {
                    ensureActive()
                    if(t.id in initial) map[t.id]=t
                }
                map
            }
        }
    }
    val ids=remember(picked) { picked.toList() }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        TextButton(back) { Text("继续选歌") }
        Text("按勾选顺序 · ${ids.size} 首",color=TextSecondary)
    }
    val rows=songs
    if(rows==null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if(ids.isEmpty()) Text("未选择歌曲",color=TextSecondary)
    else LazyColumn(Modifier.fillMaxSize()) {
        itemsIndexed(ids,key={_,id->id}) { index,id ->
            val song=rows[id]
            Row(Modifier.fillMaxWidth().heightIn(min=60.dp),verticalAlignment=Alignment.CenterVertically) {
                Text((index+1).toString(),Modifier.padding(end=12.dp),color=Amber)
                Column(Modifier.weight(1f)) {
                    Text(song?.title?.ifBlank { song.displayName } ?: "曲目不可用",
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    Text(song?.artist.orEmpty(),maxLines=1,overflow=TextOverflow.Ellipsis,color=TextSecondary)
                }
                IconButton({remove(id)}) { Icon(Icons.Rounded.Close,"取消勾选第 ${index+1} 首") }
            }
        }
    }
}
