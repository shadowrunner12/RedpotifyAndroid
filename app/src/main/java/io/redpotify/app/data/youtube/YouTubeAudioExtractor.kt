package io.redpotify.app.data.youtube

import io.redpotify.app.domain.model.AudioCandidate
import io.redpotify.app.domain.model.AudioQuality
import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class ResolvedAudioStreams(
    val videoId: String,
    val title: String,
    val uploader: String,
    val durationSecs: Long,
    val audioStreams: List<AudioStreamOption>,
    val hlsUrl: String? = null,
    val extractedAtMs: Long = System.currentTimeMillis()
) {
    fun pickForQuality(quality: AudioQuality): AudioStreamOption? {
        if (audioStreams.isEmpty()) return null
        val preferred = audioStreams.filter { it.isOriginal }.ifEmpty { audioStreams }
        val target = quality.targetBitrateKbps
        // Prefer closest bitrate <= target, or lowest available above target if all exceed target
        return preferred
            .filter { it.bitrateKbps in 1..target }
            .maxByOrNull { it.bitrateKbps }
            ?: preferred.minByOrNull { kotlin.math.abs(it.bitrateKbps - target) }
            ?: preferred.maxByOrNull { it.bitrateKbps }
    }
}

/**
 * Resolves Spotify tracks to YouTube / YouTube Music candidates and extracts playable audio streams
 * via NewPipeExtractor (zero yt-dlp binary on device).
 */
