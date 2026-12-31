package dev.localaudio.player.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.localaudio.player.data.*
import dev.localaudio.player.data.playlist.PlaylistStore
import dev.localaudio.player.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
internal fun OrderHandle(title: String, up: Boolean, down: Boolean, parentDrag: Boolean = false, move: (Int) -> Boolean) {
    val latest by rememberUpdatedState(move)
    Icon(Icons.Rounded.DragHandle, "拖动排序 · $title", Modifier.size(48.dp).semantics {
        customActions = buildList {
            if (up) add(CustomAccessibilityAction("上移") { latest(-1) })
            if (down) add(CustomAccessibilityAction("下移") { latest(1) })
        }
    }.then(if (parentDrag) Modifier else Modifier.pointerInput(Unit) {
        var delta = 0f
        val step = 56.dp.toPx()
        detectDragGestures(onDragStart = { delta = 0f }) { change, amount ->
            change.consume()
            delta += amount.y
            while (kotlin.math.abs(delta) >= step * .65f) {
                val dir = if (delta > 0) 1 else -1
                if (!latest(dir)) { delta = 0f; break }
                delta -= step * dir
            }
        }
    }).padding(12.dp), tint = TextSecondary)
}

@Composable
internal fun PlaylistOrderDialog(ids: List<Long>, tracks: List<TrackEntity>, dismiss: () -> Unit,
                                 applyOrder: (List<Long>) -> Unit) {
    val draft = remember(ids) { ids.toMutableStateList() }
    val index = remember(tracks) { tracks.associateBy { it.id } }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val order = remember(scroll, draft) { LiftOrder(scroll) }
    val reduced = rememberReduceMotion()
    AlertDialog(onDismissRequest=dismiss,title={Text("调整歌单顺序")},text={
        val drag = order.gestures(draft.size > 1, reduced) { id, from, to ->
            if (draft.getOrNull(from) == id && to in draft.indices) draft.add(to, draft.removeAt(from))
        }
        LazyColumn(Modifier.heightIn(max=440.dp).then(drag), state=scroll) {
            val source = order.mapping()
            val rows = draft.toList()
            items(count = rows.size, key = { rows[source(it)] }) { slot ->
                val position = source(slot)
                val id = rows[position]
                val title = index[id]?.title ?: "失效引用"
                val placement = if (reduced || order.from == position) Modifier else Modifier.animateItem(
                    fadeInSpec = null, placementSpec = androidx.compose.animation.core.spring(
                        dampingRatio = .91f, stiffness = 680f), fadeOutSpec = null)
                Row(placement.then(order.row(id, reduced)).fillMaxWidth().heightIn(min = 56.dp)
                    .background(if (order.from == position) Surface2 else androidx.compose.ui.graphics.Color.Transparent),
                    verticalAlignment=Alignment.CenterVertically) {
                    OrderHandle(title, position > 0, position < draft.lastIndex, parentDrag = true) { dir ->
                        val from = draft.indexOf(id)
                        val to = from + dir
                        if (from < 0 || to !in draft.indices) false else {
                            draft.add(to, draft.removeAt(from))
                            val visible = scroll.layoutInfo.visibleItemsInfo
                            if (to == visible.firstOrNull()?.index || to == visible.lastOrNull()?.index)
                                scope.launch { scroll.animateScrollToItem((to-2).coerceAtLeast(0)) }
                            true
                        }
                    }
                    Text("${slot + 1} · $title", Modifier.weight(1f), maxLines=2,overflow=TextOverflow.Ellipsis)
                    IconButton({
                        if (draft.remove(id)) {
                            draft.add(0,id)
                            scroll.requestScrollToItem(0)
                        }
                    }, enabled = position > 0) { Icon(Icons.Rounded.VerticalAlignTop,"置顶 · $title") }
                }
            }
        }
    },confirmButton={TextButton({applyOrder(draft.toList());dismiss()}) {Text("保存")}},
        dismissButton={TextButton(dismiss){Text("取消")}})
}
