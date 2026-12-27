package io.redpotify.app.player

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.playbackDataStore: DataStore<Preferences> by preferencesDataStore(name = "redpotify_playback_state")

data class PersistedPlaybackState(
    val queue: QueueSnapshot,
    val positionMs: Long
)

class PlaybackStateStore(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }
    private val queueKey = stringPreferencesKey("queue_snapshot_json")
    private val posKey = longPreferencesKey("last_position_ms")

    suspend fun save(queue: QueueSnapshot, positionMs: Long) {
        context.playbackDataStore.edit { prefs ->
            prefs[queueKey] = json.encodeToString(queue)
            prefs[posKey] = positionMs.coerceAtLeast(0L)
        }
    }

    suspend fun load(): PersistedPlaybackState? {
        val prefs = context.playbackDataStore.data.first()
        val raw = prefs[queueKey] ?: return null
        val queue = runCatching { json.decodeFromString<QueueSnapshot>(raw) }.getOrNull() ?: return null
        if (queue.tracks.isEmpty()) return null
        return PersistedPlaybackState(queue = queue, positionMs = prefs[posKey] ?: 0L)
    }
}
