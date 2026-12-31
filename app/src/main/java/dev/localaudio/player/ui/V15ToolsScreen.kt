package dev.localaudio.player.ui

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.localaudio.player.data.EnrichmentStore
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.backup.BackupCodec
import dev.localaudio.player.data.backup.BackupDecodeResult
import dev.localaudio.player.data.backup.BackupDocument
import dev.localaudio.player.data.backup.BackupMerger
import dev.localaudio.player.data.backup.CorrectionBackup
import dev.localaudio.player.data.backup.MergeResult
import dev.localaudio.player.data.backup.PlaylistBackup
import dev.localaudio.player.data.backup.RestoreMode
import dev.localaudio.player.data.backup.RestoreOptions
import dev.localaudio.player.data.maintenance.DuplicateConfidence
import dev.localaudio.player.data.maintenance.DuplicateFinder
import dev.localaudio.player.data.maintenance.DuplicateGroup
import dev.localaudio.player.data.maintenance.DuplicateReport
import dev.localaudio.player.data.maintenance.InvalidRefPlan
import dev.localaudio.player.data.maintenance.InvalidRefs
import dev.localaudio.player.data.maintenance.MaintenanceApplier
import dev.localaudio.player.data.playbackstate.PlaybackMemo
import dev.localaudio.player.data.playbackstate.PlaybackModes
import dev.localaudio.player.data.playbackstate.PlaybackSource
import dev.localaudio.player.data.playbackstate.PlaybackStateStore
import dev.localaudio.player.data.playlist.ImportMode
import dev.localaudio.player.data.playlist.M3uCodec
import dev.localaudio.player.data.playlist.M3uEntry
import dev.localaudio.player.data.playlist.M3uImportPlan
import dev.localaudio.player.data.playlist.M3uMatcher
import dev.localaudio.player.data.playlist.PlaylistNames
import dev.localaudio.player.data.playlist.PlaylistStore
import dev.localaudio.player.data.playlist.TrackRef
import dev.localaudio.player.data.store.AtomicFiles
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.Danger
import dev.localaudio.player.ui.theme.DangerTint
import dev.localaudio.player.ui.theme.Hairline
import dev.localaudio.player.ui.theme.NeutralTint
import dev.localaudio.player.ui.theme.Obsidian
import dev.localaudio.player.ui.theme.OnAccent
import dev.localaudio.player.ui.theme.SelectedTint
import dev.localaudio.player.ui.theme.Surface1
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Surface3
import dev.localaudio.player.ui.theme.Teal
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import dev.localaudio.player.ui.theme.VerifiedTint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// =================================================================================================
// 澄音 v1.5.0 · 曲库与备份工具页（纯界面层）
//
// 约定：
// - 本页只读写歌单 SharedPreferences、人工校正（经 EnrichmentStore.applyBackup）、播放记忆文件与
//   用户通过系统文件选择器指定的文件；绝不联网、绝不删除或修改任何音频文件。
// - 全屏 Surface 内容由宿主用全屏 Dialog（usePlatformDefaultWidth = false,
//   decorFitsSystemWindows = false, onDismissRequest = onBack）包裹，与 EqScreen / LyricsScreen 一致。
// - 所有颜色来自 ui.theme token，交互目标不小于 48dp。
// =================================================================================================

private const val BACKUP_MAX_BYTES = 8 * 1024 * 1024
private val ToolsTabTitles = listOf("歌单与 M3U", "曲库检查", "备份恢复", "播放记忆")

private enum class NoticeTone { NEUTRAL, SUCCESS, ERROR }

/** 读取用户选中文件时超过大小上限（不携带任何路径信息）。 */
private class LimitExceededException : Exception()

private sealed interface M3uImportUi {
    data object Idle : M3uImportUi
    data object Loading : M3uImportUi
    data class Failed(val message: String, val details: List<String> = emptyList()) : M3uImportUi
    data class Ready(
        val defaultName: String,
        val fileName: String?,
        val plan: M3uImportPlan,
        val warnings: List<String>,
        val errors: List<String>,
        val parsedCount: Int,
        val original: Map<String,List<Long>>,
    ) : M3uImportUi
}

private data class InvalidPlaylistData(val name: String, val ids: List<Long>, val plan: InvalidRefPlan)

private data class InvalidUndo(val name: String, val originalIds: List<Long>, val removedCount: Int)

private data class PlaylistApplyOutcome(val written: Int, val failed: Int, val removed: Int)

// One restore transaction across recomposition, rotation and multiple windows.
private val restoreWriter = kotlinx.coroutines.sync.Mutex()

private data class RestoreOutcome(val ok: Boolean, val message: String)

private data class RestoreCounts(
    val addedPlaylists: Int,
    val mergedPlaylists: Int,
    val keptPlaylists: Int,
    val replacedPlaylists: Int,
    val removedPlaylists: Int,
    val addedCorrections: Int,
    val mergedCorrections: Int,
    val keptCorrections: Int,
    val unmatchedCorrections: Int,
    val warnings: List<String>,
)

private data class BackupImportPreview(
    val backup: BackupDocument,
    val decodeWarnings: List<String>,
    val localPlaylists: Map<String, List<Long>>,
    val localCorrections: Map<Long, TrackEnrichment>,
    val mergedMerge: MergeResult,
    val mergedReplace: MergeResult,
)

private sealed interface BackupLoadOutcome {
    data class Ready(val preview: BackupImportPreview) : BackupLoadOutcome
    data class Failed(val message: String) : BackupLoadOutcome
}

private sealed interface MemoUiState {
    data object Loading : MemoUiState
    data object Empty : MemoUiState
    data class Loaded(val memo: PlaybackMemo) : MemoUiState
}

/**
 * 曲库与备份工具页：歌单与 M3U / 曲库检查 / 备份恢复 / 播放记忆。
 *
 * @param tracks 当前曲库快照。
 * @param enrichments 已解析（合并本地标签兜底）的人工校正，来自 EnrichmentStore / PlayerApp 的组合结果。
 * @param onBack 顶栏返回（宿主应同时把全屏 Dialog 的 onDismissRequest 接到同一回调）。
 * @param onScan 触发曲库扫描（空曲库时的“扫描音乐”入口）。
 * @param onOpenPlaylist 点击歌单行时回调歌单名；为 null 时仅展示。
 */
@Composable
internal fun V15ToolsScreen(
    tracks: List<TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
    onBack: () -> Unit,
    onScan: () -> Unit,
    onOpenPlaylist: ((String) -> Unit)? = null,
    onWriting: (Boolean) -> Unit,
) {
    var section by rememberSaveable { mutableStateOf(0) }
    var writing by remember { mutableStateOf(false) }
    val report: (Boolean) -> Unit = { writing = it; onWriting(it) }
    val host = LocalContext.current
    fun safeNavigate(action: () -> Unit) {
        if (!writing) action() else notifyPlaylist(host, "正在写入，请完成后再离开")
    }
    Surface(color = Obsidian, contentColor = TextPrimary, modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { safeNavigate(onBack) }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = TextPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "曲库与备份",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "歌单与 M3U · 曲库检查 · 备份恢复 · 播放记忆",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextTertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ToolsTabTitles.forEachIndexed { index, title ->
                    ToolsChoiceChip(
                        label = title,
                        selected = section == index,
                        onClick = { safeNavigate { section = index } },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            HorizontalDivider(color = Hairline)
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (section) {
                    0 -> PlaylistM3uSection(tracks, enrichments, { name -> safeNavigate { onOpenPlaylist?.invoke(name) } }, report)
                    1 -> LibraryCheckSection(tracks, enrichments, onScan)
                    2 -> BackupRestoreSection(report, tracks, enrichments)
                    else -> PlaybackMemorySection()
                }
            }
        }
    }
}

// =================================================================================================
// 1) 歌单与 M3U
// =================================================================================================

