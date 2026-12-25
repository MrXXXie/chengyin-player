package dev.localaudio.player.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import dev.localaudio.player.audio.OutputMode
import dev.localaudio.player.audio.OutputState
import dev.localaudio.player.audio.OutputStateStore
import dev.localaudio.player.audio.SpectrumStore
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.audio.UsbDirectState
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.EnrichmentStore
import dev.localaudio.player.data.LocalTagReader
import dev.localaudio.player.data.OnlineMetadataService
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.looksLikeDsd
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.AmberDeep
import dev.localaudio.player.ui.theme.AppTheme
import dev.localaudio.player.ui.theme.Danger
import dev.localaudio.player.ui.theme.Obsidian
import dev.localaudio.player.ui.theme.OutlineSoft
import dev.localaudio.player.ui.theme.Surface1
import dev.localaudio.player.ui.theme.Surface2
import dev.localaudio.player.ui.theme.Surface3
import dev.localaudio.player.ui.theme.Teal
import dev.localaudio.player.ui.theme.TealDeep
import dev.localaudio.player.ui.theme.TextPrimary
import dev.localaudio.player.ui.theme.TextSecondary
import dev.localaudio.player.ui.theme.TextTertiary
import dev.localaudio.player.ui.theme.TimeStyle
import dev.localaudio.player.ui.theme.Violet
import dev.localaudio.player.ui.theme.Stroke
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

private enum class MainTab(val label: String) {
    LIBRARY("曲库"), PLAYER("播放"), OUTPUT("输出"), DIAG("诊断")
}

private const val UI_PREFS = "ui_prefs"
private const val KEY_BOTTOM_TABS = "bottom_tabs"
private val DEFAULT_BOTTOM_TABS = listOf(MainTab.LIBRARY, MainTab.PLAYER, MainTab.OUTPUT)

private fun loadBottomTabs(context: Context): List<MainTab> {
    val raw = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_BOTTOM_TABS, null)
    val saved = raw?.split(',')?.mapNotNull { name ->
        MainTab.entries.firstOrNull { it.name == name }
    }?.distinct().orEmpty()
    return saved.ifEmpty { DEFAULT_BOTTOM_TABS }
}

private fun saveBottomTabs(context: Context, tabs: List<MainTab>) {
    context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        .edit().putString(KEY_BOTTOM_TABS, tabs.joinToString(",") { it.name }).apply()
}

private fun iconForTab(tab: MainTab): ImageVector = when (tab) {
    MainTab.LIBRARY -> Icons.Rounded.LibraryMusic
    MainTab.PLAYER -> Icons.Rounded.Headphones
    MainTab.OUTPUT -> Icons.Rounded.Usb
    MainTab.DIAG -> Icons.Rounded.Verified
}

private fun tabDescription(tab: MainTab): String = when (tab) {
    MainTab.LIBRARY -> "本地曲库、搜索与在线补全"
    MainTab.PLAYER -> "播放控制、歌词与进度"
    MainTab.OUTPUT -> "输出方式、USB DAC 与设备"
    MainTab.DIAG -> "AAudio 探测、直连证据与完整报告"
}

data class PlayerSnapshot(
    val hasItem: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val mediaId: String = "",
    val uri: Uri? = null,
    val mimeType: String = "",
    val queueCount: Int = 0,
    val queueIndex: Int = 0
)

internal fun formatMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val m = total / 60
    val s = total % 60
    return String.format(Locale.US, "%d:%02d", m, s)
}

internal fun formatLabel(mime: String): String = when (mime.lowercase(Locale.US)) {
    "audio/flac", "audio/x-flac" -> "FLAC"
    "audio/mpeg" -> "MP3"
    "audio/x-wav", "audio/wav", "audio/wave" -> "WAV"
    "audio/mp4", "audio/m4a", "audio/x-m4a" -> "M4A"
    "audio/aac" -> "AAC"
    "audio/ogg", "audio/opus" -> "OGG"
    "audio/alac" -> "ALAC"
    "audio/x-ape" -> "APE"
    "audio/x-dsf", "audio/dsf", "audio/x-dff", "audio/dff", "audio/dsd" -> "DSD"
    "" -> "—"
    else -> mime.substringAfter('/').uppercase(Locale.US).take(6)
}

internal fun formatColor(mime: String): Color = when (formatLabel(mime)) {
    "FLAC", "ALAC" -> Teal
    "DSD" -> Teal
    "MP3", "AAC", "M4A" -> Amber
    "WAV" -> Violet
    "APE", "OGG" -> Color(0xFFFF8A65)
    else -> TextSecondary
}

private fun hasAudioPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

internal fun cleanText(value: String, fallback: String): String =
    value.takeIf {
        it.isNotBlank() && !it.equals("<unknown>", ignoreCase = true) && it.trim() != "—"
    } ?: fallback

internal fun formatDurationLong(ms: Long): String {
    val mins = (ms.coerceAtLeast(0L) / 60000L)
    val h = mins / 60
    val m = mins % 60
    return if (h > 0) "${h}h ${m}m" else "${m} 分钟"
}

