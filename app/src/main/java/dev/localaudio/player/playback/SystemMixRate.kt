package dev.localaudio.player.playback

/** The active mixer snapshots these group settings at attachment. A route change
 * can invalidate the snapshot even when neither output forces resampling. */
internal data class MixerEffects(val transition: Int, val replay: Boolean, val fallback: Int) {
    companion object {
        fun read(group: String, saved: (String) -> Int): MixerEffects {
            val replay = saved("$group:rg") == 1
            return MixerEffects(saved("$group:transition"), replay, if (replay) saved("$group:fallback") else 0)
        }
    }
}

// Same-route edits still need the explicit Apply command. On another route,
// compare to the actual player, not to the possibly edited old preferences.
internal fun needsMixerRebuild(oldRate: Int, active: MixerEffects?, rate: Int, next: MixerEffects) =
    oldRate != rate || active != next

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
