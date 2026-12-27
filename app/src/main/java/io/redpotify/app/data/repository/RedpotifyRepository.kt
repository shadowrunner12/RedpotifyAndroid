package io.redpotify.app.data.repository

import io.redpotify.app.core.security.EncryptedSessionStore
import io.redpotify.app.data.local.ArtistStatRow
import io.redpotify.app.data.local.CachedHomeEntity
import io.redpotify.app.data.local.CachedLyricsEntity
import io.redpotify.app.data.local.CachedTrackEntity
import io.redpotify.app.data.local.OfflineDownloadEntity
import io.redpotify.app.data.local.PlayHistoryEntity
import io.redpotify.app.data.local.RedpotifyDatabase
import io.redpotify.app.data.local.TrackMatchEntity
import io.redpotify.app.data.preferences.SettingsRepository
import io.redpotify.app.data.spotify.ArtistOverview
import io.redpotify.app.data.spotify.HomeBlendInput
import io.redpotify.app.data.spotify.SearchCatalogResults
import io.redpotify.app.data.spotify.SpotifyApiClient
import io.redpotify.app.data.spotify.SpotifyAuthClient
import io.redpotify.app.domain.model.AudioCandidate
import io.redpotify.app.domain.model.HomeSection
import io.redpotify.app.domain.model.LyricsData
import io.redpotify.app.domain.model.SpotifyPlaylist
import io.redpotify.app.domain.model.SpotifySession
import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class ListeningStatsSummary(
    val totalPlays: Int,
    val totalListenMinutes: Long,
    val topArtists: List<ArtistStatRow>,
    val topTracks: List<Pair<SpotifyTrack, Int>>
)