@Composable
fun PlayerApp(controller: MediaController?, repository: LibraryRepository) {
    AppTheme {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val initialTabs = remember { loadBottomTabs(context) }
        var bottomTabs by remember { mutableStateOf(initialTabs) }
        var showSettings by remember { mutableStateOf(false) }
        var tab by remember {
            mutableStateOf(if (MainTab.LIBRARY in initialTabs) MainTab.LIBRARY else initialTabs.first())
        }
        val tracks by repository.tracks.collectAsStateWithLifecycle(initialValue = emptyList())
        val outputState by OutputStateStore.state.collectAsStateWithLifecycle()
        val usbState by UsbDirectStore.state.collectAsStateWithLifecycle()
        val snapshot = rememberPlayerSnapshot(controller)
        val enrichments by EnrichmentStore.items.collectAsStateWithLifecycle(
            initialValue = emptyMap<Long, TrackEnrichment>()
        )
        val systemTrackId = snapshot.mediaId.toLongOrNull() ?: -1L
        val uacTrackId = if (usbState.enabled) usbState.trackId else -1L
        val systemEnrichment = enrichments[systemTrackId]
        val uacEnrichment = enrichments[uacTrackId]
        val uacTrack = tracks.firstOrNull { it.id == uacTrackId }
        val systemTrack = tracks.firstOrNull { it.id == systemTrackId }
        val useUacTrack = usbState.enabled && usbState.trackId >= 0
        val activeId = if (useUacTrack) usbState.trackId else systemTrackId
        val activeEnrichment = if (useUacTrack) uacEnrichment else systemEnrichment
        val activeCover = activeEnrichment?.coverFile?.takeIf { it.isNotBlank() }
        val activeUri = if (useUacTrack) {
            LibraryRepository.trackUri(activeId)
        } else {
            snapshot.uri
        }
        val accent = rememberArtworkColor(activeId, activeUri, activeCover)
        val backdrop = rememberArtworkBitmap(activeId, activeUri, coverFile = activeCover)
        val uacActive = usbState.enabled && usbState.active
        var libraryQuery by rememberSaveable { mutableStateOf("") }
        var libraryFilter by rememberSaveable { mutableStateOf("ALL") }
        val snackbar = remember { SnackbarHostState() }

        var hasPermission by remember { mutableStateOf(hasAudioPermission(context)) }
        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted -> hasPermission = granted }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    hasPermission = hasAudioPermission(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        var scanning by remember { mutableStateOf(false) }
        var scanMessage by remember { mutableStateOf("") }
        val scanNow: () -> Unit = {
            if (!scanning) {
                scope.launch {
                    scanning = true
                    scanMessage = ""
                    try {
                        val n = repository.scan()
                        scanMessage = "扫描完成：$n 首"
                    } catch (e: Exception) {
                        scanMessage = "扫描失败：${e.message}"
                    } finally {
                        scanning = false
                    }
                }
            }
        }

        var lyricsTrackId by remember { mutableStateOf<Long?>(null) }
        var enriching by remember { mutableStateOf(false) }
        var enrichDone by remember { mutableStateOf(0) }
        var enrichTotal by remember { mutableStateOf(0) }
        var enrichJob by remember { mutableStateOf<Job?>(null) }
        val enrichService = remember { OnlineMetadataService(context.applicationContext) }
        val startEnrich: () -> Unit = {
            val job = enrichJob
            if (enriching && job != null) {
                job.cancel()
                scope.launch { snackbar.showSnackbar("已停止在线补全") }
            } else if (!enriching) {
                val latest = EnrichmentStore.items.value
                // Retry only tracks that were never attempted; individual rows can be re-matched explicitly.
                val targets = tracks.filter { t -> latest[t.id] == null }
                if (targets.isEmpty()) {
                    scope.launch { snackbar.showSnackbar("曲库信息已是最新") }
                } else {
                    enriching = true
                    enrichDone = 0
                    enrichTotal = targets.size
                    enrichJob = scope.launch {
                        try {
                            coroutineScope {
                                targets.chunked(2).forEach { pair ->
                                    pair.map { t ->
                                        async(Dispatchers.IO) { runCatching { enrichService.enrich(t) } }
                                    }.awaitAll()
                                    enrichDone += pair.size
                                }
                            }
                            snackbar.showSnackbar("在线补全完成：${targets.size} 首")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            snackbar.showSnackbar("在线补全中断：${e.message}")
                        } finally {
                            enriching = false
                        }
                    }
                }
            }
        }
        val enrichTrack: (TrackEntity) -> Unit = { t ->
            scope.launch {
                snackbar.showSnackbar("正在在线识别…")
                val r = runCatching { enrichService.enrich(t) }
                val e = r.getOrNull()
                snackbar.showSnackbar(
                    if (e != null && e.confidence > 0) "已在线匹配：${e.source}" else "未找到高置信匹配，已保留本地信息"
                )
            }
        }

        LaunchedEffect(usbState.message, usbState.isError) {
            if (usbState.isError && usbState.message.isNotBlank()) {
                snackbar.showSnackbar(usbState.message)
            }
        }
        LaunchedEffect(scanMessage) {
            if (scanMessage.isNotBlank()) {
                snackbar.showSnackbar(scanMessage)
            }
        }
        BackHandler(enabled = tab != MainTab.LIBRARY) {
            tab = if (MainTab.LIBRARY in bottomTabs) MainTab.LIBRARY else bottomTabs.first()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Obsidian)
        ) {
            if (backdrop != null) {
                Image(
                    bitmap = backdrop.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Low,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(56.dp, BlurredEdgeTreatment.Unbounded)
                        .graphicsLayer {
                            alpha = 0.38f
                            scaleX = 1.35f
                            scaleY = 1.35f
                        }
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    accent.copy(alpha = 0.22f),
                                    Color(0xFF11141A),
                                    Obsidian
                                )
                            )
                        )
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Obsidian.copy(alpha = 0.34f),
                                Obsidian.copy(alpha = 0.80f),
                                Obsidian
                            )
                        )
                    )
            )
            androidx.compose.material3.Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    if (tab != MainTab.PLAYER) {
                        AppTopBar(
                            accent = accent,
                            scanning = scanning,
                            onScan = scanNow,
                            usbActive = uacActive,
                            onSettings = { showSettings = true }
                        )
                    }
                },
                bottomBar = {
                    Column {
                        if (tab != MainTab.PLAYER) {
                            if (usbState.enabled) {
                                if (usbState.active || usbState.title.isNotBlank()) {
                                    NowPlayingBar(
                                        title = cleanText(uacEnrichment?.title ?: usbState.title, "UAC 直连播放"),
                                        artist = cleanText(uacEnrichment?.artist ?: usbState.artist, "未知艺术家"),
                                        artworkId = usbState.trackId,
                                        artworkUri = if (usbState.trackId >= 0) LibraryRepository.trackUri(usbState.trackId) else null,
                                        coverFile = uacEnrichment?.coverFile,
                                        isPlaying = usbState.active && !usbState.paused,
                                        accent = if (usbState.active) Teal else Teal.copy(alpha = 0.55f),
                                        progress = if (usbState.durationMs > 0) usbState.positionMs.toFloat() / usbState.durationMs else 0f,
                                        statusLabel = when {
                                            !usbState.active -> "UAC 已停止"
                                            usbState.paused -> "UAC 已暂停"
                                            else -> "UAC 直连 · ${usbState.dacName.ifBlank { "USB DAC" }}"
                                        },
                                        enabled = usbState.active,
                                        onToggle = { if (usbState.active) UsbDirectPlayer.pauseOrResume() },
                                        onOpen = { tab = MainTab.PLAYER }
                                    )
                                }
                            } else {
                                AnimatedVisibility(
                                    visible = snapshot.hasItem,
                                    enter = slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(180)),
                                    exit = slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(140))
                                ) {
                                    NowPlayingBar(
                                        title = cleanText(systemEnrichment?.title ?: snapshot.title, "未知曲目"),
                                        artist = cleanText(systemEnrichment?.artist ?: snapshot.artist, "未知艺术家"),
                                        artworkId = snapshot.mediaId.toLongOrNull() ?: -1L,
                                        artworkUri = snapshot.uri,
                                        coverFile = systemEnrichment?.coverFile,
                                        isPlaying = snapshot.isPlaying,
                                        accent = accent,
                                        progress = if (snapshot.durationMs > 0) snapshot.positionMs.toFloat() / snapshot.durationMs else 0f,
                                        statusLabel = if (outputState.mode == OutputMode.EXCLUSIVE) "AAudio 独占请求" else "系统混音",
                                        enabled = true,
                                        onToggle = {
                                            if (snapshot.isPlaying) controller?.pause() else controller?.play()
                                        },
                                        onOpen = { tab = MainTab.PLAYER }
                                    )
                                }
                            }
                        }
                        if (tab != MainTab.PLAYER) {
                            AppBottomBar(tab, bottomTabs) { tab = it }
                        }
                    }
                }
            ) { padding ->
                Crossfade(targetState = tab, label = "mainTab") { current ->
                    Box(
                        modifier = Modifier
                            .padding(padding)
                            .fillMaxSize()
                    ) {
                        when (current) {
                            MainTab.LIBRARY -> LibraryScreen(
                                tracks = tracks,
                                enrichments = enrichments,
                                hasPermission = hasPermission,
                                scanning = scanning,
                                enriching = enriching,
                                enrichDone = enrichDone,
                                enrichTotal = enrichTotal,
                                onEnrich = startEnrich,
                                currentMediaId = if (usbState.enabled) {
                                    usbState.trackId.takeIf { it >= 0 }?.toString()
                                } else {
                                    snapshot.mediaId.takeIf { it.isNotBlank() }
                                },
                                isPlaying = if (usbState.enabled) {
                                    usbState.active && !usbState.paused
                                } else {
                                    snapshot.isPlaying
                                },
                                query = libraryQuery,
                                onQueryChange = { libraryQuery = it },
                                filter = libraryFilter,
                                onFilterChange = { libraryFilter = it },
                                onRequestPermission = {
                                    permissionLauncher.launch(Manifest.permission.READ_MEDIA_AUDIO)
                                },
                                onScan = scanNow,
                                onPlay = { list, index ->
                                    val chosen = list[index]
                                    if (chosen.looksLikeDsd() && !UsbDirectStore.snapshot().enabled) {
                                        scope.launch {
                                            snackbar.showSnackbar("DSD 需通过 USB DAC 直连（DoP）播放，请先在「输出」页启用 USB DAC 直连")
                                        }
                                    } else if (UsbDirectStore.snapshot().enabled) {
                                        controller?.pause()
                                        UsbDirectPlayer.play(context, chosen)
                                    } else {
                                        playFrom(list, index, controller)
                                    }
                                }
                            )

                            MainTab.PLAYER -> {
                                if (usbState.enabled) {
                                    UsbDirectPlayerScreen(
                                        state = usbState,
                                        accent = accent,
                                        onBack = { tab = MainTab.LIBRARY },
                                        enrichment = uacEnrichment,
                                        onShowLyrics = {
                                            if (usbState.trackId >= 0) lyricsTrackId = usbState.trackId
                                        },
                                        onEnrich = { uacTrack?.let(enrichTrack) },
                                        enriching = enriching
                                    )
                                } else {
                                    PlayerScreen(
                                        controller = controller,
                                        snapshot = snapshot,
                                        outputState = outputState,
                                        accent = accent,
                                        onBack = { tab = MainTab.LIBRARY },
                                        enrichment = systemEnrichment,
                                        onShowLyrics = {
                                            if (systemTrackId >= 0) lyricsTrackId = systemTrackId
                                        },
                                        onEnrich = { systemTrack?.let(enrichTrack) },
                                        enriching = enriching
                                    )
                                }
                            }

                            MainTab.OUTPUT -> OutputScreen(
                                context = context,
                                outputState = outputState,
                                usbState = usbState,
                                controller = controller,
                                onOpenDiagnostics = { tab = MainTab.DIAG }
                            )

                            MainTab.DIAG -> EvidenceScreen(
                                context = context,
                                outputState = outputState
                            )
                        }
                    }
                }
            }
            val lyricsId = lyricsTrackId
            if (lyricsId != null) {
                val lt = tracks.firstOrNull { it.id == lyricsId }
                val le = enrichments[lyricsId]
                val isCurrentUac = usbState.enabled && usbState.trackId == lyricsId
                LyricsDialog(
                    title = cleanText(le?.title ?: lt?.title ?: usbState.title, "歌词"),
                    artist = cleanText(le?.artist ?: lt?.artist ?: usbState.artist, "未知艺术家"),
                    enrichment = le,
                    positionMs = if (isCurrentUac) usbState.positionMs else if (systemTrackId == lyricsId) snapshot.positionMs else 0L,
                    onDismiss = { lyricsTrackId = null }
                )
            }
            if (showSettings) {
                BottomBarSettingsDialog(
                    enabled = bottomTabs,
                    onChange = { next ->
                        if (next.isNotEmpty()) {
                            bottomTabs = next
                            saveBottomTabs(context, next)
                            if (tab !in next) tab = next.first()
                        }
                    },
                    onDismiss = { showSettings = false }
                )
            }
        }
    }
}

