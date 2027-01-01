package dev.localaudio.player.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.IntSize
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.compose.material.icons.rounded.Tune
import dev.localaudio.player.R
import dev.localaudio.player.data.AlbumGrouping
import dev.localaudio.player.data.AlbumKey
import dev.localaudio.player.data.ArtistIndex
import dev.localaudio.player.audio.OutputMode
import dev.localaudio.player.audio.OutputState
import dev.localaudio.player.audio.OutputStateStore
import dev.localaudio.player.audio.SpectrumStore
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.audio.UsbDirectState
import dev.localaudio.player.audio.streamReady
import dev.localaudio.player.audio.transportLabel
import dev.localaudio.player.audio.focusLabel
import dev.localaudio.player.audio.processingLabel
import dev.localaudio.player.audio.driverVerified
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.EnrichmentStore
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.looksLikeDsd
import dev.localaudio.player.data.playbackstate.PlaybackMemo
import dev.localaudio.player.data.playbackstate.PlaybackSource
import androidx.compose.foundation.isSystemInDarkTheme
import dev.localaudio.player.ui.theme.Amber
import dev.localaudio.player.ui.theme.AmberDeep
import dev.localaudio.player.ui.theme.AppTheme
import dev.localaudio.player.ui.theme.Danger
import dev.localaudio.player.ui.theme.Obsidian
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
import kotlinx.coroutines.launch
import java.util.Locale

internal val LocalCovered = androidx.compose.runtime.staticCompositionLocalOf { false }

private enum class MainTab(val label: String) {
    LIBRARY("曲库"), LISTS("歌单"), PLAYER("播放"), MIX("调音台"),
    FOLDERS("文件夹"), ARTISTS("歌手"), ALBUMS("专辑"), QUEUE("队列"),
    OUTPUT("输出"), DIAG("诊断"), SETTINGS("设置")
}

/* v1.5 详情路由：专辑 / 歌手二级页留在 Scaffold 内，返回时保留曲库滚动位置与迷你条。 */
private sealed interface DetailRoute {
    data class Album(val key: String) : DetailRoute
    data class Artist(val name: String) : DetailRoute
}

// Both brushes are functions of y only. Compose the same layers once at
// device height, then stretch horizontally without filtering. Never sample
// wallpaper or album art here; their sampling and blur stay on the old path.
private fun libraryBackground(base: Color, accent: Color, surface: Color, shade: Color) =
    Modifier.drawWithCache {
        val height = size.height.toInt()
        if (height < 1) return@drawWithCache onDrawBehind {}
        val strip = ImageBitmap(1, height)
        CanvasDrawScope().draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(strip),
            Size(1f, height.toFloat())) {
            drawRect(base)
            drawRect(Brush.verticalGradient(listOf(accent, surface, base)))
            drawRect(Brush.verticalGradient(listOf(shade, base.copy(alpha = .80f), base)))
        }
        onDrawBehind {
            drawImage(strip, dstSize = IntSize(size.width.toInt(), height), filterQuality = FilterQuality.None)
        }
    }

private fun initSystemTheme(look: Look, systemDark: Boolean) {
    val light = when (look.themeMode) {
        "light" -> true
        "dark" -> false
        else -> !systemDark
    }
    dev.localaudio.player.ui.theme.lightPalette.value = light
}

private const val UI_PREFS = "ui_prefs"
private const val KEY_BOTTOM_TABS = "bottom_tabs"
private val DEFAULT_BOTTOM_TABS = listOf(MainTab.LIBRARY, MainTab.LISTS, MainTab.PLAYER, MainTab.MIX)
private val shortcuts: Map<MainTab, LibraryTab> = mapOf(
    MainTab.FOLDERS to LibraryTab.FOLDERS,
    MainTab.ARTISTS to LibraryTab.ARTISTS,
    MainTab.ALBUMS to LibraryTab.ALBUMS,
    MainTab.LISTS to LibraryTab.PLAYLISTS,
)

private fun loadBottomTabs(context: Context): List<MainTab> {
    val raw = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_BOTTOM_TABS, null)
    val saved = raw?.split(',')?.mapNotNull { name ->
        MainTab.entries.firstOrNull { it.name == name }
    }?.distinct().orEmpty()
    if(saved.isEmpty()) return DEFAULT_BOTTOM_TABS
    return if (saved.size < 2) DEFAULT_BOTTOM_TABS else saved.take(5)
}

private fun saveBottomTabs(context: Context, tabs: List<MainTab>) {
    context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        .edit().putString(KEY_BOTTOM_TABS, tabs.joinToString(",") { it.name }).commit()
}

// Compose dialogs own a separate window. Activity bar settings do not follow them.
@Composable
internal fun SyncDialogBars() {
    val view = androidx.compose.ui.platform.LocalView.current
    val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return
    val light = dev.localaudio.player.ui.theme.lightPalette.value
    androidx.compose.runtime.SideEffect {
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}

@Composable
private fun FullScreenOverlay(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        SyncDialogBars()
        Box(Modifier.fillMaxSize()) { content() }
    }
}

// Before the library has been opened there is nothing underneath to preserve.
// Use the activity's window and IME instead of allocating a second full screen.
@Composable
private fun BrowserSurface(root: Boolean, close: () -> Unit, content: @Composable () -> Unit) {
    if (root) {
        BackHandler(onBack = close)
        Box(Modifier.fillMaxSize().background(Obsidian)) { content() }
    } else {
        FullScreenOverlay(close, content)
    }
}

private fun iconForTab(tab: MainTab): ImageVector = when (tab) {
    MainTab.LIBRARY -> Icons.Rounded.LibraryMusic
    MainTab.PLAYER -> Icons.Rounded.Headphones
    MainTab.OUTPUT -> Icons.Rounded.Usb
    MainTab.DIAG -> Icons.Rounded.Verified
    MainTab.MIX -> Icons.Rounded.Tune
    MainTab.LISTS -> Icons.Rounded.PlaylistPlay
    MainTab.FOLDERS -> Icons.Rounded.Folder
    MainTab.ARTISTS -> Icons.Rounded.Person
    MainTab.ALBUMS -> Icons.Rounded.Album
    MainTab.QUEUE -> Icons.Rounded.QueueMusic
    MainTab.SETTINGS -> Icons.Rounded.Settings
}

private fun tabDescription(tab: MainTab): String = when (tab) {
    MainTab.LIBRARY -> "本地曲库、搜索与在线补全"
    MainTab.PLAYER -> "播放控制、歌词与进度"
    MainTab.OUTPUT -> "输出方式、USB DAC 与设备"
    MainTab.DIAG -> "AAudio 探测、直连证据与完整报告"
    MainTab.MIX -> "均衡器与耳机预设"
    MainTab.LISTS -> "收藏和自建歌单"
    MainTab.FOLDERS -> "音乐文件夹"
    MainTab.ARTISTS -> "歌手索引"
    MainTab.ALBUMS -> "专辑网格"
    MainTab.QUEUE -> "当前播放顺序"
    MainTab.SETTINGS -> "全部设置"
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
)

internal fun formatMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val m = total / 60
    val s = total % 60
    return if (s < 10) "$m:0$s" else "$m:$s"
}