@Composable
private fun PlaylistM3uSection(
    tracks: List<TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
    onOpenPlaylist: ((String) -> Unit)?,
    report: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences(PlaylistStore.PREFS, Context.MODE_PRIVATE)
    }
    val scope = rememberCoroutineScope()
    val trackById = remember(tracks) { tracks.associateBy { it.id } }

    var version by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageTone by remember { mutableStateOf(NoticeTone.NEUTRAL) }
    var exportBusy by remember { mutableStateOf(false) }
    var pendingExportName by remember { mutableStateOf<String?>(null) }
    var pendingExportIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var importUi by remember { mutableStateOf<M3uImportUi>(M3uImportUi.Idle) }
    var importName by remember { mutableStateOf("") }
    var importMode by remember { mutableStateOf(ImportMode.MERGE) }
    var importBusy by remember { mutableStateOf(false) }
    androidx.compose.runtime.SideEffect { report(importBusy || exportBusy) }

    fun say(text: String, tone: NoticeTone = NoticeTone.NEUTRAL) {
        message = text
        messageTone = tone
    }

    val playlists by produceState<Map<String, List<Long>>?>(null, version) {
        value = withContext(Dispatchers.IO) { PlaylistStore.readAll(prefs) }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        val targetName = pendingExportName
        pendingExportName = null
        if (uri != null && targetName != null) {
            val targetUri: Uri = uri
            scope.launch {
                exportBusy = true
                val outcome = withContext(Dispatchers.IO) {
                    runCatching {
                        // 导出前重新读一次歌单，避免使用过期快照。
                        val fresh = PlaylistStore.readAll(prefs)
                        val ids = fresh[targetName] ?: pendingExportIds
                        val entries = ArrayList<M3uEntry>(ids.size)
                        var skipped = 0
                        for (id in ids.distinct()) {
                            val t = trackById[id]
                            if (t == null) {
                                skipped++
                                continue
                            }
                            val title = enrichments[id]?.title?.takeIf { it.isNotBlank() } ?: t.title
                            val artist = enrichments[id]?.artist?.takeIf { it.isNotBlank() } ?: t.artist
                            entries += M3uEntry(
                                location = LibraryRepository.trackUri(id).toString(),
                                title = title,
                                artist = artist,
                                durationSec = if (t.durationMs > 0L) t.durationMs / 1000L else -1L
                            )
                        }
                        val text = M3uCodec.encode(entries, playlistName = targetName)
                        val stream = context.contentResolver.openOutputStream(targetUri, "wt")
                            ?: error("no output stream")
                        stream.use { out ->
                            out.write(text.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                        Triple(targetName, entries.size, skipped)
                    }
                }
                exportBusy = false
                outcome.onSuccess { (name, written, skipped) ->
                    say(
                        "已导出「$name」· $written 首" +
                            if (skipped > 0) "（未在曲库中的 $skipped 首已跳过）" else "",
                        if (written > 0) NoticeTone.SUCCESS else NoticeTone.NEUTRAL
                    )
                }.onFailure {
                    say("导出失败：无法写入所选位置，请重试", NoticeTone.ERROR)
                }
            }
        }
    }

    val openImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val pickedUri: Uri = uri
            scope.launch {
                importUi = M3uImportUi.Loading
                message = null
                val result = withContext(Dispatchers.IO) {
                    try {
                        val bytes = readBytesLimited(context, pickedUri, M3uCodec.MAX_BYTES)
                        if (bytes == null) {
                            M3uImportUi.Failed("无法读取所选文件，请重新选择")
                        } else {
                            val text = M3uCodec.decode(bytes)
                            val parsed = M3uCodec.parse(text)
                            val displayName = runCatching { boundedRead { displayNameOf(context.applicationContext, pickedUri) } }.getOrNull()
                            if (parsed.entries.isEmpty()) {
                                val fallback = if (text.isBlank()) {
                                    "文件内容为空，未找到可导入的曲目"
                                } else {
                                    "未找到可导入的本地曲目（网络地址、绝对路径或不支持的位置已跳过）"
                                }
                                val messages = parsed.errors.ifEmpty { listOf(fallback) }
                                M3uImportUi.Failed(messages.joinToString("\n"), parsed.warnings.take(3))
                            } else {
                                val refs = tracks.map { t ->
                                    val e = enrichments[t.id]
                                    TrackRef(
                                        id = t.id,
                                        uri = LibraryRepository.trackUri(t.id).toString(),
                                        displayName = t.displayName,
                                        title = e?.title?.takeIf { it.isNotBlank() } ?: t.title,
                                        artist = e?.artist?.takeIf { it.isNotBlank() } ?: t.artist,
                                        album = e?.album?.takeIf { it.isNotBlank() } ?: t.album,
                                        durationMs = t.durationMs,
                                        sizeBytes = t.sizeBytes
                                    )
                                }
                                val baseFolder = runCatching {
                                    if (pickedUri.authority == "com.android.externalstorage.documents") {
                                        val doc = android.provider.DocumentsContract.getDocumentId(pickedUri)
                                        doc.substringBeforeLast('/', "").takeIf { it.isNotBlank() }
                                    } else null
                                }.getOrNull()
                                val plan = M3uMatcher.portable(M3uMatcher.plan(parsed.entries, refs, baseFolder))
                                val fileBase = displayName?.let { name ->
                                    val dot = name.lastIndexOf('.')
                                    val stem = if (dot > 0) name.substring(0, dot) else name
                                    PlaylistStore.normalizeName(stem)
                                }.orEmpty()
                                val rawName = parsed.playlistName?.takeIf { it.isNotBlank() }
                                    ?: fileBase.ifBlank { "导入的歌单" }
                                M3uImportUi.Ready(
                                    defaultName = PlaylistStore.normalizeName(rawName),
                                    fileName = displayName,
                                    plan = plan,
                                    warnings = parsed.warnings,
                                    errors = parsed.errors,
                                    original = PlaylistStore.readAll(prefs),
                                    parsedCount = parsed.entries.size
                                )
                            }
                        }
                    } catch (e: LimitExceededException) {
                        M3uImportUi.Failed("文件超过 2 MB 上限，已拒绝导入")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        M3uImportUi.Failed("读取或解析失败，请确认选择的是本地 M3U / M3U8 歌单文件")
                    }
                }
                importUi = result
                importMode = ImportMode.MERGE
                if (result is M3uImportUi.Ready) importName = result.defaultName else importName = ""
            }
        }
    }

    fun startExport(playlistName: String) {
        if (exportBusy) return
        exportBusy = true
        scope.launch {
            val fresh = runCatching {
                withContext(Dispatchers.IO) { PlaylistStore.readAll(prefs)[playlistName] }
            }.getOrNull()
            exportBusy = false
            if (fresh == null) {
                say("导出失败：该歌单已不存在，请刷新后重试", NoticeTone.ERROR)
            } else {
                pendingExportName = playlistName
                pendingExportIds = fresh
                exportLauncher.launch(m3uFileName(playlistName))
            }
        }
    }

    fun doImport(ui: M3uImportUi.Ready) {
        val validation = PlaylistStore.validName(importName, emptySet(), allowFavorites = true)
        if (validation != null) {
            say(validation, NoticeTone.ERROR)
            return
        }
        if (importBusy) return
        val normalized = PlaylistStore.normalizeName(importName)
        val favoritesTarget = PlaylistNames.isFavorites(normalized)
        val mode = if (favoritesTarget) ImportMode.MERGE else importMode
        val plan = ui.plan
        scope.launch {
            importBusy = true
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    PlaylistStore.importPlanToPlaylistDetailed(prefs, normalized, plan.matchedIds, mode, ui.original)
                }
            }
            importBusy = false
            outcome.onSuccess { r ->
                if (!r.ok) {
                    say("导入未完成：歌单已变化、名称无效或保存失败，请重新预览", NoticeTone.ERROR)
                } else {
                    val result = r.result
                    say(
                        "已导入「${result.name}」· ${result.added} 首，跳过重复 ${result.skipped} 首，未匹配 ${plan.unresolvedCount} 首",
                        NoticeTone.SUCCESS
                    )
                    importUi = M3uImportUi.Idle
                    importName = ""
                    importMode = ImportMode.MERGE
                    version++
                }
            }.onFailure {
                say("导入失败：无法写入歌单", NoticeTone.ERROR)
            }
        }
    }

    val playlistsNow = playlists
    val messageNow = message
    val toneNow = messageTone
    val uiNow = importUi
    val exportBusyNow = exportBusy
    val importBusyNow = importBusy

    LazyColumn(
        modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (messageNow != null) {
            item(key = "m3u-msg") { ToolsNotice(messageNow, toneNow) }
        }

        item(key = "m3u-playlists") {
            ToolsSectionCard {
                ToolsSectionHeader("歌单", "包含收藏 · 点击歌单行可打开歌单")
                if (playlistsNow == null) {
                    ToolsLoadingRow("正在读取歌单…")
                } else {
                    val pls = playlistsNow
                    if (onOpenPlaylist == null) {
                        ToolsCaption("当前页面仅展示歌单；可在曲库页打开歌单。")
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        pls.forEach { (name, ids) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(
                                            enabled = onOpenPlaylist != null,
                                            role = Role.Button
                                        ) { onOpenPlaylist?.invoke(name) }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = name,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = TextPrimary,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (PlaylistNames.isFavorites(name)) {
                                                Spacer(Modifier.width(6.dp))
                                                ToolsBadge("内置", VerifiedTint, Teal)
                                            }
                                        }
                                        Text(
                                            text = "${ids.size} 首" + (if (onOpenPlaylist != null) " · 点击打开" else ""),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    ToolsOutlinedButton(
                                        text = "导出 M3U8",
                                        onClick = { startExport(name) },
                                        enabled = !exportBusyNow,
                                        modifier = Modifier.padding(start = 8.dp)
                                    )
                                }
                        }
                    }
                    ToolsCaption("导出内容包含曲名、艺人与时长；未在曲库中的引用会被跳过并提示数量。")
                }
            }
        }

        item(key = "m3u-import") {
            ToolsSectionCard {
                ToolsSectionHeader("导入 M3U / M3U8", "只读取本地歌单文件，不联网；仅导入曲库中已匹配的曲目")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ToolsPrimaryButton(
                        text = "选择 M3U / M3U8 文件",
                        onClick = {
                            openImportLauncher.launch(
                                arrayOf(
                                    "audio/x-mpegurl",
                                    "audio/mpegurl",
                                    "text/plain",
                                    "application/vnd.apple.mpegurl",
                                    "*/*"
                                )
                            )
                        },
                        enabled = uiNow !is M3uImportUi.Loading && !importBusyNow
                    )
                }
                ToolsCaption("支持 UTF-8 编码，文件大小上限 2 MB；网络地址、绝对路径与不支持的位置行会被跳过并提示。")
                when (val ui = uiNow) {
                    is M3uImportUi.Idle -> Unit
                    is M3uImportUi.Loading -> ToolsLoadingRow("正在读取并解析歌单…")
                    is M3uImportUi.Failed -> {
                        ToolsNotice(ui.message, NoticeTone.ERROR)
                        if (ui.details.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                ui.details.take(3).forEach { line ->
                                    ToolsCaption("提示：$line", TextTertiary)
                                }
                            }
                        }
                    }
                    is M3uImportUi.Ready -> {
                        val readyUi: M3uImportUi.Ready = ui
                        HorizontalDivider(color = Hairline)
                        val plan = readyUi.plan
                        Text(
                            text = "可解析 ${plan.matchedCount} 首 / 歧义 ${plan.ambiguousCount} 首 / 未匹配 ${plan.unmatchedCount} 首",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (plan.matchedCount > 0) Amber else Danger,
                            fontWeight = FontWeight.SemiBold
                        )
                        ToolsCaption("文件共 ${readyUi.parsedCount} 条曲目记录" + (readyUi.fileName?.takeIf { it.isNotBlank() }?.let { " · 来源：$it" } ?: ""))
                        if (readyUi.errors.isNotEmpty()) {
                            readyUi.errors.forEach { ToolsNotice(it, NoticeTone.ERROR) }
                        }
                        if (readyUi.warnings.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                readyUi.warnings.take(3).forEach { line -> ToolsCaption("提示：$line", TextTertiary) }
                                if (readyUi.warnings.size > 3) {
                                    ToolsCaption("…另有 ${readyUi.warnings.size - 3} 条提示未显示", TextTertiary)
                                }
                            }
                        }

                        val nameError = PlaylistStore.validName(importName, emptySet(), allowFavorites = true)
                        val foldedName = PlaylistNames.key(importName)
                        val existingTarget = playlistsNow?.keys?.firstOrNull { key ->
                            foldedName.isNotEmpty() && PlaylistNames.key(key) == foldedName
                        }
                        val favoritesTarget = PlaylistNames.isFavorites(importName) ||
                            (existingTarget != null && PlaylistNames.isFavorites(existingTarget))

                        OutlinedTextField(
                            value = importName,
                            onValueChange = { importName = PlaylistStore.normalizeName(it) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            isError = nameError != null,
                            label = {
                                Text(
                                    "导入到歌单名称",
                                    color = if (nameError != null) Danger else TextSecondary,
                                    maxLines = 2
                                )
                            },
                            supportingText = {
                                Text(
                                    text = nameError ?: "最多 ${PlaylistStore.MAX_NAME} 个字符，不能包含 / 或 \\",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (nameError != null) Danger else TextTertiary
                                )
                            },
                            shape = RoundedCornerShape(12.dp),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Amber.copy(alpha = 0.55f),
                                unfocusedBorderColor = Hairline,
                                focusedContainerColor = Surface2,
                                unfocusedContainerColor = Surface2,
                                cursorColor = Amber,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary
                            )
                        )

                        if (existingTarget != null) {
                            ToolsNotice(
                                "目标歌单「$existingTarget」已存在：选择“合并”会追加并去重；选择“替换”会覆盖原曲目" +
                                    (if (PlaylistNames.isFavorites(existingTarget)) "（「收藏」只能合并，不能替换）。" else "。"),
                                NoticeTone.NEUTRAL
                            )
                        }
                        ToolsCaption("若目标歌单已存在：")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ToolsChoiceChip(
                                label = "合并（追加去重）",
                                selected = importMode == ImportMode.MERGE || favoritesTarget,
                                onClick = { importMode = ImportMode.MERGE },
                                modifier = Modifier.weight(1f)
                            )
                            ToolsChoiceChip(
                                label = if (favoritesTarget) "替换（收藏不可用）" else "替换（覆盖原歌单）",
                                selected = importMode == ImportMode.REPLACE && !favoritesTarget,
                                onClick = { importMode = ImportMode.REPLACE },
                                enabled = !favoritesTarget,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        ToolsCaption("匹配预览（前 50 条）：")
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Surface2)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            plan.matches.take(50).forEach { match ->
                                val matched = match.track
                                when {
                                    matched != null -> Text(
                                        text = "已匹配：${matched.title.ifBlank { "未命名曲目" }} — ${matched.artist.ifBlank { "未知艺人" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    match.ambiguous -> Text(
                                        text = "歧义：${locationBasename(match.entry.location)} · ${match.candidates.size} 个候选，未导入",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Amber,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    else -> Column {
                                        Text(
                                            text = "未找到对应文件：${locationBasename(match.entry.location)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val hint = extinfHint(match.entry)
                                        if (hint.isNotBlank()) {
                                            ToolsCaption("EXTINF 提示：$hint", TextTertiary)
                                        }
                                    }
                                }
                            }
                            if (plan.total > 50) {
                                ToolsCaption("…另有 ${plan.total - 50} 条未在预览中显示", TextTertiary)
                            }
                            if (plan.total == 0) {
                                ToolsCaption("没有可预览的条目", TextTertiary)
                            }
                        }
                        ToolsCaption("仅数字 ID 且缺少匹配标题的条目会跳过。只导入已唯一匹配的 ${plan.matchedIds.size} 首；歧义与未匹配的条目不会写入歌单。")
                        if (plan.matchedIds.isEmpty()) {
                            ToolsNotice("没有可导入的曲目：全部条目未匹配或存在歧义。", NoticeTone.ERROR)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ToolsPrimaryButton(
                                text = "导入",
                                onClick = { doImport(readyUi) },
                                enabled = plan.matchedIds.isNotEmpty() && nameError == null && !importBusyNow,
                                modifier = Modifier.weight(1f)
                            )
                            ToolsOutlinedButton(
                                text = "取消",
                                onClick = {
                                    importUi = M3uImportUi.Idle
                                    importName = ""
                                    importMode = ImportMode.MERGE
                                },
                                enabled = !importBusyNow,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

// =================================================================================================
// 2) 曲库检查
// =================================================================================================

@Composable
private fun LibraryCheckSection(
    tracks: List<TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
    onScan: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences(PlaylistStore.PREFS, Context.MODE_PRIVATE)
    }
    val scope = rememberCoroutineScope()
    val trackById = remember(tracks) { tracks.associateBy { it.id } }

    var checkToken by remember { mutableIntStateOf(0) }
    var dataVersion by remember { mutableIntStateOf(0) }
    var expandedNames by remember { mutableStateOf(setOf<String>()) }
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    var confirmClearRelink by remember { mutableStateOf(false) }
    var undo by remember { mutableStateOf<InvalidUndo?>(null) }
    var checkMessage by remember { mutableStateOf<String?>(null) }
    var checkTone by remember { mutableStateOf(NoticeTone.NEUTRAL) }

    val duplicateReport by produceState<DuplicateReport?>(null, tracks, checkToken) {
        value = if (tracks.isEmpty()) {
            DuplicateReport(emptyList(), 0)
        } else {
            withContext(Dispatchers.Default) { DuplicateFinder.find(tracks) }
        }
    }
    val playlistData by produceState<List<InvalidPlaylistData>?>(null, tracks, dataVersion) {
        value = withContext(Dispatchers.IO) {
            val all = PlaylistStore.readAll(prefs)
            val known = tracks.mapTo(HashSet()) { it.id }
            all.map { (name, ids) -> InvalidPlaylistData(name, ids, InvalidRefs.plan(ids, known)) }
        }
    }
    val relinkMap by produceState<Map<Long, Long>?>(null, dataVersion) {
        value = withContext(Dispatchers.IO) { MaintenanceApplier.loadRelinkMap(context) }
    }

    fun sayCheck(text: String, tone: NoticeTone) {
        checkMessage = text
        checkTone = tone
    }

    fun removeInvalidFor(name: String) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val original = MaintenanceApplier.readPlaylistIds(context, name)
                    if (original == null) {
                        null
                    } else {
                        val known = tracks.mapTo(HashSet()) { it.id }
                        val plan = InvalidRefs.plan(original, known)
                        val removed = MaintenanceApplier.removeInvalid(context, name, plan.invalidIds())
                        if (removed == null) null else InvalidUndo(name, original, removed.size)
                    }
                }.getOrNull()
            }
            when {
                result == null -> sayCheck("移除失败：歌单已变化或写入失败，请重新检查", NoticeTone.ERROR)
                result.removedCount == 0 -> sayCheck("没有可移除的失效引用（歌单可能已更新）", NoticeTone.NEUTRAL)
                else -> {
                    undo = result
                    sayCheck("已移除 ${result.removedCount} 条引用 · 只移除歌单引用，不删除音乐文件", NoticeTone.SUCCESS)
                    dataVersion++
                }
            }
        }
    }

    fun undoRemove() {
        val target = undo ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { MaintenanceApplier.restoreIds(context, target.name, target.originalIds) }.getOrDefault(false)
            }
            if (ok) {
                undo = null
                sayCheck("已撤销：恢复 ${target.removedCount} 条引用（${target.name}）", NoticeTone.SUCCESS)
                dataVersion++
            } else {
                sayCheck("撤销失败：无法写回歌单", NoticeTone.ERROR)
            }
        }
    }

    fun clearRelink() {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { MaintenanceApplier.clearRelinkMap(context) }.getOrDefault(false)
            }
            if (ok) sayCheck("已清除重关联映射（不撤回已写入歌单的 ID）", NoticeTone.SUCCESS)
            else sayCheck("清除失败：无法写入映射存储", NoticeTone.ERROR)
            dataVersion++
        }
    }

    val reportNow = duplicateReport
    val dataNow = playlistData
    val invalidEntries = dataNow?.filter { it.plan.hasInvalid }.orEmpty()
    val relinkNow = relinkMap
    val messageNow = checkMessage
    val toneNow = checkTone
    val undoNow = undo
    val expandedNow = expandedNames

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (messageNow != null) {
                item(key = "check-msg") { ToolsNotice(messageNow, toneNow) }
            }

            // ---- 重复音乐检查 ----
            item(key = "dup-header") {
                ToolsSectionCard {
                    ToolsSectionHeader("重复音乐检查", "仅检查，不删除任何文件")
                    if (reportNow == null) {
                        ToolsLoadingRow("正在检查疑似重复曲目…")
                    } else {
                        Text(
                            text = if (reportNow.totalGroups == 0) {
                                "未发现疑似重复曲目"
                            } else {
                                "发现 ${reportNow.totalGroups} 组疑似重复 · 多出 ${reportNow.duplicateTrackCount} 首（仅检查，不删除）"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = if (reportNow.totalGroups == 0) Teal else Amber,
                            fontWeight = FontWeight.SemiBold
                        )
                        ToolsCaption("本版仅比较元数据，未做内容哈希，不代表字节完全相同；不会删除任何文件。")
                        ToolsOutlinedButton("重新检查", { checkToken++ })
                    }
                }
            }
            if (reportNow != null) {
                items(reportNow.groups, key = { "dup|${it.key}" }) { group ->
                    DuplicateGroupCard(group, trackById, enrichments)
                }
            }

            // ---- 失效引用修复 ----
            item(key = "invalid-header") {
                ToolsSectionCard {
                    ToolsSectionHeader("失效引用修复", "歌单中已不在当前曲库的曲目引用")
                    if (tracks.isEmpty()) {
                        ToolsNotice("曲库为空：请先导入/扫描音乐后再清理失效引用。", NoticeTone.ERROR)
                        ToolsOutlinedButton("扫描音乐", onScan)
                    } else {
                        ToolsCaption("当前曲库 ${tracks.size} 首。只移除歌单引用，不删除音乐文件。")
                    }
                    when {
                        dataNow == null -> ToolsLoadingRow("正在检查歌单引用…")
                        invalidEntries.isEmpty() -> Text(
                            text = "所有歌单引用均可用",
                            style = MaterialTheme.typography.titleSmall,
                            color = Teal,
                            fontWeight = FontWeight.SemiBold
                        )
                        else -> Text(
                            text = "共 ${invalidEntries.size} 个歌单存在失效引用，合计 ${invalidEntries.sumOf { it.plan.invalid.size }} 条",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Amber,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (undoNow != null) {
                        ToolsNotice(
                            "已移除 ${undoNow.removedCount} 条引用（${undoNow.name}）· 只移除歌单引用，不删除音乐文件",
                            NoticeTone.SUCCESS
                        )
                        ToolsOutlinedButton("撤销", { undoRemove() })
                    }
                }
            }
            items(invalidEntries, key = { "inv|${it.name}" }) { entry ->
                val expanded = entry.name in expandedNow
                ToolsSectionCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) {
                                expandedNames = if (entry.name in expandedNames) {
                                    expandedNames - entry.name
                                } else {
                                    expandedNames + entry.name
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${entry.plan.invalid.size} 条失效引用 · 歌单共 ${entry.ids.size} 首",
                                style = MaterialTheme.typography.bodySmall,
                                color = Amber,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = if (expanded) "收起" else "展开",
                            style = MaterialTheme.typography.labelLarge,
                            color = Amber,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                    if (expanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Surface2)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            entry.plan.invalid.take(20).forEach { (index, _) ->
                                Text(
                                    text = "第 ${index + 1} 首 · 引用不可用",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (entry.plan.invalid.size > 20) {
                                ToolsCaption("…另有 ${entry.plan.invalid.size - 20} 条未显示", TextTertiary)
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ToolsOutlinedButton(
                            text = "移除失效引用",
                            onClick = { confirmRemove = entry.name },
                            danger = true,
                            enabled = entry.plan.applicable(tracks.size) && entry.plan.hasInvalid
                        )
                        if (!entry.plan.applicable(tracks.size)) {
                            ToolsCaption("先导入/扫描音乐", Danger)
                        }
                    }
                    ToolsCaption("只移除歌单引用，不删除音乐文件。")
                }
            }

            // ---- 重关联映射 ----
            item(key = "relink-card") {
                ToolsSectionCard {
                    ToolsSectionHeader("重关联映射", "曲目重新入库后的旧 ID → 新 ID 记录")
                    if (relinkNow == null) {
                        ToolsLoadingRow("正在读取重关联映射…")
                    } else {
                        val relink = relinkNow
                        if (relink.isEmpty()) {
                            ToolsCaption("尚未记录重关联映射", TextSecondary)
                        } else {
                            Text(
                                text = "已记录 ${relink.size} 条重关联映射",
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    ToolsOutlinedButton(
                        text = "清除映射",
                        onClick = { confirmClearRelink = true },
                        danger = true,
                        enabled = relinkNow != null && relinkNow.isNotEmpty()
                    )
                    ToolsCaption("只清除映射记录，不撤回已写入歌单的 ID，也不会删除任何音乐文件。")
                }
            }
        }

        // ---- 二次确认弹窗（放在 LazyColumn 外，滚动不会销毁） ----
        val removing = confirmRemove
        if (removing != null) {
            val count = dataNow?.firstOrNull { it.name == removing }?.plan?.invalid?.size ?: 0
            ToolsConfirmDialog(
                title = "移除失效引用",
                text = "将从歌单「$removing」移除 $count 条失效引用。只移除歌单引用，不删除音乐文件。是否继续？",
                confirmLabel = "移除",
                danger = true,
                onDismiss = { confirmRemove = null },
                onConfirm = {
                    confirmRemove = null
                    removeInvalidFor(removing)
                }
            )
        }
        if (confirmClearRelink) {
            ToolsConfirmDialog(
                title = "清除重关联映射",
                text = "将清除 ${relinkNow?.size ?: 0} 条映射记录。不会撤回已写入歌单的 ID，也不会删除音乐文件。是否继续？",
                confirmLabel = "清除",
                danger = true,
                onDismiss = { confirmClearRelink = false },
                onConfirm = {
                    confirmClearRelink = false
                    clearRelink()
                }
            )
        }
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateGroup,
    trackById: Map<Long, TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
) {
    ToolsSectionCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (group.confidence) {
                DuplicateConfidence.EXACT_METADATA -> ToolsBadge("文件名+大小一致", VerifiedTint, Teal)
                DuplicateConfidence.LIKELY -> ToolsBadge("大小+标题+时长接近", SelectedTint, Amber)
                DuplicateConfidence.POSSIBLE -> ToolsBadge("标题+歌手+专辑+版本接近", NeutralTint, TextSecondary)
            }
            Text(
                text = "${group.trackIds.size} 首",
                style = MaterialTheme.typography.labelMedium,
                color = TextTertiary,
                maxLines = 2
            )
        }
        val keep = trackById[group.suggestedKeepId]
        Text(
            text = "建议保留：${keep?.let { trackTitle(it, enrichments) } ?: "曲目不可用"}（其余 ${group.trackIds.size - 1} 首可人工复核）",
            style = MaterialTheme.typography.bodyMedium,
            color = TextPrimary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            group.trackIds.forEach { id ->
                val t = trackById[id]
                if (t == null) {
                    ToolsCaption("曲目已不在当前曲库中", TextTertiary)
                } else {
                    val keepMe = id == group.suggestedKeepId
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (keepMe) VerifiedTint else Surface2)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = trackTitle(t, enrichments),
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextPrimary,
                                fontWeight = if (keepMe) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (keepMe) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "建议保留",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Teal,
                                    maxLines = 2
                                )
                            }
                        }
                        Text(
                            text = "${trackArtist(t, enrichments)} · ${formatClock(t.durationMs)} · ${formatSize(t.sizeBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        ToolsCaption(group.reason, TextTertiary)
    }
}

// =================================================================================================
// 3) 备份与恢复
// =================================================================================================

@Composable
private fun BackupRestoreSection(
    report: (Boolean) -> Unit,
    tracks: List<TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
) {
    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences(PlaylistStore.PREFS, Context.MODE_PRIVATE)
    }
    val scope = rememberCoroutineScope()
    val snapshotFile = remember(context) {
        File(File(context.filesDir, "state"), "pre_restore_backup.json")
    }

    val undoGuard = remember(snapshotFile) { File(snapshotFile.parentFile, "pre_restore_guard.sha256") }
    var backupMessage by remember { mutableStateOf<String?>(null) }
    var backupTone by remember { mutableStateOf(NoticeTone.NEUTRAL) }
    var exportBusy by remember { mutableStateOf(false) }
    var importBusy by remember { mutableStateOf(false) }
    var restoreBusy by remember { mutableStateOf(false) }
    androidx.compose.runtime.SideEffect { report(restoreBusy || exportBusy) }
    var pendingExportDoc by remember { mutableStateOf<BackupDocument?>(null) }
    var backupPreview by remember { mutableStateOf<BackupImportPreview?>(null) }
    var selectedMode by remember { mutableStateOf(RestoreMode.MERGE) }
    var confirmRestore by remember { mutableStateOf(false) }
    var confirmUndo by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val snapshotReady by produceState<Boolean?>(null, refresh) {
        value = withContext(Dispatchers.IO) { snapshotFile.isFile }
    }

    fun sayBackup(text: String, tone: NoticeTone) {
        backupMessage = text
        backupTone = tone
    }

    fun buildCurrentBackup(): BackupDocument {
        val playlists = PlaylistStore.readAll(prefs).map { (name, ids) -> PlaylistBackup(name, ids) }
        val corrections = enrichments.values
            .filter { it.trackId > 0L }
            .sortedBy { it.trackId }
            .map { it.toCorrectionBackup() }
        return BackupDocument(
            createdAt = System.currentTimeMillis(),
            playlists = playlists,
            corrections = corrections,
            relinkMapping = MaintenanceApplier.loadRelinkMap(context)
        )
    }

    val createBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val doc = pendingExportDoc
        pendingExportDoc = null
        if (uri != null && doc != null) {
            val targetUri: Uri = uri
            scope.launch {
                exportBusy = true
                val outcome = withContext(Dispatchers.IO) {
                    runCatching {
                        val text = BackupCodec.encode(doc)
                        val stream = context.contentResolver.openOutputStream(targetUri, "wt")
                            ?: error("no output stream")
                        stream.use { out ->
                            out.write(text.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                        text.length
                    }
                }
                exportBusy = false
                outcome.onSuccess {
                    sayBackup(
                        "已导出备份：歌单 ${doc.playlists.size} 个 · 人工校正 ${doc.corrections.size} 条",
                        NoticeTone.SUCCESS
                    )
                }.onFailure {
                    sayBackup("导出失败：无法生成或写入备份文件，请重试", NoticeTone.ERROR)
                }
            }
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val pickedUri: Uri = uri
            scope.launch {
                importBusy = true
                backupMessage = null
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        val bytes = readBytesLimited(context, pickedUri, BACKUP_MAX_BYTES)
                        if (bytes == null) {
                            BackupLoadOutcome.Failed("无法读取所选备份文件，请重新选择")
                        } else {
                            val text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
                            when (val decoded = BackupCodec.decode(text)) {
                                is BackupDecodeResult.Invalid -> BackupLoadOutcome.Failed(
                                    decoded.message.ifBlank { "备份文件格式无效或已损坏" }
                                )
                                is BackupDecodeResult.Ok -> {
                                    val localPlaylists = PlaylistStore.readAll(prefs)
                                    val existingIds = tracks.mapTo(HashSet()) { it.id }
                                    val mergedMerge = BackupMerger.merge(
                                        localPlaylists,
                                        enrichments,
                                        decoded.backup,
                                        existingIds = existingIds,
                                        options = RestoreOptions(mode = RestoreMode.MERGE)
                                    )
                                    val mergedReplace = BackupMerger.merge(
                                        localPlaylists,
                                        enrichments,
                                        decoded.backup,
                                        existingIds = existingIds,
                                        options = RestoreOptions(mode = RestoreMode.REPLACE_PLAYLISTS)
                                    )
                                    BackupLoadOutcome.Ready(
                                        BackupImportPreview(
                                            backup = decoded.backup,
                                            decodeWarnings = decoded.warnings,
                                            localPlaylists = localPlaylists,
                                            localCorrections = enrichments,
                                            mergedMerge = mergedMerge,
                                            mergedReplace = mergedReplace
                                        )
                                    )
                                }
                            }
                        }
                    } catch (e: LimitExceededException) {
                        BackupLoadOutcome.Failed("备份文件超过 8 MB 上限，已拒绝导入")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        BackupLoadOutcome.Failed("读取或解析备份失败，请确认文件是本应用导出的 JSON 备份")
                    }
                }
                importBusy = false
                when (outcome) {
                    is BackupLoadOutcome.Ready -> {
                        backupPreview = outcome.preview
                        selectedMode = RestoreMode.MERGE
                        sayBackup("已读取备份，请核对下方预览后确认恢复", NoticeTone.NEUTRAL)
                    }
                    is BackupLoadOutcome.Failed -> {
                        backupPreview = null
                        sayBackup(outcome.message, NoticeTone.ERROR)
                    }
                }
            }
        }
    }

    fun startBackupExport() {
        if (exportBusy) return
        scope.launch {
            exportBusy = true
            val built = withContext(Dispatchers.IO) {
                runCatching { buildCurrentBackup() }
            }
            exportBusy = false
            built.onSuccess { doc ->
                pendingExportDoc = doc
                createBackupLauncher.launch(backupFileName())
            }.onFailure {
                sayBackup("导出失败：无法读取当前歌单或人工校正", NoticeTone.ERROR)
            }
        }
    }

    fun runRestore(target: BackupImportPreview, mode: RestoreMode) {
        if (restoreBusy) return
        scope.launch {
            restoreBusy = true
            val merged = if (mode == RestoreMode.REPLACE_PLAYLISTS) target.mergedReplace else target.mergedMerge
            val outcome = withContext(Dispatchers.IO) {
                if (!restoreWriter.tryLock()) return@withContext RestoreOutcome(false, "已有恢复操作正在进行")
                try {
                    val localPlaylists = PlaylistStore.readAll(prefs)
                    if (localPlaylists != target.localPlaylists || EnrichmentStore.items.value != target.localCorrections) {
                        return@withContext RestoreOutcome(false, "预览后本地资料已变化，请重新选择备份")
                    }
                    val snapshotDoc = BackupDocument(
                        createdAt = System.currentTimeMillis(),
                        playlists = localPlaylists.map { (name, ids) -> PlaylistBackup(name, ids) },
                        corrections = target.localCorrections.values
                            .filter { it.trackId > 0L }
                            .sortedBy { it.trackId }
                            .map { it.toCorrectionBackup() },
                        relinkMapping = MaintenanceApplier.loadRelinkMap(context)
                    )
                    val snapshotText = BackupCodec.encode(snapshotDoc)
                    val snapshotOk = runCatching {
                        AtomicFiles.write(undoGuard, "pending")
                        AtomicFiles.write(snapshotFile, snapshotText)
                    }.isSuccess
                    if (!snapshotOk) {
                        RestoreOutcome(false, "恢复已中止：无法保存恢复前快照，请检查可用存储空间")
                    } else {
                        val (appliedPlaylists, postState) = synchronized(PlaylistStore) {
                            val result = applyMergedPlaylists(prefs, localPlaylists, merged.playlists, mode)
                            result to PlaylistStore.readAll(prefs)
                        }
                        if (appliedPlaylists.failed > 0) return@withContext RestoreOutcome(false, "歌单有变更或无法保存，请重新预览；未写入校正")
                        val guard = restoreIdentity(snapshotText, postState, target.localCorrections)
                        if (runCatching { AtomicFiles.write(undoGuard, guard) }.isFailure)
                            return@withContext RestoreOutcome(false, "歌单已写入，但未能保存撤销凭据。已保留快照，未写入校正")
                        var appliedCorrections = target.localCorrections
                        val applyResult = runCatching {
                            EnrichmentStore.applyBackup(merged.corrections, target.localCorrections) { appliedCorrections = it }
                        }
                        if (applyResult.isSuccess && appliedCorrections != target.localCorrections &&
                            runCatching { AtomicFiles.write(undoGuard, restoreIdentity(snapshotText, postState, appliedCorrections)) }.isFailure)
                            return@withContext RestoreOutcome(false, "资料已恢复，未能保存撤销凭据。请保留备份")
                        applyResult.fold(
                            onSuccess = { count ->
                                val modeText = if (mode == RestoreMode.REPLACE_PLAYLISTS) "替换歌单" else "合并歌单"
                                val failedText = if (appliedPlaylists.failed > 0) "，失败 ${appliedPlaylists.failed} 个" else ""
                                val removedText = if (appliedPlaylists.removed > 0) "，删除本地歌单 ${appliedPlaylists.removed} 个" else ""
                                RestoreOutcome(
                                    true,
                                    "恢复完成（$modeText）：写入歌单 ${appliedPlaylists.written} 个$failedText$removedText · 人工校正 $count 条；恢复前快照已保存"
                                )
                            },
                            onFailure = {
                                RestoreOutcome(false, "歌单已写入，但人工校正恢复失败；可点击「撤销上次恢复」还原")
                            }
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RestoreOutcome(false, "恢复失败：无法写入歌单或人工校正；可尝试「撤销上次恢复」还原")
                } finally {
                    restoreWriter.unlock()
                }
            }
            restoreBusy = false
            sayBackup(outcome.message, if (outcome.ok) NoticeTone.SUCCESS else NoticeTone.ERROR)
            backupPreview = null
            refresh++
        }
    }

    fun runUndoRestore() {
        if (restoreBusy) return
        scope.launch {
            restoreBusy = true
            val outcome = withContext(Dispatchers.IO) {
                if (!restoreWriter.tryLock()) return@withContext RestoreOutcome(false, "已有恢复操作正在进行")
                try {
                    val text = AtomicFiles.read(snapshotFile)
                    if (text == null) {
                        RestoreOutcome(false, "未找到恢复前快照，无法撤销")
                    } else {
                        val decoded = BackupCodec.decode(text)
                        if (decoded !is BackupDecodeResult.Ok) {
                            RestoreOutcome(false, "恢复前快照无法解析，无法撤销")
                        } else {
                            val snap = decoded.backup
                            val snapPlaylists: Map<String, List<Long>> = snap.playlists.associate { it.name to it.ids }
                            val localPlaylists = PlaylistStore.readAll(prefs)
                            // Keep the expected-map check at commit too: another editor may win after this read.
                            val currentCorrections = EnrichmentStore.items.value
                            if (AtomicFiles.readLimited(undoGuard, 128) != restoreIdentity(text, localPlaylists, currentCorrections))
                                return@withContext RestoreOutcome(false, "恢复后歌单、收藏或校正已变化，或缺少撤销凭据。已保留当前资料，请先导出备份")
                            val appliedPlaylists = applyMergedPlaylists(
                                prefs, localPlaylists, snapPlaylists, RestoreMode.REPLACE_PLAYLISTS
                            )
                            if (appliedPlaylists.failed > 0) return@withContext RestoreOutcome(false, "撤销未完成，请先检查歌单")
                            val snapCorrections = snap.corrections.associate { it.trackId to it.toEnrichment() }
                            val applyResult = runCatching { EnrichmentStore.applyBackup(snapCorrections, currentCorrections) }
                            applyResult.fold(
                                onSuccess = { count ->
                                    AtomicFiles.write(undoGuard, "used")
                                    RestoreOutcome(true, "已写回快照（保留新增校正与本地封面）：歌单 ${appliedPlaylists.written} 个 · 人工校正 $count 条")
                                },
                                onFailure = {
                                    RestoreOutcome(false, "歌单已还原，但人工校正还原失败，请重试或手动核对")
                                }
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RestoreOutcome(false, "撤销失败：无法读取快照或写入歌单")
                } finally {
                    restoreWriter.unlock()
                }
            }
            restoreBusy = false
            sayBackup(outcome.message, if (outcome.ok) NoticeTone.SUCCESS else NoticeTone.ERROR)
            refresh++
        }
    }

    val messageNow = backupMessage
    val toneNow = backupTone
    val previewNow = backupPreview
    val modeNow = selectedMode
    val exportBusyNow = exportBusy
    val importBusyNow = importBusy
    val restoreBusyNow = restoreBusy
    val snapshotNow = snapshotReady
    val mergedNow = if (previewNow != null) {
        if (modeNow == RestoreMode.REPLACE_PLAYLISTS) previewNow.mergedReplace else previewNow.mergedMerge
    } else null
    val countsNow = if (previewNow != null && mergedNow != null) {
        computeRestoreCounts(previewNow, mergedNow)
    } else null

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (messageNow != null) {
                item(key = "backup-msg") { ToolsNotice(messageNow, toneNow) }
            }

            item(key = "backup-export") {
                ToolsSectionCard {
                    ToolsSectionHeader("导出备份", "把歌单与人工校正保存为 JSON 文件")
                    ToolsNotice(
                        "备份只包含歌单与人工校正，不含音频文件、外观或网络设置。",
                        NoticeTone.NEUTRAL
                    )
                    ToolsCaption("校正不包含本地封面缓存文件；封面链接只保留 https 地址，其余置空。")
                    ToolsOutlinedButton(
                        text = "导出备份 JSON",
                        onClick = { startBackupExport() },
                        enabled = !exportBusyNow && !restoreBusyNow
                    )
                    if (exportBusyNow) ToolsLoadingRow("正在生成备份…")
                }
            }

            item(key = "backup-import") {
                ToolsSectionCard {
                    ToolsSectionHeader("导入备份", "读取本应用导出的 JSON 备份并预览合并结果")
                    ToolsCaption("备份文件上限 8 MB。恢复前会自动把当前歌单与人工校正保存为快照，随后可撤销。")
                    ToolsOutlinedButton(
                        text = "选择备份文件",
                        onClick = { openBackupLauncher.launch(arrayOf("application/json", "*/*")) },
                        enabled = !importBusyNow && !restoreBusyNow
                    )
                    if (importBusyNow) ToolsLoadingRow("正在读取并校验备份…")

                    if (previewNow != null && mergedNow != null && countsNow != null) {
                        HorizontalDivider(color = Hairline)
                        Text(
                            text = "恢复预览",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = buildString {
                                append("歌单：新增 ${countsNow.addedPlaylists} 个 · 合并 ${countsNow.mergedPlaylists} 个 · 保留本地 ${countsNow.keptPlaylists} 个")
                                if (countsNow.replacedPlaylists > 0) append(" · 替换 ${countsNow.replacedPlaylists} 个")
                                if (countsNow.removedPlaylists > 0) append(" · 移除本地 ${countsNow.removedPlaylists} 个")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "人工校正：新增 ${countsNow.addedCorrections} 条 · 合并 ${countsNow.mergedCorrections} 条 · 保留本地 ${countsNow.keptCorrections} 条 · 未匹配当前曲库 ${countsNow.unmatchedCorrections} 条",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                        ToolsCaption(
                            "备份生成时间：${formatRecordTime(previewNow.backup.createdAt)} · 备份应用版本 ${previewNow.backup.appVersion.ifBlank { "未知" }}" +
                                " · 备份内歌单 ${previewNow.backup.playlists.size} 个 · 校正 ${previewNow.backup.corrections.size} 条"
                        )
                        val warnings = countsNow.warnings
                        if (warnings.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                warnings.take(3).forEach { line -> ToolsCaption("提示：$line", TextTertiary) }
                                if (warnings.size > 3) ToolsCaption("…另有 ${warnings.size - 3} 条提示未显示", TextTertiary)
                            }
                        }
                        ToolsCaption("恢复模式：")
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ToolsChoiceChip(
                                label = "合并（推荐）",
                                selected = modeNow == RestoreMode.MERGE,
                                onClick = { selectedMode = RestoreMode.MERGE },
                                enabled = !restoreBusyNow,
                                modifier = Modifier.weight(1f)
                            )
                            ToolsChoiceChip(
                                label = "替换歌单",
                                selected = modeNow == RestoreMode.REPLACE_PLAYLISTS,
                                onClick = { selectedMode = RestoreMode.REPLACE_PLAYLISTS },
                                enabled = !restoreBusyNow,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        ToolsCaption(
                            if (modeNow == RestoreMode.REPLACE_PLAYLISTS) {
                                "替换歌单：用备份歌单覆盖本地歌单（本地有而备份没有的非收藏歌单会被删除；「收藏」永不删除，为空也保留）；人工校正仍按字段合并，保留本地人工修改。"
                            } else {
                                "合并（推荐）：把备份歌单合并进本地（已存在的同名歌单追加去重、不删除本地其他歌单）；人工校正按字段合并，保留本地人工修改。"
                            }
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ToolsPrimaryButton(
                                text = "确认恢复",
                                onClick = { confirmRestore = true },
                                enabled = !restoreBusyNow && !importBusyNow,
                                modifier = Modifier.weight(1f)
                            )
                            ToolsOutlinedButton(
                                text = "取消",
                                onClick = {
                                    backupPreview = null
                                    confirmRestore = false
                                },
                                enabled = !restoreBusyNow,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    HorizontalDivider(color = Hairline)
                    Text(
                        text = "撤销上次恢复",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    ToolsOutlinedButton(
                        text = "撤销上次恢复",
                        onClick = { confirmUndo = true },
                        danger = true,
                        enabled = snapshotNow == true && !restoreBusyNow
                    )
                    when (snapshotNow) {
                        null -> ToolsLoadingRow("正在检查恢复前快照…")
                        false -> ToolsCaption("尚无恢复前快照（完成一次恢复后可用）", TextTertiary)
                        true -> ToolsCaption("已找到恢复前快照：将把歌单（按“替换歌单”方式）与人工校正还原为上次恢复前的状态；恢复后新建的非收藏歌单会被移除。")
                    }
                    if (restoreBusyNow) ToolsLoadingRow("正在写入，请稍候…")
                }
            }
        }

        if (confirmRestore && previewNow != null) {
            ToolsConfirmDialog(
                title = "确认恢复备份",
                text = "将先自动保存当前歌单与人工校正的快照到应用私有目录，再" + (
                    if (modeNow == RestoreMode.REPLACE_PLAYLISTS) {
                        "用备份歌单替换本地歌单（「收藏」不会被删除），并合并人工校正。恢复后可点击「撤销上次恢复」还原。"
                    } else {
                        "把备份歌单合并到本地（追加去重），并合并人工校正。恢复后可点击「撤销上次恢复」还原。"
                    }
                ),
                confirmLabel = "确认恢复",
                onDismiss = { confirmRestore = false },
                onConfirm = {
                    confirmRestore = false
                    runRestore(previewNow, modeNow)
                }
            )
        }
        if (confirmUndo) {
            ToolsConfirmDialog(
                title = "撤销上次恢复",
                text = "将写回恢复前的歌单与校正，保留本机封面。若恢复后又修改过歌单、收藏或校正，将停止撤销。是否继续？",
                confirmLabel = "撤销恢复",
                danger = true,
                onDismiss = { confirmUndo = false },
                onConfirm = {
                    confirmUndo = false
                    runUndoRestore()
                }
            )
        }
    }
}

private fun computeRestoreCounts(
    preview: BackupImportPreview,
    merged: MergeResult,
): RestoreCounts {
    val playlistChanges = merged.report.playlistChanges
    val correctionChanges = merged.report.correctionChanges
    return RestoreCounts(
        addedPlaylists = playlistChanges.count { it.action == "新增" },
        mergedPlaylists = playlistChanges.count { it.action == "合并" },
        keptPlaylists = playlistChanges.count { it.action == "保留本地" },
        replacedPlaylists = playlistChanges.count { it.action == "替换" },
        removedPlaylists = playlistChanges.count { it.action == "移除" },
        addedCorrections = merged.report.correctionsAdded,
        mergedCorrections = merged.report.correctionsMerged,
        keptCorrections = correctionChanges.count { it.action == "保留本地" },
        unmatchedCorrections = correctionChanges.count { it.action == "未匹配" },
        warnings = (preview.decodeWarnings + merged.report.warnings).distinct()
    )
}

/** 把合并后的歌单写回 playlists prefs。MERGE 只写变更项；REPLACE 先删除本地非收藏且不在 merged 中的歌单。 */
private fun restoreIdentity(snapshot: String, lists: Map<String, List<Long>>,
                            corrections: Map<Long, TrackEnrichment>): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    val sink = java.io.DataOutputStream(java.security.DigestOutputStream(
        object : java.io.OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }, digest))
    fun string(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        sink.writeInt(bytes.size)
        sink.write(bytes)
    }
    string(snapshot)
    sink.writeInt(corrections.size)
    for ((id, item) in corrections.toSortedMap()) {
        sink.writeLong(id)
        string(item.title)
        string(item.artist)
        string(item.album)
        string(item.albumArtist)
        string(item.coverUrl)
        string(item.coverFile)
        string(item.lyricsPlain)
        string(item.lyricsSynced)
        string(item.lyricsSource)
        string(item.source)
        sink.writeInt(item.confidence)
        sink.writeLong(item.updatedAt)
    }
    for ((name, ids) in lists.toSortedMap()) {
        string(name)
        sink.writeInt(ids.size)
        ids.forEach { sink.writeLong(it) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun applyMergedPlaylists(
    prefs: SharedPreferences,
    local: Map<String, List<Long>>,
    merged: Map<String, List<Long>>,
    mode: RestoreMode,
): PlaylistApplyOutcome {
    val localByFold = local.entries.associateBy { PlaylistNames.key(it.key) }
    // PlaylistStore 的名称匹配忽略大小写与空白；结果里若出现折叠同名的多个条目，先合并 id 避免相互覆盖。
    val mergedByFold = LinkedHashMap<String, Pair<String, List<Long>>>()
    for ((name, ids) in merged) {
        val fold = PlaylistNames.key(name)
        val existing = mergedByFold[fold]
        if (existing == null) {
            mergedByFold[fold] = name to ids
        } else {
            val union = LinkedHashSet<Long>(existing.second)
            union.addAll(ids)
            mergedByFold[fold] = existing.first to union.toList()
        }
    }
    val updates = LinkedHashMap<String, List<Long>>()
    val removals = ArrayList<String>()
    if (mode == RestoreMode.REPLACE_PLAYLISTS) {
        for ((fold, entry) in localByFold) {
            if (fold in mergedByFold) continue
            if (PlaylistNames.isFavorites(entry.key)) continue
            removals += entry.key
        }
        for ((_, pair) in mergedByFold) {
            val targetName = if (PlaylistNames.isFavorites(pair.first)) PlaylistNames.FAVORITES else pair.first
            updates[targetName] = pair.second
        }
    } else {
        for ((fold, pair) in mergedByFold) {
            val old = localByFold[fold]?.value
            if (old == pair.second) continue
            val targetName = if (PlaylistNames.isFavorites(pair.first)) PlaylistNames.FAVORITES else pair.first
            updates[targetName] = pair.second
        }
    }
    val result = PlaylistStore.applyChanges(prefs, updates, removals, expected=local)
    if (!result.ok) return PlaylistApplyOutcome(written=0, failed=maxOf(1,result.failed), removed=0)
    return PlaylistApplyOutcome(written = result.written, failed = result.failed, removed = result.removed)
}

private fun TrackEnrichment.toCorrectionBackup(): CorrectionBackup = CorrectionBackup(
    trackId = trackId,
    title = title,
    artist = artist,
    album = album,
    albumArtist = albumArtist,
    coverUrl = coverUrl.takeIf { it.startsWith("https://") }.orEmpty(),
    lyricsPlain = lyricsPlain,
    lyricsSynced = lyricsSynced,
    lyricsSource = lyricsSource,
    source = source,
    confidence = confidence,
    updatedAt = updatedAt,
)

private fun CorrectionBackup.toEnrichment(): TrackEnrichment = TrackEnrichment(
    trackId = trackId,
    title = title,
    artist = artist,
    album = album,
    albumArtist = albumArtist,
    coverUrl = coverUrl.takeIf { it.startsWith("https://") }.orEmpty(),
    coverFile = "",
    lyricsPlain = lyricsPlain,
    lyricsSynced = lyricsSynced,
    lyricsSource = lyricsSource,
    source = source,
    confidence = confidence,
    updatedAt = updatedAt,
)

// =================================================================================================
// 4) 播放记忆
// =================================================================================================

@Composable
private fun PlaybackMemorySection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val stateFile = remember(context) { File(File(context.filesDir, "state"), "playback_state.json") }
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var tone by remember { mutableStateOf(NoticeTone.NEUTRAL) }
    var confirmClear by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }

    val state by produceState<MemoUiState>(MemoUiState.Loading, refresh) {
        value = withContext(Dispatchers.IO) {
            val memo = runCatching { PlaybackStateStore(stateFile).load() }.getOrNull()
            if (memo == null) MemoUiState.Empty else MemoUiState.Loaded(memo)
        }
    }

    fun clearMemory() {
        if (clearing) return
        scope.launch {
            clearing = true
            val remaining = withContext(Dispatchers.IO) {
                runCatching {
                    val store = PlaybackStateStore(stateFile)
                    store.clear()
                    store.load()
                }.getOrNull()
            }
            clearing = false
            if (remaining == null) {
                message = "已清除播放记忆"
                tone = NoticeTone.SUCCESS
            } else {
                message = "清除未生效：播放记忆仍然存在，请重试"
                tone = NoticeTone.ERROR
            }
            refresh++
        }
    }

    val stateNow = state
    val messageNow = message
    val toneNow = tone
    val clearingNow = clearing

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (messageNow != null) {
                item(key = "memo-msg") { ToolsNotice(messageNow, toneNow) }
            }
            item(key = "memo-card") {
                ToolsSectionCard {
                    ToolsSectionHeader("播放记忆", "上次播放的来源、队列、进度与模式")
                    when (val s = stateNow) {
                        is MemoUiState.Loading -> ToolsLoadingRow("正在读取播放记忆…")
                        is MemoUiState.Empty -> Text(
                            text = "暂无播放记忆",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextSecondary,
                            fontWeight = FontWeight.SemiBold
                        )
                        is MemoUiState.Loaded -> {
                            val memo = s.memo
                            val current = memo.queue.getOrNull(memo.index)
                            ToolsKeyValue("上次来源", sourceLabel(memo.source))
                            ToolsKeyValue("队列", "${memo.queue.size} 首")
                            ToolsKeyValue(
                                "当前曲目",
                                if (current == null) "无（队列为空）"
                                else "第 ${memo.index + 1} 首 · ${current.title.ifBlank { "未知曲目" }}"
                            )
                            ToolsKeyValue(
                                "进度",
                                if (memo.durationMs > 0L) {
                                    "${formatClock(memo.positionMs)} / ${formatClock(memo.durationMs)}"
                                } else {
                                    formatClock(memo.positionMs)
                                }
                            )
                            ToolsKeyValue("模式", modeLabel(memo.mode))
                            ToolsKeyValue("随机历史", "${memo.shuffleHistory.size} 首")
                            ToolsKeyValue("记录时间", formatRecordTime(memo.updatedAt))
                        }
                    }
                    ToolsNotice(
                        "恢复队列后保持暂停。USB 直连需确认设备并手动播放。",
                        NoticeTone.NEUTRAL
                    )
                    ToolsOutlinedButton(
                        text = "清除播放记忆",
                        onClick = { confirmClear = true },
                        danger = true,
                        enabled = stateNow is MemoUiState.Loaded && !clearingNow
                    )
                    ToolsCaption("清除只删除本应用的播放记忆文件（state/playback_state.json），不会删除任何音频文件。")
                    if (clearingNow) ToolsLoadingRow("正在清除播放记忆…")
                }
            }
        }

        if (confirmClear) {
            ToolsConfirmDialog(
                title = "清除播放记忆",
                text = "将清除上次播放的队列、进度、模式与随机历史，下次启动不再续播。不会删除任何音频文件。是否继续？",
                confirmLabel = "清除",
                danger = true,
                onDismiss = { confirmClear = false },
                onConfirm = {
                    confirmClear = false
                    clearMemory()
                }
            )
        }
    }
}

// =================================================================================================
// 通用小部件
// =================================================================================================

@Composable
private fun ToolsSectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Surface1,
        border = BorderStroke(1.dp, Hairline)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

@Composable
private fun ToolsSectionHeader(title: String, subtitle: String? = null) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
    }
}

@Composable
private fun ToolsCaption(text: String, color: Color = TextSecondary) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color
    )
}

@Composable
private fun ToolsNotice(text: String, tone: NoticeTone = NoticeTone.NEUTRAL) {
    val background = when (tone) {
        NoticeTone.NEUTRAL -> NeutralTint
        NoticeTone.SUCCESS -> VerifiedTint
        NoticeTone.ERROR -> DangerTint
    }
    val foreground = when (tone) {
        NoticeTone.NEUTRAL -> TextSecondary
        NoticeTone.SUCCESS -> Teal
        NoticeTone.ERROR -> Danger
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = background
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = foreground
        )
    }
}

@Composable
private fun ToolsBadge(text: String, background: Color, foreground: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = foreground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ToolsLoadingRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Amber, strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ToolsKeyValue(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
            modifier = Modifier.width(76.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = TextPrimary,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ToolsPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Amber,
            contentColor = OnAccent,
            disabledContainerColor = Surface3,
            disabledContentColor = TextTertiary
        )
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ToolsOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val borderColor = when {
        !enabled -> Hairline
        danger -> Danger.copy(alpha = 0.55f)
        else -> Hairline
    }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        border = BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (danger && enabled) DangerTint else Color.Transparent,
            contentColor = if (danger) Danger else TextPrimary,
            disabledContentColor = TextTertiary
        )
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ToolsChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) SelectedTint else Surface2)
            .border(1.dp, if (selected) Amber.copy(alpha = 0.55f) else Hairline, shape)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = when {
                !enabled -> TextTertiary
                selected -> Amber
                else -> TextSecondary
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ToolsConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "取消",
    danger: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface1,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )
        },
        dismissButton = {
            ToolsTextButton(text = dismissLabel, onClick = onDismiss, tint = TextSecondary)
        },
        confirmButton = {
            ToolsTextButton(
                text = confirmLabel,
                onClick = onConfirm,
                tint = if (danger) Danger else Amber
            )
        }
    )
}

