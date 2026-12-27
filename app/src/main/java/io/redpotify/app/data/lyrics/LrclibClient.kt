package io.redpotify.app.data.lyrics

import io.redpotify.app.domain.model.LyricLine
import io.redpotify.app.domain.model.LyricsData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
private data class LrcLibResp(
    val syncedLyrics: String? = null,
    val plainLyrics: String? = null
)

/**
 * Port of Redpotify's LRCLIB synced/plain lyrics client using the unified OkHttp client.
 */
class LrclibClient(
    private val clientProvider: () -> OkHttpClient,
    private val baseUrl: String = "https://lrclib.net"
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetchLyrics(
        trackName: String,
        artistName: String,
        albumName: String,
        durationMs: Long
    ): LyricsData? = withContext(Dispatchers.IO) {
        val client = clientProvider()
        val durationSecs = (durationMs / 1000L).coerceAtLeast(0L)

        // 1. Exact lookup via /api/get
        val getUrl = "$baseUrl/api/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", trackName)
            .addQueryParameter("artist_name", artistName)
            .addQueryParameter("album_name", albumName)
            .addQueryParameter("duration", durationSecs.toString())
            .build()
        runCatching {
            val req = Request.Builder().url(getUrl).header("User-Agent", "Redpotify-Android").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val parsed = json.decodeFromString<LrcLibResp>(resp.body?.string().orEmpty())
                buildLyricsData(trackName, artistName, parsed)
            }
        }.getOrNull()?.let { return@withContext it }

        // 2. Fallback via /api/search
        val searchUrl = "$baseUrl/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", "$artistName $trackName".trim())
            .build()
        runCatching {
            val req = Request.Builder().url(searchUrl).header("User-Agent", "Redpotify-Android").build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val items = json.decodeFromString<List<LrcLibResp>>(resp.body?.string().orEmpty())
                items.firstNotNullOfOrNull { buildLyricsData(trackName, artistName, it) }
            }
        }.getOrNull()
    }

    private fun buildLyricsData(trackName: String, artistName: String, resp: LrcLibResp): LyricsData? {
        if (!resp.syncedLyrics.isNullOrBlank()) {
            val parsedLines = parseLrc(resp.syncedLyrics)
            if (parsedLines.isNotEmpty()) {
                return LyricsData(
                    trackName = trackName,
                    artistName = artistName,
                    synced = true,
                    lines = parsedLines,
                    plainLyrics = resp.plainLyrics,
                    source = "LRCLIB"
                )
            }
        }
        return resp.plainLyrics?.takeIf { it.isNotBlank() }?.let { plain ->
            LyricsData(
                trackName = trackName,
                artistName = artistName,
                synced = false,
                lines = emptyList(),
                plainLyrics = plain,
                source = "LRCLIB"
            )
        }
    }

    companion object {
        fun parseLrc(raw: String): List<LyricLine> {
            val lines = mutableListOf<LyricLine>()
            for (line in raw.lineSequence()) {
                val trimmed = line.trim()
                if (!trimmed.startsWith('[')) continue
                val closeIdx = trimmed.indexOf(']')
                if (closeIdx <= 1) continue
                val tag = trimmed.substring(1, closeIdx)
                val text = trimmed.substring(closeIdx + 1).trim()
                val timeMs = parseTimestamp(tag) ?: continue
                lines.add(LyricLine(timeMs = timeMs, text = text))
            }
            return lines.sortedBy { it.timeMs }
        }

        private fun parseTimestamp(tag: String): Long? {
            val parts = tag.split(':', limit = 2)
            if (parts.size != 2) return null
            val mins = parts[0].trim().toLongOrNull() ?: return null
            val secParts = parts[1].split('.', limit = 2)
            val secs = secParts[0].trim().toLongOrNull() ?: return null
            val frac = secParts.getOrNull(1)?.trim().orEmpty()
            val ms = when (frac.length) {
                0 -> 0L
                1 -> (frac.toLongOrNull() ?: return null) * 100L
                2 -> (frac.toLongOrNull() ?: return null) * 10L
                else -> frac.take(3).toLongOrNull() ?: return null
            }
            return mins * 60_000L + secs * 1_000L + ms
        }

        fun findActiveLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
            if (lines.isEmpty()) return -1
            var active = -1
            for (i in lines.indices) {
                if (lines[i].timeMs <= positionMs) active = i else break
            }
            return active
        }
    }
}
