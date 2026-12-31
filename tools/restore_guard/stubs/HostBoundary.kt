package dev.localaudio.player.data

/** Host stand-in for the Android image-decoding check; only referenced by TrackEnrichment.hasCover. */
internal fun validCoverFile(path: String): Boolean = path.isNotBlank()