class RedpotifyRepository(
    val sessionStore: EncryptedSessionStore,
    val authClient: SpotifyAuthClient,
    val apiClient: SpotifyApiClient,
    val db: RedpotifyDatabase,
    private val settingsRepository: SettingsRepository
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val tokenRefreshMutex = Mutex()

    val sessionFlow: StateFlow<SpotifySession?> = sessionStore.session

    val downloadsFlow: Flow<List<OfflineDownloadEntity>> = db.downloadDao().observeAll()

    val recentHistoryFlow: Flow<List<SpotifyTrack>> = db.playHistoryDao().observeRecent(40).map { rows ->
        rows.mapNotNull { runCatching { json.decodeFromString<SpotifyTrack>(it.payloadJson) }.getOrNull() }
    }

    val likedTracksFlow: Flow<List<SpotifyTrack>> = db.trackDao().observeLiked().map { rows ->
        rows.map { it.toDomain() }
    }

    suspend fun signInWithSpDc(rawSpDc: String): Result<SpotifySession> {
        val settings = settingsRepository.getSettings()
        val res = authClient.exchangeSpDcForToken(
            rawSpDc = rawSpDc,
            manualTotpSecret = settings.customTotpSecret,
            manualTotpVersion = settings.customTotpVersion
        )
        val initial = res.getOrElse { return Result.failure(it) }
        val profile = apiClient.fetchProfile(initial.accessToken).getOrNull()
        val enriched = initial.copy(
            userId = profile?.userId,
            displayName = profile?.displayName,
            avatarUrl = profile?.avatarUrl
        )
        sessionStore.saveSession(enriched)
        return Result.success(enriched)
    }

    suspend fun signOut() {
        sessionStore.signOutAndWipe()
        db.homeCacheDao().clear()
    }

    suspend fun requireValidSession(): Result<SpotifySession> = tokenRefreshMutex.withLock {
        val current = sessionStore.session.value
            ?: return@withLock Result.failure(IllegalStateException("Not signed in to Spotify."))
        if (!SpotifyAuthClient.isTokenExpired(current)) {
            return@withLock Result.success(current)
        }
        val settings = settingsRepository.getSettings()
        val refreshed = authClient.exchangeSpDcForToken(
            rawSpDc = current.spDc,
            manualTotpSecret = settings.customTotpSecret,
            manualTotpVersion = settings.customTotpVersion
        ).getOrElse { return@withLock Result.failure(it) }
        val merged = refreshed.copy(
            userId = current.userId,
            displayName = current.displayName,
            avatarUrl = current.avatarUrl
        )
        sessionStore.saveSession(merged)
        Result.success(merged)
    }

    suspend fun loadCachedHome(): List<HomeSection> = withContext(Dispatchers.IO) {
        val row = db.homeCacheDao().get() ?: return@withContext emptyList()
        runCatching { json.decodeFromString<List<HomeSection>>(row.payloadJson) }.getOrDefault(emptyList())
    }

    suspend fun refreshHomeFeed(rotationSeed: Int = 0): Result<List<HomeSection>> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        val localRecent = withContext(Dispatchers.IO) {
            db.playHistoryDao().getRecent(20).mapNotNull {
                runCatching { json.decodeFromString<SpotifyTrack>(it.payloadJson) }.getOrNull()
            }
        }
        val localTopArtists = withContext(Dispatchers.IO) {
            db.playHistoryDao().topArtists(12).map { it.primaryArtist }
        }
        val sections = apiClient.fetchHomeFeed(
            token = session.accessToken,
            blend = HomeBlendInput(
                displayName = session.displayName,
                localRecentTracks = localRecent,
                localTopArtists = localTopArtists,
                rotationSeed = rotationSeed
            )
        ).getOrElse { return Result.failure(it) }

        if (sections.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                db.homeCacheDao().upsert(
                    CachedHomeEntity(
                        id = 1,
                        payloadJson = json.encodeToString(sections),
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
        }
        return Result.success(sections)
    }

    suspend fun fetchUserPlaylists(): Result<List<SpotifyPlaylist>> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        return apiClient.fetchUserPlaylists(session.accessToken, session.userId)
    }

    suspend fun fetchLikedSongs(offset: Int = 0, limit: Int = 50): Result<List<SpotifyTrack>> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        return apiClient.fetchLikedSongs(session.accessToken, offset, limit).onSuccess { tracks ->
            cacheTracks(tracks)
        }
    }

    suspend fun fetchPlaylistTracks(playlistId: String): Result<List<SpotifyTrack>> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        return apiClient.fetchPlaylistTracks(session.accessToken, playlistId).onSuccess { tracks ->
            cacheTracks(tracks)
        }
    }

    suspend fun fetchAlbumTracks(
        albumId: String,
        albumTitle: String = "",
        artistHint: String = "",
        coverUrl: String? = null
    ): Result<List<SpotifyTrack>> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        return apiClient.fetchAlbumTracks(session.accessToken, albumId, albumTitle, artistHint, coverUrl)
            .onSuccess { cacheTracks(it) }
    }

    suspend fun fetchArtistOverview(artistId: String, artistNameHint: String = ""): Result<ArtistOverview> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        return apiClient.fetchArtistOverview(session.accessToken, artistId, artistNameHint)
            .onSuccess { cacheTracks(it.topTracks) }
    }

    suspend fun search(query: String): Result<SearchCatalogResults> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        return apiClient.searchCatalog(session.accessToken, query).onSuccess { cacheTracks(it.tracks) }
    }

    // ---------- Synced Spotify Writes ----------

    suspend fun toggleLikeTrack(track: SpotifyTrack, like: Boolean): Result<Unit> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        val res = apiClient.toggleLikeTrack(session.accessToken, track.id, like)
        if (res.isSuccess) {
            withContext(Dispatchers.IO) {
                val existing = db.trackDao().getById(track.id)
                if (existing != null) {
                    db.trackDao().setLiked(track.id, like)
                } else {
                    db.trackDao().upsertAll(listOf(track.copy(isLiked = like).toEntity()))
                }
            }
        }
        return res
    }

    suspend fun createPlaylist(name: String, description: String = "", isPublic: Boolean = false): Result<SpotifyPlaylist> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        val userId = session.userId ?: apiClient.fetchProfile(session.accessToken).getOrNull()?.userId
            ?: return Result.failure(IllegalStateException("Could not determine Spotify user ID."))
        return apiClient.createPlaylist(session.accessToken, userId, name, description, isPublic)
    }

    suspend fun addTrackToPlaylist(playlistId: String, trackId: String): Result<Unit> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        return apiClient.addTracksToPlaylist(session.accessToken, playlistId, listOf(trackId))
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): Result<Unit> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        return apiClient.removeTrackFromPlaylist(session.accessToken, playlistId, trackId)
    }

    suspend fun reorderPlaylistTrack(playlistId: String, fromIndex: Int, toIndex: Int): Result<Unit> {
        val session = requireValidSession().getOrElse { return Result.failure(it) }
        val insertBefore = if (toIndex > fromIndex) toIndex + 1 else toIndex
        return apiClient.reorderPlaylistTrack(session.accessToken, playlistId, fromIndex, insertBefore)
    }

    // ---------- Local Cache, Track Matches, Lyrics, History & Stats ----------

    suspend fun cacheTracks(tracks: List<SpotifyTrack>) = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext
        db.trackDao().upsertAll(tracks.map { it.toEntity() })
    }

    suspend fun getTrackMatch(spotifyId: String): TrackMatchEntity? = withContext(Dispatchers.IO) {
        db.trackMatchDao().getMatch(spotifyId)
    }

    suspend fun saveTrackMatch(spotifyId: String, candidate: AudioCandidate, isManual: Boolean) =
        withContext(Dispatchers.IO) {
            db.trackMatchDao().upsert(
                TrackMatchEntity(
                    spotifyId = spotifyId,
                    provider = candidate.provider,
                    videoId = candidate.videoId,
                    title = candidate.title,
                    uploader = candidate.uploader,
                    durationSecs = candidate.durationSecs,
                    isManualOverride = isManual,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }

    suspend fun deleteAutoTrackMatch(spotifyId: String) = withContext(Dispatchers.IO) {
        db.trackMatchDao().deleteAutoMatch(spotifyId)
    }

    suspend fun getCachedLyrics(spotifyId: String): LyricsData? = withContext(Dispatchers.IO) {
        val row = db.lyricsDao().get(spotifyId) ?: return@withContext null
        runCatching { json.decodeFromString<LyricsData>(row.payloadJson) }.getOrNull()
    }

    suspend fun saveCachedLyrics(spotifyId: String, data: LyricsData) = withContext(Dispatchers.IO) {
        db.lyricsDao().upsert(
            CachedLyricsEntity(
                spotifyId = spotifyId,
                payloadJson = json.encodeToString(data),
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun recordPlay(track: SpotifyTrack, listenMs: Long = track.durationMs) = withContext(Dispatchers.IO) {
        val existing = db.playHistoryDao().getById(track.id)
        val now = System.currentTimeMillis()
        val entity = PlayHistoryEntity(
            spotifyId = track.id,
            payloadJson = json.encodeToString(track),
            primaryArtist = track.artists.firstOrNull().orEmpty(),
            playedAtMs = now,
            playCount = (existing?.playCount ?: 0) + 1,
            totalListenMs = (existing?.totalListenMs ?: 0L) + listenMs.coerceAtLeast(0L)
        )
        db.playHistoryDao().upsert(entity)
    }

    suspend fun getListeningStats(): ListeningStatsSummary = withContext(Dispatchers.IO) {
        val plays = db.playHistoryDao().totalPlays() ?: 0
        val totalMs = db.playHistoryDao().totalListenMs() ?: 0L
        val topArtists = db.playHistoryDao().topArtists(10)
        val topTracks = db.playHistoryDao().topTracks(15).mapNotNull { row ->
            runCatching { json.decodeFromString<SpotifyTrack>(row.payloadJson) }.getOrNull()?.let { it to row.playCount }
        }
        ListeningStatsSummary(
            totalPlays = plays,
            totalListenMinutes = totalMs / 60_000L,
            topArtists = topArtists,
            topTracks = topTracks
        )
    }

    suspend fun clearMetadataCache() = withContext(Dispatchers.IO) {
        db.trackDao().clearAll()
        db.lyricsDao().clearAll()
        db.trackMatchDao().clearAutoMatches()
        db.homeCacheDao().clear()
    }

    private fun SpotifyTrack.toEntity() = CachedTrackEntity(
        spotifyId = id,
        name = name,
        artistsJson = json.encodeToString(artists),
        albumName = albumName,
        albumId = albumId,
        durationMs = durationMs,
        coverUrl = coverUrl,
        isrc = isrc,
        isLiked = isLiked,
        updatedAtMs = System.currentTimeMillis()
    )

    private fun CachedTrackEntity.toDomain() = SpotifyTrack(
        id = spotifyId,
        name = name,
        artists = runCatching { json.decodeFromString<List<String>>(artistsJson) }.getOrDefault(emptyList()),
        albumName = albumName,
        albumId = albumId,
        durationMs = durationMs,
        coverUrl = coverUrl,
        isrc = isrc,
        isLiked = isLiked
    )
}
