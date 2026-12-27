package io.redpotify.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        CachedTrackEntity::class,
        TrackMatchEntity::class,
        CachedLyricsEntity::class,
        CachedHomeEntity::class,
        OfflineDownloadEntity::class,
        PlayHistoryEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class RedpotifyDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun trackMatchDao(): TrackMatchDao
    abstract fun lyricsDao(): LyricsDao
    abstract fun homeCacheDao(): HomeCacheDao
    abstract fun downloadDao(): DownloadDao
    abstract fun playHistoryDao(): PlayHistoryDao

    companion object {
        const val DB_NAME = "redpotify.db"

        /**
         * Explicit non-destructive migration v1 -> v2 ensuring user history, manual overrides,
         * and offline downloads survive database upgrades cleanly.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_history_playedAtMs` ON `play_history` (`playedAtMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_source_matches_isManualOverride` ON `track_source_matches` (`isManualOverride`)")
            }
        }

        fun create(context: Context): RedpotifyDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                RedpotifyDatabase::class.java,
                DB_NAME
            )
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