@Composable
private fun rememberPlayerSnapshot(controller: MediaController?): PlayerSnapshot {
    var snap by remember { mutableStateOf(PlayerSnapshot()) }
    LaunchedEffect(controller) {
        while (true) {
            val c = controller
            if (c != null) {
                val item = c.currentMediaItem
                val md = item?.mediaMetadata
                val dur = c.duration
                snap = PlayerSnapshot(
                    hasItem = item != null,
                    isPlaying = c.isPlaying,
                    positionMs = c.currentPosition.coerceAtLeast(0L),
                    durationMs = if (dur > 0) dur else 0L,
                    title = md?.title?.toString().orEmpty(),
                    artist = md?.artist?.toString().orEmpty(),
                    album = md?.albumTitle?.toString().orEmpty(),
                    mediaId = item?.mediaId.orEmpty(),
                    uri = item?.localConfiguration?.uri,
                    mimeType = md?.extras?.getString("mimeType").orEmpty(),
                    queueCount = c.mediaItemCount,
                    queueIndex = c.currentMediaItemIndex.coerceAtLeast(0)
                )
            }
            delay(300)
        }
    }
    return snap
}

@Composable
private fun AppTopBar(
    accent: Color,
    scanning: Boolean,
    onScan: () -> Unit,
    usbActive: Boolean,
    onSettings: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .shadow(10.dp, RoundedCornerShape(14.dp), ambientColor = Amber.copy(alpha = 0.55f), spotColor = Amber.copy(alpha = 0.45f))
                .clip(RoundedCornerShape(14.dp))
                .background(Brush.linearGradient(listOf(Color(0xFFFFC978), Amber, AmberDeep)))
                .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = Color(0xFF1D1300),
                modifier = Modifier.size(27.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "澄音",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.2.sp
            )
            Text(
                text = "CHENGYIN · 高保真本地音频",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = accent.copy(alpha = 0.92f),
                letterSpacing = 1.1.sp
            )
        }
        if (usbActive) {
            val dot by rememberInfiniteTransition(label = "topDot").animateFloat(
                initialValue = 0.35f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
                label = "topDotAlpha"
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Teal.copy(alpha = 0.12f))
                    .border(1.dp, Teal.copy(alpha = 0.35f), RoundedCornerShape(50))
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .graphicsLayer { alpha = dot }
                        .clip(CircleShape)
                        .background(Teal)
                )
                Spacer(Modifier.width(5.dp))
                Text("UAC", style = MaterialTheme.typography.labelSmall, color = Teal, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(4.dp))
        }
        if (scanning) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = Amber
            )
            Spacer(Modifier.width(8.dp))
        }
        IconButton(onClick = onScan, enabled = !scanning) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "扫描曲库",
                tint = Amber
            )
        }
        IconButton(onClick = onSettings) {
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "界面设置",
                tint = TextSecondary
            )
        }
    }
}

@Composable
private fun PlayingBars(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "playingBars")
    val a by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "barA"
    )
    val b by transition.animateFloat(
        initialValue = 0.65f,
        targetValue = 0.28f,
        animationSpec = infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "barB"
    )
    val c by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(tween(470, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "barC"
    )
    Row(
        modifier = modifier.height(12.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        listOf(a, b, c).forEach { h ->
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .fillMaxHeight(h.coerceIn(0.1f, 1f))
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
    }
}

@Composable
private fun NowPlayingBar(
    title: String,
    artist: String,
    artworkId: Long,
    artworkUri: Uri?,
    coverFile: String? = null,
    isPlaying: Boolean,
    accent: Color,
    progress: Float,
    statusLabel: String,
    enabled: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(280, easing = LinearEasing),
        label = "npProgress"
    )
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Surface2.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, Stroke),
        shadowElevation = 10.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable { onOpen() }
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            listOf(accent.copy(alpha = 0.14f), Color.Transparent)
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TrackArtwork(
                    trackId = artworkId,
                    uri = artworkUri,
                    size = 44.dp,
                    corner = 13.dp,
                    modifier = Modifier.shadow(6.dp, RoundedCornerShape(13.dp)),
                    coverFile = coverFile
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title.ifBlank { "未知曲目" },
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isPlaying) {
                            PlayingBars(color = accent, modifier = Modifier.padding(end = 6.dp))
                        }
                        Text(
                            text = "$statusLabel · $artist",
                            style = MaterialTheme.typography.bodySmall,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = if (enabled) 0.16f else 0.07f))
                        .clickable(enabled = enabled, role = Role.Button, onClick = onToggle),
                    contentAlignment = Alignment.Center
                ) {
                    Crossfade(targetState = isPlaying, label = "npToggle") { playing ->
                        Icon(
                            imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playing) "暂停" else "播放",
                            tint = if (enabled) accent else accent.copy(alpha = 0.5f),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = accent,
                trackColor = Surface3
            )
        }
    }
}

