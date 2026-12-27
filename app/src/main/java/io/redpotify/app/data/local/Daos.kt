package io.redpotify.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class ArtistStatRow(
    val primaryArtist: String,
    val totalPlays: Int,
    val totalMs: Long
)

@Dao
interface TrackDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tracks: List<CachedTrackEntity>)

    @Query("SELECT * FROM cached_tracks WHERE spotifyId = :id LIMIT 1")
    suspend fun getById(id: String): CachedTrackEntity?

    @Query("SELECT * FROM cached_tracks WHERE isLiked = 1 ORDER BY updatedAtMs DESC")
    fun observeLiked(): Flow<List<CachedTrackEntity>>

    @Query("UPDATE cached_tracks SET isLiked = :liked, updatedAtMs = :now WHERE spotifyId = :id")
    suspend fun setLiked(id: String, liked: Boolean, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM cached_tracks")
    suspend fun clearAll()
}

@Dao
interface TrackMatchDao {
    @Query("SELECT * FROM track_source_matches WHERE spotifyId = :spotifyId LIMIT 1")
    suspend fun getMatch(spotifyId: String): TrackMatchEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(match: TrackMatchEntity)

    @Query("DELETE FROM track_source_matches WHERE spotifyId = :spotifyId AND isManualOverride = 0")
    suspend fun deleteAutoMatch(spotifyId: String)

    @Query("DELETE FROM track_source_matches WHERE isManualOverride = 0")
    suspend fun clearAutoMatches()
}

@Dao
interface LyricsDao {
    @Query("SELECT * FROM cached_lyrics WHERE spotifyId = :spotifyId LIMIT 1")
    suspend fun get(spotifyId: String): CachedLyricsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedLyricsEntity)

    @Query("DELETE FROM cached_lyrics")
    suspend fun clearAll()
}

@Dao
interface HomeCacheDao {
    @Query("SELECT * FROM cached_home WHERE id = 1 LIMIT 1")
    suspend fun get(): CachedHomeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedHomeEntity)

    @Query("DELETE FROM cached_home")
    suspend fun clear()
}

@Dao
interface PlaylistCacheDao {
    @Query("SELECT * FROM cached_playlists ORDER BY sortOrder ASC")
    suspend fun getAll(): List<CachedPlaylistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(playlists: List<CachedPlaylistEntity>)

    @Query("DELETE FROM cached_playlists")
    suspend fun clearAll()

    @Transaction
    suspend fun replaceAll(playlists: List<CachedPlaylistEntity>) {
        clearAll()
        if (playlists.isNotEmpty()) upsertAll(playlists)
    }
}

@Dao
interface TrackCollectionCacheDao {
    @Query("SELECT * FROM cached_track_collections WHERE collectionKey = :key LIMIT 1")
    suspend fun get(key: String): CachedTrackCollectionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedTrackCollectionEntity)

    @Query("DELETE FROM cached_track_collections WHERE collectionKey = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM cached_track_collections")
    suspend fun clearAll()
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM offline_downloads ORDER BY downloadedAtMs DESC")
    fun observeAll(): Flow<List<OfflineDownloadEntity>>

    @Query("SELECT * FROM offline_downloads WHERE spotifyId = :id LIMIT 1")
    suspend fun getById(id: String): OfflineDownloadEntity?

    @Query("SELECT * FROM offline_downloads WHERE status = 'COMPLETED' ORDER BY downloadedAtMs DESC")
    suspend fun listCompleted(): List<OfflineDownloadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: OfflineDownloadEntity)

    @Query(
        "UPDATE offline_downloads SET status = :status, progressPercent = :progress, filePath = :filePath, sizeBytes = :sizeBytes WHERE spotifyId = :id"
    )
    suspend fun updateProgress(
        id: String,
        status: String,
        progress: Int,
        filePath: String,
        sizeBytes: Long
    )

    @Query("DELETE FROM offline_downloads WHERE spotifyId = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface PlayHistoryDao {
    @Query("SELECT * FROM play_history ORDER BY playedAtMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<PlayHistoryEntity>>

    @Query("SELECT * FROM play_history ORDER BY playedAtMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 50): List<PlayHistoryEntity>

    @Query("SELECT * FROM play_history WHERE spotifyId = :id LIMIT 1")
    suspend fun getById(id: String): PlayHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PlayHistoryEntity)

    @Query("SELECT SUM(playCount) FROM play_history")
    suspend fun totalPlays(): Int?

    @Query("SELECT SUM(totalListenMs) FROM play_history")
    suspend fun totalListenMs(): Long?

    @Query(
        """
        SELECT primaryArtist, SUM(playCount) AS totalPlays, SUM(totalListenMs) AS totalMs
        FROM play_history
        WHERE primaryArtist != ''
        GROUP BY primaryArtist
        ORDER BY totalPlays DESC, totalMs DESC
        LIMIT :limit
        """
    )
    suspend fun topArtists(limit: Int = 15): List<ArtistStatRow>

    @Query("SELECT * FROM play_history ORDER BY playCount DESC, playedAtMs DESC LIMIT :limit")
    suspend fun topTracks(limit: Int = 20): List<PlayHistoryEntity>

    @Query("DELETE FROM play_history")
    suspend fun clearAll()
}
