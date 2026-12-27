package io.redpotify.app.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "cached_tracks")
data class CachedTrackEntity(
    @PrimaryKey val spotifyId: String,
    val name: String,
    val artistsJson: String,
    val albumName: String,
    val albumId: String?,
    val durationMs: Long,
    val coverUrl: String?,
    val isrc: String?,
    val isLiked: Boolean,
    val updatedAtMs: Long
)

@Entity(
    tableName = "track_source_matches",
    indices = [Index(value = ["isManualOverride"], name = "index_track_source_matches_isManualOverride")]
)
data class TrackMatchEntity(
    @PrimaryKey val spotifyId: String,
    val provider: String,
    val videoId: String,
    val title: String,
    val uploader: String,
    val durationSecs: Long,
    val isManualOverride: Boolean,
    val updatedAtMs: Long
)

@Entity(tableName = "cached_lyrics")
data class CachedLyricsEntity(
    @PrimaryKey val spotifyId: String,
    val payloadJson: String,
    val updatedAtMs: Long
)

@Entity(tableName = "cached_home")
data class CachedHomeEntity(
    @PrimaryKey val id: Int = 1,
    val payloadJson: String,
    val updatedAtMs: Long
)

@Entity(tableName = "offline_downloads")
data class OfflineDownloadEntity(
    @PrimaryKey val spotifyId: String,
    val title: String,
    val artistsJson: String,
    val albumName: String,
    val durationMs: Long,
    val coverUrl: String?,
    val filePath: String,
    val quality: String,
    val status: String, // QUEUED, DOWNLOADING, COMPLETED, FAILED
    val progressPercent: Int,
    val sizeBytes: Long,
    val downloadedAtMs: Long
)

@Entity(
    tableName = "play_history",
    indices = [Index(value = ["playedAtMs"], name = "index_play_history_playedAtMs")]
)
data class PlayHistoryEntity(
    @PrimaryKey val spotifyId: String,
    val payloadJson: String,
    val primaryArtist: String,
    val playedAtMs: Long,
    val playCount: Int,
    val totalListenMs: Long
)

@Entity(tableName = "cached_playlists")
data class CachedPlaylistEntity(
    @PrimaryKey val playlistId: String,
    val name: String,
    val description: String,
    val owner: String,
    val ownerId: String?,
    val trackCount: Int,
    val coverUrl: String?,
    val isOwnedByMe: Boolean,
    val sortOrder: Int,
    val updatedAtMs: Long
)

@Entity(tableName = "cached_track_collections")
data class CachedTrackCollectionEntity(
    @PrimaryKey val collectionKey: String,
    val payloadJson: String,
    val updatedAtMs: Long
)