internal fun formatLabel(mime: String): String = when (mime.lowercase(Locale.US)) {
    "audio/flac", "audio/x-flac" -> "FLAC"
    "audio/mpeg" -> "MP3"
    "audio/x-wav", "audio/wav", "audio/wave" -> "WAV"
    "audio/mp4", "audio/m4a", "audio/x-m4a" -> "M4A"
    "audio/aac" -> "AAC"
    "audio/ogg" -> "OGG"
    "audio/opus" -> "Opus"
    "audio/alac" -> "ALAC"
    "audio/x-ape", "audio/ape" -> "APE"
    "audio/x-aiff", "audio/aiff", "audio/aifc" -> "AIFF"
    "audio/x-wavpack", "audio/wavpack", "audio/wv" -> "WavPack"
    "audio/x-dsd-iso", "audio/x-dsf", "audio/dsf", "audio/x-dff", "audio/dff", "audio/dsd" -> "DSD"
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerApp(controller: MediaController?, repository: LibraryRepository,
              library: kotlinx.coroutines.flow.StateFlow<dev.localaudio.player.LibrarySnapshot?>) {
    AppTheme {
        val context = LocalContext.current
        var look by remember { mutableStateOf(Look.load(context)) }
        var showAuto by remember { mutableStateOf(false) }
        var showTools by rememberSaveable { mutableStateOf(false) }
        var appearanceOpen by rememberSaveable { mutableStateOf(false) }
        var detail by rememberSaveable { mutableStateOf<String?>(null) }
        var detailParent by rememberSaveable { mutableStateOf<String?>(null) }
        var settingsOpen by rememberSaveable { mutableStateOf(false) }
        var returnToSettings by rememberSaveable { mutableStateOf(false) }
        // 从设置进入的二级页关闭后回到设置；顶层打开时保持原有去向。
        fun closeSettingsSub() {
            if (returnToSettings) {
                returnToSettings = false
                settingsOpen = true
            }
        }
        fun openSubFromSettings(open: () -> Unit) {
            returnToSettings = true
            settingsOpen = false
            open()
        }
        val systemDark = isSystemInDarkTheme()
        val scope = rememberCoroutineScope()
        val initialTabs = remember { loadBottomTabs(context) }
        var bottomTabs by rememberSaveable { mutableStateOf(initialTabs.map { it.name }) }
        val tabs = remember(bottomTabs) {
            bottomTabs.mapNotNull { name -> MainTab.entries.firstOrNull { it.name == name } }
                .ifEmpty { initialTabs }
        }
        val libraryViews = rememberPrefs("library_view")
        fun preferredLibraryRoot() = LibraryTab.entry(null, libraryViews.getString(LibraryTab.PREFS_KEY, null))
        var request by remember { mutableStateOf<Pair<LibraryTab,String>?>(null) }
        var libraryPage by rememberSaveable { mutableStateOf(preferredLibraryRoot().id) }
        var showBottomNav by rememberSaveable { mutableStateOf(false) }
        var tabName by rememberSaveable {
            mutableStateOf(MainTab.LIBRARY.name)
        }
        val tab = MainTab.entries.firstOrNull { it.name == tabName } ?: MainTab.LIBRARY
        fun selectTab(next: MainTab) { tabName = next.name }
        // A restored detail route must not be dismissed before Room emits its first snapshot.
        val librarySnapshot by library.collectAsStateWithLifecycle()
        val tracks = librarySnapshot?.rows.orEmpty()
        LaunchedEffect(repository) { repository.refreshLegacySacd() }
        val outputState by OutputStateStore.state.collectAsStateWithLifecycle()
        val usbState by UsbDirectStore.state.collectAsStateWithLifecycle()
        val snapshot = rememberPlayerSnapshot(controller)
        val corrections by EnrichmentStore.items.collectAsStateWithLifecycle()
        // The queue, corrections and mini-player all use the same Room snapshot.
        val byId = librarySnapshot?.byId.orEmpty()
        LaunchedEffect(tracks) { dev.localaudio.player.data.AutoMatch.restore(context, byId) }
        val enrichments = remember(tracks, corrections) {
            if (corrections.isEmpty()) return@remember corrections
            corrections.mapValues { (id, info) ->
                val local = byId[id]
                info.copy(title = info.title.ifBlank { local?.title.orEmpty() },
                    artist = info.artist.ifBlank { local?.artist.orEmpty() },
                    album = info.album.ifBlank { local?.album.orEmpty() },
                    albumArtist = info.albumArtist.ifBlank { local?.albumArtist.orEmpty() })
            }
        }
        val transport = rememberTransport(controller, usbState, enrichments, byId) {
            request = LibraryTab.SONGS to ""
            selectTab(MainTab.LIBRARY)
        }
        val resolvedData = remember(tracks, enrichments) {
            // Art and lyrics alone must not allocate another catalogue or
            // invalidate the search index / root sorting for unchanged tags.
            if (enrichments.none { (id, e) ->
                    val t = byId[id]
                    t != null && (t.title != e.title || t.artist != e.artist ||
                        t.album != e.album || t.albumArtist != e.albumArtist)
                }) return@remember tracks
            tracks.map { t ->
                val e = enrichments[t.id]
                if (e == null) t else t.copy(title = e.title.ifBlank { t.title }, artist = e.artist.ifBlank { t.artist },
                    album = e.album.ifBlank { t.album }, albumArtist = e.albumArtist.ifBlank { t.albumArtist })
            }
        }
        val libraryLookup = remember(resolvedData) { LibraryLookup() }

        val trackSearch = remember(libraryLookup) {
            val manager = context.applicationContext.getSystemService(android.app.ActivityManager::class.java)
            TrackSearch(resolvedData, libraryLookup) {
                // Only the recovery worker asks. Low memory suppresses the full index.
                manager != null && try {
                    val info = android.app.ActivityManager.MemoryInfo()
                    manager.getMemoryInfo(info)
                    !info.lowMemory
                } catch (_: RuntimeException) { false }
            }
        }
        androidx.compose.runtime.DisposableEffect(libraryLookup) {
            val app=context.applicationContext
            val listener=object : android.content.ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig:android.content.res.Configuration) = Unit
                override fun onLowMemory() {
                    trackSearch.trim()
                    libraryLookup.trim()
                }
                override fun onTrimMemory(level:Int) {
                    if (level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
                        level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) onLowMemory()
                }
            }
            app.registerComponentCallbacks(listener)
            onDispose { app.unregisterComponentCallbacks(listener) }
        }
        val resolvedAlbumIndex = remember(resolvedData) { lazy { AlbumGrouping.index(resolvedData) } }
        val artistCounts = remember(resolvedData) { lazy { ArtistIndex.counts(resolvedData, uniqueIds = true) } }
        val snackbar = remember { SnackbarHostState() }
        val playbackSource = if (usbState.enabled) PlaybackSource.USB else PlaybackSource.SYSTEM
        val playbackPosition = if (usbState.enabled) usbState.positionMs else snapshot.positionMs
        val playbackDuration = if (usbState.enabled) usbState.durationMs else snapshot.durationMs
        val playbackWasPlaying = if (usbState.enabled) usbState.active && !usbState.paused
            else snapshot.isPlaying
        PlaybackSessionHost(
            controller = controller,
            tracks = tracks,
            byId = byId,
            enrichments = enrichments,
            transport = transport,
            positionMs = playbackPosition,
            durationMs = playbackDuration,
            wasPlaying = playbackWasPlaying,
            source = playbackSource,
            onMessage = { message -> scope.launch { snackbar.showSnackbar(message) } }
        )
        val systemTrackId = snapshot.mediaId.toLongOrNull() ?: -1L
        val uacTrackId = if (usbState.enabled) usbState.trackId else -1L
        val uacTrack = byId[uacTrackId]
        val systemTrack = byId[systemTrackId]
        fun playbackInfo(t: TrackEntity?, id: Long): TrackEnrichment? {
            val info = enrichments[id]
            if (t == null) return info
            val albumArtist = info?.albumArtist.orEmpty().ifBlank { t.albumArtist }
            if (albumArtist.isBlank() || info?.artist.orEmpty().ifBlank { t.artist }.isNotBlank()) return info
            return (info ?: TrackEnrichment(id, title=t.title, album=t.album, albumArtist=t.albumArtist))
                .copy(artist=dev.localaudio.player.data.MatchRules.artistLabel("", albumArtist))
        }
        val systemEnrichment = playbackInfo(systemTrack, systemTrackId)
        val uacEnrichment = playbackInfo(uacTrack, uacTrackId)
        val useUacTrack = usbState.enabled
        val activeId = if (usbState.enabled) usbState.trackId else systemTrackId
        val history = rememberPrefs("recent")
        val reallyPlaying = if (usbState.enabled) usbState.active && !usbState.paused &&
            usbState.positionMs > 0 else snapshot.isPlaying
        LaunchedEffect(activeId,reallyPlaying,tracks.isEmpty()) {
            if (reallyPlaying && activeId >= 0 && tracks.isNotEmpty()) {
                val old = history.getString("ids","").orEmpty().split(',').mapNotNull(String::toLongOrNull)
                history.edit().putString("ids",(listOf(activeId)+old.filterNot { it==activeId }).take(100).joinToString(",")).apply()
            }
        }
        androidx.compose.runtime.DisposableEffect(controller) {
            SleepTimer.pause = {
                val u = UsbDirectStore.snapshot()
                if (u.enabled && u.active && !u.paused) UsbDirectPlayer.pauseOrResume()
                controller?.pause()
            }
            onDispose { SleepTimer.pause=null }
        }
        val libraryState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        // Keep only the open detail while the user visits the full player.
        // The artist screen can be absent during rotation in the full player.
        // Keep one bookmark at the same stable level as the saved route.
        val artistBrowse = rememberSaveable(detail, saver = ArtistBrowseState.Saver) { ArtistBrowseState() }
        // 多层详情（专辑→歌手→专辑）共用同一个保存器，返回上一层时恢复滚动位置。
        val detailState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        var sleepMenu by remember { mutableStateOf(false) }
        if (sleepMenu) SleepDialog { sleepMenu=false; closeSettingsSub() }
        var playbackMemo by remember { mutableStateOf<PlaybackMemo?>(null) }
        LaunchedEffect(settingsOpen, showTools) {
            if (settingsOpen || showTools) playbackMemo = loadPlaybackMemo(context)
        }
        val activeEnrichment = if (useUacTrack) uacEnrichment else systemEnrichment
        val activeCover = activeEnrichment?.coverFile?.takeIf { it.isNotBlank() }
        val activeUri = if (useUacTrack) {
            LibraryRepository.trackUri(activeId)
        } else {
            snapshot.uri
        }
        val accent = rememberArtworkColor(activeId, activeUri, activeCover)
        val inPlayer = tab == MainTab.PLAYER
        val wall = look.photo.isNotBlank() && (inPlayer && look.scope != 0 || tab == MainTab.LIBRARY && look.scope != 1)
        val uacActive = usbState.enabled && usbState.active
        val libraryQuery = rememberSaveable { mutableStateOf("") }
        val systemDarkNow = isSystemInDarkTheme()

        var showEq by rememberSaveable { mutableStateOf(false) }
        val nova = look.style == 4
        val pulse = look.style == 3 || nova
        var pulseInfo by rememberSaveable { mutableStateOf(false) }
        var browser by rememberSaveable {
            mutableStateOf(if (nova && tabs == DEFAULT_BOTTOM_TABS) "home" else "")
        }
        // Keep the library and its selection, scroll and query once visited.
        var libraryOpened by rememberSaveable { mutableStateOf(browser.isEmpty()) }
        val browserRoot = !libraryOpened && browser.isNotEmpty() && tab == MainTab.LIBRARY && detail == null
        val backdrop = if (!browserRoot && !wall && look.style != 1)
            rememberArtworkBitmap(activeId, activeUri, coverFile = activeCover) else null
        var pulseQuery by rememberSaveable { mutableStateOf("") }
        val browserState=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        var searchParent by rememberSaveable { mutableStateOf("") }
        var detailOrigin by rememberSaveable { mutableStateOf("") }
        var playerOrigin by rememberSaveable { mutableStateOf("") }
        var playerOriginTab by rememberSaveable { mutableStateOf("") }
        fun openSearchOverlay() {
            trackSearch.onOpen(scope)
            searchParent=browser.takeIf { it=="home" || it=="library" }.orEmpty()
            browser="search"
        }
        fun closeOverlay() {
            browser=if(browser=="search") searchParent else ""
            searchParent=""
        }
        fun pushDetail(route: String) {
            if (detail != null && detail != route) detailParent = detail
            detail = route
        }
        fun leaveDetail() {
            val parent = detailParent
            if (parent != null) {
                detailParent = null
                detail = parent
                return
            }
            detail=null
            if(detailOrigin=="player") selectTab(MainTab.PLAYER)
            else if(detailOrigin.isNotEmpty()) browser=detailOrigin
            detailOrigin=""
        }
        fun openPlayer() {
            if (tab != MainTab.PLAYER) playerOriginTab = tab.name
            selectTab(MainTab.PLAYER)
        }
        fun leavePlayer() {
            val back = MainTab.entries.firstOrNull { it.name == playerOriginTab } ?: MainTab.LIBRARY
            selectTab(if (back == MainTab.PLAYER) MainTab.LIBRARY else back)
            if(playerOrigin.isNotEmpty()) browser=playerOrigin
            playerOrigin=""
            playerOriginTab=""
        }
        fun browseAlbum(song:TrackEntity,origin:String) {
            resolvedAlbumIndex.value.keyOf(song.id)?.let {
                detailOrigin=origin
                detailParent=null
                detail="album:"+it.encode()
                browser=""
                selectTab(MainTab.LIBRARY)
            }
        }
        fun browseArtist(name:String,origin:String) {
            detailOrigin=origin
            detailParent=null
            detail="artist:$name"
            browser=""
            selectTab(MainTab.LIBRARY)
        }
        fun openFolder(path:String) {
            detailOrigin=""
            playerOrigin=""
            detailParent=null
            detail=null
            browser=""
            request=LibraryTab.FOLDERS to path
            selectTab(MainTab.LIBRARY)
        }
        val pulseDock: @Composable () -> Unit = {
            PulseDock(
                library = { browser = if (nova) "home" else "library" },
                eq = { showEq = true },
                search = { openSearchOverlay() },
                menu = { returnToSettings = false; settingsOpen = true }
            )
        }

        var importing by remember { mutableStateOf(false) }
        val scanNow = { importing = true }
        if (importing) ImportDialog(repository) { importing = false; closeSettingsSub() }
        var lyricsTrackId by rememberSaveable { mutableStateOf<Long?>(null) }
        var matching by remember { mutableStateOf<TrackEntity?>(null) }
        var moreTrack by remember { mutableStateOf<TrackEntity?>(null) }
        var addTrack by remember { mutableStateOf<Long?>(null) }
        moreTrack?.let { track ->
            androidx.compose.material3.AlertDialog(onDismissRequest={moreTrack=null},
                title={Text(track.title)}, text={
                    Column {
                        TextButton({addTrack=track.id;moreTrack=null}) { Text("加入歌单") }
                        TextButton({matching=track;moreTrack=null}) { Text("校正资料与在线匹配") }
                    }
                },confirmButton={TextButton({moreTrack=null}) { Text("关闭") }})
        }
        addTrack?.let { PlaylistDestination(listOf(it)) { addTrack=null } }
        val enrichTrack: (TrackEntity) -> Unit = { matching = it }
        if (showAuto) AutoMatchDialog(tracks, { matching=it }, { showAuto=false; closeSettingsSub() })
        matching?.let { selected -> MetadataDialog(tracks.firstOrNull { it.id == selected.id } ?: selected) { matching = null } }

        LaunchedEffect(usbState.message, usbState.isError) {
            if (usbState.isError && usbState.message.isNotBlank()) {
                snackbar.showSnackbar(usbState.message)
            }
        }
        BackHandler(enabled = tab != MainTab.LIBRARY) {
            if (tab == MainTab.PLAYER && pulse) leavePlayer()
            else if (tab != MainTab.PLAYER && returnToSettings) {
                returnToSettings = false
                settingsOpen = true
                selectTab(MainTab.LIBRARY)
            } else selectTab(MainTab.LIBRARY)
        }

        val base = Obsidian
        val tint = accent.copy(alpha = if (look.light) .1f else if (look.style == 2) .65f else .22f)
        val shade = base.copy(alpha = if (look.light) .84f else if (wall) .62f else .34f)
        val flatLibrary = !browserRoot && !wall && backdrop == null && !inPlayer &&
            tab == MainTab.LIBRARY && detail == null
        val background = if (flatLibrary) {
            val surface = Surface1
            remember(base, tint, surface, shade) { libraryBackground(base, tint, surface, shade) }
        } else Modifier.background(base)
        Box(Modifier.fillMaxSize().then(background)) {
            if (!browserRoot && !flatLibrary) {
                if (wall) Wallpaper(look)
                else if (look.style == 1 && inPlayer) Box(Modifier.fillMaxSize().background(Surface1))
                else if (backdrop != null) {
                    Image(
                        bitmap = backdrop.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.Low,
                        modifier = Modifier
                            .fillMaxSize()
                            .blur(56.dp, BlurredEdgeTreatment.Unbounded)
                            .graphicsLayer {
                                alpha = if (pulse) .93f else if (look.style == 2) .78f else .38f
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
                                        tint,
                                        Surface1,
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
                                    shade,
                                    Obsidian.copy(alpha = if (pulse && inPlayer) .32f else .80f),
                                    Obsidian.copy(alpha = if (pulse && inPlayer) .5f else 1f)
                                )
                            )
                        )
                )
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalLook provides look.style, LocalPlayerModules provides look.modules, LocalReducedMotion provides observeReducedMotion(), LocalCovered provides (showEq || lyricsTrackId != null || showBottomNav || showTools || importing || matching != null || showAuto || settingsOpen || appearanceOpen || pulseInfo || browser.isNotEmpty())) {
            val motion = pulse && !rememberReduceMotion()
            // Defer hidden transitions and bars. Keep the snackbar lifecycle.
            if (browserRoot) {
                SnackbarHost(snackbar)
            } else SharedTransitionLayout {
                val shared = this
                val screen = tab to detail.takeIf { tab == MainTab.LIBRARY }
                val opening = tab != MainTab.PLAYER
                val preview = if (opening) MainTab.PLAYER to null else MainTab.LIBRARY to detail
                val canPreview = if (opening) tab == MainTab.LIBRARY else playerOrigin.isEmpty() &&
                    (playerOriginTab.isEmpty() || playerOriginTab == MainTab.LIBRARY.name)
                val drag = rememberPlayerPull(motion && canPreview, opening, detail, activeId)
                val pages = playerPages(screen, preview, drag, motion)
                androidx.compose.runtime.CompositionLocalProvider(LocalPlayerPull provides drag) {
                androidx.compose.material3.Scaffold(
                    containerColor = Color.Transparent,
                    contentColor = TextPrimary,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    snackbarHost = { SnackbarHost(snackbar) },
                    topBar = {
                        if (tab != MainTab.PLAYER && tab != MainTab.LIBRARY && detail == null) {
                            AppTopBar(
                                accent = accent,
                                usbActive = uacActive,
                                onSettings = { returnToSettings = false; settingsOpen = true }
                            )
                        }
                    },
                    bottomBar = {
                        Column {
                            val hasNowPlaying = if (usbState.enabled) usbState.active || usbState.title.isNotBlank() else snapshot.hasItem
                            if (hasNowPlaying) pages.AnimatedVisibility(visible = { it.first != MainTab.PLAYER },
                                modifier = if (detail != null && hasNowPlaying) Modifier.navigationBarsPadding()
                                    else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                                enter = fadeIn(tween(if(motion) 255 else 0)),
                                exit = fadeOut(tween(if(motion) 155 else 0))) {
                                val visibility = this
                                val miniCover = with(shared) {
                                    Modifier.sharedElement(rememberSharedContentState("cover:$activeId"), visibility,
                                        boundsTransform = { _,_ -> tween(if(motion) 340 else 0, easing=PlayerEase) })
                                }
                                if (usbState.enabled) {
                                    if (usbState.active || usbState.title.isNotBlank()) {
                                        NowPlayingBar(
                                            transport = transport, coverModifier = miniCover,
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
                                            enabled = transport.rows.isNotEmpty(),
                                            onToggle = transport.toggle,
                                            onOpen = { openPlayer() },
                                            onQueue = { transport.show() }
                                        )
                                    }
                                } else {
                                    if (snapshot.hasItem) {
                                        NowPlayingBar(
                                            transport = transport, coverModifier = miniCover,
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
                                            onToggle = transport.toggle,
                                            onOpen = { openPlayer() },
                                            onQueue = { transport.show() }
                                        )
                                    }
                                }
                            }
                            if (tab != MainTab.PLAYER && detail == null) {
                                val selected = if(tab==MainTab.LIBRARY)
                                    tabs.firstOrNull { shortcuts[it]?.id==libraryPage } ?: MainTab.LIBRARY else tab
                                if (pulse && tab == MainTab.LIBRARY && tabs == DEFAULT_BOTTOM_TABS) {
                                    Box(Modifier.navigationBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)) {
                                        pulseDock()
                                    }
                                } else AppBottomBar(selected, tabs, {showBottomNav=true}) { item ->
                                    when(item) {
                                        MainTab.MIX -> showEq=true
                                        MainTab.QUEUE -> transport.show()
                                        MainTab.SETTINGS -> { returnToSettings = false; settingsOpen=true }
                                        MainTab.LIBRARY -> {
                                            request = preferredLibraryRoot() to ""
                                            selectTab(MainTab.LIBRARY)
                                        }
                                        MainTab.OUTPUT, MainTab.DIAG, MainTab.PLAYER -> selectTab(item)
                                        else -> {
                                            request = shortcuts.getValue(item) to ""
                                            selectTab(MainTab.LIBRARY)
                                        }
                                    }
                                }
                            }
                        }
                    }
                ) { padding ->
                    pages.AnimatedContent(
                        transitionSpec = {
                            when {
                                !motion -> fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                                targetState.first == MainTab.PLAYER ->
                                    (fadeIn(tween(240)) + slideInVertically(tween(340, easing = PlayerEase)){ it/9 }) togetherWith
                                        (fadeOut(tween(180)) + scaleOut(tween(300),targetScale=.95f))
                                initialState.first == MainTab.PLAYER ->
                                    (fadeIn(tween(250)) + scaleIn(tween(330),initialScale=.95f)) togetherWith
                                        (fadeOut(tween(220)) + slideOutVertically(tween(320, easing = PlayerEase)){ it/9 })
                                targetState.second?.startsWith("album:")==true ->
                                    (fadeIn(tween(210)) + scaleIn(tween(325, easing = AlbumEase),initialScale=.97f)) togetherWith
                                        (fadeOut(tween(160)) + scaleOut(tween(260),targetScale=1.025f))
                                initialState.second?.startsWith("album:")==true ->
                                    (fadeIn(tween(220)) + scaleIn(tween(280),initialScale=1.025f)) togetherWith
                                        (fadeOut(tween(165)) + scaleOut(tween(240),targetScale=.97f))
                                else -> fadeIn(tween(180)) togetherWith fadeOut(tween(150))
                            }
                        }) { (current, route) ->
                        val visibility = this
                        val fullCover = with(shared) {
                            Modifier.sharedElement(rememberSharedContentState("cover:$activeId"), visibility,
                                        boundsTransform = { _,_ -> tween(if(motion) 340 else 0, easing=PlayerEase) })
                        }
                        val albumMotion: @Composable (String) -> Modifier = { encoded ->
                            if (!motion || current != MainTab.LIBRARY) Modifier else with(shared) {
                                Modifier.sharedElement(rememberSharedContentState("album-art:$encoded"), visibility,
                                    boundsTransform = { _,_ -> tween(325,easing=AlbumEase) })
                            }
                        }
                        // safeDrawing includes the moving IME. On the library root
                        // lay out the toolbar and grid for its destination once,
                        // not again for every frame of the keyboard animation.
                        val insets = if (current == MainTab.LIBRARY && route == null)
                            WindowInsets.systemBars.union(WindowInsets.displayCutout)
                                .union(WindowInsets.imeAnimationTarget)
                        else WindowInsets.safeDrawing
                        val reveal = if (motion && route?.startsWith("album:") == true)
                            visibility.transition.animateFloat(
                                transitionSpec = { tween(340, easing = androidx.compose.animation.core.LinearEasing) },
                                label = "albumEntrance"
                            ) { if (it == androidx.compose.animation.EnterExitState.PreEnter) 0f else 1f }
                        else null
                        val playerReveal = if (motion && current == MainTab.PLAYER)
                            visibility.transition.animateFloat(
                                transitionSpec = { tween(325, easing = LinearEasing) },
                                label = "playerControls"
                            ) { if (it == androidx.compose.animation.EnterExitState.Visible) 1f else 0f }
                        else null
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalPlayerReveal provides playerReveal,
                            LocalAlbumMotion provides albumMotion, LocalAlbumReveal provides reveal
                        ) {
                        Box(
                            modifier = Modifier
                                .padding(padding)
                                .then(if (current == MainTab.LIBRARY) Modifier.consumeWindowInsets(padding)
                                    .windowInsetsPadding(insets.only(
                                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)) else Modifier)
                                .fillMaxSize()
                        ) {
                            if (current == MainTab.LIBRARY && librarySnapshot == null) {
                                // No empty-library prompt or disposable empty grid before the first Room result.
                                if (route != null) BackHandler { leaveDetail() }
                                CircularProgressIndicator(Modifier.align(Alignment.Center))
                            } else if (route != null) detailState.SaveableStateProvider(route) {
                                val currentMediaId = if (usbState.enabled) {
                                    usbState.trackId.takeIf { it >= 0 }?.toString()
                                } else {
                                    snapshot.mediaId.takeIf { it.isNotBlank() }
                                }
                                val playingNow = if (usbState.enabled) {
                                    usbState.active && !usbState.paused
                                } else {
                                    snapshot.isPlaying
                                }
                                val playList: (List<TrackEntity>, Int) -> Unit = { list, idx ->
                                    val chosen = list.getOrNull(idx)
                                    if (chosen != null && chosen.looksLikeDsd() && !UsbDirectStore.snapshot().enabled) {
                                        scope.launch {
                                            snackbar.showSnackbar("DSD 需通过 USB DAC 直连（Native/DoP）播放，请先在「输出」页启用 USB DAC 直连")
                                        }
                                    } else if (UsbDirectStore.snapshot().enabled) {
                                        controller?.pause()
                                        UsbDirectPlayer.play(context, list, idx)
                                    } else {
                                        playFrom(list, idx, controller, context)
                                    }
                                }
                                val shuffleList: (List<TrackEntity>) -> Unit = { list ->
                                    val pool = if (UsbDirectStore.snapshot().enabled) list
                                        else list.filterNot { it.looksLikeDsd() }
                                    if (pool.isNotEmpty()) {
                                        transport.change(dev.localaudio.player.playback.PlayMode.SHUFFLE)
                                        playList(pool, pool.indices.random())
                                    }
                                }
                                val key = if (route.startsWith("album:")) AlbumKey.decode(route.removePrefix("album:")) else null
                                if (key != null) {
                                    val members = remember(resolvedAlbumIndex, key, resolvedData) {
                                        resolvedAlbumIndex.value.members(key)
                                    }
                                    val verified = rememberAlbumOrder(members)
                                    val albumPending = verified.ready != true
                                    LaunchedEffect(members.isEmpty(), route) {
                                        if (members.isEmpty()) leaveDetail()
                                    }
                                    val verifiedOrder = verified.order
                                    AlbumDetailScreen(
                                        albumKey = key,
                                        tracks = members,
                                        enrichments = enrichments,
                                        albumOrder = verifiedOrder?.ids,
                                        albumPending = albumPending,
                                        albumMessage = verified.message,
                                        albumActionLabel = null,
                                        onAlbumAction = null,
                                        currentMediaId = currentMediaId,
                                        isPlaying = playingNow,
                                        onBack = { leaveDetail() },
                                        onPlay = playList,
                                        onShuffle = shuffleList,
                                        onOpenArtist = { artist -> pushDetail("artist:$artist") },
                                        onTrackMore = { track -> moreTrack = track },
                                        albumAction = { verified.action() }
                                    )
                                } else {
                                    val artistName = route.removePrefix("artist:")
                                    val artists = remember(resolvedData, resolvedAlbumIndex) {
                                        ArtistIndex.build(resolvedData, resolvedAlbumIndex.value)
                                    }
                                    val summary = artists.firstOrNull { AlbumGrouping.fold(it.name) == AlbumGrouping.fold(artistName) }
                                    if (summary != null) {
                                        ArtistDetailScreen(
                                            active = tab == MainTab.LIBRARY && route == detail,
                                            browse = remember(route) { artistBrowse },
                                            lookup = libraryLookup,
                                            artist = summary,
                                            tracks = resolvedData,
                                            albumIndex = resolvedAlbumIndex.value,
                                            enrichments = enrichments,
                                            currentMediaId = currentMediaId,
                                            isPlaying = playingNow,
                                            onBack = { leaveDetail() },
                                            onPlay = playList,
                                            onShuffle = shuffleList,
                                            onOpenAlbum = { albumKey ->
                                                pushDetail("album:" + albumKey.encode())
                                            },
                                            onTrackMore = { track -> moreTrack = track }
                                        )
                                    } else {
                                        LaunchedEffect(route) { leaveDetail() }
                                    }
                                }
                            } else
                            when (current) {
                                MainTab.LIBRARY -> libraryState.SaveableStateProvider("library") {
                                    if (!libraryOpened) androidx.compose.runtime.SideEffect { libraryOpened = true }
                                    LibraryScreen(
                                    initialPage = libraryPage, lookup = libraryLookup, trackSearch = trackSearch, tracks = resolvedData, albumIndex = resolvedAlbumIndex,
                                    enrichments = enrichments,
                                    onSettings={ returnToSettings = false; settingsOpen = true },
                                    request=request, consumeRequest={request=null}, onPage={libraryPage=it.id},
                                    onMatch = enrichTrack,
                                    onOnline = { showAuto=true },
                                    onNext = { song ->
                                        val i = transport.rows.indexOfFirst { it.id==song.id.toString() }
                                        val now = transport.index
                                        val message = when {
                                            !usbState.enabled && song.looksLikeDsd() -> "DSD 需要 USB 直连"
                                            i>=0 && i==now -> "正在播放此曲"
                                            usbState.enabled -> {
                                                if (transport.mode==dev.localaudio.player.playback.PlayMode.ONE)
                                                    transport.change(dev.localaudio.player.playback.PlayMode.ORDER)
                                                UsbDirectPlayer.playNext(song)
                                                "已安排下一首"
                                            }
                                            controller==null -> "播放服务未连接"
                                            else -> {
                                                if (transport.mode==dev.localaudio.player.playback.PlayMode.SHUFFLE ||
                                                    transport.mode==dev.localaudio.player.playback.PlayMode.ONE)
                                                    transport.change(dev.localaudio.player.playback.PlayMode.ORDER)
                                                val to=(now+1).coerceIn(0,transport.rows.size)
                                                if(i>=0) controller.moveMediaItem(i,if(i<now) now else to)
                                                else controller.addMediaItems(to,mediaItems(listOf(song)))
                                                if(controller.playbackState==androidx.media3.common.Player.STATE_IDLE) controller.prepare()
                                                "已安排下一首 · 顺序优先"
                                            }
                                        }
                                        scope.launch { snackbar.showSnackbar(message) }
                                    },
                                    onAppend = { batch ->
                                        val queued = transport.rows.mapTo(hashSetOf()) { it.id }
                                        val fresh = batch.filterNot { it.id.toString() in queued }
                                        val accepted = if (usbState.enabled) fresh else fresh.filterNot { it.looksLikeDsd() }
                                        if (usbState.enabled) UsbDirectPlayer.append(accepted)
                                        else controller?.let { c ->
                                            c.addMediaItems(mediaItems(accepted))
                                            if (c.playbackState == androidx.media3.common.Player.STATE_IDLE) c.prepare()
                                        }
                                        scope.launch { snackbar.showSnackbar("已加入 ${accepted.size} 首 · 跳过重复或需 USB 的曲目 ${batch.size - accepted.size} 首") }
                                    },
                                    transport = transport,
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
                                    queryState = libraryQuery,
                                    onScan = scanNow,
                                    onPlay = { list, index ->
                                        val chosen = list[index]
                                        if (chosen.looksLikeDsd() && !UsbDirectStore.snapshot().enabled) {
                                            scope.launch {
                                                snackbar.showSnackbar("DSD 需通过 USB DAC 直连（Native/DoP）播放，请先在「输出」页启用 USB DAC 直连")
                                            }
                                        } else if (UsbDirectStore.snapshot().enabled) {
                                            controller?.pause()
                                            UsbDirectPlayer.play(context, list, index)
                                        } else {
                                            playFrom(list, index, controller, context)
                                        }
                                    },
                                    onOpenAlbum = { albumKey -> pushDetail("album:" + albumKey.encode()) },
                                    onOpenArtist = { name -> pushDetail("artist:$name") }
                                ) }

                                MainTab.PLAYER -> {
                                    if (pulse) {
                                        val item = if (useUacTrack) uacTrack else systemTrack
                                        val src = if (useUacTrack) usbState.mimeType else snapshot.mimeType
                                        val title = activeEnrichment?.title.orEmpty().ifBlank {
                                            if (useUacTrack) usbState.title else snapshot.title
                                        }
                                        val artist = activeEnrichment?.artist.orEmpty().ifBlank {
                                            if (useUacTrack) usbState.artist else snapshot.artist
                                        }
                                        val album = activeEnrichment?.album.orEmpty().ifBlank {
                                            item?.album ?: if (useUacTrack) "" else snapshot.album
                                        }
                                        val summary = if (useUacTrack) {
                                            listOf("USB", usbState.transportLabel, usbState.processingLabel)
                                        } else listOf(
                                            if (outputState.mode == OutputMode.EXCLUSIVE) "AAudio 独占请求" else "系统输出",
                                            item?.sampleRate?.takeIf { it > 0 }?.let { "$it Hz" }.orEmpty(),
                                            item?.bitDepth?.takeIf { it > 0 }?.let { "$it bit" }.orEmpty(),
                                            if (src.isNotBlank()) formatLabel(src) else ""
                                        )
                                        PulsePlayer(transport, activeId, activeUri, activeCover, fullCover,
                                            title, artist, album, summary.filter { it.isNotBlank() }.joinToString(" · "),
                                            playbackPosition, playbackDuration, accent, pulseDock,
                                            canSeek = if (useUacTrack) usbState.active else snapshot.hasItem && controller != null,
                                            seek = { ms ->
                                                val live = UsbDirectStore.snapshot()
                                                val queue = UsbDirectPlayer.queue.value
                                                if (useUacTrack && live.enabled && live.active && live.trackId == activeId &&
                                                    live.durationMs==playbackDuration && queue.items.indexOf(queue.selected)==transport.index)
                                                    UsbDirectPlayer.seekTo(ms)
                                                else if (!useUacTrack && !live.enabled && controller!=null &&
                                                    controller.currentMediaItem?.mediaId == snapshot.mediaId &&
                                                    controller.currentMediaItem?.localConfiguration?.uri==snapshot.uri &&
                                                    controller.currentMediaItemIndex==transport.index &&
                                                    controller.duration==playbackDuration) controller.seekTo(ms)
                                            },
                                            back = { leavePlayer() },
                                            albumLink = item?.takeIf { album.isNotBlank() }?.let { song ->
                                                { browseAlbum(song,"player") }
                                            },
                                            artistLinks = remember(item?.id,artist) {
                                                if(item==null) emptyList() else dev.localaudio.player.data.MatchRules.artists(
                                                    activeEnrichment?.artist?.ifBlank { item.artist } ?: item.artist)
                                            },
                                            artistLink = { name -> browseArtist(name,"player") },
                                            folderLink = item?.folder?.trim('/')?.takeIf { it.isNotBlank() }?.let { path ->
                                                { openFolder(path) }
                                            },
                                            lyrics = { if (activeId >= 0) lyricsTrackId = activeId },
                                            usb = useUacTrack, dsd = (useUacTrack && usbState.dsd) || item?.looksLikeDsd() == true,
                                            advancing = if(useUacTrack) usbState.active && !usbState.paused && usbState.streamReady &&
                                                !usbState.isError && usbState.focusRequest==0L else snapshot.isPlaying,
                                            unobscured = !LocalCovered.current && !pulseInfo && !settingsOpen && !appearanceOpen,
                                            info = { pulseInfo = true },
                                            more = { item?.let { moreTrack = it } },
                                            appearance = { appearanceOpen = true })
                                    } else if (usbState.enabled) {
                                        UsbDirectPlayerScreen(
                                            albumName = uacEnrichment?.album ?: uacTrack?.album.orEmpty(),
                                            transport = transport, coverModifier = fullCover,
                                            state = usbState,
                                            accent = accent,
                                            onBack = { selectTab(MainTab.LIBRARY) },
                                            enrichment = uacEnrichment,
                                            onShowLyrics = {
                                                if (usbState.trackId >= 0) lyricsTrackId = usbState.trackId
                                            },
                                            onEnrich = { uacTrack?.let(enrichTrack) },
                                            onOpenEq = { showEq = true }
                                        )
                                    } else {
                                        PlayerScreen(
                                            transport = transport, coverModifier = fullCover,
                                            controller = controller,
                                            snapshot = snapshot,
                                            sourceRate = systemTrack?.sampleRate ?: 0,
                                            outputState = outputState,
                                            accent = accent,
                                            onBack = { selectTab(MainTab.LIBRARY) },
                                            enrichment = systemEnrichment,
                                            onShowLyrics = {
                                                if (systemTrackId >= 0) lyricsTrackId = systemTrackId
                                            },
                                            onEnrich = { systemTrack?.let(enrichTrack) },
                                            onOpenEq = { showEq = true }
                                        )
                                    }
                                }

                                MainTab.OUTPUT -> OutputScreen(
                                    context = context,
                                    outputState = outputState,
                                    usbState = usbState,
                                    controller = controller,
                                    onOpenDiagnostics = { selectTab(MainTab.DIAG) },
                                    onOpenEq = { showEq = true }
                                )

                                MainTab.DIAG -> EvidenceScreen(
                                    context = context,
                                    outputState = outputState
                                )
                                else -> Unit // Bottom-bar shortcuts open a library page or overlay.
                            }
                            }
                        }
                    }
                }
            }
            }
            }
            if (pulseInfo) FullScreenOverlay({ pulseInfo = false }) {
                Column(Modifier.fillMaxSize().background(Obsidian).windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ pulseInfo = false }) { Icon(Icons.Rounded.KeyboardArrowDown, "返回播放", tint = TextPrimary) }
                        Text("音频信号路径", color = TextPrimary, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.weight(1f))
                        TraceMarkers()
                    }
                    OutputScreen(context = context, outputState = outputState, usbState = usbState,
                        controller = controller, onOpenDiagnostics = { pulseInfo = false; selectTab(MainTab.DIAG) },
                        onOpenEq = { pulseInfo = false; showEq = true })
                }
            }
            if (browser.isNotEmpty()) BrowserSurface(browserRoot, { closeOverlay() }) {
              browserState.SaveableStateProvider(browser) {
                val categoryAction: (LibraryTab) -> Unit = { page ->
                        playerOrigin=""
                        playerOriginTab=""
                        detailOrigin=""
                        detailParent=null
                        browser = ""
                        detail = null
                        request = page to ""
                        selectTab(MainTab.LIBRARY)
                }
                val albumAction: (TrackEntity) -> Unit = { song -> browseAlbum(song,browser) }
                val playAction: (List<TrackEntity>, Int) -> Unit = { list, index ->
                        val song = list[index]
                        val origin=browser
                        if (UsbDirectStore.snapshot().enabled) {
                            browser=""
                            playerOrigin=origin
                            controller?.pause()
                            UsbDirectPlayer.play(context, list, index)
                            openPlayer()
                        } else if (song.looksLikeDsd()) {
                            android.widget.Toast.makeText(context,"DSD 需要 USB DAC 直连",android.widget.Toast.LENGTH_SHORT).show()
                        } else if (playFrom(list, index, controller, context)) {
                            browser=""
                            playerOrigin=origin
                            openPlayer()
                        }
                }
                if (browser == "home" && nova) {
                    AfterglowHome(librarySnapshot != null, resolvedData, resolvedAlbumIndex, artistCounts, enrichments,
                        remember(resolvedData,activeId) {
                            if (resolvedData === tracks) byId[activeId]
                            else resolvedData.firstOrNull { it.id == activeId }
                        }, transport, playbackPosition, playbackDuration,
                        library = { browser = "" }, category = categoryAction,
                        search = { openSearchOverlay() }, settings = { returnToSettings = false; settingsOpen = true },
                        addMusic = { browser = ""; scanNow() },
                        player = { playerOrigin=browser; browser = ""; openPlayer() },
                        lyrics = { browser = ""; if (activeId >= 0) lyricsTrackId = activeId },
                        openAlbum = albumAction, play = playAction)
                } else PulseBrowser(browser == "search", librarySnapshot != null, pulseQuery, { pulseQuery = it },
                    resolvedData, resolvedAlbumIndex, artistCounts, libraryLookup, trackSearch, enrichments,
                    close = { closeOverlay() }, search = { openSearchOverlay() },
                    category = categoryAction, queue = { browser = ""; transport.show() },
                    player = { playerOrigin=browser; browser = ""; openPlayer() }, album = albumAction,
                    artist = { name -> browseArtist(name,browser) },
                    folder = { openFolder(it) }, activeId=activeId, transport=transport,
                    options = { moreTrack=it }, play = playAction)
              }
            }
            val applyLook: (Look) -> Unit = { next ->
                val clean = next.copy(themeMode = next.themeMode.takeIf { it == "light" || it == "dark" || it == "system" } ?: "system")
                val resolved = when (clean.themeMode) {
                    "light" -> true
                    "dark" -> false
                    else -> !systemDarkNow
                }
                val stored = clean.copy(light = resolved)
                stored.save(context)
                dev.localaudio.player.ui.theme.lightPalette.value = resolved
                if (stored.style == 4 && look.style != 4) browser = "home"
                look = stored
            }
            if (settingsOpen) {
                val queueSummary = playbackMemoSummary(playbackMemo, tracks)
                FullScreenOverlay(onDismiss = { settingsOpen = false; returnToSettings = false }) {
                    SettingsScreen(
                        look = look,
                        onApplyLook = applyLook,
                        queueSummary = queueSummary.ifBlank { "暂无播放记忆" },
                        onOpenQueue = {
                            settingsOpen = false
                            returnToSettings = false
                            scope.launch { transport.show() }
                        },
                        onOpenTools = { openSubFromSettings { showTools = true } },
                        onOpenAppearance = { openSubFromSettings { appearanceOpen = true } },
                        onOpenBottomNav = { openSubFromSettings { showBottomNav = true } },
                        onSleep = { openSubFromSettings { sleepMenu = true } },
                        onEq = { openSubFromSettings { showEq = true } },
                        onOutput = { returnToSettings = true; settingsOpen = false; selectTab(MainTab.OUTPUT) },
                        onImport = { openSubFromSettings { importing = true } },
                        onOnline = { openSubFromSettings { showAuto = true } },
                        onDiagnostics = { returnToSettings = true; settingsOpen = false; selectTab(MainTab.DIAG) },
                        onBack = { settingsOpen = false; returnToSettings = false }
                    )
                }
            }
            if (showTools) {
                var writing by remember { mutableStateOf(false) }
                FullScreenOverlay(onDismiss = {
                    if (writing) notifyPlaylist(context, "正在写入，请完成后再离开")
                    else { showTools = false; closeSettingsSub() }
                }) {
                    V15ToolsScreen(
                        onWriting = { writing = it },
                        tracks = tracks,
                        enrichments = corrections,
                        onBack = { showTools = false; playbackMemo = null; closeSettingsSub() },
                        onScan = { showTools = false; importing = true },
                        onOpenPlaylist = { name ->
                            request=LibraryTab.PLAYLISTS to name
                            showTools = false
                            returnToSettings = false
                            selectTab(MainTab.LIBRARY)
                        }
                    )
                }
            }
            if (appearanceOpen) {
                FullScreenOverlay(onDismiss = { appearanceOpen = false; closeSettingsSub() }) {
                    AppearanceScreen(
                        original = look,
                        apply = { applyLook(it); appearanceOpen = false; closeSettingsSub() },
                        close = { appearanceOpen = false; closeSettingsSub() }
                    )
                }
            }
            if (showEq) {
                EqScreen(onDismiss = { showEq = false; closeSettingsSub() })
            }
            // During rotation the media controller reconnects after saved UI state is restored.
            LaunchedEffect(activeId, lyricsTrackId) {
                if (activeId < 0 && lyricsTrackId != null) {
                    kotlinx.coroutines.delay(2500)
                    lyricsTrackId = null
                }
            }
            val lyricsId = lyricsTrackId?.let { activeId.takeIf { id -> id >= 0 } }
            if (lyricsId != null) {
                val lt = remember(tracks,lyricsId) { tracks.firstOrNull { it.id == lyricsId } }
                val saved = enrichments[lyricsId]
                val le = lt?.localLyrics?.takeIf { it.isNotBlank() }?.let { lyric ->
                    (saved ?: TrackEnrichment(lyricsId, lt.title, lt.artist)).copy(
                        lyricsPlain = lyric, lyricsSynced = lyric, lyricsSource = "本地歌词")
                } ?: saved
                val isCurrentUac = usbState.enabled && usbState.trackId == lyricsId
                val lyricsOnSeek: ((Long) -> Unit)? = when {
                    isCurrentUac -> { { ms -> UsbDirectPlayer.seekTo(ms) } }
                    systemTrackId == lyricsId -> { { ms -> controller?.seekTo(ms) } }
                    else -> null
                }
                androidx.compose.runtime.key(lyricsId) {
                    LyricsScreen(
                        album = le?.album ?: lt?.album.orEmpty(), local = lt?.localLyrics?.isNotBlank()==true,
                        immersive = PlayerModules.on(look.modules,look.style,PlayerModule.IMMERSIVE_LYRICS), moving = playbackWasPlaying && !showEq && !settingsOpen,
                        controls = { TransportBar(transport, compact = true) },
                        title = cleanText(le?.title ?: lt?.title ?: usbState.title, "歌词"),
                        artist = cleanText(le?.artist ?: lt?.artist ?: usbState.artist, "未知艺术家"),
                        enrichment = le,
                        positionMs = if (isCurrentUac) usbState.positionMs else if (systemTrackId == lyricsId) snapshot.positionMs else 0L,
                        durationMs = if (isCurrentUac) usbState.durationMs else if (systemTrackId == lyricsId) snapshot.durationMs else 0L,
                        trackId = lyricsId,
                        uri = LibraryRepository.trackUri(lyricsId),
                        coverFile = le?.coverFile?.takeIf { it.isNotBlank() },
                        onSeek = lyricsOnSeek,
                        onDismiss = { lyricsTrackId = null }
                    )
                }
            }
            if (showBottomNav) {
                BottomBarSettingsDialog(
                    enabled = tabs,
                    onChange = { next ->
                        if (next.isNotEmpty()) {
                            bottomTabs = next.map { it.name }
                            saveBottomTabs(context, next)
                            if (tab == MainTab.LIBRARY && MainTab.LIBRARY !in next && next.none { shortcuts[it]?.id == libraryPage }) {
                                next.firstNotNullOfOrNull { shortcuts[it] }?.let { request = it to "" }
                            } else if (tab !in next && tab != MainTab.LIBRARY) selectTab(MainTab.LIBRARY)
                        }
                    },
                    onDismiss = { showBottomNav = false; closeSettingsSub() }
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
                )
            }
            delay(if (c?.isPlaying == true) 240 else 480)
        }
    }
    return snap
}

