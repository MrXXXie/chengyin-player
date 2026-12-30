package dev.localaudio.player.data

import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*

// Android-only regression fixture. Copy into an isolated test variant and call from a coroutine.
internal suspend fun checkCoverRepair(context: Context) = withContext(Dispatchers.IO) {
    val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "cover-check").toFile()
    val bmp = Bitmap.createBitmap(192,192,Bitmap.Config.ARGB_8888)
    try {
        val bytes = ByteArrayOutputStream().apply {
            check(bmp.compress(Bitmap.CompressFormat.JPEG,95,this))
        }.toByteArray()
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
            cancel()
            cacheCover(dir, 43, bytes)
        }
        cancelled.join()
        check(cancelled.isCancelled && dir.listFiles().orEmpty().isEmpty())
        val copies = (1..12).map { async { cacheCover(dir,42,bytes) } }.awaitAll()
        val first = copies.distinct().single()
        check(validCoverFile(first))
        val partial = bytes.copyOf(bytes.size/2)
        check(runCatching { cacheCover(dir,42,partial) }.isFailure)
        check(File(first).readBytes().contentEquals(bytes))
        File(first).writeBytes(partial)
        check(!validCoverFile(first))
        val repaired = cacheCover(dir,42,bytes,first)
        check(first != repaired && validCoverFile(repaired))
        check(File(repaired).delete())
        val restored = cacheCover(dir,42,bytes,repaired)
        check(restored != repaired && validCoverFile(restored))
        check(dir.listFiles()!!.none { it.extension == "tmp" })
        val track = TrackEntity(42,"Local","Artist","",6000,"audio/wav",42,"fixture.wav")
        val manual = TrackEnrichment(42, artist="Manual", source="人工确认",lyricsPlain="fixture")
        val candidate = TrackEnrichment(42,artist="Other",album="Album",source="online",
            confidence=96,coverFile=restored)
        val next = supplement(track,manual,candidate)
        check(next.artist==manual.artist && next.lyricsPlain==manual.lyricsPlain)
        check(next.origin("歌手")==manual.source && next.origin("专辑")==candidate.source)
        check(next.album=="Album" && next.coverFile==restored)
        val userImage = manual.copy(coverFile=File(dir,"unavailable.img").path)
        check(supplement(track,userImage,candidate).coverFile == userImage.coverFile)
        check(supplement(track.copy(hasEmbeddedArt=true),manual,candidate).coverFile.isBlank())
        val url="https://example.invalid/test.jpg"
        val repairedManual=supplement(track,userImage.copy(coverUrl=url),candidate.copy(coverUrl=url))
        check(repairedManual.coverFile==restored && repairedManual.origin("封面")=="人工确认")
        check(runCatching { supplement(track,manual,candidate.copy(confidence=89)) }.isFailure)
        check(runCatching { supplement(track,manual,candidate.copy(trackId=41)) }.isFailure)
    } finally {
        bmp.recycle()
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
    }
}
