package dev.localaudio.player.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.localaudio.player.BuildConfig
import dev.localaudio.player.R
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Obsidian
import dev.localaudio.player.ui.theme.OutlineSoft
import dev.localaudio.player.ui.theme.SelectedTint
import dev.localaudio.player.ui.theme.Surface1
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import dev.localaudio.player.ui.theme.lightPalette

// =================================================================================================
// 澄音 v1.5.0 · 全屏设置页（纯界面层）
//
// 约定：
// - 只负责展示与回调，不读写偏好存储、不联网、不访问文件；外观保存与主题生效由宿主完成。
// - 由宿主用全屏弹层（usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
//   onDismissRequest = onBack）包裹，与 EqScreen / V15ToolsScreen / LyricsScreen 一致；
//   本页不自带窗口，也不处理系统返回键。
// - 所有颜色来自 ui.theme token（随 lightPalette 自动切换深浅色），交互目标不小于 48dp。
// - 单滚动轴：页面内容随字体放大自然增高，标题最多 2 行，横屏/200% 字号不裁切。
// =================================================================================================

private val SettingsMaxWidth = 640.dp
private val SettingsCardShape = RoundedCornerShape(14.dp)
private val SettingsSegmentShape = RoundedCornerShape(12.dp)

private val SettingsThemeModes = listOf(
    "system" to "跟随系统",
    "dark" to "深色",
    "light" to "浅色"
)

// 与 Appearance 页共用同一份风格表，避免 3/5 标签不一致时静默改写用户选择。
private val SettingsStyleLabels = LookStyleLabels
private val SettingsStyleHints = LookStyleHints

/**
 * 设置页：外观 / 播放 / 曲库与资料 / 输出与设备 四个分组。
 *
 * @param look 当前外观配置；主题模式与界面风格直接通过 [onApplyLook] 提交（宿主负责保存）。
 * @param onApplyLook 提交新的外观配置（保留 photo/scope/fit/opacity 等未改动字段）。
 * @param queueSummary 上次播放队列摘要；为空白时显示「暂无记录」。
 * @param onOpenQueue 打开播放队列。
 * @param onOpenTools 打开曲库与备份工具页。
 * @param onOpenAppearance 打开「外观与壁纸」细项（壁纸、适配、不透明度等）。
 * @param onOpenBottomNav 打开底部导航设置。
 * @param onSleep 打开睡眠定时。
 * @param onEq 打开调音台（EQ 与耳机库）。
 * @param onOutput 打开音频输出 / USB DAC。
 * @param onImport 打开导入音乐。
 * @param onOnline 打开音乐资料管理（本地缺失检查与线上自动匹配）。
 * @param onDiagnostics 打开诊断 / 信号链。
 * @param onBack 顶栏返回（宿主应同时把全屏 Dialog 的 onDismissRequest 接到同一回调）。
 */
