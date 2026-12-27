package dev.localaudio.player.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val mimeType: String,
    val sizeBytes: Long,
    val displayName: String,
    val albumArtist: String = "",
    val trackNumber: Int = 0,
    val discNumber: Int = 0,
    val year: Int = 0,
    val genre: String = "",
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 0,
    val bitrateKbps: Int = 0,
    val codec: String = "",
    val tagSource: String = "",
    val titleSource: String = "",
    val location: String = "",
    val folder: String = "",
    val localLyrics: String = "",
    val hasEmbeddedArt: Boolean = false,
    /** 首次入库（扫描发现）顺序，只增不改；未核验专辑按此顺序展示，不按标题/文件名/本地曲号重排。 */
    val addedOrder: Long = 0L
)

/** True for DSD-family files (DSF/DFF) that must go through DoP / native DSD instead of PCM codecs. */
fun TrackEntity.looksLikeDsd(): Boolean {
    val n = displayName.lowercase()
    return n.endsWith(".dsf") || n.endsWith(".dff") ||
        mimeType.contains("dsd", ignoreCase = true) ||
        mimeType.contains("dsf", ignoreCase = true) ||
        mimeType.contains("dff", ignoreCase = true) ||
        codec.startsWith("DSD", ignoreCase = true)
}
