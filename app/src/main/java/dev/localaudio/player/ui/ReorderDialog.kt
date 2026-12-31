package dev.localaudio.player.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.*
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ReorderDialog(label: String, ids: List<Long>, tracks: List<TrackEntity>,
    close: () -> Unit, apply: (List<Long>) -> Boolean) {
    var order by remember { mutableStateOf(BrowseOrder(SortField.TITLE)) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val latestIds by rememberUpdatedState(ids)
    val latestTracks by rememberUpdatedState(tracks)
    val latestApply by rememberUpdatedState(apply)
    val preview by produceState<List<Long>>(emptyList(), ids, tracks, order) {
        value = withContext(Dispatchers.Default) { orderedIds(ids, tracks, order) }
    }
    val trackById = remember(tracks) { tracks.associateBy { it.id } }
    AlertDialog(onDismissRequest=close, title={ Text("排列$label") }, text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            SortField.entries.filter { it != SortField.GROUP }.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    pair.forEach { field ->
                        FilterChip(order.field==field,{ order=order.copy(field=field) },
                            { Text(field.label) },Modifier.weight(1f),enabled=!busy)
                    }
                }
            }
            HorizontalDivider()
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf(false,true).forEach { desc ->
                    FilterChip(order.descending==desc,{ order=order.copy(descending=desc) },
                        { Text(if (desc) "降序" else "升序") },enabled=!busy)
                }
            }
            HorizontalDivider()
            Text("排序预览", color=TextSecondary)
            preview.take(8).forEachIndexed { index, id ->
                Text("${index + 1}. ${trackById[id]?.title ?: "失效引用"}", maxLines = 1)
            }
            if (preview.size > 8) Text("… 共 ${preview.size} 首", color=TextSecondary)
            if (error.isNotEmpty()) {
                Text(error, color = Danger, style = MaterialTheme.typography.bodySmall)
            }
            Text("只改变${label}顺序，可撤销。失效引用保留原位。")
        }
    },confirmButton={
        TextButton(enabled=!busy,onClick={
            busy=true
            scope.launch {
                val next = withContext(Dispatchers.Default) { orderedIds(ids,tracks,order) }
                if (ids == latestIds && tracks == latestTracks) {
                    if (latestApply(next)) close() else {
                        error = "未能应用：$label 已变化或当前不可排序，请取消后重试。"
                        busy = false
                    }
                } else {
                    error = "${label}已变化，未应用排序。请取消后重新打开。"
                    busy = false
                }
            }
        }) { Text("应用排序") }
    },dismissButton={ TextButton(close) { Text("取消") } })
}
