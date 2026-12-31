package dev.localaudio.player.playback

/** First explicit preference wins. Unknown routes and unsupported stored rates must not
 * enable a resampler. The Android sink can negotiate a different hardware rate. */
internal fun systemMixRate(keys: List<String>, saved: (String) -> Int?): Int {
    for (key in keys) {
        val rate = saved("$key:rate") ?: continue
        return if (rate == 48_000) rate else 0
    }
    return 0
}

/** The UI request may have been queued for a route that is no longer active. */
internal inline fun applyMixerSettings(systemMixer: Boolean, direct: Boolean, knownKey: String?,
    requestedKey: String?, pause: () -> Unit, rebuild: () -> Unit): Boolean {
    if (!systemMixer || direct || knownKey.isNullOrBlank() || knownKey != requestedKey) return false
    pause()
    rebuild()
    return true
}
