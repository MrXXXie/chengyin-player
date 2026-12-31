package dev.localaudio.player

import android.app.Instrumentation
import android.content.ComponentName
import android.content.ContentValues
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionToken
import dev.localaudio.player.audio.OutputMode
import dev.localaudio.player.audio.OutputStateStore
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.playback.PlaybackService
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Invoked only by the isolated AVD suite. No USB request, hardware or real media. */
@UnstableApi
internal class OwnerAdmissionProbe(private val ins: Instrumentation, private val report: StringBuilder) {
    private val ctx = ins.targetContext
    private fun <T> main(block: () -> T): T {
        val task = FutureTask<T> { block() }; ins.runOnMainSync(task); return task.get()
    }
    private fun await(label: String, condition: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        while (!main(condition)) {
            check(SystemClock.elapsedRealtime() - start < 7_000) { label }
            SystemClock.sleep(20)
        }
    }
    fun run() {
        val service = ComponentName(ctx, PlaybackService::class.java)
        val c = main { MediaController.Builder(ctx, SessionToken(ctx, service))
            .setApplicationLooper(Looper.getMainLooper()).buildAsync() }.get(8, TimeUnit.SECONDS)
        var item: android.net.Uri? = null
        var changed = false
        try {
            check(main { PlaybackService.commandPlayer?.let { it.mediaItemCount == 0 && !it.playWhenReady } == true &&
                !UsbDirectStore.snapshot().let { it.enabled || it.active } &&
                OutputStateStore.state.value.mode == OutputMode.MIXER }) { "Needs an idle, empty system mixer on isolated AVD" }
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "cy-owner-silent-${System.nanoTime()}.wav")
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/ChengyinQA")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values))
            item = uri
            val n = 48_000 * 4 * 3
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(n+36).put("WAVEfmt ".toByteArray()).putInt(16)
                putShort(1).putShort(2).putInt(48_000).putInt(192_000).putShort(4).putShort(16)
                put("data".toByteArray()).putInt(n)
            }
            checkNotNull(ctx.contentResolver.openOutputStream(uri)).use { it.write(header.array()); it.write(ByteArray(n)) }
            ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING,0) }, null,null)
            main { c.setMediaItem(MediaItem.Builder().setUri(uri).setMediaId("owner-probe").build()); c.prepare() }
            await("trusted controller did not prepare synthetic silence") { PlaybackService.commandPlayer?.playbackState == Player.STATE_READY }
            val old = main { PlaybackService.commandPlayer }
            main { c.seekTo(460) }
            await("seek baseline") { (PlaybackService.commandPlayer?.currentPosition ?: 0L) in 450L..480L }
            changed = true
            main { UsbDirectPlayer.setEnabled(ctx, true) }
            await("prior system owner not retired") {
                val p = PlaybackService.commandPlayer
                p != null && p !== old && p.playbackState == Player.STATE_IDLE && !p.playWhenReady && p.mediaItemCount == 1
            }
            val denied = listOf(PlaybackService.ACTION_SET_MODE to OutputMode.MIXER.key,
                PlaybackService.ACTION_SET_MODE to OutputMode.EXCLUSIVE.key, PlaybackService.ACTION_TEST_EXCLUSIVE to "")
            for ((action, mode) in denied) {
                val future = main {
                    c.prepare(); c.play(); c.playWhenReady = true
                    c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), Bundle().apply {
                        if (mode.isNotEmpty()) putString(PlaybackService.EXTRA_MODE, mode)
                    })
                }
                check(future.get(4, TimeUnit.SECONDS).resultCode == SessionError.ERROR_INVALID_STATE) { action }
                check(main { PlaybackService.commandPlayer?.let { !it.playWhenReady && it.playbackState == Player.STATE_IDLE } == true })
            }
            report.appendLine("PASS real MediaController prepare/play/setPlayWhenReady and advanced MIXER/EXCLUSIVE/probe cannot start the parked backend while USB is selected")
            main { UsbDirectPlayer.setEnabled(ctx, false) }
            await("explicit return lost cursor or auto-played") { PlaybackService.commandPlayer?.let {
                it.playbackState == Player.STATE_READY && !it.playWhenReady && it.currentPosition in 450L..480L
            } == true }
            main { c.play() }; await("explicit system play did not resume") {
                PlaybackService.commandPlayer?.let { it.isPlaying && it.currentPosition > 510L } == true
            }
            report.appendLine("PASS synthetic PCM silence resumed only after explicit play, queue/cursor preserved through USB selection and release")
        } finally {
            if (changed && UsbDirectStore.snapshot().enabled) main { UsbDirectPlayer.setEnabled(ctx, false) }
            main { if (item != null) { c.pause(); c.stop(); c.clearMediaItems() }; c.release() }
            item?.let { ctx.contentResolver.delete(it, null, null) }
        }
    }
}