@Composable
private fun AppTopBar(
    accent: Color,
    usbActive: Boolean,
    onSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            painter = painterResource(R.drawable.ic_brand_mark),
            contentDescription = null,
            modifier = Modifier.size(40.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "澄音",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp
            )
            Text(
                text = "CHENGYIN",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary,
                letterSpacing = 2.2.sp,
                maxLines = 1,
                softWrap = false
            )
        }
        if (usbActive && !LocalCovered.current) {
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
    if (LocalCovered.current) return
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
    transport: Transport,
    coverModifier: Modifier,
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
    onOpen: () -> Unit,
    onQueue: (() -> Unit)? = null
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(280, easing = LinearEasing),
        label = "npProgress"
    )
    if (LocalLook.current in 3..4) {
        val reduced=rememberReduceMotion()
        val wash by animateColorAsState(accent,tween(if(reduced) 0 else 360),label="miniArtwork")
        val ink=androidx.compose.ui.graphics.lerp(TextPrimary,wash,.23f)
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(18.dp)).background(Brush.horizontalGradient(listOf(
                androidx.compose.ui.graphics.lerp(Surface2,wash,.24f),Surface2)))
            .transportGestures(transport, true, onOpen).clickable(onClick = onOpen)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TrackArtwork(artworkId, artworkUri, 46.dp, 12.dp, coverModifier, coverFile)
                AnimatedContent(Triple(artworkId,title,artist.ifBlank { statusLabel }),
                    modifier=Modifier.weight(1f).padding(horizontal=10.dp),
                    transitionSpec={
                        if(reduced) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                        else (fadeIn(tween(170)) + slideInVertically(tween(205)){it/4}) togetherWith
                            (fadeOut(tween(110)) + slideOutVertically(tween(145)){-it/4})
                    },label="miniCredits") { credits ->
                Column {
                    Text(credits.second.ifBlank { "未知曲目" }, fontSize = 15.sp, color = TextPrimary,
                        maxLines = 1, fontWeight = FontWeight.Bold, overflow = TextOverflow.Ellipsis)
                    Text(credits.third, fontSize = 12.sp, color = ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                }
                IconButton(onClick = onToggle, enabled = enabled, modifier = Modifier.background(ink, CircleShape)) {
                    Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (isPlaying) "暂停" else "播放", tint = Obsidian)
                }
                Skip(transport, true)
                if (onQueue != null) IconButton(onQueue) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, "播放队列", tint = TextPrimary)
                }
            }
            LinearProgressIndicator(progress = { animatedProgress }, modifier = Modifier.fillMaxWidth().height(2.dp),
                color = ink, trackColor = Surface3)
        }
        return
    }
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Surface2.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, Stroke),
        shadowElevation = 10.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .transportGestures(transport, true, onOpen)
            .clickable { onOpen() }
    ) {
        Column {
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = accent,
                trackColor = Surface3
            )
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
                    modifier = coverModifier.shadow(6.dp, RoundedCornerShape(13.dp)),
                    coverFile = coverFile
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f).clickable { onOpen() }) {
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
                            text = "$artist · $statusLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Skip(transport, false)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = if (enabled) 0.16f else 0.07f))
                        .clickable(enabled = enabled, role = Role.Button, onClick = onToggle),
                    contentAlignment = Alignment.Center
                ) {
                    Crossfade(targetState = isPlaying, label = "npToggle") { playing ->
                        Icon(
                            imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (playing) "暂停" else "播放",
                            tint = if (enabled) TextPrimary else TextPrimary.copy(alpha = 0.5f),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Skip(transport, true)
                if (onQueue != null) {
                    IconButton(onClick = onQueue) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = "播放队列",
                            tint = TextPrimary
                        )
                    }
                }
            }

        }
    }
}