@Composable
private fun AppBottomBar(
    selected: MainTab,
    tabs: List<MainTab>,
    onSelect: (MainTab) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Surface1.copy(alpha = 0.55f), Surface1.copy(alpha = 0.98f))
                )
            )
    ) {
        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
        NavigationBar(
            containerColor = Color.Transparent,
            tonalElevation = 0.dp
        ) {
            tabs.forEach { tab ->
                NavigationBarItem(
                    selected = selected == tab,
                    onClick = { onSelect(tab) },
                    icon = { Icon(iconForTab(tab), contentDescription = tab.label) },
                    label = { Text(tab.label, style = MaterialTheme.typography.labelMedium) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Amber,
                        selectedTextColor = Amber,
                        indicatorColor = Amber.copy(alpha = 0.16f),
                        unselectedIconColor = TextSecondary,
                        unselectedTextColor = TextSecondary
                    )
                )
            }
        }
    }
}

@Composable
private fun LibraryScreen(
    tracks: List<TrackEntity>,
    enrichments: Map<Long, TrackEnrichment>,
    hasPermission: Boolean,
    scanning: Boolean,
    enriching: Boolean,
    enrichDone: Int,
    enrichTotal: Int,
    onEnrich: () -> Unit,
    currentMediaId: String?,
    isPlaying: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    filter: String,
    onFilterChange: (String) -> Unit,
    onRequestPermission: () -> Unit,
    onScan: () -> Unit,
    onPlay: (List<TrackEntity>, Int) -> Unit
) {
    if (!hasPermission) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(Brush.radialGradient(listOf(Amber.copy(alpha = 0.24f), Surface2)))
                    .border(1.dp, Amber.copy(alpha = 0.25f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LibraryMusic,
                    contentDescription = null,
                    tint = Amber,
                    modifier = Modifier.size(40.dp)
                )
            }
            Spacer(Modifier.height(20.dp))
            Text("允许读取本地音频", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            Spacer(Modifier.height(8.dp))
            Text(
                "扫描本机的 WAV / FLAC / MP3 等本地音频\n仅在本机读取，不上传任何文件",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(22.dp))
            Button(onClick = onRequestPermission, shape = RoundedCornerShape(16.dp)) {
                Text("授予音频权限")
            }
        }
        return
    }

    val focusManager = LocalFocusManager.current
    val formats = remember(tracks) {
        listOf("ALL") + tracks.map { it.mimeType }.distinct().sortedBy { formatLabel(it) }
    }
    LaunchedEffect(formats) {
        if (filter !in formats) onFilterChange("ALL")
    }
    val filtered = remember(tracks, query, filter, enrichments) {
        val q = query.trim().lowercase(Locale.US)
        tracks.filter { t ->
            val e = enrichments[t.id]
            (filter == "ALL" || t.mimeType == filter) &&
                (q.isEmpty() ||
                    t.title.lowercase(Locale.US).contains(q) ||
                    t.artist.lowercase(Locale.US).contains(q) ||
                    t.album.lowercase(Locale.US).contains(q) ||
                    t.displayName.lowercase(Locale.US).contains(q) ||
                    e?.title?.lowercase(Locale.US)?.contains(q) == true ||
                    e?.artist?.lowercase(Locale.US)?.contains(q) == true ||
                    e?.album?.lowercase(Locale.US)?.contains(q) == true)
        }
    }
    val counts = remember(tracks) { tracks.groupingBy { formatLabel(it.mimeType) }.eachCount() }
    val totalMs = remember(tracks) { tracks.sumOf { it.durationMs.coerceAtLeast(0L) } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "曲库",
                    style = MaterialTheme.typography.headlineSmall,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${tracks.size} 首本地音频 · ${formatDurationLong(totalMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            if (scanning) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = Amber
                )
            } else if (enriching) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Amber.copy(alpha = 0.14f))
                        .border(1.dp, Amber.copy(alpha = 0.35f), RoundedCornerShape(50))
                        .clickable { onEnrich() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(12.dp),
                        strokeWidth = 1.6.dp,
                        color = Amber
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "补全 $enrichDone/$enrichTotal",
                        style = MaterialTheme.typography.labelSmall,
                        color = Amber,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Surface2.copy(alpha = 0.85f))
                        .border(1.dp, Stroke, RoundedCornerShape(50))
                        .clickable { onEnrich() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = Amber,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "在线补全",
                        style = MaterialTheme.typography.labelSmall,
                        color = Amber,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        if (enriching) {
            LinearProgressIndicator(
                progress = {
                    if (enrichTotal > 0) (enrichDone.toFloat() / enrichTotal).coerceIn(0f, 1f) else 0f
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(1.dp)),
                color = Amber,
                trackColor = Surface3
            )
        }
        Spacer(Modifier.height(10.dp))
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            placeholder = { Text("搜索曲目 / 艺术家 / 专辑", color = TextTertiary) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = TextSecondary) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = "清除搜索", tint = TextSecondary)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Amber.copy(alpha = 0.7f),
                unfocusedBorderColor = Color.White.copy(alpha = 0.05f),
                focusedContainerColor = Surface2,
                unfocusedContainerColor = Surface2.copy(alpha = 0.85f),
                cursorColor = Amber,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary
            )
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(formats) { mime ->
                val label = if (mime == "ALL") "全部" else formatLabel(mime)
                val count = if (mime == "ALL") tracks.size else counts[label] ?: 0
                PillChip(
                    text = "$label $count",
                    selected = filter == mime,
                    onClick = { onFilterChange(mime) }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        if (tracks.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(CircleShape)
                        .background(Surface2)
                        .border(1.dp, Stroke, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.MusicNote, null, tint = Amber.copy(alpha = 0.8f), modifier = Modifier.size(38.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "曲库还是空的",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "点击下方按钮扫描本机音频，\n或点右上角刷新重新扫描",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = onScan, enabled = !scanning, shape = RoundedCornerShape(16.dp)) {
                    Text(if (scanning) "扫描中…" else "扫描本地音频")
                }
            }
            return@Column
        }
        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(CircleShape)
                        .background(Surface2)
                        .border(1.dp, Stroke, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Search, null, tint = TextSecondary, modifier = Modifier.size(36.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text("没有匹配的曲目", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Spacer(Modifier.height(6.dp))
                Text(
                    "换个关键词，或清除当前的搜索与筛选条件",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = {
                        onQueryChange("")
                        onFilterChange("ALL")
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Amber.copy(alpha = 0.45f)),
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(contentColor = Amber)
                ) {
                    Text("清除搜索与筛选")
                }
            }
            return@Column
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
        ) {
            itemsIndexed(filtered, key = { _, item -> item.id }) { index, item ->
                TrackRow(
                    track = item,
                    enrichment = enrichments[item.id],
                    isCurrent = currentMediaId != null && currentMediaId == item.id.toString(),
                    isPlaying = isPlaying,
                    onClick = { onPlay(filtered, index) }
                )
            }
        }
    }
}

private fun labelColor(label: String): Color = when (label) {
    "FLAC", "ALAC" -> Teal
    "WAV" -> Violet
    "MP3", "AAC", "M4A" -> Amber
    else -> TextSecondary
}

@Composable
private fun StatChip(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Surface2.copy(alpha = 0.85f))
            .border(1.dp, Color.White.copy(alpha = 0.05f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
private fun PillChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Amber else Surface2.copy(alpha = 0.85f))
            .border(
                width = 1.dp,
                color = if (selected) Amber else Color.White.copy(alpha = 0.07f),
                shape = RoundedCornerShape(50)
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) Color(0xFF201500) else TextSecondary
        )
    }
}

