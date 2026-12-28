package dev.localaudio.player

import android.app.Activity
import android.os.Bundle
import android.util.Log
import dev.localaudio.player.data.checkCoverRepair
import dev.localaudio.player.data.maintenance.MaintenanceApplier
import dev.localaudio.player.data.playlist.*
import kotlinx.coroutines.*

// Only compile with CoverCheck.kt into a disposable emulator variant.
class M0Probe : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(packageName == "dev.localaudio.player.qa.m0probe")
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if ("m0-silence.m4a" in assets.list("").orEmpty()) {
                    val sample = java.io.File.createTempFile("m0-silence", ".m4a", cacheDir)
                    try {
                        assets.open("m0-silence.m4a").use { src -> sample.outputStream().use { src.copyTo(it) } }
                        val player = dev.localaudio.player.audio.UsbDirectPlayer
                        val open = player.javaClass.getDeclaredMethod("openCodecSource",
                            android.content.Context::class.java, android.net.Uri::class.java,
                            Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                        fun source(bits: Int, lossless: Boolean) =
                            open.invoke(player, applicationContext, android.net.Uri.fromFile(sample), bits, lossless) as java.io.Closeable
                        check(runCatching { source(24, true).close() }.exceptionOrNull()?.cause?.message?.contains("拒绝降位深") == true)
                        source(0, false).use { src ->
                            val read = src.javaClass.getDeclaredMethod("read", java.nio.ByteBuffer::class.java, Int::class.javaPrimitiveType)
                            read.isAccessible = true
                            val buf = java.nio.ByteBuffer.allocateDirect(4096)
                            var bytes = 0
                            var attempts = 0
                            while (++attempts < 150) {
                                buf.clear()
                                val n = read.invoke(src, buf, buf.capacity()) as Int
                                if (n < 0) break
                                check(n == buf.position() && n % 4 == 0)
                                bytes += n
                            }
                            check(attempts < 150 && bytes / 4 in 46000..51000) { "decoded bytes=$bytes attempts=$attempts" }
                            Log.i("M0Probe", "PCM16 DECODE PASS frames=${bytes / 4}")
                        }
                    } finally {
                        sample.delete()
                    }
                }
                val online = dev.localaudio.player.data.OnlineMetadataService(applicationContext)
                val endpoint = online.javaClass.getDeclaredMethod("allowedEndpoint", java.net.URL::class.java,
                    Boolean::class.javaPrimitiveType).apply { isAccessible = true }
                fun allowed(url: String, cover: Boolean) = endpoint.invoke(online, java.net.URL(url), cover) as Boolean
                check(allowed("https://itunes.apple.com/search", false))
                check(allowed("https://is1-ssl.mzstatic.com/test", true))
                check(!allowed("https://itunes.apple.com/search", true))
                check(!allowed("https://example.invalid/test", false))
                check(!allowed("http://is1-ssl.mzstatic.com/test", true))
                val rules = dev.localaudio.player.data.MatchRules
                check(rules.cleanMetadataField("A".repeat(181)) == null)
                check(rules.cleanMetadataField("A\u202eB") == null)
                check(rules.cleanLyrics("A\u202eB\nC") == "AB\nC")
                check(rules.cleanLyrics("A".repeat(65537)).length == 65536)
                Log.i("M0Probe", "ENDPOINTS + FIELDS PASS")
                checkCoverRepair(applicationContext)
                Log.i("M0Probe", "COVER PASS")
                val prefs = getSharedPreferences(PlaylistStore.PREFS, MODE_PRIVATE)
                val name = "Probe-" + System.nanoTime()
                val rows = listOf(M3uEntry("音乐/一.flac", "一", "甲", 32), M3uEntry("音楽/二.wav", "二", "乙", 25))
                val decoded = M3uCodec.parse(M3uCodec.encode(rows, name))
                check(decoded.errors.isEmpty() && decoded.entries == rows) { decoded }
                check(PlaylistStore.write(prefs, name, listOf(1L,2L)))
                val original = PlaylistStore.readAll(prefs)
                check(PlaylistStore.write(prefs, name, listOf(2L,1L)))
                val ids = listOf(3L,1L,3L)
                check(!PlaylistStore.importPlanToPlaylistDetailed(prefs, name, ids, ImportMode.REPLACE, original).ok)
                check(!PlaylistStore.applyChanges(prefs, emptyMap(), listOf(name), original).ok)
                check(!PlaylistStore.writeIfUnchanged(prefs, name, ids, original[name]))
                check(!PlaylistStore.writeIfUnchanged(prefs, name.lowercase(), ids, null))
                check(!PlaylistStore.remove(prefs, name, original[name]))
                check(PlaylistStore.writeIfUnchanged(prefs, name, listOf(2L,1L), listOf(2L,1L)))
                val now = PlaylistStore.readAll(prefs)
                check(now[name] == listOf(2L,1L))
                check(!PlaylistStore.applyChanges(prefs, mapOf("bad/name" to ids), listOf(name), now).ok)
                check(PlaylistStore.importPlanToPlaylistDetailed(prefs, name, ids, ImportMode.REPLACE, now).ok)
                check(PlaylistStore.readAll(prefs)[name] == listOf(3L,1L))
                Log.i("M0Probe", "M3U + SNAPSHOT PASS")
                check(MaintenanceApplier.applyRelink(applicationContext, mapOf(3L to 99L)).ok)
                check(MaintenanceApplier.readPlaylistIds(applicationContext, name) == listOf(99L,1L))
                check(MaintenanceApplier.applyRelink(applicationContext, mapOf(99L to 1L)).ok)
                check(MaintenanceApplier.readPlaylistIds(applicationContext, name) == listOf(1L))
                Log.i("M0Probe", "RELINK PASS")
                if (intent.getBooleanExtra("checkController", false)) {
                    val other = android.content.ComponentName("dev.localaudio.player.qa.upgrade150m0",
                        "dev.localaudio.player.playback.PlaybackService")
                    check(packageManager.getServiceInfo(other, 0).exported)
                    val token = androidx.media3.session.SessionToken(applicationContext, other)
                    val future = androidx.media3.session.MediaController.Builder(applicationContext, token)
                        .setApplicationLooper(android.os.Looper.getMainLooper()).buildAsync()
                    try {
                        val controller = future.get(10, java.util.concurrent.TimeUnit.SECONDS)
                        runOnUiThread { controller.release() }
                        error("Unexpected connection from distinct QA application")
                    } catch (e: java.util.concurrent.ExecutionException) {
                        check(e.cause is SecurityException) { e.cause.toString() }
                        Log.i("M0Probe", "FOREIGN CONTROLLER DENIED")
                    }
                }
            } catch (t: Throwable) {
                Log.e("M0Probe", "FAIL", t)
            } finally {
                runOnUiThread { finish() }
            }
        }
    }
}
