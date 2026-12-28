package io.redpotify.app.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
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
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/**
 * Media3 MediaLibraryService providing:
 * - Persistent system media notification bar with artwork, seekbar, Play/Pause, Next, Previous
 * - Reliable background playback, lock-screen controls, Bluetooth & headset commands
 * - Monochrome Redpotify status bar notification icon
 * - Android Auto browsable music library (Recent, Liked Songs, Downloads)
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var mediaLibrarySession: MediaLibrarySession? = null
    private val serviceExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        PlaybackDiagnosticsLog.logError("SVC_SCOPE_ERR", throwable)
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + serviceExceptionHandler)

    companion object {
        private const val ROOT_ID = "redpotify_root"
        private const val NODE_RECENT = "redpotify_recent"
        private const val NODE_LIKED = "redpotify_liked"
        private const val NODE_DOWNLOADS = "redpotify_downloads"
        const val CHANNEL_ID = "redpotify_playback_channel"
    }

    override fun onCreate() {
        super.onCreate()
        PlaybackDiagnosticsLog.log("SVC", "onCreate start")
        val app = runCatching { application as? RedpotifyApp }.getOrNull()
        if (app == null) {
            PlaybackDiagnosticsLog.log("SVC_ERR", "Application is not RedpotifyApp")
            return
        }
        val controller = runCatching { app.container.playerController }.getOrElse { t ->
            PlaybackDiagnosticsLog.logError("SVC_ERR", t)
            return
        }
        val repo = app.container.repository

        runCatching {
            val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL_ID)
                .setChannelName(R.string.playback_channel_name)
                .build()
                .apply { setSmallIcon(R.drawable.ic_notification_redpotify) }
            setMediaNotificationProvider(notificationProvider)
        }.onFailure {
            PlaybackDiagnosticsLog.logError("SVC_NOTIF_ERR", it)
        }

        val sessionActivity = runCatching {
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }.onFailure {
            PlaybackDiagnosticsLog.logError("SVC_PI_ERR", it)
        }.getOrNull()

        // Wrap ExoPlayer so Notification / Lock Screen / Bluetooth Next & Previous buttons
        // route directly to Redpotify's QueueManager (since ExoPlayer loads 1 resolved stream at a time).
        val queueAwarePlayer = object : ForwardingPlayer(controller.exoPlayer) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(COMMAND_SEEK_TO_NEXT)
                    .add(COMMAND_SEEK_TO_PREVIOUS)
                    .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    COMMAND_SEEK_TO_NEXT,
                    COMMAND_SEEK_TO_PREVIOUS,
                    COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> true
                    else -> super.isCommandAvailable(command)
                }
            }

            override fun hasNextMediaItem(): Boolean = true
            override fun hasPreviousMediaItem(): Boolean = true

            override fun seekToNext() {
                runCatching { controller.skipNext() }
                    .onFailure { PlaybackDiagnosticsLog.logError("SVC_CMD_ERR", it) }
            }

            override fun seekToNextMediaItem() {
                runCatching { controller.skipNext() }
                    .onFailure { PlaybackDiagnosticsLog.logError("SVC_CMD_ERR", it) }
            }

            override fun seekToPrevious() {
                runCatching { controller.skipPrevious() }
                    .onFailure { PlaybackDiagnosticsLog.logError("SVC_CMD_ERR", it) }
            }

            override fun seekToPreviousMediaItem() {
                runCatching { controller.skipPrevious() }
                    .onFailure { PlaybackDiagnosticsLog.logError("SVC_CMD_ERR", it) }
            }
        }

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
                val items: List<MediaItem> = try {
                    when (parentId) {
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
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    PlaybackDiagnosticsLog.logError("SVC_BROWSE_ERR", t)
                    emptyList()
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
                    serviceScope.launch {
                        try {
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
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            PlaybackDiagnosticsLog.logError("SVC_ADD_ERR", t)
                        }
                    }
                }
                return Futures.immediateFuture(mediaItems)
            }
        }

        runCatching {
            val builder = MediaLibrarySession.Builder(this, queueAwarePlayer, callback)
            if (sessionActivity != null) {
                builder.setSessionActivity(sessionActivity)
            }
            val session = builder.build()
            mediaLibrarySession = session
            addSession(session)
            PlaybackDiagnosticsLog.log("SVC", "MediaLibrarySession ready")
        }.onFailure {
            PlaybackDiagnosticsLog.logError("SVC_SESSION_ERR", it)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching {
            val player = mediaLibrarySession?.player
            if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
                stopSelf()
            }
        }.onFailure {
            PlaybackDiagnosticsLog.logError("SVC_TASK_ERR", it)
        }
    }

    override fun onDestroy() {
        PlaybackDiagnosticsLog.log("SVC", "onDestroy")
        runCatching { mediaLibrarySession?.release() }
            .onFailure { PlaybackDiagnosticsLog.logError("SVC_DESTROY_ERR", it) }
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