@Composable
private fun FormatBadge(mime: String, bitDepth: Int = 0) {
    val color = formatColor(mime)
    val label = formatLabel(mime) + if (bitDepth > 16) " ${bitDepth}b" else ""
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun TrackRow(
    track: TrackEntity,
    enrichment: TrackEnrichment?,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    val title = cleanText(enrichment?.title ?: track.title, LocalTagReader.cleanFilename(track.displayName))
    val artist = cleanText(enrichment?.artist ?: track.artist, "未知艺术家")
    val album = cleanText(enrichment?.album ?: track.album, "")
    val coverFile = enrichment?.coverFile?.takeIf { it.isNotBlank() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (isCurrent) {
                    Brush.horizontalGradient(
                        listOf(Amber.copy(alpha = 0.16f), Amber.copy(alpha = 0.05f), Color.Transparent)
                    )
                } else {
                    Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
                }
            )
            .border(
                1.dp,
                if (isCurrent) Amber.copy(alpha = 0.22f) else Color.Transparent,
                RoundedCornerShape(16.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TrackArtwork(
            trackId = track.id,
            uri = LibraryRepository.trackUri(track.id),
            size = 52.dp,
            corner = 14.dp,
            modifier = Modifier.shadow(5.dp, RoundedCornerShape(14.dp)),
            coverFile = coverFile
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (isCurrent) Amber else TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = buildString {
                    append(artist)
                    if (album.isNotBlank()) {
                        append(" · ")
                        append(album)
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            if (isCurrent && isPlaying) {
                PlayingBars(color = Amber)
                Spacer(Modifier.height(4.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (enrichment != null && (enrichment.source.isNotBlank() || enrichment.hasLyrics)) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = "已在线补全",
                        tint = Teal,
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(11.dp)
                    )
                }
                FormatBadge(track.mimeType, track.bitDepth)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = formatMs(track.durationMs),
                style = TimeStyle,
                color = TextTertiary
            )
        }
    }
}

@Composable
private fun ModePill(mode: OutputMode) {
    val isExclusive = mode == OutputMode.EXCLUSIVE
    val color = if (isExclusive) Teal else Amber
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (isExclusive) Icons.Rounded.Usb else Icons.Rounded.Speaker,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(13.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (isExclusive) "AAudio 独占" else "系统混音",
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun InfoPill(text: String, color: Color = TextSecondary) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Surface2)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
private fun PlayerScreen(
    controller: MediaController?,
    snapshot: PlayerSnapshot,
    outputState: OutputState,
    accent: Color,
    onBack: () -> Unit,
    enrichment: TrackEnrichment?,
    onShowLyrics: () -> Unit,
    onEnrich: () -> Unit,
    enriching: Boolean
) {
    if (controller == null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator(color = Amber)
            Spacer(Modifier.height(12.dp))
            Text("正在连接播放服务…", color = TextSecondary)
        }
        return
    }
    var dragValue by remember { mutableFloatStateOf(-1f) }
    var optimisticSeekMs by remember { mutableStateOf(-1L) }
    var optimisticAt by remember { mutableStateOf(0L) }
    LaunchedEffect(snapshot.mediaId) {
        dragValue = -1f
        optimisticSeekMs = -1L
    }
    LaunchedEffect(snapshot.positionMs, optimisticSeekMs) {
        if (optimisticSeekMs >= 0 && (
                kotlin.math.abs(snapshot.positionMs - optimisticSeekMs) < 750L ||
                    System.currentTimeMillis() - optimisticAt > 1800L
                )
        ) {
            optimisticSeekMs = -1L
        }
    }
    val isPlaying = snapshot.isPlaying
    val displayTitle = cleanText(
        enrichment?.title ?: snapshot.title,
        if (snapshot.hasItem) "未知曲目" else "未在播放"
    )
    val displayArtist = cleanText(enrichment?.artist ?: snapshot.artist, "未知艺术家")
    val displayAlbum = cleanText(enrichment?.album ?: snapshot.album, "本地音频")
    val coverFile = enrichment?.coverFile?.takeIf { it.isNotBlank() }
    val pulse by rememberInfiniteTransition(label = "playerGlow").animateFloat(
        initialValue = 0.20f,
        targetValue = 0.42f,
        animationSpec = infiniteRepeatable(tween(3000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glowPulse"
    )
    val artScale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.97f,
        animationSpec = tween(450),
        label = "artScale"
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val playScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 600f),
        label = "playScale"
    )
    val shuffleOn = controller.shuffleModeEnabled
    val shuffleBg by animateColorAsState(
        targetValue = if (shuffleOn) Amber.copy(alpha = 0.16f) else Color.Transparent,
        label = "shuffleBg"
    )
    val repeat = controller.repeatMode
    val repeatBg by animateColorAsState(
        targetValue = if (repeat != Player.REPEAT_MODE_OFF) Amber.copy(alpha = 0.16f) else Color.Transparent,
        label = "repeatBg"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Surface2.copy(alpha = 0.85f))
                    .border(1.dp, Stroke, CircleShape)
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "返回曲库",
                    tint = TextPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    "NOW PLAYING",
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.6.sp),
                    color = Amber,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = displayAlbum,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ModePill(outputState.mode)
        }
        Spacer(Modifier.height(14.dp))
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(276.dp)) {
            Box(
                modifier = Modifier
                    .size(276.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(listOf(accent.copy(alpha = pulse), Color.Transparent))
                    )
            )
            Box(
                modifier = Modifier
                    .size(244.dp)
                    .clip(CircleShape)
                    .background(Brush.radialGradient(listOf(Color(0xFF0F131A), Surface1)))
                    .border(1.dp, Color.White.copy(alpha = 0.05f), CircleShape)
            )
            TrackArtwork(
                trackId = snapshot.mediaId.toLongOrNull() ?: -1L,
                uri = snapshot.uri,
                size = 212.dp,
                corner = 26.dp,
                coverFile = coverFile,
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = artScale
                        scaleY = artScale
                    }
                    .shadow(20.dp, RoundedCornerShape(26.dp), ambientColor = accent, spotColor = accent)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(26.dp))
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = displayTitle,
            style = MaterialTheme.typography.headlineSmall,
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = displayArtist,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (displayAlbum.isNotBlank() && displayAlbum != "本地音频") {
            Spacer(Modifier.height(2.dp))
            Text(
                displayAlbum,
                style = MaterialTheme.typography.bodySmall,
                color = TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InfoPill(formatLabel(snapshot.mimeType), formatColor(snapshot.mimeType))
            InfoPill(
                if (outputState.mode == OutputMode.EXCLUSIVE) "AAudio EXCLUSIVE 请求" else "系统混音 48kHz",
                if (outputState.mode == OutputMode.EXCLUSIVE) Teal else Amber
            )
            if (enrichment?.source?.isNotBlank() == true) {
                InfoPill("在线：${enrichment.source}", Teal)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallActionChip(
                icon = Icons.Rounded.Subtitles,
                label = if (enrichment?.hasLyrics == true) "歌词" else "歌词（待补全）",
                onClick = onShowLyrics
            )
            SmallActionChip(
                icon = Icons.Rounded.AutoAwesome,
                label = when {
                    enriching -> "识别中…"
                    enrichment == null -> "在线识别"
                    else -> "重新识别"
                },
                onClick = onEnrich,
                enabled = !enriching && snapshot.hasItem
            )
        }
        Spacer(Modifier.height(14.dp))
        val duration = snapshot.durationMs.coerceAtLeast(1L).toFloat()
        val value = when {
            dragValue >= 0f -> dragValue
            optimisticSeekMs >= 0L -> optimisticSeekMs.toFloat().coerceIn(0f, duration)
            else -> snapshot.positionMs.toFloat().coerceIn(0f, duration)
        }
        AppSeekBar(
            value = value,
            range = 0f..duration,
            enabled = snapshot.hasItem && snapshot.durationMs > 0,
            modifier = Modifier.fillMaxWidth(),
            onValueChange = { dragValue = it },
            onValueChangeFinished = {
                val target = dragValue
                dragValue = -1f
                if (target >= 0f) {
                    controller.seekTo(target.toLong())
                    optimisticSeekMs = target.toLong()
                    optimisticAt = System.currentTimeMillis()
                }
            },
            onDragCancelled = { dragValue = -1f }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(formatMs(value.toLong()), style = TimeStyle, color = TextSecondary)
            Text(formatMs(snapshot.durationMs), style = TimeStyle, color = TextTertiary)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { controller.shuffleModeEnabled = !shuffleOn },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(shuffleBg)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shuffle,
                    contentDescription = "随机播放",
                    tint = if (shuffleOn) Amber else TextSecondary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Surface2.copy(alpha = 0.8f))
                    .border(1.dp, Stroke, CircleShape)
                    .clickable(role = Role.Button) { controller.seekToPreviousMediaItem() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "上一首",
                    tint = TextPrimary,
                    modifier = Modifier.size(28.dp)
                )
            }
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .graphicsLayer {
                        scaleX = playScale
                        scaleY = playScale
                    }
                    .shadow(16.dp, CircleShape, ambientColor = Amber, spotColor = Amber)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Color(0xFFFFC978), Amber, AmberDeep)))
                    .clickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        role = Role.Button
                    ) {
                        if (snapshot.isPlaying) controller.pause() else controller.play()
                    },
                contentAlignment = Alignment.Center
            ) {
                Crossfade(targetState = snapshot.isPlaying, label = "playIcon") { playing ->
                    Icon(
                        imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playing) "暂停" else "播放",
                        tint = Color(0xFF1D1300),
                        modifier = Modifier.size(38.dp)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Surface2.copy(alpha = 0.8f))
                    .border(1.dp, Stroke, CircleShape)
                    .clickable(role = Role.Button) { controller.seekToNextMediaItem() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "下一首",
                    tint = TextPrimary,
                    modifier = Modifier.size(28.dp)
                )
            }
            IconButton(
                onClick = {
                    controller.repeatMode = when (repeat) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(repeatBg)
            ) {
                Icon(
                    imageVector = if (repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    contentDescription = "循环模式",
                    tint = if (repeat != Player.REPEAT_MODE_OFF) Amber else TextSecondary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(Modifier.height(17.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Surface1.copy(alpha = 0.74f),
            border = BorderStroke(1.dp, Stroke),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Teal.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QueueMusic,
                        contentDescription = null,
                        tint = Teal,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("播放队列", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                    Text(
                        text = if (snapshot.queueCount > 0) {
                            "${snapshot.queueCount} 首 · 当前第 ${snapshot.queueIndex + 1} 首"
                        } else {
                            "尚未开始播放"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                Text("输出状态见「输出」", style = MaterialTheme.typography.labelSmall, color = TextTertiary)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun AppSeekBar(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color = Amber,
    accentDeep: Color = AmberDeep,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    onDragCancelled: () -> Unit = {}
) {
    var dragging by remember { mutableStateOf(false) }
    val curRange by rememberUpdatedState(range)
    val curOnValueChange by rememberUpdatedState(onValueChange)
    val curOnFinished by rememberUpdatedState(onValueChangeFinished)
    val curOnCancelled by rememberUpdatedState(onDragCancelled)
    val thumbRadius by animateDpAsState(
        targetValue = if (dragging) 9.dp else 6.dp,
        label = "seekThumb"
    )
    val span = (range.endInclusive - range.start).takeIf { it > 0f } ?: 1f
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(36.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    dragging = true
                    var completed = false
                    try {
                        val r = curRange
                        val sp = (r.endInclusive - r.start).takeIf { it > 0f } ?: 1f
                        fun report(x: Float) {
                            if (size.width <= 0) return
                            val f = (x / size.width.toFloat()).coerceIn(0f, 1f)
                            curOnValueChange(r.start + f * sp)
                        }
                        report(down.position.x)
                        drag(down.id) { change -> report(change.position.x) }
                        completed = true
                    } finally {
                        dragging = false
                        if (completed) curOnFinished() else curOnCancelled()
                    }
                }
            }
            .drawBehind {
                val cy = size.height / 2f
                val trackH = 4.dp.toPx()
                val r = thumbRadius.toPx()
                val x = (size.width * fraction).coerceIn(r, size.width - r)
                drawRoundRect(
                    color = Surface3,
                    topLeft = Offset(0f, cy - trackH / 2f),
                    size = Size(size.width, trackH),
                    cornerRadius = CornerRadius(trackH / 2f)
                )
                drawRoundRect(
                    brush = Brush.horizontalGradient(listOf(accentDeep, accent)),
                    topLeft = Offset(0f, cy - trackH / 2f),
                    size = Size(x.coerceAtLeast(0f), trackH),
                    cornerRadius = CornerRadius(trackH / 2f)
                )
                drawCircle(color = accent.copy(alpha = 0.22f), radius = r * 2.2f, center = Offset(x, cy))
                drawCircle(color = Color(0xFF1D1300), radius = r + 1.5.dp.toPx(), center = Offset(x, cy))
                drawCircle(color = accent, radius = r, center = Offset(x, cy))
            }
    )
}

@Composable
private fun UsbDirectPlayerScreen(
    state: UsbDirectState,
    accent: Color,
    onBack: () -> Unit,
    enrichment: TrackEnrichment?,
    onShowLyrics: () -> Unit,
    onEnrich: () -> Unit,
    enriching: Boolean
) {
    val isPlaying = state.active && !state.paused
    val displayTitle = cleanText(enrichment?.title ?: state.title, "UAC 直连播放")
    val displayArtist = cleanText(
        enrichment?.artist ?: state.artist,
        if (state.title.isNotBlank() || enrichment != null) "未知艺术家" else "从曲库选择曲目以 UAC 直连播放"
    )
    val coverFile = enrichment?.coverFile?.takeIf { it.isNotBlank() }
    var dragSeek by remember { mutableStateOf<Float?>(null) }
    var detailsOpen by remember { mutableStateOf(false) }
    val pulse by rememberInfiniteTransition(label = "uacGlow").animateFloat(
        initialValue = 0.20f,
        targetValue = 0.40f,
        animationSpec = infiniteRepeatable(tween(3000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "uacGlowPulse"
    )
    val artScale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.97f,
        animationSpec = tween(450),
        label = "uacArtScale"
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val playScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 600f),
        label = "uacPlayScale"
    )
    val statusDot by rememberInfiniteTransition(label = "uacStatusDot").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "uacDotAlpha"
    )
    val artworkUri = if (state.trackId >= 0) LibraryRepository.trackUri(state.trackId) else null
    val bpVerified = state.bitPerfect.startsWith("Verified")
    val bpText = when {
        state.bitPerfect.isBlank() -> "流状态待回读"
        bpVerified -> "流状态 Verified"
        else -> "流状态 未验证"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Surface2.copy(alpha = 0.85f))
                    .border(1.dp, Stroke, CircleShape)
                    .clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "返回曲库",
                    tint = TextPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    "USB DAC 直连",
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.6.sp),
                    color = Teal,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "绕过系统混音 · 原采样率与位深直通",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (state.active) Teal.copy(alpha = 0.12f) else Surface2.copy(alpha = 0.7f))
                    .border(
                        1.dp,
                        if (state.active) Teal.copy(alpha = 0.35f) else Stroke,
                        RoundedCornerShape(50)
                    )
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .graphicsLayer { alpha = if (state.active) statusDot else 0.4f }
                        .clip(CircleShape)
                        .background(if (state.active) Teal else TextTertiary)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = when {
                        !state.active -> "已停止"
                        state.paused -> "已暂停"
                        else -> "直连中"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state.active) Teal else TextSecondary,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(224.dp)) {
            Box(
                modifier = Modifier
                    .size(224.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(listOf(Teal.copy(alpha = pulse), Color.Transparent))
                    )
            )
            Box(
                modifier = Modifier
                    .size(196.dp)
                    .clip(CircleShape)
                    .background(Brush.radialGradient(listOf(Color(0xFF0E1517), Surface1)))
                    .border(1.dp, Teal.copy(alpha = 0.08f), CircleShape)
            )
            TrackArtwork(
                trackId = state.trackId,
                uri = artworkUri,
                size = 164.dp,
                corner = 22.dp,
                coverFile = coverFile,
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = artScale
                        scaleY = artScale
                    }
                    .shadow(16.dp, RoundedCornerShape(22.dp), ambientColor = Teal, spotColor = Teal)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(22.dp))
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = displayTitle,
            style = MaterialTheme.typography.headlineSmall,
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = displayArtist,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.mimeType.isNotBlank()) {
                InfoPill(formatLabel(state.mimeType), formatColor(state.mimeType))
            }
            val statusText = when {
                state.dsd && bpVerified -> "DSD DoP · Verified"
                state.dsd -> "DSD DoP"
                state.trackId < 0 -> bpText
                state.lossless && bpVerified -> "无损 · Verified"
                state.lossless -> "位深保持 · $bpText"
                else -> "有损源 · $bpText"
            }
            InfoPill(
                statusText,
                if (bpVerified && (state.lossless || state.dsd)) Teal else Amber
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallActionChip(
                icon = Icons.Rounded.Subtitles,
                label = if (enrichment?.hasLyrics == true) "歌词" else "歌词（待补全）",
                onClick = onShowLyrics,
                enabled = state.trackId >= 0
            )
            SmallActionChip(
                icon = Icons.Rounded.AutoAwesome,
                label = when {
                    enriching -> "识别中…"
                    enrichment == null -> "在线识别"
                    else -> "重新识别"
                },
                onClick = onEnrich,
                enabled = !enriching && state.trackId >= 0
            )
        }
        Spacer(Modifier.height(8.dp))
        if (isPlaying) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayingBars(color = Teal)
                Spacer(Modifier.width(6.dp))
                Text("直通 USB DAC", style = MaterialTheme.typography.labelSmall, color = Teal)
            }
        } else {
            Text(
                text = when {
                    state.paused -> "已暂停 · DAC 保持锁定"
                    state.active -> "正在打开 USB DAC…"
                    else -> "UAC 直连待机"
                },
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary
            )
        }
        Spacer(Modifier.height(8.dp))
        if (state.dsd) {
            Text(
                "DSD 以 DoP 原样直通，不转 PCM；实时 FFT 频谱仅用于 PCM 源。",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        } else {
            SpectrumPanel(active = isPlaying, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
        val totalMs = state.durationMs.coerceAtLeast(0L)
        val shownPosMs = dragSeek?.toLong() ?: state.positionMs
        AppSeekBar(
            value = if (totalMs > 0) shownPosMs.toFloat().coerceIn(0f, totalMs.toFloat()) else 0f,
            range = 0f..(if (totalMs > 0) totalMs.toFloat() else 1f),
            enabled = state.active && totalMs > 0,
            modifier = Modifier.fillMaxWidth(),
            accent = Teal,
            accentDeep = TealDeep,
            onValueChange = { dragSeek = it },
            onValueChangeFinished = {
                val target = dragSeek
                dragSeek = null
                if (target != null && state.active) {
                    UsbDirectPlayer.seekTo(target.toLong())
                }
            },
            onDragCancelled = { dragSeek = null }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(formatMs(shownPosMs), style = TimeStyle, color = TextSecondary)
            Text(formatMs(totalMs), style = TimeStyle, color = TextTertiary)
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .graphicsLayer {
                        scaleX = playScale
                        scaleY = playScale
                    }
                    .shadow(16.dp, CircleShape, ambientColor = Teal, spotColor = Teal)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Teal, TealDeep)))
                    .clickable(
                        enabled = state.active,
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        role = Role.Button
                    ) {
                        UsbDirectPlayer.pauseOrResume()
                    },
                contentAlignment = Alignment.Center
            ) {
                Crossfade(targetState = state.paused, label = "uacPlayIcon") { paused ->
                    Icon(
                        imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = if (paused) "继续" else "暂停",
                        tint = Color(0xFF00201C),
                        modifier = Modifier.size(38.dp)
                    )
                }
            }
            Spacer(Modifier.width(20.dp))
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(if (state.active) Teal.copy(alpha = 0.14f) else Surface2.copy(alpha = 0.5f))
                    .border(1.dp, if (state.active) Teal.copy(alpha = 0.3f) else Stroke, CircleShape)
                    .clickable(enabled = state.active, role = Role.Button) { UsbDirectPlayer.stop() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Stop,
                    contentDescription = "停止",
                    tint = if (state.active) Teal else TextTertiary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (state.paused) "继续" else "暂停",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(96.dp)
            )
            Spacer(Modifier.width(20.dp))
            Text(
                text = "停止",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(52.dp)
            )
        }
        if (state.message.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.isError) Danger else TextSecondary,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Surface1.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, Stroke),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .clickable { detailsOpen = !detailsOpen }
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Teal.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Usb,
                            contentDescription = null,
                            tint = Teal,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    Spacer(Modifier.width(9.dp))
                    Text(
                        "直连技术详情",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        if (detailsOpen) "收起" else "展开",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextTertiary
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = TextTertiary,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = if (detailsOpen) 180f else 0f }
                    )
                }
                if (detailsOpen) {
                    Spacer(Modifier.height(10.dp))
                    EvidenceLine("DAC", state.dacName.ifBlank { "—" }, TextSecondary)
                    if (state.sourceInfo.isNotBlank()) {
                        EvidenceLine("源", state.sourceInfo, TextSecondary)
                    }
                    if (state.wireInfo.isNotBlank()) {
                        EvidenceLine("线", state.wireInfo, Teal)
                    }
                    if (state.bitPerfect.isNotBlank()) {
                        EvidenceLine("流", state.bitPerfect, if (bpVerified) Teal else Amber)
                    }
                    EvidenceLine(
                        "位",
                        when {
                            state.dsd -> "DSD 原始比特 · DoP 封装无损直通"
                            state.lossless -> "无损链路 · 位深保持"
                            else -> "有损源 / 16-bit 解码"
                        },
                        if (state.lossless || state.dsd) Teal else Amber
                    )
                    if (state.pcmCrc32.isNotBlank()) {
                        EvidenceLine(
                            "CRC",
                            if (state.dsd) "写入 DoP 的 DSD 数据 CRC32=${state.pcmCrc32}（非环回）"
                            else "写入 usbdac 队列的 PCM CRC32=${state.pcmCrc32}（非环回）",
                            TextSecondary
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "无损/DSD 与 CRC 为写入 usbdac 的数据流本地校验（跳转后从跳转点重新累计）；DSD 以 DoP 封装直通（不转 PCM）；流状态由 usbdac 驱动回读；未做外部环回前不宣称整机 bit-perfect。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextTertiary
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun EvidenceLine(label: String, value: String, color: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextTertiary,
            modifier = Modifier.width(28.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 16.sp),
            color = color,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun SmallActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Surface2.copy(alpha = if (enabled) 0.85f else 0.4f))
            .border(1.dp, Stroke, RoundedCornerShape(50))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) Amber else TextTertiary,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) TextPrimary else TextTertiary,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun SpectrumPanel(active: Boolean, modifier: Modifier = Modifier) {
    val bands by SpectrumStore.bands.collectAsStateWithLifecycle()
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Surface1.copy(alpha = 0.55f))
            .border(1.dp, Stroke, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "实时频谱",
                style = MaterialTheme.typography.labelSmall,
                color = Teal,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (active) "解码 PCM 自算 FFT · 40Hz–16kHz" else "待播放（仅 UAC 直连模式）",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary
            )
        }
        Spacer(Modifier.height(6.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
        ) {
            val n = bands.size.coerceAtLeast(1)
            val gap = 2.dp.toPx()
            val barW = ((size.width - gap * (n - 1)) / n).coerceAtLeast(1f)
            val maxH = size.height
            for (i in 0 until n) {
                val v = bands.getOrElse(i) { 0f }.coerceIn(0.02f, 1f)
                val h = maxH * v
                val x = i * (barW + gap)
                val y = maxH - h
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        listOf(Teal, Color(0xFF3FB8A6)),
                        startY = y,
                        endY = maxH
                    ),
                    topLeft = Offset(x, y),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                )
            }
        }
    }
}

