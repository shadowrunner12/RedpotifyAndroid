package io.redpotify.app.data.export

import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ExportedPlaylist(
    val name: String,
    val description: String = "",
    val exportedAtIso: String = "",
    val tracks: List<SpotifyTrack>
)

/**
 * Pure Kotlin playlist export/import utility supporting JSON and standard M3U formats.
 */
object PlaylistTransferManager {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun exportToJson(name: String, description: String, tracks: List<SpotifyTrack>): String {
        val payload = ExportedPlaylist(
            name = name,
            description = description,
            exportedAtIso = java.time.Instant.now().toString(),
            tracks = tracks
        )
        return json.encodeToString(payload)
    }

    fun exportToM3u(name: String, tracks: List<SpotifyTrack>): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#PLAYLIST:$name")
        tracks.forEach { t ->
            val secs = (t.durationMs / 1000L).coerceAtLeast(0L)
            appendLine("#EXTINF:$secs,${t.artistDisplay} - ${t.name}")
            appendLine("https://open.spotify.com/track/${t.id}")
        }
    }

    fun importFromText(raw: String): Result<ExportedPlaylist> = runCatching {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Import content is empty" }
        if (trimmed.startsWith("{")) {
            return@runCatching json.decodeFromString<ExportedPlaylist>(trimmed)
        }
        // Parse M3U
        var playlistName = "Imported Playlist"
        val tracks = mutableListOf<SpotifyTrack>()
        var pendingTitle = ""
        var pendingArtist = ""
        var pendingDurationMs = 0L

        for (line in trimmed.lineSequence()) {
            val l = line.trim()
            when {
                l.startsWith("#PLAYLIST:", ignoreCase = true) -> {
                    playlistName = l.substringAfter(':').trim().ifBlank { playlistName }
                }
                l.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val rest = l.substringAfter(':')
                    val secs = rest.substringBefore(',').trim().toLongOrNull() ?: 0L
                    pendingDurationMs = secs.coerceAtLeast(0L) * 1000L
                    val label = rest.substringAfter(',', "").trim()
                    if (label.contains(" - ")) {
                        pendingArtist = label.substringBefore(" - ").trim()
                        pendingTitle = label.substringAfter(" - ").trim()
                    } else {
                        pendingTitle = label
                        pendingArtist = ""
                    }
                }
                l.isNotEmpty() && !l.startsWith("#") -> {
                    val id = Regex("""(?:track/|spotify:track:)([A-Za-z0-9]{22})""")
                        .find(l)?.groupValues?.getOrNull(1)
                    if (id != null) {
                        tracks.add(
                            SpotifyTrack(
                                id = id,
                                name = pendingTitle.ifBlank { id },
                                artists = if (pendingArtist.isNotBlank()) listOf(pendingArtist) else emptyList(),
                                durationMs = pendingDurationMs
                            )
                        )
                    }
                    pendingTitle = ""
                    pendingArtist = ""
                    pendingDurationMs = 0L
                }
            }
        }
        require(tracks.isNotEmpty()) { "No valid Spotify track links found in import data" }
        ExportedPlaylist(name = playlistName, tracks = tracks)
    }
}
