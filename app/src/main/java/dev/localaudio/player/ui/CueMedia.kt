package dev.localaudio.player.ui

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import dev.localaudio.player.data.CueRange

@androidx.annotation.OptIn(UnstableApi::class)
internal fun MediaItem.Builder.cueUri(uri: Uri): MediaItem.Builder {
    val range = CueRange.parse(uri.fragment) ?: return setUri(uri)
    val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionUs(range.startAt(1_000_000))
    range.endAt(1_000_000)?.let { clip.setEndPositionUs(it) } // absent = real end of source
    return setUri(uri).setClippingConfiguration(clip.build())
}
