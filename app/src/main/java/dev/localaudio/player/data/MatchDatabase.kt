package dev.localaudio.player.data

import android.content.Context
import androidx.room.*

/** Private recovery state, deliberately separate from the user's tracks and corrections. */
@Entity(tableName = "matches")
internal data class MatchEntry(
    @PrimaryKey val id: Long,
    val location: String,
    val size: Long,
    val title: String,
    val artist: String,
    val album: String,
    val revision: Long,
    val queued: Boolean = true,
    val failure: String? = null,
    @Embedded(prefix = "candidate_") val candidate: TrackEnrichment? = null
) {
    constructor(t: TrackEntity, correction: TrackEnrichment?) : this(
        t.id, t.location, t.sizeBytes, t.title, t.artist, t.album, correction?.updatedAt ?: 0L
    )
}

@Dao
internal interface MatchJournal {
    @Query("SELECT * FROM matches")
    suspend fun read(): List<MatchEntry>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(rows: List<MatchEntry>)

    @Query("DELETE FROM matches WHERE id=:id")
    suspend fun remove(id: Long)
}

@Database(entities = [MatchEntry::class], version = 1, exportSchema = false)
internal abstract class MatchDatabase : RoomDatabase() {
    abstract fun journal(): MatchJournal

    companion object {
        private var instance: MatchJournal? = null

        @Synchronized fun get(context: Context): MatchJournal =
            instance ?: Room.databaseBuilder(context.applicationContext, MatchDatabase::class.java,
                "match-recovery.db").build().journal().also { instance = it }
    }
}