@Composable
internal fun SettingsScreen(
    look: Look,
    onApplyLook: (Look) -> Unit,
    queueSummary: String,
    onOpenQueue: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenBottomNav: () -> Unit,
    onSleep: () -> Unit,
    onEq: () -> Unit,
    onOutput: () -> Unit,
    onImport: () -> Unit,
    onOnline: () -> Unit,
    onDiagnostics: () -> Unit,
    onBack: () -> Unit,
) {
    // @Composable 读取：系统深浅色变化时重组，点击主题模式时用最新值解析「跟随系统」。
    val systemDark = isSystemInDarkTheme()
    val styleIndex = look.style.coerceIn(0, SettingsStyleLabels.lastIndex)
    val author = stringResource(R.string.project_author)
    val credit = stringResource(R.string.author_credit, author)
    var about by rememberSaveable { mutableStateOf(false) }
    if (about) {
        val context = LocalContext.current
        val projectUrl = stringResource(R.string.project_github_url)
        AlertDialog(
            onDismissRequest = { about = false },
            title = { Text("关于澄音") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("CHENGYIN · 本地高保真音乐播放器")
                    Text(credit, style = MaterialTheme.typography.titleMedium)
                    Text("版本 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    Text("源码 ${BuildConfig.SOURCE_SHA.take(12)} · 诊断 v${BuildConfig.SCHEMA_VERSION}")
                    Text("GPL-3.0-only", style = MaterialTheme.typography.bodySmall)
                    Text("喜欢澄音？欢迎在 GitHub 上点个 Star。")
                    SelectionContainer {
                        Text(projectUrl, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(projectUrl)))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "未找到浏览器，请长按复制项目链接", Toast.LENGTH_LONG).show()
                    } catch (_: SecurityException) {
                        Toast.makeText(context, "系统限制打开链接，请长按复制", Toast.LENGTH_LONG).show()
                    }
                }) {
                    Icon(Icons.Rounded.Star, null, Modifier.size(18.dp))
                    Text(" 去 GitHub 点 Star")
                }
            },
            dismissButton = { TextButton(onClick = { about = false }) { Text("关闭") } }
        )
    }

    Surface(
        color = Obsidian,
        contentColor = TextPrimary,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ---- 顶栏（固定，不随内容滚动）----
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.TopCenter
            ) {
                Row(
                    modifier = Modifier
                        .widthIn(max = SettingsMaxWidth)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = TextPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f).padding(start = 4.dp)
                    ) {
                        Text(
                            text = "设置",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text("v${BuildConfig.VERSION_NAME}", color = TextSecondary,
                            style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClick = { about = true }) {
                        Text(credit, color = Amber, style = MaterialTheme.typography.labelLarge)
                        Icon(Icons.Rounded.ChevronRight, "关于澄音", tint = Amber, modifier = Modifier.size(18.dp))
                    }
                }
            }

            // ---- 单滚动内容区 ----
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = SettingsMaxWidth)
                            .fillMaxWidth()
                            .align(Alignment.CenterHorizontally)
                            .padding(horizontal = 16.dp)
                    ) {
                        // ============ 1) 外观 ============
                        SettingsGroupHeader("外观", first = true)
                        ThemeModeCard(
                            look = look,
                            systemDark = systemDark,
                            onApplyLook = onApplyLook
                        )
                        Spacer(Modifier.height(8.dp))
                        StyleCard(
                            look = look,
                            selectedStyle = styleIndex,
                            onApplyLook = onApplyLook
                        )
                        Spacer(Modifier.height(8.dp))
                        SettingsRow(
                            title = "外观与壁纸",
                            subtitle = "壁纸 · 适配 · 不透明度",
                            icon = Icons.Rounded.Wallpaper,
                            trailingText = SettingsStyleLabels[styleIndex],
                            onClick = onOpenAppearance,
                            onClickLabel = "打开外观与壁纸"
                        )
                        Spacer(Modifier.height(8.dp))
                        SettingsRow(
                            title = "底部导航",
                            subtitle = "选择底部栏显示的页面",
                            icon = Icons.Rounded.SpaceDashboard,
                            onClick = onOpenBottomNav,
                            onClickLabel = "打开底部导航设置"
                        )

                        // ============ 2) 播放 ============
                        SettingsGroupHeader("播放")
                        SettingsRow(
                            title = "队列记忆",
                            subtitle = queueSummary.trim().ifBlank { "暂无记录" },
                            icon = Icons.AutoMirrored.Rounded.QueueMusic,
                            onClick = onOpenQueue,
                            onClickLabel = "打开播放队列"
                        )
                        Spacer(Modifier.height(8.dp))
                        SettingsRow(
                            title = "睡眠定时",
                            subtitle = "到时暂停当前播放",
                            icon = Icons.Rounded.Bedtime,
                            onClick = onSleep,
                            onClickLabel = "打开睡眠定时"
                        )
                        Spacer(Modifier.height(8.dp))
                        SettingsRow(
                            title = "调音台 · EQ 与耳机库",
                            subtitle = "图形 EQ · 耳机曲线库 · 内置风格",
                            icon = Icons.Rounded.GraphicEq,
                            onClick = onEq,
                            onClickLabel = "打开调音台"
                        )

                        // ============ 3) 曲库与资料 ============
                        SettingsGroupHeader("曲库与资料")
                        SettingsRow(
                            title = "导入音乐",
                            subtitle = "选择目录或文件 · 扫描并导入曲库",
                            icon = Icons.Rounded.LibraryAdd,
                            onClick = onImport,
                            onClickLabel = "打开导入音乐"
                        )
                        Spacer(Modifier.height(8.dp))
                        SettingsRow(
                            title = "音乐资料管理",
                            subtitle = "缺失资料检查 · 在线自动匹配 · 人工校正",
                            icon = Icons.Rounded.CloudDownload,
                            onClick = onOnline,
                            onClickLabel = "打开音乐资料管理"
                        )
                        Spacer(Modifier.height(8.dp))
                        SettingsRow(
                            title = "曲库与备份工具",
                            subtitle = "M3U 导入导出 · 重复检查 · 重关联 · 备份恢复",
                            icon = Icons.Rounded.Storage,
                            onClick = onOpenTools,
                            onClickLabel = "打开曲库与备份工具"
                        )

                        // ============ 4) 输出与设备 ============
                        SettingsGroupHeader("输出与设备")
                        SettingsRow(
                            title = "音频输出 · USB DAC",
                            subtitle = "系统混音 / USB DAC 直连",
                            icon = Icons.Rounded.Usb,
                            onClick = onOutput,
                            onClickLabel = "打开音频输出"
                        )
                        Spacer(Modifier.height(8.dp))
                        SettingsRow(
                            title = "诊断 · 信号链",
                            subtitle = "输出证据 · 运行时回读 · 信号链",
                            icon = Icons.Rounded.MonitorHeart,
                            onClick = onDiagnostics,
                            onClickLabel = "打开诊断与信号链"
                        )

                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

// =================================================================================================
// 外观：主题模式与界面风格（三段等宽单选）
// =================================================================================================

@Composable
private fun ThemeModeCard(
    look: Look,
    systemDark: Boolean,
    onApplyLook: (Look) -> Unit,
) {
    val currentMode = look.themeMode.takeIf { mode ->
        SettingsThemeModes.any { it.first == mode }
    } ?: "system"

    SettingsCard {
        SettingsCardTitle("主题模式")
        Spacer(Modifier.height(10.dp))
        SettingsSegmented(
            options = SettingsThemeModes,
            selected = currentMode,
            onSelect = { mode ->
                onApplyLook(
                    look.copy(
                        themeMode = mode,
                        light = when (mode) {
                            "light" -> true
                            "dark" -> false
                            else -> !systemDark
                        }
                    )
                )
            }
        )
        Spacer(Modifier.height(8.dp))
        SettingsCardCaption("跟随系统会随系统深浅色自动切换")
    }
}

@Composable
private fun StyleCard(
    look: Look,
    selectedStyle: Int,
    onApplyLook: (Look) -> Unit,
) {
    SettingsCard {
        SettingsCardTitle("界面风格")
        Spacer(Modifier.height(10.dp))
        SettingsSegmented(
            options = SettingsStyleLabels.mapIndexed { index, label -> index to label },
            selected = selectedStyle,
            onSelect = { index -> onApplyLook(look.copy(style = index)) }
        )
        Spacer(Modifier.height(8.dp))
        SettingsCardCaption(
            SettingsStyleHints.getOrElse(selectedStyle) { SettingsStyleHints[0] }
        )
    }
}

@Composable
private fun <T> SettingsSegmented(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.chunked(3).forEach { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                row.forEach { (value, label) ->
                    val isSelected = value == selected
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(SettingsSegmentShape)
                            .background(if (isSelected) SelectedTint else Surface2)
                            .then(
                                if (isSelected) {
                                    Modifier.border(1.dp, Amber.copy(alpha = 0.45f), SettingsSegmentShape)
                                } else {
                                    Modifier
                                }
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
    }
}

// =================================================================================================
// 通用设置行与卡片
// =================================================================================================

@Composable
private fun SettingsGroupHeader(
    title: String,
    first: Boolean = false,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = TextTertiary,
        letterSpacing = 0.8.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (first) 8.dp else 22.dp, bottom = 8.dp)
            .semantics { heading() }
    )
}

@Composable
private fun SettingsRow(
    title: String,
    onClick: () -> Unit,
    onClickLabel: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    trailingText: String? = null,
    subtitleMaxLines: Int = 3,
) {
    val light = lightPalette.value
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(SettingsCardShape)
            .background(Surface1)
            .then(if (light) Modifier.border(1.dp, OutlineSoft, SettingsCardShape) else Modifier)
            .clickable(
                role = Role.Button,
                onClickLabel = onClickLabel,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(SelectedTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Amber,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = subtitleMaxLines,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!trailingText.isNullOrBlank()) {
            Text(
                text = trailingText,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                textAlign = TextAlign.End,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = TextTertiary,
            modifier = Modifier
                .padding(start = 2.dp)
                .size(20.dp)
        )
    }
}

@Composable
private fun SettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val light = lightPalette.value
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(SettingsCardShape)
            .background(Surface1)
            .then(if (light) Modifier.border(1.dp, OutlineSoft, SettingsCardShape) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content
    )
}

@Composable
private fun SettingsCardTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = TextPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() }
    )
}

@Composable
private fun SettingsCardCaption(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = TextSecondary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}