class YouTubeAudioExtractor(
    private val audioClientProvider: () -> OkHttpClient
) {
    companion object {
        private val initialized = AtomicBoolean(false)
        private const val STREAM_CACHE_TTL_MS = 20L * 60L * 1000L
        private const val MAX_CACHE_SIZE = 48
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val json = Json { ignoreUnknownKeys = true }

    private val streamCache: MutableMap<String, ResolvedAudioStreams> =
        Collections.synchronizedMap(object : LinkedHashMap<String, ResolvedAudioStreams>(MAX_CACHE_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedAudioStreams>?): Boolean =
                size > MAX_CACHE_SIZE
        })

    init {
        ensureNewPipeInit()
    }

    private fun ensureNewPipeInit() {
        if (initialized.compareAndSet(false, true)) {
            val locale = Locale.getDefault()
            val loc = Localization(locale.language.ifBlank { "en" }, locale.country.ifBlank { "US" })
            val country = ContentCountry(locale.country.ifBlank { "US" })
            NewPipe.init(OkHttpDownloader(audioClientProvider), loc, country)
        }
    }

    /** Searches YouTube Music (fast InnerTube WEB_REMIX + NewPipeExtractor fallback) for track candidates. */
    suspend fun searchCandidates(track: SpotifyTrack): List<AudioCandidate> = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<AudioCandidate>()
        val isrcIds = mutableSetOf<String>()

        // 1. If ISRC is available, query YouTube Music by ISRC first for ultra-accurate official audio hits
        if (!track.isrc.isNullOrBlank()) {
            val isrcHits = searchInnerTubeMusic(track.isrc)
            isrcHits.forEach { isrcIds.add(it.videoId) }
            candidates.addAll(isrcHits)
        }

        // 2. Primary query via YouTube Music InnerTube WEB_REMIX
        val primaryQuery = "${track.artists.joinToString(" ")} - ${track.name}".trim()
        candidates.addAll(searchInnerTubeMusic(primaryQuery))

        // 3. Fallback / enrichment via NewPipeExtractor YouTube Music Songs & standard YouTube search
        if (candidates.size < 4) {
            candidates.addAll(searchWithNewPipe(primaryQuery, musicSongsOnly = true))
        }
        if (candidates.isEmpty()) {
            candidates.addAll(searchWithNewPipe("$primaryQuery official audio", musicSongsOnly = false))
        }

        TrackMatcher.rankCandidates(track, candidates, isrcIds).map { it.first }
    }

    /** Free-text search for the "Wrong song?" manual override picker. */
    suspend fun searchManualCandidates(query: String): List<AudioCandidate> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val ytm = searchInnerTubeMusic(q)
        val np = if (ytm.size < 6) searchWithNewPipe(q, musicSongsOnly = false) else emptyList()
        (ytm + np).filter { TrackMatcher.isValidYouTubeVideoId(it.videoId) }.distinctBy { it.videoId }
    }

    suspend fun resolveAudioStreams(
        videoId: String,
        forceRefresh: Boolean = false
    ): Result<ResolvedAudioStreams> = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            streamCache[videoId]?.takeIf {
                (System.currentTimeMillis() - it.extractedAtMs) < STREAM_CACHE_TTL_MS
            }?.let { return@withContext Result.success(it) }
        }
        ensureNewPipeInit()
        runCatching {
            val url = "https://www.youtube.com/watch?v=$videoId"
            val info = StreamInfo.getInfo(ServiceList.YouTube, url)
            val safeDur = info.duration.coerceAtLeast(1L)

            val streams = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .map { a ->
                    val dashXml = a.itagItem?.let { itag ->
                        runCatching {
                            YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(
                                a.content, itag, safeDur
                            )
                        }.getOrNull()
                    }
                    AudioStreamOption(
                        url = a.content,
                        bitrateKbps = a.averageBitrate.coerceAtLeast(32),
                        mimeType = a.format?.mimeType ?: "audio/mp4",
                        isOriginal = a.audioTrackType == AudioTrackType.ORIGINAL || a.audioTrackType == null,
                        dashManifestXml = dashXml
                    )
                }
                .sortedByDescending { it.bitrateKbps }

            if (streams.isEmpty() && info.hlsUrl.isNullOrBlank()) {
                error("No playable audio streams found for video $videoId")
            }

            val resolved = ResolvedAudioStreams(
                videoId = videoId,
                title = info.name.orEmpty(),
                uploader = info.uploaderName.orEmpty(),
                durationSecs = info.duration.coerceAtLeast(0L),
                audioStreams = streams,
                hlsUrl = info.hlsUrl?.takeIf { it.isNotBlank() }
            )
            streamCache[videoId] = resolved
            resolved
        }
    }

    fun invalidateStream(videoId: String) {
        streamCache.remove(videoId)
    }

    private fun searchWithNewPipe(query: String, musicSongsOnly: Boolean): List<AudioCandidate> {
        ensureNewPipeInit()
        return runCatching {
            val filters = if (musicSongsOnly) {
                listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
            } else {
                emptyList()
            }
            val extractor = ServiceList.YouTube.getSearchExtractor(query, filters, "")
            extractor.fetchPage()
            extractor.initialPage.items
                .filterIsInstance<StreamInfoItem>()
                .mapNotNull { item ->
                    val vid = extractVideoId(item.url) ?: return@mapNotNull null
                    AudioCandidate(
                        provider = if (musicSongsOnly) "ytmusic" else "youtube",
                        videoId = vid,
                        title = item.name.orEmpty(),
                        uploader = item.uploaderName.orEmpty(),
                        durationSecs = item.duration.coerceAtLeast(0L),
                        thumbnailUrl = item.thumbnails.maxByOrNull { it.width }?.url
                    )
                }
                .take(10)
        }.getOrDefault(emptyList())
    }

    private fun searchInnerTubeMusic(query: String): List<AudioCandidate> {
        val payload = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", "1.20260115.01.00")
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("query", query)
            put("params", "EgWKAQIIAWoMEAMQBBAJEAoQBRAV")
        }
        val req = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/search?prettyPrint=false")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("User-Agent", OkHttpDownloader.USER_AGENT)
            .build()

        return runCatching {
            audioClientProvider().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use emptyList()
                val root = json.parseToJsonElement(resp.body?.string().orEmpty())
                val out = mutableListOf<AudioCandidate>()
                collectInnerTubeCandidates(root, out)
                out
            }
        }.getOrDefault(emptyList())
    }

    private fun collectInnerTubeCandidates(el: JsonElement, out: MutableList<AudioCandidate>) {
        if (out.size >= 10) return
        when (el) {
            is JsonObject -> {
                (el["musicResponsiveListItemRenderer"] as? JsonObject)?.let { mr ->
                    val vid = (mr["playlistItemData"] as? JsonObject)?.get("videoId")?.jsonPrimitive?.contentOrNull
                        ?: (((((mr["overlay"] as? JsonObject)
                            ?.get("musicItemThumbnailOverlayRenderer") as? JsonObject)
                            ?.get("content") as? JsonObject)
                            ?.get("musicPlayButtonRenderer") as? JsonObject)
                            ?.get("playNavigationEndpoint") as? JsonObject)
                            ?.let { (it["watchEndpoint"] as? JsonObject)?.get("videoId")?.jsonPrimitive?.contentOrNull }
                    if (vid != null && TrackMatcher.isValidYouTubeVideoId(vid) && out.none { it.videoId == vid }) {
                        val cols = mr["flexColumns"] as? JsonArray
                        val title = ((((cols?.getOrNull(0) as? JsonObject)
                            ?.get("musicResponsiveListItemFlexColumnRenderer") as? JsonObject)
                            ?.get("text") as? JsonObject)
                            ?.get("runs") as? JsonArray)
                            ?.firstOrNull()
                            ?.let { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
                            ?: "Unknown"
                        val col1Runs = ((((cols?.getOrNull(1) as? JsonObject)
                            ?.get("musicResponsiveListItemFlexColumnRenderer") as? JsonObject)
                            ?.get("text") as? JsonObject)
                            ?.get("runs") as? JsonArray)
                        val uploader = col1Runs?.firstOrNull()
                            ?.let { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
                            .orEmpty()
                        val durSecs = col1Runs?.mapNotNull { r ->
                            (r as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                        }?.map { parseDurationText(it) }?.firstOrNull { it > 0L } ?: 0L
                        val thumb = ((((mr["thumbnail"] as? JsonObject)
                            ?.get("musicThumbnailRenderer") as? JsonObject)
                            ?.get("thumbnail") as? JsonObject)
                            ?.get("thumbnails") as? JsonArray)
                            ?.lastOrNull()
                            ?.let { (it as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull }
                        out.add(
                            AudioCandidate(
                                provider = "ytmusic",
                                videoId = vid,
                                title = title,
                                uploader = uploader,
                                durationSecs = durSecs,
                                thumbnailUrl = thumb
                            )
                        )
                    }
                }
                for (child in el.values) {
                    collectInnerTubeCandidates(child, out)
                }
            }
            is JsonArray -> {
                for (item in el) {
                    collectInnerTubeCandidates(item, out)
                }
            }
            else -> Unit
        }
    }

    private fun parseDurationText(text: String): Long {
        val parts = text.trim().split(':').mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60L + parts[1]
            3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
            else -> 0L
        }
    }

    private fun extractVideoId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        if (TrackMatcher.isValidYouTubeVideoId(url)) return url
        val m = Regex("""[?&]v=([a-zA-Z0-9_-]{11})""").find(url)
            ?: Regex("""youtu\.be/([a-zA-Z0-9_-]{11})""").find(url)
        return m?.groupValues?.get(1)
    }
}
