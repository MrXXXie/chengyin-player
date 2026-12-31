package dev.localaudio.player

import android.app.Instrumentation
import android.net.Uri
import android.os.Bundle
import dev.localaudio.player.audio.AudioTrace
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
import java.io.File

/** QA-only. Synthetic files in app cache, no USB session, media scan or audio playback. */
class OfflineTraceProbe : Instrumentation() {
    private var options = Bundle()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        if (arguments != null) options = arguments
        start()
    }

    override fun onStart() {
        val report = StringBuilder("SIMULATED offline, no DAC\n")
        val result = runCatching {
            val ctx = targetContext
            check(ctx.packageName == "dev.localaudio.player.qa.integration" && BuildConfig.DEBUG)
            if (options.getString("playerUi") == "scrub") {
                PlayerSeekUiProbe(this).run(report)
                return@runCatching
            }
            options.getString("frames")?.let { suite ->
                check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
                MixerFrameProbe(this, report).run(suite)
                return@runCatching
            }
            options.getString("reliability")?.let { test ->
                check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
                val token = options.getString("token").orEmpty()
                check(token.matches(Regex("cy-qa-[0-9a-f]{16}")))
                val dir = File(ctx.cacheDir, token)
                check(File(dir, "isolated").isFile)
                report.appendLine("source=${BuildConfig.SOURCE_SHA} emulator only")
                when (test) {
                    "grant", "saf", "release", "released" -> SafProbe(this, dir, report).run(test)
                    "seed", "library", "home" -> {
                        val count = options.getString("rows", "10000").toInt()
                        if (test == "home") HomeBenchmark(this, count).measure(report)
                        else {
                            LibraryBenchmark(this, report, count).run(test)
                            // Never touch appearance until the synthetic seed
                            // and its full Room/cover checks have succeeded.
                            if (test == "seed") options.getString("surface")?.let {
                                HomeBenchmark(this, count).selectSurface(it)
                            }
                        }
                    }
                    "owner" -> OwnerAdmissionProbe(this, report).run()
                    "albumwall" -> AlbumWallProbe(this, report).run(options.getString("rows", "10000").toInt())
                    "search" -> LibrarySearchProbe(this, report).run()
                    "cost" -> LibraryCostProbe(this).run(options.getString("rows", "10000").toInt(), report)
                    "home-routes" -> NavigationCostProbe(this).run(options.getString("rows", "10000").toInt(), report)
                    "home-complete" -> HomeCompletionProbe(this).run(report)
                    "memory" -> SearchMemoryProbe(this).measure(options.getString("surface").orEmpty(), report)
                    else -> error("Unknown suite")
                }
                report.appendLine("PASS $test")
                return@runCatching
            }
            options.getString("direct")?.let { token ->
                check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
                check(token.matches(Regex("cy-direct-[0-9a-f]{16}")))
                val dir = File(ctx.cacheDir, token)
                val worker = DirectWorkerProbe(this, dir, report)
                val stress = options.getString("stress")
                val capture = options.getString("trace") == "yes"
                check(!capture || stress == null)
                if (capture) AudioTrace.start()
                try {
                    if (options.getString("searchLoad") == "yes") {
                        check(stress != null)
                        val rows = options.getString("rows", "10000").toInt()
                        LibrarySearchProbe(this, report).withSearchLoad(rows) {
                            if (options.getString("jointUi") == "yes") {
                                JointLibraryProbe(this, rows, report).run { stopUi ->
                                    worker.runStress(stress.toInt(), stopUi)
                                }
                            } else worker.runStress(stress.toInt())
                        }
                    } else if (stress == null) worker.run() else worker.runStress(stress.toInt())
                } finally {
                    if (capture) {
                        AudioTrace.stop()
                        AudioTrace.export(File(dir, "trace.csv").outputStream())
                    }
                }
                return@runCatching
            }
            val dir = File(ctx.cacheDir, "SIMULATED23")
            @Suppress("UNCHECKED_CAST")
            val locations = LibraryRepository::class.java.getDeclaredField("locations")
                .apply { isAccessible = true }.get(null) as MutableMap<Long, Uri>
            val cases = listOf(
                Triple("A.wav", "audio/wav", "E5CFD76A"),
                Triple("B.flac", "audio/flac", "DB05D0CE"),
                Triple("C.m4a", "audio/mp4", "FD39001A"),
                Triple("WV16.wv", "audio/x-wavpack", "E6BFD6AE"),
                Triple("ALAC16.m4a", "audio/mp4", "E6BFD6AE"),
                Triple("unknown.flac", "audio/flac", "DB05D0CE"),
                Triple("bad.flac", "audio/flac", "CRC"),
                Triple("bad-unknown.flac", "audio/flac", "CRC")
            )
            var failures = 0
            for ((name, mime, expected) in cases) {
                val file = File(dir, name)
                check(file.isFile) { "Missing fixture $name" }
                val id = Long.MIN_VALUE
                check(locations.putIfAbsent(id, Uri.fromFile(file)) == null)
                val status = try {
                    val track = TrackEntity(id, name, "", "", 0L, mime, file.length(), name)
                    UsbDirectPlayer.debugPcmCrc(ctx, track, if ("16" in name) 2 else 4)
                } finally { locations.remove(id) }
                val ok = if (expected == "CRC") status.startsWith("error=") && "CRC" in status
                    else "crc=$expected " in status
                if (!ok) failures++
                report.appendLine("$name ok=$ok ${status.substringBefore(" desc=").take(95)}")
            }
            AudioTrace.start()
            for (event in listOf(AudioTrace.Event.SYNC, AudioTrace.Event.PAUSE,
                AudioTrace.Event.SEEK, AudioTrace.Event.RESUME, AudioTrace.Event.FOCUS_LOSS)) {
                Thread.sleep(10)
                AudioTrace.record(event)
            }
            AudioTrace.stop()
            AudioTrace.export(File(dir,"SIMULATED-trace.csv").outputStream())
            check(failures == 0) { "failed=$failures" }
        }
        result.exceptionOrNull()?.let { error ->
            report.appendLine(error.toString())
            error.stackTrace.take(5).forEach { report.appendLine("  at $it") }
        }
        finish(if (result.isSuccess) -1 else 0, Bundle().apply { putString("stream", report.toString()) })
    }
}
