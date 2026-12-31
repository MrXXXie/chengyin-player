package dev.localaudio.player

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.lifecycle.lifecycleScope
import dev.localaudio.player.data.AppDatabase
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.ui.LibraryLookup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.common.util.concurrent.ListenableFuture
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.EnrichmentStore
import dev.localaudio.player.playback.PlaybackService
import dev.localaudio.player.ui.PlayerApp
import dev.localaudio.player.ui.Look
import dev.localaudio.player.ui.trimArtworkCaches
import dev.localaudio.player.audio.UsbDirectPlayer

// Publish the lookup and the ordered rows as a single snapshot. Point lookups
// need no linked entries; display and playback order come from the lists.
internal class LibrarySnapshot(val rows: List<TrackEntity>) {
    val byId: Map<Long, TrackEntity> =
        rows.associateByTo(HashMap(rows.size + rows.size / 3 + 1)) { it.id }

    // A resumed collector can read equal rows in new objects. Keep the
    // existing map and search indexes, but never reuse by ID or count alone.
    fun updated(next: List<TrackEntity>) = if (rows == next) this else LibrarySnapshot(next)
}

class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private lateinit var repository: LibraryRepository
    private val library = MutableStateFlow<LibrarySnapshot?>(null)
    private var observation: Job? = null

    private fun observeLibrary() {
        if (observation != null) return
        observation = lifecycleScope.launch {
            // Room and tag cleanup are upstream of flowOn(IO). Compare and
            // index off main; cancellation on stop prevents late publication.
            repository.tracks.collect { rows ->
                val previous = library.value
                library.value = withContext(Dispatchers.Default) {
                    previous?.updated(rows) ?: LibrarySnapshot(rows)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Start the one subscription before configuring the window and media
        // controller. A separate first() would read the entire catalogue twice.
        repository = LibraryRepository(applicationContext)
        observeLibrary()
        lifecycleScope.launch(Dispatchers.Default) {
            if (AppDatabase.get(applicationContext).trackDao().count() > 0) LibraryLookup.prepareReadings()
        }
        val storedLook = Look.load(this)
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        dev.localaudio.player.ui.theme.lightPalette.value = when (storedLook.themeMode) {
            "light" -> true
            "dark" -> false
            else -> !systemDark
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        UsbDirectPlayer.init(applicationContext)
        EnrichmentStore.init(applicationContext)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                100
            )
        }

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future: ListenableFuture<MediaController> =
            MediaController.Builder(this, token).buildAsync()
        future.addListener({
            try {
                val ready = future.get()
                if (isDestroyed) ready.release() else {
                    controller = ready
                    dev.localaudio.player.playback.CommandReceiver.connect(ready)
                }
            } catch (_: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))

        setContent {
            val light = dev.localaudio.player.ui.theme.lightPalette.value
            androidx.compose.runtime.SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window,window.decorView).apply {
                    isAppearanceLightStatusBars=light
                    isAppearanceLightNavigationBars=light
                }
            }
            dev.localaudio.player.ui.WithOutputRoute {
                dev.localaudio.player.ui.DeviceSuggestion()
                PlayerApp(controller = controller, repository = repository, library = library)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        observeLibrary()
    }

    override fun onStop() {
        observation?.cancel()
        observation = null
        super.onStop()
    }

    override fun onDestroy() {
        controller?.let {
            dev.localaudio.player.playback.CommandReceiver.disconnect(it)
            it.release()
        }
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimArtworkCaches(level)
    }
}