@Composable
private fun ToolsTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Amber,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) tint else TextTertiary,
            maxLines = 2,
            textAlign = TextAlign.Center
        )
    }
}

// =================================================================================================
// 纯函数辅助
// =================================================================================================

/** 把歌单名清洗为 SAF 建议文件名：替换路径分隔符与控制符，去掉首尾点号，空名回退。 */
internal fun m3uFileName(playlistName: String): String {
    val cleaned = buildString(playlistName.length) {
        for (ch in playlistName) {
            when {
                ch == '/' || ch == '\\' -> append('_')
                ch.isISOControl() || ch == '\u2028' || ch == '\u2029' -> append(' ')
                else -> append(ch)
            }
        }
    }.trim().trim('.').ifEmpty { "playlist" }.take(64)
    return "$cleaned.m3u8"
}

private fun backupFileName(now: Long = System.currentTimeMillis()): String =
    "chengyin-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(now)) + ".json"

/** 读取 ContentResolver URI 的内容，最多 [maxBytes] 字节；超限抛 [LimitExceededException]。 */
private val providerReaders = java.util.concurrent.ThreadPoolExecutor(
    0, 2, 15, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue(),
    java.util.concurrent.ThreadFactory { task -> Thread(task, "PlaylistDocument").apply { isDaemon=true } }
)