@Composable
private fun AppBottomBar(
    selected: MainTab,
    tabs: List<MainTab>,
    edit: ()->Unit,
    onSelect: (MainTab) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Surface1.copy(alpha = 0.95f))
    ) {
        HorizontalDivider(color = dev.localaudio.player.ui.theme.Hairline, thickness = 0.5.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEach { tab ->
                val selectedTab = selected == tab
                val tint by animateColorAsState(if (selectedTab) Amber else TextTertiary, label = "tabTint")
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 64.dp)
                        .combinedClickable(onClick={onSelect(tab)}, onLongClick=edit, onLongClickLabel="自定义底栏")
                        // One selected tab and one label, not separate copies
                        // of the same name on the icon and text.
                        .clearAndSetSemantics {
                            role = Role.Tab
                            this.selected = selectedTab
                            text = AnnotatedString(tab.label)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(16.dp)
                            .height(2.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(if (selectedTab) Amber else Color.Transparent)
                    )
                    Spacer(Modifier.height(7.dp))
                    Icon(
                        imageVector = iconForTab(tab),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tab.label, maxLines=1, overflow=TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = tint,
                        fontWeight = if (selectedTab) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun ModePill(mode: OutputMode) {
    val isExclusive = mode == OutputMode.EXCLUSIVE
    // This enum selects the requested path. It does not establish an opened/verified stream.
    val color = TextSecondary
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.Speaker,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(13.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (isExclusive) "AAudio 独占请求" else "系统混音",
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
            .clip(RoundedCornerShape(9.dp))
            .background(Surface2.copy(alpha = 0.55f))
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlayerScreen(
    transport: Transport,
    coverModifier: Modifier,
    controller: MediaController?,
    snapshot: PlayerSnapshot,
    sourceRate: Int,
    outputState: OutputState,
    accent: Color,
    onBack: () -> Unit,
    enrichment: TrackEnrichment?,
    onShowLyrics: () -> Unit,
    onEnrich: () -> Unit,
    onOpenEq: () -> Unit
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
    val isPlaying = snapshot.isPlaying
    val displayTitle = cleanText(
        enrichment?.title ?: snapshot.title,
        if (snapshot.hasItem) "未知曲目" else "未在播放"
    )
    val displayArtist = cleanText(enrichment?.artist ?: snapshot.artist, "未知艺术家")
    val displayAlbum = cleanText(enrichment?.album ?: snapshot.album, "本地音频")
    val coverFile = enrichment?.coverFile?.takeIf { it.isNotBlank() }
    val artScale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.97f,
        animationSpec = tween(450),
        label = "artScale"
    )
    val isDsd=snapshot.mimeType.contains("dsd",true) || snapshot.mimeType.contains("dsf",true) || snapshot.mimeType.contains("dff",true)
    val signal=rememberSignalModule(snapshot.mediaId.toLongOrNull() ?: -1L,false,isDsd,isPlaying,displayTitle,transport)
    val coverSize = playerCoverSize()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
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
                    .size(48.dp)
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
                    "正在播放", maxLines=1, overflow=TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.6.sp),
                    color = Amber,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (sourceRate>0) (sourceRate / 1000.0).toString().removeSuffix(".0") + " kHz" else "本地音频",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            AddPlayingSong(snapshot.mediaId.toLongOrNull())
            IconButton(onClick = onOpenEq, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "调音台 / 耳机库",
                    tint = Amber,
                    modifier = Modifier.size(21.dp)
                )
            }
            ModePill(outputState.mode)
        }
        Spacer(Modifier.height(8.dp))
        PlayerCover(snapshot.mediaId.toLongOrNull() ?: -1L, snapshot.uri, coverFile, coverSize, artScale, accent,
            coverModifier, transport, onBack, onShowLyrics, signal, isPlaying && !isDsd, false)
        Spacer(Modifier.height(14.dp))
        TrackHeading(displayTitle, listOf(displayArtist,displayAlbum).joinToString(" · "))
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if (snapshot.hasItem) InfoPill(formatLabel(snapshot.mimeType),Amber)
            InfoPill(if (outputState.mode == OutputMode.EXCLUSIVE) "AAudio 独占请求" else "系统混音",TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            TraceMarkers()
            ListeningActions(snapshot.mediaId.toLongOrNull() ?: -1L)
            if(signal!=null) SmallActionChip(Icons.Rounded.GraphicEq,"信号分析",onClick=signal.show)
            SmallActionChip(
                icon = Icons.Rounded.Subtitles,
                label = "歌词",
                onClick = onShowLyrics
            )
            SmallActionChip(
                icon = Icons.Rounded.AutoAwesome,
                label = "校正资料",
                onClick = onEnrich,
                enabled = snapshot.hasItem
            )
        }
        Spacer(Modifier.height(14.dp))
        PlayerSeekRail(snapshot.mediaId.toLongOrNull() ?: -1L,snapshot.uri,snapshot.positionMs,
            snapshot.durationMs,isPlaying,snapshot.hasItem,accent,TextSecondary,{ target ->
                if (!UsbDirectStore.snapshot().enabled && controller.currentMediaItem?.mediaId==snapshot.mediaId &&
                    controller.currentMediaItem?.localConfiguration?.uri==snapshot.uri &&
                    controller.currentMediaItemIndex==transport.index && controller.duration==snapshot.durationMs)
                    controller.seekTo(target)
            },visible=signal?.open!=true,occurrence=transport.index,showSteps=true)
        Spacer(Modifier.height(8.dp))
        TransportBar(transport)
        TransportCaption(transport)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun UsbDirectPlayerScreen(
    albumName: String,
    transport: Transport,
    coverModifier: Modifier,
    state: UsbDirectState,
    accent: Color,
    onBack: () -> Unit,
    enrichment: TrackEnrichment?,
    onShowLyrics: () -> Unit,
    onEnrich: () -> Unit,
    onOpenEq: () -> Unit
) {
    val isPlaying = state.active && !state.paused
    val displayTitle = cleanText(enrichment?.title ?: state.title, "UAC 直连播放")
    val displayArtist = cleanText(
        enrichment?.artist ?: state.artist,
        if (state.title.isNotBlank() || enrichment != null) "未知艺术家" else "从曲库选择曲目以 UAC 直连播放"
    )
    val coverFile = enrichment?.coverFile?.takeIf { it.isNotBlank() }
    var detailsOpen by remember { mutableStateOf(false) }
    val artScale by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.97f,
        animationSpec = tween(450),
        label = "uacArtScale"
    )
    val advancing=isPlaying && state.streamReady && state.focusRequest==0L && !state.isError
    val signal=rememberSignalModule(state.trackId,true,state.dsd,advancing,displayTitle,transport)
    val coverSize = playerCoverSize()
    val statusDot by if (!state.active || LocalCovered.current) rememberUpdatedState(.4f) else rememberInfiniteTransition(label = "uacStatusDot").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "uacDotAlpha"
    )
    val artworkUri = if (state.trackId >= 0) LibraryRepository.trackUri(state.trackId) else null
    val bpVerified = state.driverVerified
    val bpText = when {
        state.bitPerfect.isBlank() -> "流状态待回读"
        bpVerified -> "流状态 Verified"
        "FEEDBACK_UNLOCKED" in state.bitPerfect -> "反馈未锁定"
        else -> "流状态 未验证"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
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
                    .size(48.dp)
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
                    "USB 直连", maxLines=1, overflow=TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = Teal,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    state.dacName.ifBlank { "外置 DAC" } + if (state.dsp) " · DSP 处理" else " · 绕过系统混音",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            AddPlayingSong(state.trackId)
            IconButton(onClick = onOpenEq, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Tune, "调音台 / 耳机库", tint=Amber)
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
                        state.reselect -> "待重连"
                        !state.active -> "已停止"
                        state.focusRequest != 0L -> "等待焦点"
                        state.paused -> "已暂停"
                        !state.streamReady -> "协商中"
                        else -> "直连中"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state.active) Teal else TextSecondary,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        PlayerCover(state.trackId, artworkUri, coverFile, coverSize, artScale, accent,
            coverModifier, transport, onBack, onShowLyrics, signal, advancing && !state.dsd, true)
        Spacer(Modifier.height(12.dp))
        TrackHeading(displayTitle, listOf(displayArtist, albumName).filter { it.isNotBlank() }.joinToString(" · "))
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.mimeType.isNotBlank()) {
                InfoPill(formatLabel(state.mimeType), formatColor(state.mimeType))
            }
            val statusText = when {
                state.isError && "CLOCK_UNVERIFIED" in state.message -> "时钟未验证 · 已拒播"
                state.isError && "UNSUPPORTED" in state.message -> "设备不支持 · 已拒播"
                state.isError -> "直连失败 · 查看下方详情"
                !state.active -> "等待播放"
                state.focusRequest != 0L -> "等待焦点"
                !state.streamReady -> if (state.paused) "已暂停" else "正在协商"
                state.paused -> "已暂停 · 末次协商"
                state.dsd && bpVerified -> "DSD ${state.dsdTransport} · Verified"
                state.dsd -> "DSD ${state.dsdTransport}"
                state.trackId < 0 -> bpText
                state.dsp -> "DSP · 非源码位精确"
                state.lossless && bpVerified -> "位深保持 · 驱动已验证"
                state.lossless -> "位深保持 · $bpText"
                else -> "PCM 转换 · $bpText"
            }
            InfoPill(
                state.transportLabel.let { if (it.isEmpty()) statusText else "$it · $statusText" },
                when {
                    bpVerified && (state.lossless || state.dsd) -> Teal
                    state.dsp -> Amber
                    else -> Amber
                }
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            TraceMarkers()
            ListeningActions(state.trackId)
            if(signal!=null) SmallActionChip(Icons.Rounded.GraphicEq,"信号分析",onClick=signal.show)
            SmallActionChip(
                icon = Icons.Rounded.Subtitles,
                label = "歌词",
                onClick = onShowLyrics,
                enabled = state.trackId >= 0
            )
            SmallActionChip(
                icon = Icons.Rounded.AutoAwesome,
                label = "校正资料",
                onClick = onEnrich,
                enabled = state.trackId >= 0
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
            if (state.dsd) {
                Text(if (state.streamReady) "DSD · ${state.dsdTransport} 原样直通  /  DSP 自动旁路"
                    else "DSD · 暂无活动传输", color = if (state.streamReady) Teal else TextSecondary,
                    style = MaterialTheme.typography.labelMedium)
            } else if(signal?.open!=true) {
                SpectrumPanel(active = isPlaying, dsp = state.dsp, modifier = Modifier.fillMaxWidth())
            }
        }
        Spacer(Modifier.height(6.dp))
        PlayerSeekRail(state.trackId,artworkUri,state.positionMs,state.durationMs,advancing,
            state.active,Teal,TextSecondary,{ target ->
                val live = UsbDirectStore.snapshot()
                val queue=UsbDirectPlayer.queue.value
                if(live.enabled && live.active && live.trackId==state.trackId && live.durationMs==state.durationMs &&
                    queue.items.indexOf(queue.selected)==transport.index) UsbDirectPlayer.seekTo(target)
            },visible=signal?.open!=true,occurrence=transport.index,showSteps=true)
        Spacer(Modifier.height(14.dp))
        TransportBar(transport)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TransportCaption(transport)
            androidx.compose.material3.TextButton(enabled = state.active, onClick = UsbDirectPlayer::stop) {
                Icon(Icons.Rounded.Stop, null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                Text("停止直连", color = TextSecondary)
            }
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
                        "音频信号路径",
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
                    EvidenceLine("焦点", state.focusLabel, TextSecondary)
                    EvidenceLine("处理", state.processingLabel, if (state.dsp) Amber else TextSecondary)
                    if (!state.dsd && !LocalCovered.current) {
                        val levels by SpectrumStore.levels.collectAsStateWithLifecycle()
                        levels?.let { level ->
                            EvidenceLine("频谱", "窗口中心第 ${level.centerFrame} 帧 · 采样时落后播放时钟 ${level.lagMs} ms", TextSecondary)
                            val db = 20 * kotlin.math.log10(level.peak.coerceAtLeast(1e-6f))
                            val rms = 20 * kotlin.math.log10(level.rms.coerceAtLeast(1e-6f))
                            EvidenceLine("表", "源 PCM · ${level.frames} 帧 · 处理前\n".plus(
                                "峰值 %.1f / RMS %.1f dBFS · 余量 %.1f dB".format(db,rms,-db)), TextSecondary)
                        }
                    }
                    if (state.dsp) EvidenceLine("峰", "处理后超限样本 ${state.clipped}",
                        if (state.clipped == 0L) Teal else Amber)
                    EvidenceLine("DAC", state.dacName.ifBlank { "—" }, TextSecondary)
                    if (state.streamReady) {
                        state.decoded?.let { EvidenceLine("解码", it.label, TextSecondary) }
                        EvidenceLine("开流增益", state.hardwareDbAtOpen?.let { "%.2f dB · 硬件回读".format(it) }
                            ?: "无硬件音量回读", TextSecondary)
                    }
                    if (state.sourceInfo.isNotBlank()) {
                        EvidenceLine("源", state.sourceInfo, TextSecondary)
                    }
                    if (state.wireInfo.isNotBlank()) {
                        EvidenceLine("线", state.wireInfo, Teal)
                    }
                    val health = state.health
                    if (health == null) {
                        EvidenceLine("反馈", "暂无驱动统计", TextSecondary)
                    } else {
                        EvidenceLine("反馈", (if (state.paused || !state.active) "末次采样 · " else "") + health.clockDetails,
                            if (health.lockConfirmed) Teal else Amber)
                        EvidenceLine("驱动记录", health.streamEvidence, TextSecondary)
                        EvidenceLine("读取与解码", "最长 ${health.maxReadMs} ms · ≥20 ms 共 ${health.slowReads} 次", TextSecondary)
                        if (health.lastEvent.isNotBlank()) EvidenceLine("最近异常", health.lastEvent, Amber)
                        EvidenceLine("报告", "收到 ${health.reports} · 拒绝 ${health.rejected} · 空包 ${health.empty}", TextSecondary)
                        EvidenceLine("异常", "超时 ${health.timeouts} · 错误 ${health.errors}", TextSecondary)
                        EvidenceLine("传输", "缓冲 ${health.bufferMs} ms · 欠载 ${health.underruns} · 丢帧 ${health.lostFrames}",
                            if (health.transportClean) Teal else Amber)
                    }
                    EvidenceLine("输出", "物理输出未测量", TextSecondary)
                    if (state.bitPerfect.isNotBlank()) {
                        EvidenceLine("流", state.bitPerfect, if (bpVerified) Teal else Amber)
                    }
                    EvidenceLine(
                        "位",
                        when {
                            !state.streamReady -> "暂无活动传输"
                            state.dsd -> "DSD 原始比特 · ${state.dsdTransport} 封装 · EQ/DSP 旁路"
                            state.dsp -> "应用内 PEQ · ${state.dspLabel}（非源码位精确）"
                            state.lossless -> if (bpVerified) "位深保持 · 驱动已验证" else "位深保持 · 驱动未验证"
                            state.sourceInfo.isBlank() -> "等待协商"
                            else -> "PCM 转换 · 非源码位精确"
                        },
                        if (bpVerified && (state.lossless || state.dsd)) Teal else Amber
                    )
                    if (state.pcmCrc32.isNotBlank()) {
                        EvidenceLine(
                            "CRC",
                            when {
                                state.dsd && state.dsdTransport.isBlank() -> "DSD 数据 CRC32=${state.pcmCrc32}（传输未确认）"
                                state.dsd -> "写入 ${state.dsdTransport} 的 DSD 数据 CRC32=${state.pcmCrc32}（非环回）"
                                state.dsp -> "写入 DAC 的 DSP PCM CRC32=${state.pcmCrc32}（非环回）"
                                else -> "写入 usbdac 队列的 PCM CRC32=${state.pcmCrc32}（非环回）"
                            },
                            TextSecondary
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "无损/DSD 与 CRC 为写入 usbdac 的数据流本地校验（跳转后从跳转点重新累计）；DSD 以 Native DSD 或 DoP 直通（不转 PCM）；DSP 开启时 PCM 经应用内 PEQ 处理（不再源码位精确，DSD 自动旁路）；流状态由 usbdac 驱动回读；未做外部环回前不宣称整机 bit-perfect。",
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
            modifier = Modifier.width(46.dp)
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
            .background(Surface2.copy(alpha = if (enabled) 0.55f else 0.25f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .height(48.dp)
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
private fun SpectrumPanel(active: Boolean, dsp: Boolean, modifier: Modifier = Modifier) {
    if (LocalCovered.current) return
    val bands by SpectrumStore.bands.collectAsStateWithLifecycle()
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Surface1)
            .border(1.dp, Stroke, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "实时频谱",
                style = MaterialTheme.typography.labelSmall,
                color = Amber,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (dsp) "PEQ · 非源码位精确" else if (active) "PCM · 低频  →  高频" else "待播放",
                style = MaterialTheme.typography.labelSmall,
                color = TextTertiary
            )
        }
        Spacer(Modifier.height(6.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            val gap = 3.dp.toPx()
            val barW = (size.width - gap * (bands.size - 1)) / bands.size
            val fill = Brush.verticalGradient(listOf(Color(0xFFFFE4AC), Color(0xFFFFBE59), Amber))
            val cap = 2.dp.toPx()
            for (i in bands.indices) {
                val x = i * (barW + gap)
                val h = if (active) size.height * bands[i].coerceIn(0f, 1f) else 0f
                drawRoundRect(Amber.copy(alpha = .30f), Offset(x, size.height - cap),
                    Size(barW, cap), CornerRadius(cap))
                if (h <= cap) continue
                val top = size.height - h
                drawRoundRect(fill, Offset(x, top), Size(barW, h), CornerRadius(2.dp.toPx()))
                drawRoundRect(Color(0xFFFFE7B9), Offset(x, top), Size(barW, cap), CornerRadius(cap))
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
    val draft=remember(enabled) { androidx.compose.runtime.mutableStateListOf<MainTab>().apply { addAll(enabled) } }
    androidx.compose.material3.AlertDialog(onDismissRequest=onDismiss,title={Text("自定义底栏 · ${draft.size}/5")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("选择 2–5 项，拖动调整顺序。可用文件夹等入口替代曲库。",style=MaterialTheme.typography.bodySmall)
                draft.toList().forEach { item ->
                    androidx.compose.runtime.key(item) {
                        Row(Modifier.height(56.dp),verticalAlignment=Alignment.CenterVertically) {
                            OrderHandle(item.label, item != draft.first(), item != draft.last()) { dir ->
                                val i=draft.indexOf(item)
                                if(i<0 || i+dir !in draft.indices) false else {
                                    draft.add(i+dir,draft.removeAt(i));true
                                }
                            }
                            Text(item.label,Modifier.weight(1f))
                            IconButton({draft.remove(item)}) {
                                Icon(Icons.Rounded.Close,"移除${item.label}")
                            }
                        }
                    }
                }
                HorizontalDivider()
                MainTab.entries.filterNot { it in draft }.forEach { item ->
                    Row(Modifier.fillMaxWidth().clickable(enabled=draft.size<5) { draft.add(item) }
                        .heightIn(min=56.dp), verticalAlignment=Alignment.CenterVertically) {
                        Icon(iconForTab(item),null,tint=TextSecondary)
                        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                            Text(item.label)
                            Text(tabDescription(item),style=MaterialTheme.typography.bodySmall,color=TextSecondary)
                        }
                        Text("＋",color=if(draft.size<5) Amber else TextSecondary)
                    }
                }
                HorizontalDivider()
                TextButton({ onChange(DEFAULT_BOTTOM_TABS.toList()); onDismiss() }) { Text("恢复默认") }
            }
        },confirmButton={TextButton({onChange(draft.toList());onDismiss()},enabled=draft.size in 2..5){Text("保存")}},
        dismissButton={TextButton(onDismiss){Text("取消")}})
}

private fun playFrom(tracks: List<TrackEntity>, index: Int, controller: MediaController?, context: Context): Boolean {
    fun reject(reason: String): Boolean {
        android.widget.Toast.makeText(context, reason, android.widget.Toast.LENGTH_SHORT).show()
        return false
    }
    val c = controller?.takeIf { it.isConnected } ?: return reject("正在连接播放服务")
    val selected = tracks.getOrNull(index) ?: return reject("曲目已变更，请重新选择")
    if (selected.looksLikeDsd()) return reject("DSD 需要 USB DAC 直连")
    // Count by position, not equality. A playlist can contain a track more than once.
    var start = index
    val playable = tracks.filterIndexed { i, track ->
        val skip = track.looksLikeDsd()
        if (skip && i < index) start--
        !skip
    }
    val items = mediaItems(playable)
    if (items.any { !dev.localaudio.player.playback.PlaybackService.acceptsLocalItem(it) }) {
        return reject("队列包含不支持的文件来源，请重新导入或单独选择可播放的歌曲")
    }
    c.setMediaItems(items, start, 0L)
    c.prepare()
    c.play()
    return true
}

@Composable
private fun playerCoverSize(): androidx.compose.ui.unit.Dp {
    val config = LocalConfiguration.current
    if (config.screenWidthDp > config.screenHeightDp) return (config.screenHeightDp * .42f).dp
    val style = LocalLook.current
    val width = when(style) { 1 -> 212; 2 -> config.screenWidthDp-40; else -> config.screenWidthDp-56 }
    return minOf(width,config.screenHeightDp - if(style==2) 490 else 526,400).coerceAtLeast(128).dp
}

private data class CoverSource(val id: Long, val uri: Uri?, val file: String?)

@Composable
private fun PlayerCover(
    id: Long, uri: Uri?, file: String?, size: androidx.compose.ui.unit.Dp,
    scale: Float, accent: Color, modifier: Modifier, transport: Transport,
    onBack: () -> Unit, onLyrics: () -> Unit, signal:SignalModuleUi?, showScope:Boolean, usb:Boolean
) {
    val corner = when(LocalLook.current) { 1 -> size / 2; 2 -> 28.dp; else -> 18.dp }
    Box(modifier.size(size)
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .shadow(16.dp, RoundedCornerShape(corner), ambientColor = accent.copy(alpha = .42f),
            spotColor = accent.copy(alpha = .28f))
        .clip(RoundedCornerShape(corner))
        .transportGestures(transport, false, onBack)
        .clickable(enabled = id >= 0, onClickLabel = "查看歌词", onClick = onLyrics)
    ) {
        Crossfade(CoverSource(id, uri, file), animationSpec = tween(240), label = "cover") { art ->
            TrackArtwork(trackId = art.id, uri = art.uri, size = size, corner = corner, coverFile = art.file)
            if (LocalLook.current==2) {
                Box(Modifier.size(size).background(Brush.verticalGradient(
                    listOf(Color.Transparent,Color.Transparent,accent.copy(alpha=.12f),Obsidian.copy(alpha=.58f)))))
            }
        }
        if (signal?.pinned==true && !signal.open && showScope && !LocalCovered.current && !rememberReduceMotion()) {
            Box(Modifier.align(Alignment.TopCenter).padding(top=14.dp)) {
                SleeveSpectrum(id,usb,accent,size*.65f)
            }
        }
    }
}

@Composable
private fun TransportCaption(transport: Transport) {
    val count = transport.rows.size
    Text(
        if (count == 0) "从曲库选择曲目" else
            transport.mode.label + "   ·   " + (transport.index + 1) + " / " + count,
        modifier = Modifier.clickable(onClickLabel = "打开播放队列", onClick = transport.show)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        color = TextSecondary, style = MaterialTheme.typography.labelMedium
    )
}


@Composable
private fun TrackHeading(title: String, artist: String) {
    Crossfade(title to artist, animationSpec = tween(200), label = "metadata") { (name, byline) ->
        Column(Modifier.fillMaxWidth(), horizontalAlignment = if(LocalLook.current==2) Alignment.Start else Alignment.CenterHorizontally) {
            Text(name, style = MaterialTheme.typography.headlineSmall, color = TextPrimary,
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Spacer(Modifier.height(5.dp))
            Text(byline, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun mediaItems(playable: List<TrackEntity>) = playable.map { t ->
        MediaItem.Builder()
            .cueUri(LibraryRepository.trackUri(t.id))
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
