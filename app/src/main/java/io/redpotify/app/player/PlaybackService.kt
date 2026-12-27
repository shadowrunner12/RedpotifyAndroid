package io.redpotify.app.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.redpotify.app.MainActivity
import io.redpotify.app.R
import io.redpotify.app.RedpotifyApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.guava.future

/**
 * Media3 MediaLibraryService providing:
 * - Reliable background playback, lock-screen controls, Bluetooth & headset commands
 * - Monochrome Redpotify status bar notification icon
 * - Android Auto browsable music library (Recent, Liked Songs, Downloads)
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var mediaLibrarySession: MediaLibrarySession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val ROOT_ID = "redpotify_root"
        private const val NODE_RECENT = "redpotify_recent"
        private const val NODE_LIKED = "redpotify_liked"
        private const val NODE_DOWNLOADS = "redpotify_downloads"
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as RedpotifyApp
        val controller = app.container.playerController
        val repo = app.container.repository

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .build()
            .apply { setSmallIcon(R.drawable.ic_notification_redpotify) }
        setMediaNotificationProvider(notificationProvider)

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val callback = object : MediaLibrarySession.Callback {
            override fun onGetLibraryRoot(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                params: LibraryParams?
            ): ListenableFuture<LibraryResult<MediaItem>> {
                val root = MediaItem.Builder()
                    .setMediaId(ROOT_ID)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("Redpotify")
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .build()
                    )
                    .build()
                return Futures.immediateFuture(LibraryResult.ofItem(root, params))
            }

            override fun onGetChildren(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                parentId: String,
                page: Int,
                pageSize: Int,
                params: LibraryParams?
            ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = serviceScope.future {
                val items: List<MediaItem> = when (parentId) {
                    ROOT_ID -> listOf(
                        browsableNode(NODE_RECENT, "Recently Played"),
                        browsableNode(NODE_LIKED, "Liked Songs"),
                        browsableNode(NODE_DOWNLOADS, "Downloads")
                    )
                    NODE_RECENT -> {
                        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                        repo.db.playHistoryDao().getRecent(25).mapNotNull { row ->
                            runCatching {
                                json.decodeFromString<io.redpotify.app.domain.model.SpotifyTrack>(row.payloadJson)
                            }.getOrNull()
                        }.map { trackToMediaItem(it) }
                    }
                    NODE_LIKED -> {
                        repo.fetchLikedSongs(0, 30).getOrDefault(emptyList()).map { trackToMediaItem(it) }
                    }
                    NODE_DOWNLOADS -> {
                        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                        repo.db.downloadDao().listCompleted().map { dl ->
                            val artists = runCatching { json.decodeFromString<List<String>>(dl.artistsJson) }
                                .getOrDefault(emptyList())
                            MediaItem.Builder()
                                .setMediaId("track:${dl.spotifyId}")
                                .setMediaMetadata(
                                    MediaMetadata.Builder()
                                        .setTitle(dl.title)
                                        .setArtist(artists.joinToString(", "))
                                        .setAlbumTitle(dl.albumName)
                                        .apply { dl.coverUrl?.let { setArtworkUri(Uri.parse(it)) } }
                                        .setIsBrowsable(false)
                                        .setIsPlayable(true)
                                        .build()
                                )
                                .build()
                        }
                    }
                    else -> emptyList()
                }
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }

            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controllerInfo: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>
            ): ListenableFuture<MutableList<MediaItem>> {
                val firstId = mediaItems.firstOrNull()?.mediaId?.removePrefix("track:")
                if (!firstId.isNullOrBlank()) {
                    serviceScope.future {
                        val cached = repo.db.trackDao().getById(firstId)
                        if (cached != null) {
                            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                            val track = io.redpotify.app.domain.model.SpotifyTrack(
                                id = cached.spotifyId,
                                name = cached.name,
                                artists = runCatching { json.decodeFromString<List<String>>(cached.artistsJson) }.getOrDefault(emptyList()),
                                albumName = cached.albumName,
                                albumId = cached.albumId,
                                durationMs = cached.durationMs,
                                coverUrl = cached.coverUrl,
                                isrc = cached.isrc,
                                isLiked = cached.isLiked
                            )
                            kotlinx.coroutines.withContext(Dispatchers.Main) {
                                controller.playSingle(track)
                            }
                        }
                    }
                }
                return Futures.immediateFuture(mediaItems)
            }
        }

        mediaLibrarySession = MediaLibrarySession.Builder(this, controller.exoPlayer, callback)
            .setSessionActivity(sessionActivity)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaLibrarySession?.release()
        mediaLibrarySession = null
        super.onDestroy()
    }

    private fun browsableNode(id: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .build()
            )
            .build()

    private fun trackToMediaItem(t: io.redpotify.app.domain.model.SpotifyTrack): MediaItem =
        MediaItem.Builder()
            .setMediaId("track:${t.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.name)
                    .setArtist(t.artistDisplay)
                    .setAlbumTitle(t.albumName)
                    .apply { t.coverUrl?.let { setArtworkUri(Uri.parse(it)) } }
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build()
            )
            .build()
}