// A misbehaving document provider can ignore interruption. Bound both the wait and worker count.
private fun <T> boundedRead(block: () -> T): T {
    val task = providerReaders.submit(java.util.concurrent.Callable { block() })
    return try { task.get(12, java.util.concurrent.TimeUnit.SECONDS) }
    catch (e: java.util.concurrent.ExecutionException) { throw (e.cause ?: e) }
    finally { task.cancel(true) }
}

private fun readBytesLimited(context: Context, uri: Uri, maxBytes: Int): ByteArray? = boundedRead {
    readDocument(context.applicationContext, uri, maxBytes)
}

private fun readDocument(context: Context, uri: Uri, maxBytes: Int): ByteArray? {
    val input = context.contentResolver.openInputStream(uri) ?: return null
    input.use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (read == 0 || Thread.currentThread().isInterrupted) throw java.io.IOException("读取已停止")
            total += read
            if (total > maxBytes) throw LimitExceededException()
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}

/** 读取用户所选文件的显示名（不含路径）；部分 provider 不支持查询时返回 null。 */
private fun displayNameOf(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && !cursor.isNull(column)) cursor.getString(column)?.takeIf { it.isNotBlank() } else null
        } else null
    }
}.getOrNull()

/** 未匹配 M3U 条目展示用：只取 basename，不显示目录、绝对路径或完整 URL。 */
private fun locationBasename(location: String): String {
    val trimmed = location.trim().substringBefore('?').substringBefore('#').trimEnd('/')
    val rawTail = trimmed.substringAfterLast('/').substringAfterLast('\\')
    val decoded = runCatching { Uri.decode(rawTail) }.getOrDefault(rawTail)
    val tail = decoded.substringAfterLast('/').substringAfterLast('\\').trim()
    return tail.ifEmpty { "未命名位置" }.take(80)
}