private data class LyricLine(val timeMs: Long, val text: String)

private fun parseSyncedLyrics(lrc: String): List<LyricLine> {
    val re = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    val out = ArrayList<LyricLine>()
    for (raw in lrc.lines()) {
        val matches = re.findAll(raw).toList()
        if (matches.isEmpty()) continue
        val text = re.replace(raw, "").trim()
        if (text.isEmpty()) continue
        for (m in matches) {
            val min = m.groupValues[1].toLongOrNull() ?: 0L
            val sec = m.groupValues[2].toLongOrNull() ?: 0L
            val fracRaw = m.groupValues[3]
            val frac = when (fracRaw.length) {
                0 -> 0L
                1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                else -> fracRaw.take(3).toLongOrNull() ?: 0L
            }
            out.add(LyricLine(min * 60000L + sec * 1000L + frac, text))
        }
    }
    out.sortBy { it.timeMs }
    return out
}

@Composable
private fun LyricsDialog(
    title: String,
    artist: String,
    enrichment: TrackEnrichment?,
    positionMs: Long,
    onDismiss: () -> Unit
) {
    val syncedLines = remember(enrichment?.lyricsSynced) {
        enrichment?.lyricsSynced?.takeIf { it.isNotBlank() }?.let { parseSyncedLyrics(it) }.orEmpty()
    }
    val plainLines = remember(enrichment?.lyricsPlain) {
        enrichment?.lyricsPlain?.takeIf { it.isNotBlank() }?.split('\n')
            ?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    }
    val currentIndex = remember(syncedLines, positionMs) {
        if (syncedLines.isEmpty()) {
            -1
        } else {
            var idx = -1
            for (i in syncedLines.indices) {
                if (syncedLines[i].timeMs <= positionMs) idx = i else break
            }
            idx
        }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(currentIndex, syncedLines.size) {
        if (currentIndex >= 0) {
            listState.animateScrollToItem(maxOf(0, currentIndex - 2))
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Surface1,
            border = BorderStroke(1.dp, Stroke),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 60.dp)
                .heightIn(max = 700.dp)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(Amber.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Subtitles,
                            contentDescription = null,
                            tint = Amber,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = artist + if (enrichment?.hasLyrics == true && enrichment.lyricsSource.isNotBlank()) {
                                " · 歌词来源：${enrichment.lyricsSource}"
                            } else {
                                ""
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭歌词", tint = TextSecondary)
                    }
                }
                Spacer(Modifier.height(10.dp))
                when {
                    syncedLines.isNotEmpty() -> LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 520.dp)
                    ) {
                        itemsIndexed(syncedLines) { idx, line ->
                            val current = idx == currentIndex
                            Text(
                                text = line.text,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                                    lineHeight = 24.sp
                                ),
                                color = if (current) Amber else if (idx < currentIndex) TextTertiary else TextSecondary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 5.dp)
                            )
                        }
                    }

                    plainLines.isNotEmpty() -> LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 520.dp)
                    ) {
                        items(plainLines) { line ->
                            Text(
                                line,
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }

                    else -> Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Subtitles,
                            contentDescription = null,
                            tint = TextTertiary,
                            modifier = Modifier.size(40.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text("暂无歌词", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "可在播放页点击「在线识别」补全歌曲信息与歌词",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomBarSettingsDialog(
    enabled: List<MainTab>,
    onChange: (List<MainTab>) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Surface1,
            border = BorderStroke(1.dp, Stroke),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .heightIn(max = 640.dp)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(Amber.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = null,
                            tint = Amber,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "底部导航",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "选择要放在底部栏的页面",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = TextSecondary)
                    }
                }
                Spacer(Modifier.height(12.dp))
                MainTab.entries.forEach { item ->
                    val checked = item in enabled
                    val remaining = enabled.filter { it != item }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (checked) Amber.copy(alpha = 0.10f) else Surface2.copy(alpha = 0.5f))
                            .border(
                                1.dp,
                                if (checked) Amber.copy(alpha = 0.30f) else Stroke,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable {
                                if (checked) {
                                    if (remaining.isNotEmpty()) onChange(remaining)
                                } else {
                                    onChange((enabled + item).sortedBy { it.ordinal })
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = iconForTab(item),
                            contentDescription = null,
                            tint = if (checked) Amber else TextTertiary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.label, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                            Text(
                                tabDescription(item),
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                        if (checked) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "已显示",
                                tint = Amber,
                                modifier = Modifier.size(22.dp)
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .border(1.5.dp, TextTertiary, CircleShape)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "至少保留一个页面；「诊断」默认隐藏，可随时在这里开启。",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextTertiary
                )
            }
        }
    }
}

private fun playFrom(tracks: List<TrackEntity>, index: Int, controller: MediaController?) {
    val c = controller ?: return
    if (tracks.isNotEmpty().not() || index !in tracks.indices) return
    val items = tracks.map { t ->
        MediaItem.Builder()
            .setUri(LibraryRepository.trackUri(t.id))
            .setMediaId(t.id.toString())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title)
                    .setArtist(t.artist)
                    .setAlbumTitle(t.album)
                    .setExtras(android.os.Bundle().apply { putString("mimeType", t.mimeType) })
                    .build()
            )
            .build()
    }
    c.setMediaItems(items, index, 0L)
    c.prepare()
    c.play()
}
