package io.redpotify.app.data.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import io.redpotify.app.R
import io.redpotify.app.RedpotifyApp
import io.redpotify.app.data.local.OfflineDownloadEntity
import io.redpotify.app.data.youtube.TrackMatcher
import io.redpotify.app.data.youtube.YouTubePlaybackHttp
import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        const val KEY_TRACK_JSON = "track_json"
        private const val CHANNEL_ID = "redpotify_downloads"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val rawTrack = inputData.getString(KEY_TRACK_JSON) ?: return@withContext Result.failure()
        val track = runCatching { json.decodeFromString<SpotifyTrack>(rawTrack) }.getOrNull()
            ?: return@withContext Result.failure()

        val app = applicationContext as RedpotifyApp
        val repo = app.container.repository
        val extractor = app.container.audioExtractor
        val settings = app.container.settingsRepository.getSettings()
        val dao = repo.db.downloadDao()

        val notifId = track.id.hashCode()
        createChannelIfNeeded()
        setForeground(createForegroundInfo(notifId, track.name, 0))

        dao.upsert(
            OfflineDownloadEntity(
                spotifyId = track.id,
                title = track.name,
                artistsJson = json.encodeToString(track.artists),
                albumName = track.albumName,
                durationMs = track.durationMs,
                coverUrl = track.coverUrl,
                filePath = "",
                quality = settings.wifiQuality.name,
                status = "DOWNLOADING",
                progressPercent = 0,
                sizeBytes = 0L,
                downloadedAtMs = System.currentTimeMillis()
            )
        )

        val savedMatch = repo.getTrackMatch(track.id)
        val videoId = savedMatch?.videoId?.takeIf { TrackMatcher.isValidYouTubeVideoId(it) }
            ?: TrackMatcher.pickBestCandidate(track, extractor.searchCandidates(track))?.also {
                repo.saveTrackMatch(track.id, it, isManual = false)
            }?.videoId

        if (videoId == null) {
            dao.updateProgress(track.id, "FAILED", 0, "", 0L)
            return@withContext Result.failure()
        }

        val resolved = extractor.resolveAudioStreams(videoId, forceRefresh = true).getOrNull()
        val stream = resolved?.pickForQuality(settings.wifiQuality)
        if (stream == null || stream.url.isBlank()) {
            dao.updateProgress(track.id, "FAILED", 0, "", 0L)
            return@withContext Result.failure()
        }

        val dir = applicationContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: applicationContext.filesDir
        dir.mkdirs()
        val ext = if (stream.mimeType.contains("webm", ignoreCase = true) || stream.mimeType.contains("opus", ignoreCase = true)) "webm" else "m4a"
        val outFile = File(dir, "redpotify_${track.id}.$ext")

        return@withContext runCatching {
            stream.userAgent?.let { YouTubePlaybackHttp.registerStreamUserAgent(stream.url, it) }
            val dlClient = YouTubePlaybackHttp.buildClient(
                app.container.networkFactory.audioClient(),
                rangeParameterEnabled = false,
                rnParameterEnabled = true
            )
            val req = Request.Builder().url(stream.url).build()
            dlClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body ?: error("Empty response body")
                val total = body.contentLength()
                var downloaded = 0L
                var lastPct = -1

                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct && (pct - lastPct >= 5 || pct == 100)) {
                                    lastPct = pct
                                    dao.updateProgress(track.id, "DOWNLOADING", pct, outFile.absolutePath, downloaded)
                                    setForeground(createForegroundInfo(notifId, track.name, pct))
                                }
                            }
                        }
                    }
                }
            }

            dao.upsert(
                OfflineDownloadEntity(
                    spotifyId = track.id,
                    title = track.name,
                    artistsJson = json.encodeToString(track.artists),
                    albumName = track.albumName,
                    durationMs = track.durationMs,
                    coverUrl = track.coverUrl,
                    filePath = outFile.absolutePath,
                    quality = "${stream.bitrateKbps} kbps",
                    status = "COMPLETED",
                    progressPercent = 100,
                    sizeBytes = outFile.length(),
                    downloadedAtMs = System.currentTimeMillis()
                )
            )
            Result.success()
        }.getOrElse {
            outFile.delete()
            dao.updateProgress(track.id, "FAILED", 0, "", 0L)
            Result.failure()
        }
    }

    private fun createChannelIfNeeded() {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            applicationContext.getString(R.string.downloads_title),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    private fun createForegroundInfo(notifId: Int, title: String, progress: Int): ForegroundInfo {
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_redpotify)
            .setContentTitle(title)
            .setContentText("$progress%")
            .setProgress(100, progress, progress == 0)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notif)
        }
    }
}