/** 未匹配条目的 #EXTINF 提示（标题 — 艺人）；不包含任何位置信息。 */
private fun extinfHint(entry: M3uEntry): String {
    val parts = listOf(entry.title.trim(), entry.artist.trim()).filter { it.isNotEmpty() }
    return parts.joinToString(" — ").take(100)
}

private fun trackTitle(track: TrackEntity, enrichments: Map<Long, TrackEnrichment>): String =
    enrichments[track.id]?.title?.takeIf { it.isNotBlank() } ?: track.title.ifBlank { "未命名曲目" }

private fun trackArtist(track: TrackEntity, enrichments: Map<Long, TrackEnrichment>): String =
    enrichments[track.id]?.artist?.takeIf { it.isNotBlank() } ?: track.artist.ifBlank { "未知艺人" }

/** mm:ss（超过 1 小时时分钟数继续累加）。 */
private fun formatClock(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

private fun formatSize(bytes: Long): String = when {
    bytes <= 0L -> "大小未知"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

private fun sourceLabel(source: PlaybackSource): String = when (source) {
    PlaybackSource.SYSTEM -> "系统混音"
    PlaybackSource.USB -> "USB 直连"
}

private fun modeLabel(mode: String): String = when (PlaybackModes.normalize(mode)) {
    PlaybackModes.ALL -> "列表循环"
    PlaybackModes.ONE -> "单曲循环"
    PlaybackModes.SHUFFLE -> "随机播放"
    else -> "顺序播放"
}

private fun formatRecordTime(updatedAt: Long): String {
    if (updatedAt <= 0L) return "未记录"
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(updatedAt))
    }.getOrDefault("未记录")
}
