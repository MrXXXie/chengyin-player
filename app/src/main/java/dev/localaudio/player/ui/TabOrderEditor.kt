package dev.localaudio.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import kotlin.math.abs

/**
 * 分类栏自定义：上方为与曲库一致的横向分类条（左右拖动），下方提供显式的上移/下移按钮，
 * 让 TalkBack 用户不依赖拖动手势也能调整顺序。弹窗本身不占用曲库常驻空间。
 */
@Composable
internal fun TabOrderDialog(
    order: List<LibraryTab>,
    selected: LibraryTab,
    dismiss: () -> Unit,
    save: (List<LibraryTab>) -> Unit,
) {
    val draft = remember(order) { mutableStateListOf<LibraryTab>().apply { addAll(LibraryTab.normalizeOrder(order)) } }
    fun move(item: LibraryTab, direction: Int): Boolean {
        val from = draft.indexOf(item)
        val to = from + direction
        if (from < 0 || to !in draft.indices) return false
        draft.add(to, draft.removeAt(from))
        return true
    }
    val isDefault = draft.toList() == LibraryTab.DEFAULT_ORDER
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("分类栏自定义") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "左右拖动上方分类调整顺序；也可使用下方上移/下移按钮。",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    draft.toList().forEach { item ->
                        key(item) {
                            TabOrderChip(
                                item = item,
                                selected = item == selected,
                                modifier = Modifier.weight(1f),
                                move = ::move
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "当前选中：${selected.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                draft.toList().forEachIndexed { index, item ->
                    key(item) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${index + 1}. ${item.label}",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            IconButton(
                                onClick = { move(item, -1) },
                                enabled = index > 0
                            ) {
                                Icon(Icons.Rounded.KeyboardArrowUp, "上移 · ${item.label}")
                            }
                            IconButton(
                                onClick = { move(item, 1) },
                                enabled = index < draft.lastIndex
                            ) {
                                Icon(Icons.Rounded.KeyboardArrowDown, "下移 · ${item.label}")
                            }
                        }
                    }
                }
                TextButton(
                    onClick = {
                        draft.clear()
                        draft.addAll(LibraryTab.DEFAULT_ORDER)
                    },
                    enabled = !isDefault
                ) {
                    Text("恢复默认排列")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { save(LibraryTab.normalizeOrder(draft.toList())) }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } }
    )
}

@Composable
private fun TabOrderChip(
    item: LibraryTab,
    selected: Boolean,
    modifier: Modifier = Modifier,
    move: (LibraryTab, Int) -> Boolean,
) {
    val latestMove by rememberUpdatedState(move)
    val latestItem by rememberUpdatedState(item)
    Column(
        modifier = modifier
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Amber.copy(alpha = 0.18f) else Surface2)
            .semantics {
                role = Role.Tab
                customActions = listOf(
                    CustomAccessibilityAction("上移 · ${item.label}") { latestMove(latestItem, -1) },
                    CustomAccessibilityAction("下移 · ${item.label}") { latestMove(latestItem, 1) },
                )
            }
            .pointerInput(Unit) {
                var delta = 0f
                val step = 56.dp.toPx()
                detectDragGestures(onDragStart = { delta = 0f }) { change, amount ->
                    change.consume()
                    delta += amount.x
                    while (abs(delta) >= step * 0.55f) {
                        val direction = if (delta > 0) 1 else -1
                        if (!latestMove(latestItem, direction)) {
                            delta = 0f
                            break
                        }
                        delta -= step * direction
                    }
                }
            }
            .padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Rounded.DragHandle,
            contentDescription = "左右拖动排序 · ${item.label}",
            tint = if (selected) Amber else TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.height(2.dp))
        Text(
            item.label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Amber else TextPrimary,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
