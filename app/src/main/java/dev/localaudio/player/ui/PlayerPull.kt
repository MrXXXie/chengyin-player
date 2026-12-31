package dev.localaudio.player.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest

internal val PlayerEase = CubicBezierEasing(.21f, .72f, .24f, 1f)
internal val AlbumEase = CubicBezierEasing(.22f, .65f, .28f, 1f)
internal val LocalPlayerReveal = staticCompositionLocalOf<State<Float>?> { null }
internal val LocalPlayerPull = staticCompositionLocalOf<PlayerPull?> { null }

internal class PlayerPull(val opening: Boolean, private val distance: Float) {
    private val speed = VelocityTracker()
    var progress by mutableFloatStateOf(0f)
        private set

    fun reset() {
        speed.resetTracking()
        progress = 0f
    }

    fun move(time: Long, y: Float) {
        val travel = if (opening) -y else y
        speed.addPosition(time, Offset(0f, travel))
        progress = (travel / distance).coerceIn(0f, .96f)
    }

    fun ready(): Boolean {
        val projection = (speed.calculateVelocity().y * .09f / distance).coerceIn(-.48f, .36f)
        return progress >= .07f && progress + projection >= .38f
    }

    fun finish(commit: () -> Unit) {
        if (ready()) commit() else reset()
    }
}

// Only the transition observes frame progress. Navigation commits once on release.
@Composable
internal fun <T> playerPages(screen: T, preview: T, pull: PlayerPull?, motion: Boolean):
    androidx.compose.animation.core.Transition<T> {
    val state = remember { SeekableTransitionState(screen) }
    val pages = rememberTransition(state, label = "mainTab")
    LaunchedEffect(screen, preview, pull, motion) {
        snapshotFlow { pull?.progress ?: 0f }.collectLatest { progress ->
            when {
                !motion -> state.snapTo(screen)
                progress > 0f -> state.seekTo(progress, preview)
                state.targetState != screen && state.currentState == screen ->
                    state.animateTo(screen, tween(205, easing = PlayerEase))
                state.currentState != screen || state.fraction != 0f -> state.animateTo(screen)
            }
        }
    }
    return pages
}

@Composable
internal fun rememberPlayerPull(enabled: Boolean, opening: Boolean, route: String?, track: Long?): PlayerPull? {
    val height = LocalConfiguration.current.screenHeightDp
    val distance = with(LocalDensity.current) { (height * .36f).coerceIn(150f, 315f).dp.toPx() }
    return remember(enabled, opening, route, track, distance) {
        if (enabled) PlayerPull(opening, distance) else null
    }
}
