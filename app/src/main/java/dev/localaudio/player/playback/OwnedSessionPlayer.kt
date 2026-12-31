package dev.localaudio.player.playback

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/** Last-mile gate for the system session, including framework media keys and delayed callbacks. */
@UnstableApi
internal class OwnedSessionPlayer(delegate: Player, private val admitted: () -> Boolean) : ForwardingPlayer(delegate) {
    override fun play() { if (admitted()) super.play() }
    override fun prepare() { if (admitted()) super.prepare() }
    override fun setPlayWhenReady(value: Boolean) { if (!value || admitted()) super.setPlayWhenReady(value) }
}
