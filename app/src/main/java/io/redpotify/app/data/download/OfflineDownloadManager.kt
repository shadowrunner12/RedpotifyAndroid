package io.redpotify.app.data.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import io.redpotify.app.data.local.DownloadDao
import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class OfflineDownloadManager(
    context: Context,
    private val downloadDao: DownloadDao
) {
    private val appContext = context.applicationContext
    private val workManager = WorkManager.getInstance(appContext)
    private val json = Json { ignoreUnknownKeys = true }

    fun enqueue(track: SpotifyTrack) {
        val input = Data.Builder()
            .putString(DownloadWorker.KEY_TRACK_JSON, json.encodeToString(track))
            .build()
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInputData(input)
            .build()
        workManager.enqueueUniqueWork("dl_${track.id}", ExistingWorkPolicy.REPLACE, req)
    }

    suspend fun delete(spotifyId: String) = withContext(Dispatchers.IO) {
        workManager.cancelUniqueWork("dl_$spotifyId")
        downloadDao.getById(spotifyId)?.filePath?.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { File(path).delete() }
        }
        downloadDao.deleteById(spotifyId)
    }
}
