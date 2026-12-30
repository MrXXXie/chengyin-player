package dev.localaudio.player.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [TrackEntity::class, TrackEnrichment::class], version = 7, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "localaudio.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7).build().also { INSTANCE = it }
            }

        // v1.3.0：未核验专辑不得按标题/文件名/本地曲号推测排序；持久化“首次观察到的顺序”。
        // 旧库迁移按当前存储顺序（rowid=id）冻结为首次观察序列，不声称恢复真实历史扫描顺序。
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN addedOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TEMP TABLE migrated_order (pos INTEGER PRIMARY KEY, trackId INTEGER UNIQUE)")
                db.execSQL("INSERT INTO migrated_order(trackId) SELECT id FROM tracks ORDER BY id")
                db.execSQL("UPDATE tracks SET addedOrder = (SELECT pos FROM migrated_order WHERE trackId = tracks.id)")
                db.execSQL("DROP TABLE migrated_order")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE corrections ADD COLUMN albumArtist TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN hasEmbeddedArt INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS corrections (
                    trackId INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL,
                    artist TEXT NOT NULL, album TEXT NOT NULL, coverUrl TEXT NOT NULL,
                    coverFile TEXT NOT NULL, lyricsPlain TEXT NOT NULL, lyricsSynced TEXT NOT NULL,
                    lyricsSource TEXT NOT NULL, source TEXT NOT NULL, confidence INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL)""")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (column in listOf("location", "folder", "localLyrics")) {
                    db.execSQL("ALTER TABLE tracks ADD COLUMN $column TEXT NOT NULL DEFAULT ''")
                }
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN albumArtist TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tracks ADD COLUMN trackNumber INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN discNumber INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN year INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN genre TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tracks ADD COLUMN sampleRate INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN bitDepth INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN channels INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN bitrateKbps INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN codec TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tracks ADD COLUMN tagSource TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE tracks ADD COLUMN titleSource TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
