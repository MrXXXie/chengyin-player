package dev.localaudio.player.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface TrackDao {
    // Fixed projection, independent of column order after in-place migrations.
    @Query("""SELECT id, title, artist, album, durationMs, mimeType, sizeBytes, displayName,
        albumArtist, trackNumber, discNumber, year, genre, sampleRate, bitDepth, channels,
        bitrateKbps, codec, tagSource, titleSource, location, folder, localLyrics,
        hasEmbeddedArt, addedOrder FROM tracks""")
    fun libraryCursor(): android.database.Cursor

    @Query("SELECT * FROM corrections ORDER BY trackId")
    suspend fun corrections(): List<TrackEnrichment>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveCorrection(item: TrackEnrichment)

    @Query("DELETE FROM corrections WHERE trackId IN (:ids)")
    suspend fun deleteCorrections(ids: List<Long>)

    @Transaction
    suspend fun saveAlbumArt(rows: List<TrackEnrichment>) {
        rows.forEach { saveCorrection(it) }
    }

    @Query("SELECT * FROM tracks WHERE mimeType = 'audio/x-dsd-iso' AND tagSource = '' AND location != ''")
    suspend fun legacySacd(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :id")
    suspend fun trackById(id: Long): TrackEntity?

    @androidx.room.Update
    suspend fun updateSacdRows(rows: List<TrackEntity>)

    @Transaction
    suspend fun refreshSacdIfUnchanged(before: List<TrackEntity>, after: List<TrackEntity>) {
        if (before.size != after.size || before.indices.any { before[it].id != after[it].id }) return
        for (row in before) if (trackById(row.id) != row) return
        updateSacdRows(after)
    }

    @Query("SELECT id FROM tracks")
    suspend fun indexedIds(): List<Long>

    @Query("SELECT COUNT(*) FROM tracks")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<TrackEntity>)

    @Query("SELECT * FROM tracks ORDER BY id")
    suspend fun snapshot(): List<TrackEntity>

    @Query("DELETE FROM tracks WHERE id IN (:ids)")
    suspend fun forget(ids: List<Long>)

    @Transaction
    suspend fun replaceAll(items: List<TrackEntity>) {
        val previous = snapshot().associateBy { it.id }
        val ids = items.mapTo(hashSetOf()) { it.id }
        (previous.keys - ids).chunked(400).forEach { forget(it) }
        items.filter { previous[it.id] != it }.chunked(128).forEach { upsertAll(it) }
    }
}
