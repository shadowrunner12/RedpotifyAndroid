package io.redpotify.app.data.youtube

import android.content.Context
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import io.redpotify.app.core.network.NetworkFactory
import io.redpotify.app.core.security.YouTubeSession
import io.redpotify.app.domain.model.AudioCandidate
import io.redpotify.app.domain.model.AudioQuality
import io.redpotify.app.domain.model.SpotifyTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import io.redpotify.app.data.youtube.potoken.RedpotifyPoTokenProvider
import io.redpotify.app.data.youtube.potoken.WebPoTokens
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import java.io.File
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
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
        return preferred
            .filter { it.bitrateKbps in 1..target }
            .maxByOrNull { it.bitrateKbps }
            ?: preferred.minByOrNull { kotlin.math.abs(it.bitrateKbps - target) }
            ?: preferred.maxByOrNull { it.bitrateKbps }
    }
}

data class YouTubeAccountProfile(
    val name: String,
    val handle: String?
)

/**
 * Resolves Spotify tracks to YouTube / YouTube Music candidates and extracts playable audio streams.
 * Uses RedTube's battle-tested multi-client InnerTube `/player` pipeline (VISIONOS, IOS, ANDROID,
 * ANDROID_VR, TVHTML5, and cookie-authenticated TVHTML5 / WEB with SAPISIDHASH + QuackJS cipher
 * solving) with strict per-attempt timeouts, cancellable OkHttp calls, last-working-client memory,
 * RedTube-parity stream probing, and a guaranteed NewPipeExtractor fallback within 20 seconds.
 */
class YouTubeAudioExtractor(
    private val audioClientProvider: () -> OkHttpClient,
    private val ytSessionProvider: () -> YouTubeSession? = { null },
    cacheRootDir: File? = null,
    appContext: Context? = null,
    internal val originOverride: String? = null,
    internal val gapisPlayerUrlOverride: String? = null,
    internal val newPipeFallbackOverride: (suspend (String) -> Result<ResolvedAudioStreams>)? = null,
    internal val initNewPipe: Boolean = true
) {
    companion object {
        private val initialized = AtomicBoolean(false)
        private const val STREAM_CACHE_TTL_MS = 20L * 60L * 1000L
        private const val PAGE_CFG_TTL_MS = 15L * 60L * 1000L
        private const val MAX_CACHE_SIZE = 48
        const val DEFAULT_TOTAL_BUDGET_MS = 20_000L
        private const val PREFS_NAME = "redpotify_yt_diag"
        private const val KEY_LAST_WORKING_CLIENT = "last_working_client"
        private const val ORIGIN = "https://www.youtube.com"
        private const val PLAYER_URL = "$ORIGIN/youtubei/v1/player?prettyPrint=false"
        private const val GAPIS_PLAYER_URL = "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false"
        private const val ACCOUNT_MENU_URL = "$ORIGIN/youtubei/v1/account/account_menu?prettyPrint=false"
        // Exact client versions from yt-dlp master yt_dlp/extractor/youtube/_base.py
        private const val WEB_CLIENT_VERSION = "2.20260708.00.00"
        private const val MWEB_CLIENT_VERSION = "2.20260708.05.00"
        private const val TV_DOWNGRADED_VERSION = "5.20260707"
        private const val VISIONOS_CLIENT_VERSION = "1.02"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    internal data class PlayerClientProfile(
        val label: String,
        val clientName: String,
        val clientVersion: String,
        val clientId: String,
        val userAgent: String,
        val extraClientJson: String = "",
        val supportsCookies: Boolean = false,
        val useGapis: Boolean = false,
        val requireJsPlayer: Boolean = true,
        val jsVariant: PlayerJsVariant = PlayerJsVariant.MAIN,
        val usesPoToken: Boolean = false,
        val discardFetchedConfig: Boolean = false
    )

    private val prefs = runCatching {
        appContext?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    private val poTokenProvider: RedpotifyPoTokenProvider? = appContext?.let {
        RedpotifyPoTokenProvider(it, audioClientProvider)
    }

    @Volatile
    private var cachedPageConfigKey: String? = null

    @Volatile
    private var cachedPageConfig: YouTubePageConfig? = null

    @Volatile
    var lastWorkingClient: String? = prefs?.getString(KEY_LAST_WORKING_CLIENT, null)?.takeIf { it.isNotBlank() }
        internal set

    private fun recordWorkingClient(label: String) {
        lastWorkingClient = label
        runCatching {
            prefs?.edit()?.putString(KEY_LAST_WORKING_CLIENT, label)?.apply()
        }
    }

    fun resetClientMemory() {
        lastWorkingClient = null
        visionOsCooldownUntilMs = 0L
        cachedPageConfig = null
        cachedPageConfigKey = null
        poTokenProvider?.invalidate()
        runCatching {
            prefs?.edit()?.remove(KEY_LAST_WORKING_CLIENT)?.apply()
        }
    }

    private val effectiveOrigin: String
        get() = originOverride?.trimEnd('/') ?: ORIGIN

    private val effectivePlayerUrl: String
        get() = if (originOverride != null) "$effectiveOrigin/youtubei/v1/player?prettyPrint=false" else PLAYER_URL

    private val effectiveGapisPlayerUrl: String
        get() = gapisPlayerUrlOverride ?: if (originOverride != null) effectivePlayerUrl else GAPIS_PLAYER_URL

    private val json = Json { ignoreUnknownKeys = true }
    private val cipherSolver: YouTubeCipherSolver? = cacheRootDir?.let {
        YouTubeCipherSolver(audioClientProvider, it)
    }

    @Volatile
    private var visionOsCooldownUntilMs: Long = 0L

    private val visitorDataByClient = ConcurrentHashMap<String, String>()

    private val streamCache: MutableMap<String, ResolvedAudioStreams> =
        Collections.synchronizedMap(object : LinkedHashMap<String, ResolvedAudioStreams>(MAX_CACHE_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolvedAudioStreams>?): Boolean =
                size > MAX_CACHE_SIZE
        })

    init {
        if (initNewPipe) {
            ensureNewPipeInit()
        }
    }

    private fun ensureNewPipeInit() {
        if (initialized.compareAndSet(false, true)) {
            val locale = Locale.getDefault()
            val loc = Localization(locale.language.ifBlank { "en" }, locale.country.ifBlank { "US" })
            val country = ContentCountry(locale.country.ifBlank { "US" })
            NewPipe.init(
                OkHttpDownloader(
                    clientProvider = { NetworkFactory.stripRetryInterceptor(audioClientProvider()) },
                    ytSessionProvider = ytSessionProvider
                ),
                loc,
                country
            )
            poTokenProvider?.let { provider ->
                runCatching { YoutubeStreamExtractor.setPoTokenProvider(provider) }
            }
        }
    }

    fun cancelInFlight() {
        OkHttpDownloader.cancelActiveCalls()
    }

    fun clearStreamCache() {
        streamCache.clear()
        visitorDataByClient.clear()
        visionOsCooldownUntilMs = 0L
        cachedPageConfig = null
        cachedPageConfigKey = null
        poTokenProvider?.invalidate()
    }

    fun invalidateStream(videoId: String) {
        streamCache.remove(videoId)
    }

    internal fun orderProfilesByLastWorking(
        profiles: List<PlayerClientProfile>,
        lastWorking: String?
    ): List<PlayerClientProfile> {
        if (lastWorking.isNullOrBlank()) return profiles
        val match = profiles.firstOrNull { it.label == lastWorking } ?: return profiles
        return listOf(match) + profiles.filterNot { it.label == lastWorking }
    }

    suspend fun fetchYouTubeAccountProfile(cookieHeader: String, sapisid: String): YouTubeAccountProfile? =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = """
                    {
                      "context": {
                        "client": {
                          "clientName": "WEB",
                          "clientVersion": "$WEB_CLIENT_VERSION",
                          "hl": "en",
                          "gl": "US"
                        }
                      }
                    }
                """.trimIndent()
                val req = Request.Builder()
                    .url(ACCOUNT_MENU_URL)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .header("User-Agent", OkHttpDownloader.USER_AGENT)
                    .header("Origin", ORIGIN)
                    .header("Referer", "$ORIGIN/")
                    .header("Cookie", cookieHeader)
                    .header("Authorization", YouTubeAuthHelper.buildFullAuthHeader(cookieHeader, sapisid))
                    .header("X-Origin", ORIGIN)
                    .header("X-Goog-AuthUser", "0")
                    .header("X-Youtube-Client-Name", "1")
                    .header("X-Youtube-Client-Version", WEB_CLIENT_VERSION)
                    .build()
                audioClientProvider().newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val root = json.parseToJsonElement(resp.body?.string().orEmpty())
                    val header = findObjectByKey(root, "activeAccountHeaderRenderer") ?: return@use null
                    val name = readYtText(header["accountName"]) ?: return@use null
                    val handle = readYtText(header["channelHandle"])
                    YouTubeAccountProfile(name = name, handle = handle)
                }
            }.getOrNull()
        }

    /** Searches YouTube Music (fast InnerTube WEB_REMIX + NewPipeExtractor fallback) for track candidates. */
    suspend fun searchCandidates(track: SpotifyTrack): List<AudioCandidate> = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<AudioCandidate>()
        val isrcIds = mutableSetOf<String>()

        if (!track.isrc.isNullOrBlank()) {
            val isrcHits = searchInnerTubeMusic(track.isrc)
            isrcHits.forEach { isrcIds.add(it.videoId) }
            candidates.addAll(isrcHits)
        }

        val primaryQuery = "${track.artists.joinToString(" ")} - ${track.name}".trim()
        candidates.addAll(searchInnerTubeMusic(primaryQuery))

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
        forceRefresh: Boolean = false,
        totalBudgetMs: Long = DEFAULT_TOTAL_BUDGET_MS
    ): Result<ResolvedAudioStreams> = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            streamCache[videoId]?.takeIf {
                (System.currentTimeMillis() - it.extractedAtMs) < STREAM_CACHE_TTL_MS
            }?.let {
                PlaybackDiagnosticsLog.log("EXTRACT_CACHE", "Cache hit for $videoId (${it.audioStreams.size} streams)")
                return@withContext Result.success(it)
            }
        }

        val startMs = System.currentTimeMillis()
        val safeTotalMs = totalBudgetMs.coerceIn(3_000L, DEFAULT_TOTAL_BUDGET_MS)
        val innerTubeBudgetMs = (safeTotalMs * 70L / 100L).coerceAtLeast(1_500L)
        val fallbackBudgetMs = (safeTotalMs - innerTubeBudgetMs).coerceAtLeast(1_500L)
        val ytSession = ytSessionProvider()
        val hasCookies = ytSession != null && ytSession.cookieHeader.isNotBlank()
        var sawAnonLoginRequired = false
        var sawCookieAuthRejected = false
        val attemptSummary = Collections.synchronizedList(mutableListOf<String>())
        var innerTubeLastError: String? = null

        PlaybackDiagnosticsLog.log(
            "EXTRACT_START",
            "videoId=$videoId budget=${safeTotalMs}ms (it=${innerTubeBudgetMs}ms np=${fallbackBudgetMs}ms) lastClient=${lastWorkingClient ?: "none"} cookies=$hasCookies"
        )

        // 1. Fast RedTube-style multi-client InnerTube /player extraction (bounded budget)
        val innerTubeRes = withTimeoutOrNull(innerTubeBudgetMs) {
            resolveViaInnerTube(
                videoId = videoId,
                ytSession = ytSession,
                deadlineMs = startMs + innerTubeBudgetMs,
                attemptSummary = attemptSummary,
                onAnonLoginRequired = { sawAnonLoginRequired = true },
                onCookieAuthRejected = { sawCookieAuthRejected = true }
            )
        } ?: run {
            attemptSummary.add("innerTube: timeout")
            PlaybackDiagnosticsLog.log(
                "IT_TIMEOUT",
                "InnerTube budget exhausted for $videoId",
                durationMs = System.currentTimeMillis() - startMs
            )
            Result.failure(IllegalStateException("InnerTube extraction timed out"))
        }

        innerTubeRes.onSuccess { resolved ->
            streamCache[videoId] = resolved
            PlaybackDiagnosticsLog.log(
                "EXTRACT_OK",
                "videoId=$videoId streams=${resolved.audioStreams.size} hls=${!resolved.hlsUrl.isNullOrBlank()}",
                client = lastWorkingClient,
                durationMs = System.currentTimeMillis() - startMs
            )
            return@withContext Result.success(resolved)
        }.onFailure { err ->
            innerTubeLastError = err.message
        }

        // 2. Fallback: NewPipeExtractor (guaranteed budget, no extra per-stream DASH manifest network calls)
        val npStartMs = System.currentTimeMillis()
        PlaybackDiagnosticsLog.log("NP_START", "videoId=$videoId budget=${fallbackBudgetMs}ms", client = "newpipe")
        val npRes = withTimeoutOrNull(fallbackBudgetMs) {
            if (newPipeFallbackOverride != null) {
                newPipeFallbackOverride.invoke(videoId)
            } else {
                extractWithNewPipe(videoId)
            }
        } ?: run {
            cancelInFlight()
            attemptSummary.add("newpipe: timeout")
            PlaybackDiagnosticsLog.log(
                "NP_TIMEOUT",
                "NewPipe fallback timed out for $videoId",
                client = "newpipe",
                durationMs = System.currentTimeMillis() - npStartMs
            )
            Result.failure(IllegalStateException("NewPipe fallback timed out"))
        }

        npRes.onSuccess { resolved ->
            streamCache[videoId] = resolved
            recordWorkingClient("newpipe")
            PlaybackDiagnosticsLog.log(
                "NP_OK",
                "videoId=$videoId streams=${resolved.audioStreams.size} hls=${!resolved.hlsUrl.isNullOrBlank()}",
                client = "newpipe",
                durationMs = System.currentTimeMillis() - npStartMs
            )
            return@withContext Result.success(resolved)
        }

        val npErr = npRes.exceptionOrNull()?.message
        if (!npErr.isNullOrBlank()) {
            attemptSummary.add("newpipe: ${npErr.take(40)}")
        }
        PlaybackDiagnosticsLog.log(
            "EXTRACT_FAIL",
            "videoId=$videoId err=${npErr ?: innerTubeLastError ?: "unknown"}",
            durationMs = System.currentTimeMillis() - startMs
        )
        if (YouTubeAuthHelper.isSignInRequiredError(npErr)) {
            if (hasCookies) sawCookieAuthRejected = true else sawAnonLoginRequired = true
        }

        val details = attemptSummary.joinToString(" | ")
        val friendlyMsg = when {
            !hasCookies && sawAnonLoginRequired ->
                "Sign in required by YouTube (bot check on your IP/VPN). Sign in to YouTube or paste YouTube cookies to play."
            hasCookies && sawCookieAuthRejected ->
                "YouTube rejected the saved cookies (Sign in required). Please refresh your YouTube sign-in or cookies." +
                    (if (details.isNotBlank()) "\n$details" else "")
            else ->
                (npErr ?: innerTubeLastError ?: "Could not extract playable audio stream") +
                    (if (details.isNotBlank()) "\n$details" else "")
        }
        Result.failure(IllegalStateException(friendlyMsg))
    }

    private suspend fun extractWithNewPipe(videoId: String): Result<ResolvedAudioStreams> =
        withContext(Dispatchers.IO) {
            ensureNewPipeInit()
            try {
                val url = "https://www.youtube.com/watch?v=$videoId"
                val info = StreamInfo.getInfo(ServiceList.YouTube, url)

                // Preserve null userAgent so YouTubePlaybackHttp.resolveUserAgent detects the exact
                // client UA (VISIONOS / ANDROID_VR / IOS / TVHTML5) from the stream URL.
                val streams = info.audioStreams
                    .filter { !it.content.isNullOrBlank() }
                    .map { a ->
                        AudioStreamOption(
                            url = a.content,
                            bitrateKbps = a.averageBitrate.coerceAtLeast(32),
                            mimeType = a.format?.mimeType ?: "audio/mp4",
                            isOriginal = a.audioTrackType == AudioTrackType.ORIGINAL || a.audioTrackType == null,
                            dashManifestXml = null,
                            userAgent = null
                        )
                    }
                    .sortedByDescending { it.bitrateKbps }

                val hlsUrl = info.hlsUrl?.takeIf { it.isNotBlank() }

                if (streams.isEmpty() && hlsUrl == null) {
                    error("No playable audio streams found for video $videoId")
                }

                val noRetryBase = NetworkFactory.stripRetryInterceptor(audioClientProvider())
                var npFailureDetail = "NewPipe stream rejected by YouTube (probe failed)"
                val primary = streams.firstOrNull { it.isOriginal } ?: streams.firstOrNull()
                if (primary != null) {
                    val ua = YouTubePlaybackHttp.resolveUserAgent(primary.url)
                    val probeStartMs = System.currentTimeMillis()
                    val code = try {
                        withTimeoutOrNull(3_000L) {
                            YouTubePlaybackHttp.probeStreamCancellable(noRetryBase, primary.url, ua)
                        } ?: 408
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        PlaybackDiagnosticsLog.logError("NP_PROBE_ERR", t, client = "newpipe")
                        0
                    }
                    PlaybackDiagnosticsLog.log(
                        "NP_PROBE",
                        "probe ${if (code in 200..299) "ok" else "fail"} (${primary.bitrateKbps}kbps ${primary.mimeType})",
                        client = "newpipe",
                        httpCode = code,
                        durationMs = System.currentTimeMillis() - probeStartMs
                    )
                    if (code in 200..299) {
                        return@withContext Result.success(
                            ResolvedAudioStreams(
                                videoId = videoId,
                                title = info.name.orEmpty(),
                                uploader = info.uploaderName.orEmpty(),
                                durationSecs = info.duration.coerceAtLeast(0L),
                                audioStreams = streams,
                                hlsUrl = hlsUrl
                            )
                        )
                    }
                    npFailureDetail = "NewPipe audio probe HTTP $code"
                }

                if (hlsUrl != null) {
                    val hlsUa = YouTubePlaybackHttp.resolveUserAgent(hlsUrl)
                    val hlsOk = try {
                        withTimeoutOrNull(3_500L) {
                            YouTubePlaybackHttp.probeHlsChainCancellable(noRetryBase, hlsUrl, hlsUa, isGapis = true)
                        } ?: false
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        PlaybackDiagnosticsLog.logError("NP_HLS_ERR", t, client = "newpipe")
                        false
                    }
                    PlaybackDiagnosticsLog.log("NP_HLS", "hls probe ${if (hlsOk) "ok" else "fail"}", client = "newpipe")
                    if (hlsOk) {
                        return@withContext Result.success(
                            ResolvedAudioStreams(
                                videoId = videoId,
                                title = info.name.orEmpty(),
                                uploader = info.uploaderName.orEmpty(),
                                durationSecs = info.duration.coerceAtLeast(0L),
                                audioStreams = emptyList(),
                                hlsUrl = hlsUrl
                            )
                        )
                    }
                    npFailureDetail = "NewPipe HLS segment rejected ($npFailureDetail)"
                }

                Result.failure(IllegalStateException(npFailureDetail))
            } catch (ce: CancellationException) {
                cancelInFlight()
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("NP_ERR", t, client = "newpipe")
                Result.failure(t)
            }
        }

    private suspend fun fetchPageConfig(
        noRetryBase: OkHttpClient,
        ytSession: YouTubeSession?,
        videoId: String
    ): YouTubePageConfig? {
        val cacheKey = ytSession?.cookieHeader?.hashCode()?.toString() ?: "anon"
        val now = System.currentTimeMillis()
        val cached = cachedPageConfig
        if (cached != null && cachedPageConfigKey == cacheKey && (now - cached.fetchedAtMs) < PAGE_CFG_TTL_MS) {
            return cached
        }

        val startMs = System.currentTimeMillis()
        val pageClient = noRetryBase.newBuilder()
            .connectTimeout(3000, TimeUnit.MILLISECONDS)
            .readTimeout(4000, TimeUnit.MILLISECONDS)
            .callTimeout(5000, TimeUnit.MILLISECONDS)
            .build()
        val reqBuilder = Request.Builder()
            .url("$effectiveOrigin/watch?v=$videoId")
            .header("User-Agent", OkHttpDownloader.USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")

        if (ytSession != null && ytSession.cookieHeader.isNotBlank()) {
            val cookie = if (ytSession.cookieHeader.contains("SOCS=")) {
                ytSession.cookieHeader
            } else {
                "${ytSession.cookieHeader}; SOCS=CAI"
            }
            reqBuilder.header("Cookie", cookie)
        } else {
            reqBuilder.header("Cookie", "SOCS=CAI")
        }

        val parsed = try {
            pageClient.awaitCancellableUse(reqBuilder.build()) { resp ->
                if (!resp.isSuccessful) return@awaitCancellableUse null
                val html = resp.body?.string().orEmpty()
                YouTubeAuthHelper.extractYtCfg(html)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PlaybackDiagnosticsLog.logError("YTCFG_ERR", t)
            null
        }

        if (parsed != null) {
            cachedPageConfig = parsed
            cachedPageConfigKey = cacheKey
            PlaybackDiagnosticsLog.log(
                "YTCFG",
                "logged_in=${parsed.loggedIn} hasVisitor=${!parsed.visitorData.isNullOrBlank()} " +
                    "hasDataSync=${!parsed.dataSyncId.isNullOrBlank()} authUser=${parsed.sessionIndex ?: 0} " +
                    "sts=${parsed.sts} pid=${parsed.playerId}",
                durationMs = System.currentTimeMillis() - startMs
            )
        }
        return parsed
    }

    private suspend fun resolveViaInnerTube(
        videoId: String,
        ytSession: YouTubeSession?,
        deadlineMs: Long,
        attemptSummary: MutableList<String>,
        onAnonLoginRequired: () -> Unit,
        onCookieAuthRejected: () -> Unit
    ): Result<ResolvedAudioStreams> {
        val noRetryBase = NetworkFactory.stripRetryInterceptor(audioClientProvider())
        val fastApiClient = noRetryBase.newBuilder()
            .connectTimeout(3000, TimeUnit.MILLISECONDS)
            .readTimeout(4500, TimeUnit.MILLISECONDS)
            .callTimeout(5000, TimeUnit.MILLISECONDS)
            .build()

        // Exact user agents & contexts from yt-dlp master yt_dlp/extractor/youtube/_base.py
        val cobaltUa = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
        val tizenUa =
            "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1"
        val safariUa =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)"
        val mwebUa =
            "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1,gzip(gfe)"
        val visionOsUa =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"

        val now = System.currentTimeMillis()
        val hasCookies = ytSession != null && ytSession.cookieHeader.isNotBlank()
        val ytcfg = withTimeoutOrNull(4_500L) {
            fetchPageConfig(noRetryBase, ytSession, videoId)
        }
        val dynamicWebVersion = ytcfg?.clientVersion?.takeIf { it.startsWith("2.") } ?: WEB_CLIENT_VERSION

        val baseProfiles = buildList {
            if (hasCookies) {
                // Cookie path (exact yt-dlp _DEFAULT_AUTHED_CLIENTS + web_safari/mweb with PO Token)
                add(
                    PlayerClientProfile(
                        label = "tv_downgraded",
                        clientName = "TVHTML5",
                        clientVersion = TV_DOWNGRADED_VERSION,
                        clientId = "7",
                        userAgent = cobaltUa,
                        supportsCookies = true,
                        requireJsPlayer = true,
                        jsVariant = PlayerJsVariant.TCL, // FORCE_STS_SUFFIX = '001' (8-digit STS)
                        usesPoToken = false,
                        discardFetchedConfig = true
                    )
                )
                add(
                    PlayerClientProfile(
                        label = "web_safari",
                        clientName = "WEB",
                        clientVersion = dynamicWebVersion,
                        clientId = "1",
                        userAgent = safariUa,
                        extraClientJson = ""","userAgent":"$safariUa"""",
                        supportsCookies = true,
                        requireJsPlayer = true,
                        jsVariant = PlayerJsVariant.MAIN,
                        usesPoToken = true
                    )
                )
                add(
                    PlayerClientProfile(
                        label = "mweb",
                        clientName = "MWEB",
                        clientVersion = MWEB_CLIENT_VERSION,
                        clientId = "2",
                        userAgent = mwebUa,
                        extraClientJson = ""","userAgent":"$mwebUa"""",
                        supportsCookies = true,
                        requireJsPlayer = true,
                        jsVariant = PlayerJsVariant.MAIN,
                        usesPoToken = true
                    )
                )
                add(
                    PlayerClientProfile(
                        label = "web",
                        clientName = "WEB",
                        clientVersion = dynamicWebVersion,
                        clientId = "1",
                        userAgent = OkHttpDownloader.USER_AGENT,
                        supportsCookies = true,
                        requireJsPlayer = true,
                        jsVariant = PlayerJsVariant.MAIN,
                        usesPoToken = true
                    )
                )
            }
            // Anonymous path (exact yt-dlp _DEFAULT_CLIENTS: tv_samsung, visionos)
            add(
                PlayerClientProfile(
                    label = "tv_samsung",
                    clientName = "TVHTML5",
                    clientVersion = TV_DOWNGRADED_VERSION,
                    clientId = "7",
                    userAgent = tizenUa,
                    extraClientJson = ""","deviceMake":"Samsung","deviceModel":"UKS9800","osName":"Tizen","osVersion":"2.4.0","userAgent":"$tizenUa"""",
                    supportsCookies = false,
                    requireJsPlayer = true,
                    jsVariant = PlayerJsVariant.MAIN,
                    usesPoToken = false,
                    discardFetchedConfig = true
                )
            )
            if (now >= visionOsCooldownUntilMs) {
                add(
                    PlayerClientProfile(
                        label = "visionos",
                        clientName = "VISIONOS",
                        clientVersion = VISIONOS_CLIENT_VERSION,
                        clientId = "101",
                        userAgent = visionOsUa,
                        extraClientJson = ""","deviceMake":"Apple","deviceModel":"RealityDevice17,1","osName":"visionOS","osVersion":"26.5.23O471"""",
                        supportsCookies = false,
                        useGapis = true,
                        requireJsPlayer = false,
                        usesPoToken = false
                    )
                )
            }
        }

        val profiles = orderProfilesByLastWorking(baseProfiles, lastWorkingClient)
        val stsByVariant = mutableMapOf<PlayerJsVariant, Int?>()
        var cachedPoTokens: WebPoTokens? = null
        var poTokenAttempted = false
        var lastError = "Could not extract audio streams"

        for (profile in profiles) {
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs < 1_000L) {
                PlaybackDiagnosticsLog.log("IT_BUDGET", "Stopping client loop (${remainingMs}ms left)", client = profile.label)
                break
            }

            val stepStartMs = System.currentTimeMillis()
            val sts: Int? = if (profile.requireJsPlayer) {
                stsByVariant.getOrPut(profile.jsVariant) {
                    // Use ytcfg STS immediately if it matches the required variant (8-digit 001 for TCL, 5-digit for MAIN)
                    val cfgSts = ytcfg?.sts
                    val cfgMatches = cfgSts != null && when (profile.jsVariant) {
                        PlayerJsVariant.TCL -> cfgSts.toString().endsWith("001") && cfgSts.toString().length >= 8
                        PlayerJsVariant.MAIN -> cfgSts.toString().length in 5..6
                    }
                    if (cfgMatches) {
                        cfgSts
                    } else {
                        val stsBudget = remainingMs.coerceAtMost(7_500L)
                        withTimeoutOrNull(stsBudget) {
                            cipherSolver?.getSignatureTimestamp(
                                variant = profile.jsVariant,
                                preferredPlayerId = ytcfg?.playerId
                            )
                        } ?: cfgSts
                    }
                }
            } else {
                null
            }

            val stsBlock = if (sts != null && sts > 0) {
                """"playbackContext":{"contentPlaybackContext":{"signatureTimestamp":$sts}},"""
            } else {
                ""
            }

            val cpn = if (profile.useGapis) randomNonce(16) else null
            val visitorData = if (profile.supportsCookies) {
                ytcfg?.visitorData ?: fetchVisitorData(noRetryBase, profile)
            } else if (profile.useGapis) {
                fetchVisitorData(noRetryBase, profile)
            } else {
                ytcfg?.visitorData ?: fetchVisitorData(noRetryBase, profile)
            }

            // Mint BotGuard PO Token once when needed by web_safari / mweb / web
            val poTokens: WebPoTokens? = if (profile.usesPoToken && poTokenProvider != null) {
                if (!poTokenAttempted) {
                    poTokenAttempted = true
                    val binding = if (hasCookies) {
                        ytcfg?.dataSyncId ?: ytcfg?.userSessionId ?: visitorData
                    } else {
                        visitorData
                    }
                    if (!binding.isNullOrBlank()) {
                        val potBudget = (deadlineMs - System.currentTimeMillis()).coerceIn(2_000L, 6_000L)
                        cachedPoTokens = withTimeoutOrNull(potBudget) {
                            poTokenProvider.getPoTokens(videoId = videoId, sessionBinding = binding)
                        }
                        PlaybackDiagnosticsLog.log(
                            "POT",
                            "mint=${if (cachedPoTokens != null) "ok" else "none"} signedIn=$hasCookies",
                            client = profile.label
                        )
                    }
                }
                cachedPoTokens
            } else {
                null
            }

            val visitorBlock = if (!visitorData.isNullOrBlank()) ""","visitorData":"$visitorData"""" else ""
            val cpnBlock = if (cpn != null) """"cpn":"$cpn",""" else ""
            val potBlock = if (poTokens != null) {
                """"serviceIntegrityDimensions":{"poToken":"${poTokens.playerPoToken}"},"""
            } else {
                ""
            }

            val payload = """
                {
                  "context": {
                    "client": {
                      "clientName": "${profile.clientName}",
                      "clientVersion": "${profile.clientVersion}"${profile.extraClientJson}$visitorBlock,
                      "hl": "en",
                      "gl": "US",
                      "utcOffsetMinutes": 0
                    }
                  },
                  "videoId": "$videoId",
                  $cpnBlock
                  $stsBlock
                  $potBlock
                  "contentCheckOk": true,
                  "racyCheckOk": true
                }
            """.trimIndent()

            val playerUrl = if (profile.useGapis) {
                val sep = if (effectiveGapisPlayerUrl.contains("?")) "&" else "?"
                "${effectiveGapisPlayerUrl}${sep}t=${randomNonce(12)}&id=$videoId"
            } else {
                effectivePlayerUrl
            }
            val reqBuilder = Request.Builder()
                .url(playerUrl)
                .post(payload.toRequestBody(JSON_MEDIA))
                .header("User-Agent", profile.userAgent)
                .header("X-Goog-Api-Format-Version", "2")
                .header("X-Youtube-Client-Name", profile.clientId)
                .header("X-Youtube-Client-Version", profile.clientVersion)

            if (!visitorData.isNullOrBlank()) {
                reqBuilder.header("X-Goog-Visitor-Id", visitorData)
            }

            var activeCookieHeader: String? = null
            if (profile.supportsCookies && ytSession != null && ytSession.cookieHeader.isNotBlank()) {
                val cookie = if (ytSession.cookieHeader.contains("SOCS=")) {
                    ytSession.cookieHeader
                } else {
                    "${ytSession.cookieHeader}; SOCS=CAI"
                }
                activeCookieHeader = cookie
                reqBuilder
                    .header("Origin", effectiveOrigin)
                    .header("Referer", "$effectiveOrigin/watch?v=$videoId")
                    .header("Cookie", cookie)
                    .header("X-Origin", effectiveOrigin)
                    .header("X-Goog-AuthUser", (ytcfg?.sessionIndex ?: 0).toString())
                ytcfg?.delegatedSessionId?.takeIf { it.isNotBlank() }?.let { pageId ->
                    reqBuilder.header("X-Goog-PageId", pageId)
                }
                if (ytcfg?.loggedIn == true) {
                    reqBuilder.header("X-Youtube-Bootstrap-Logged-In", "true")
                }
                if (ytSession.sapisid.isNotBlank()) {
                    reqBuilder.header(
                        "Authorization",
                        YouTubeAuthHelper.buildFullAuthHeader(
                            cookieHeader = ytSession.cookieHeader,
                            fallbackSapisid = ytSession.sapisid,
                            origin = effectiveOrigin,
                            userSessionId = ytcfg?.userSessionId
                        )
                    )
                }
            }

            var httpCode: Int? = null
            val rawBody = try {
                fastApiClient.awaitCancellableUse(reqBuilder.build()) { resp ->
                    httpCode = resp.code
                    if (!resp.isSuccessful) {
                        lastError = "InnerTube ${profile.label} HTTP ${resp.code}"
                        attemptSummary.add("${profile.label}: HTTP ${resp.code}")
                        PlaybackDiagnosticsLog.log(
                            "IT_PLAYER",
                            "HTTP error",
                            client = profile.label,
                            httpCode = resp.code,
                            durationMs = System.currentTimeMillis() - stepStartMs
                        )
                        return@awaitCancellableUse null
                    }
                    resp.body?.string().orEmpty()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = "InnerTube ${profile.label}: ${t.message}"
                attemptSummary.add("${profile.label}: ${t.javaClass.simpleName}")
                PlaybackDiagnosticsLog.log(
                    "IT_PLAYER_ERR",
                    "${t.javaClass.simpleName}: ${t.message.orEmpty()}",
                    client = profile.label,
                    durationMs = System.currentTimeMillis() - stepStartMs
                )
                null
            }

            if (rawBody.isNullOrBlank()) {
                if (httpCode != null && httpCode in 200..299) {
                    attemptSummary.add("${profile.label}: empty body")
                    PlaybackDiagnosticsLog.log("IT_EMPTY", "Empty player response body", client = profile.label, httpCode = httpCode)
                }
                continue
            }

            val root = runCatching { json.parseToJsonElement(rawBody) as? JsonObject }.getOrNull() ?: run {
                attemptSummary.add("${profile.label}: bad json")
                PlaybackDiagnosticsLog.log("IT_JSON_ERR", "Invalid JSON player response", client = profile.label, httpCode = httpCode)
                continue
            }
            val responseContext = root["responseContext"] as? JsonObject
            val mainWebCtx = responseContext?.get("mainAppWebResponseContext") as? JsonObject
            val loggedOutFlag = mainWebCtx?.get("loggedOut")?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
            val loggedInLabel = when (loggedOutFlag) {
                true -> "0"
                false -> "1"
                null -> "?"
            }
            if (profile.supportsCookies && loggedOutFlag == true) {
                onCookieAuthRejected()
            }

            val playability = root["playabilityStatus"] as? JsonObject
            val status = playability?.get("status")?.jsonPrimitive?.contentOrNull.orEmpty()
            val reason = playability?.get("reason")?.jsonPrimitive?.contentOrNull.orEmpty()
            if (status != "OK") {
                val isLoginError = status.equals("LOGIN_REQUIRED", ignoreCase = true) ||
                    YouTubeAuthHelper.isSignInRequiredError(reason)
                if (isLoginError) {
                    if (profile.supportsCookies) {
                        onCookieAuthRejected()
                    } else {
                        onAnonLoginRequired()
                    }
                }
                if (profile.label == "visionos" && status.equals("LOGIN_REQUIRED", ignoreCase = true)) {
                    visionOsCooldownUntilMs = System.currentTimeMillis() + 10L * 60L * 1000L
                }
                lastError = "InnerTube ${profile.label}: $status ${reason.take(120)}".trim()
                attemptSummary.add("${profile.label}: $status(li=$loggedInLabel)")
                PlaybackDiagnosticsLog.log(
                    "IT_PLAYABILITY",
                    "$status logged_in=$loggedInLabel ${reason.take(80)}",
                    client = profile.label,
                    httpCode = httpCode,
                    durationMs = System.currentTimeMillis() - stepStartMs
                )
                continue
            }

            val parsed = parseAudioFromPlayerRoot(
                root = root,
                videoId = videoId,
                userAgent = profile.userAgent,
                urlSuffix = if (cpn != null) "&cpn=$cpn" else "",
                jsVariant = profile.jsVariant,
                preferredPlayerId = ytcfg?.playerId,
                streamingPoToken = poTokens?.streamingPoToken,
                clientLabel = profile.label
            ) ?: run {
                attemptSummary.add("${profile.label}: no streamingData(li=$loggedInLabel)")
                PlaybackDiagnosticsLog.log(
                    "IT_NO_STREAMS",
                    "OK but streamingData missing logged_in=$loggedInLabel",
                    client = profile.label,
                    httpCode = httpCode,
                    durationMs = System.currentTimeMillis() - stepStartMs
                )
                continue
            }

            parsed.audioStreams.forEach { opt ->
                YouTubePlaybackHttp.registerStreamUserAgent(opt.url, profile.userAgent)
                if (activeCookieHeader != null) {
                    YouTubePlaybackHttp.registerStreamCookies(opt.url, activeCookieHeader)
                }
            }
            parsed.hlsUrl?.let { hls ->
                YouTubePlaybackHttp.registerStreamUserAgent(hls, profile.userAgent)
                if (activeCookieHeader != null) {
                    YouTubePlaybackHttp.registerStreamCookies(hls, activeCookieHeader)
                }
            }

            val candidate = parsed.audioStreams.firstOrNull { it.isOriginal } ?: parsed.audioStreams.firstOrNull()
            if (candidate != null) {
                val probeStartMs = System.currentTimeMillis()
                val probeCode = try {
                    withTimeoutOrNull(3_800L) {
                        YouTubePlaybackHttp.probeStreamCancellable(
                            base = noRetryBase,
                            url = candidate.url,
                            userAgent = profile.userAgent,
                            cookieHeader = activeCookieHeader
                        )
                    } ?: 408
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    PlaybackDiagnosticsLog.log(
                        "PROBE_ERR",
                        "${t.javaClass.simpleName}: ${t.message.orEmpty()}",
                        client = profile.label,
                        durationMs = System.currentTimeMillis() - probeStartMs
                    )
                    0
                }
                PlaybackDiagnosticsLog.log(
                    "PROBE",
                    "probe ${if (probeCode in 200..299) "ok" else "fail"} logged_in=$loggedInLabel (${candidate.bitrateKbps}kbps ${candidate.mimeType})",
                    client = profile.label,
                    httpCode = probeCode,
                    durationMs = System.currentTimeMillis() - probeStartMs
                )
                if (probeCode in 200..299) {
                    recordWorkingClient(profile.label)
                    return Result.success(parsed)
                }
                lastError = "InnerTube ${profile.label} audio probe HTTP $probeCode"
                attemptSummary.add("${profile.label}: probe $probeCode(li=$loggedInLabel)")
            }
            if (!parsed.hlsUrl.isNullOrBlank()) {
                val hlsStartMs = System.currentTimeMillis()
                val hlsOk = try {
                    withTimeoutOrNull(4_000L) {
                        YouTubePlaybackHttp.probeHlsChainCancellable(
                            base = noRetryBase,
                            hlsUrl = parsed.hlsUrl,
                            userAgent = profile.userAgent,
                            isGapis = profile.useGapis,
                            cookieHeader = activeCookieHeader,
                            visitorData = visitorData
                        )
                    } ?: false
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    PlaybackDiagnosticsLog.logError("HLS_PROBE_ERR", t, client = profile.label)
                    false
                }
                PlaybackDiagnosticsLog.log(
                    "IT_HLS",
                    "hls probe ${if (hlsOk) "ok" else "fail"} logged_in=$loggedInLabel",
                    client = profile.label,
                    durationMs = System.currentTimeMillis() - hlsStartMs
                )
                if (hlsOk) {
                    recordWorkingClient(profile.label)
                    return Result.success(parsed.copy(audioStreams = emptyList()))
                }
                lastError = "InnerTube ${profile.label} HLS segment rejected"
                attemptSummary.add("${profile.label}: hls fail(li=$loggedInLabel)")
            } else if (candidate == null) {
                lastError = "InnerTube ${profile.label} returned no playable streams"
                attemptSummary.add("${profile.label}: no playable streams(li=$loggedInLabel)")
                PlaybackDiagnosticsLog.log(
                    "IT_NO_STREAMS",
                    "OK but 0 playable streams and no HLS logged_in=$loggedInLabel",
                    client = profile.label,
                    httpCode = httpCode,
                    durationMs = System.currentTimeMillis() - stepStartMs
                )
            }
        }

        return Result.failure(IllegalStateException(lastError))
    }

    private suspend fun parseAudioFromPlayerRoot(
        root: JsonObject,
        videoId: String,
        userAgent: String,
        urlSuffix: String,
        jsVariant: PlayerJsVariant = PlayerJsVariant.MAIN,
        preferredPlayerId: String? = null,
        streamingPoToken: String? = null,
        clientLabel: String = ""
    ): ResolvedAudioStreams? {
        val streamingData = root["streamingData"] as? JsonObject ?: return null
        val details = root["videoDetails"] as? JsonObject
        val title = details?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty()
        val uploader = details?.get("author")?.jsonPrimitive?.contentOrNull.orEmpty()
        val durationSecs = details?.get("lengthSeconds")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        val safeDur = durationSecs.coerceAtLeast(1L)
        val rawHlsUrl = streamingData["hlsManifestUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        // Solve /n/<challenge>/ path segment (matches yt-dlp _video.py), then append /pot/<token>
        val hlsUrl = rawHlsUrl?.let { url ->
            val (nResolvedUrl, nStatus) = if (cipherSolver != null) {
                cipherSolver.resolveManifestNChallenge(
                    manifestUrl = url,
                    variant = jsVariant,
                    preferredPlayerId = preferredPlayerId
                )
            } else {
                url to "no_solver"
            }
            PlaybackDiagnosticsLog.log(
                "HLS_N",
                "status=$nStatus hasPot=${!streamingPoToken.isNullOrBlank()}",
                client = clientLabel.ifBlank { jsVariant.cachePrefix }
            )
            if (streamingPoToken.isNullOrBlank() || "/pot/" in nResolvedUrl) nResolvedUrl
            else "${nResolvedUrl.trimEnd('/')}/pot/$streamingPoToken"
        }

        val adaptiveAudioObjs = (streamingData["adaptiveFormats"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter { obj ->
                obj["mimeType"]?.jsonPrimitive?.contentOrNull?.startsWith("audio/", ignoreCase = true) == true
            }
        val muxedFallbackObjs = if (adaptiveAudioObjs.isEmpty()) {
            (streamingData["formats"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        } else {
            emptyList()
        }
        val targetObjs = adaptiveAudioObjs.ifEmpty { muxedFallbackObjs }

        val resolvedUrls = if (cipherSolver != null && targetObjs.isNotEmpty()) {
            cipherSolver.resolveFormatUrls(
                formats = targetObjs,
                variant = jsVariant,
                preferredPlayerId = preferredPlayerId
            )
        } else {
            targetObjs.map { it["url"]?.jsonPrimitive?.contentOrNull?.takeIf { u -> u.isNotBlank() } }
        }

        val audioOptions = mutableListOf<AudioStreamOption>()
        for (i in targetObjs.indices) {
            val obj = targetObjs[i]
            val rawUrl = resolvedUrls.getOrNull(i) ?: continue
            var finalUrl = if (urlSuffix.isNotEmpty() && !rawUrl.contains("cpn=")) rawUrl + urlSuffix else rawUrl
            if (!streamingPoToken.isNullOrBlank() && !finalUrl.contains("&pot=") && !finalUrl.contains("?pot=")) {
                val sep = if (finalUrl.contains("?")) "&" else "?"
                finalUrl += "${sep}pot=$streamingPoToken"
            }
            val mimeFull = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "audio/mp4"
            val mime = mimeFull.substringBefore(";").trim().ifBlank { "audio/mp4" }
            val bitrateBps = obj["averageBitrate"]?.jsonPrimitive?.intOrNull
                ?: obj["bitrate"]?.jsonPrimitive?.intOrNull
                ?: 128_000
            val kbps = (bitrateBps / 1000).coerceAtLeast(32)
            val audioTrack = obj["audioTrack"] as? JsonObject
            val trackId = audioTrack?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
            val isDefault = audioTrack?.get("audioIsDefault")?.jsonPrimitive?.contentOrNull == "true"
            val isOriginal = audioTrack == null || isDefault || trackId.endsWith(".4") ||
                audioTrack["displayName"]?.jsonPrimitive?.contentOrNull?.contains("original", ignoreCase = true) == true
            val dashXml = if (adaptiveAudioObjs.isNotEmpty()) {
                buildDashManifestFromFormatJson(obj, finalUrl, safeDur)
            } else {
                null
            }
            audioOptions.add(
                AudioStreamOption(
                    url = finalUrl,
                    bitrateKbps = kbps,
                    mimeType = mime,
                    isOriginal = isOriginal,
                    dashManifestXml = dashXml,
                    userAgent = userAgent
                )
            )
        }

        if (audioOptions.isEmpty() && hlsUrl == null) return null
        return ResolvedAudioStreams(
            videoId = videoId,
            title = title,
            uploader = uploader,
            durationSecs = durationSecs,
            audioStreams = audioOptions.sortedByDescending { it.bitrateKbps },
            hlsUrl = hlsUrl
        )
    }

    private fun buildDashManifestFromFormatJson(obj: JsonObject, url: String, durationSec: Long): String? {
        return runCatching {
            val itagId = obj["itag"]?.jsonPrimitive?.intOrNull ?: return null
            val initObj = obj["initRange"] as? JsonObject ?: return null
            val indexObj = obj["indexRange"] as? JsonObject ?: return null
            val initStart = initObj["start"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return null
            val initEnd = initObj["end"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return null
            val indexStart = indexObj["start"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return null
            val indexEnd = indexObj["end"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return null
            if (indexEnd <= 0) return null

            val baseItag = ItagItem.getItag(itagId)
            val item = ItagItem(baseItag)
            item.setInitStart(initStart)
            item.setInitEnd(initEnd)
            item.setIndexStart(indexStart)
            item.setIndexEnd(indexEnd)
            obj["bitrate"]?.jsonPrimitive?.intOrNull?.let { item.setBitrate(it) }
            obj["approxDurationMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.let { item.setApproxDurationMs(it) }
            obj["contentLength"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.let { item.setContentLength(it) }
            obj["audioSampleRate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.let { item.setSampleRate(it) }
            obj["audioChannels"]?.jsonPrimitive?.intOrNull?.let { item.setAudioChannels(it) }
            val mimeFull = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
            Regex("codecs=\"([^\"]+)\"").find(mimeFull)?.groupValues?.getOrNull(1)?.let { item.setCodec(it) }

            YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(url, item, durationSec.coerceAtLeast(1L))
        }.getOrNull()
    }

    private suspend fun fetchVisitorData(noRetryBase: OkHttpClient, profile: PlayerClientProfile): String? {
        visitorDataByClient[profile.clientName]?.let { return it }
        val body = """
            {"context":{"client":{"clientName":"${profile.clientName}","clientVersion":"${profile.clientVersion}"${profile.extraClientJson},"hl":"en","gl":"US","utcOffsetMinutes":0}}}
        """.trimIndent()
        val req = Request.Builder()
            .url("$effectiveOrigin/youtubei/v1/visitor_id?prettyPrint=false")
            .post(body.toRequestBody(JSON_MEDIA))
            .header("User-Agent", profile.userAgent)
            .header("X-Goog-Api-Format-Version", "2")
            .build()
        val fastClient = noRetryBase.newBuilder()
            .connectTimeout(2000, TimeUnit.MILLISECONDS)
            .readTimeout(2000, TimeUnit.MILLISECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .build()
        val value = try {
            fastClient.awaitCancellableUse(req) { resp ->
                if (!resp.isSuccessful) return@awaitCancellableUse null
                val raw = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(raw) as? JsonObject
                (root?.get("responseContext") as? JsonObject)?.get("visitorData")?.jsonPrimitive?.contentOrNull
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (!value.isNullOrBlank()) visitorDataByClient[profile.clientName] = value
        return value
    }

    private fun randomNonce(length: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val rnd = SecureRandom()
        return buildString(length) { repeat(length) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
    }

    private fun findObjectByKey(element: JsonElement, key: String): JsonObject? {
        when (element) {
            is JsonObject -> {
                (element[key] as? JsonObject)?.let { return it }
                for ((_, value) in element) {
                    findObjectByKey(value, key)?.let { return it }
                }
            }
            is JsonArray -> {
                for (item in element) {
                    findObjectByKey(item, key)?.let { return it }
                }
            }
            else -> Unit
        }
        return null
    }

    private fun readYtText(element: JsonElement?): String? {
        val obj = element as? JsonObject ?: return null
        obj["simpleText"]?.jsonPrimitive?.contentOrNull?.let { return it }
        val runs = obj["runs"] as? JsonArray ?: return null
        return runs.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }
            .joinToString("")
            .takeIf { it.isNotBlank() }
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

    private suspend fun searchInnerTubeMusic(query: String): List<AudioCandidate> {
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
        val reqBuilder = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/search?prettyPrint=false")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("Origin", "https://music.youtube.com")
            .header("Referer", "https://music.youtube.com/")
            .header("User-Agent", OkHttpDownloader.USER_AGENT)

        ytSessionProvider()?.takeIf { it.cookieHeader.isNotBlank() }?.let { session ->
            reqBuilder.header("Cookie", session.cookieHeader)
            if (session.sapisid.isNotBlank()) {
                reqBuilder.header(
                    "Authorization",
                    YouTubeAuthHelper.buildFullAuthHeader(session.cookieHeader, session.sapisid, "https://music.youtube.com")
                )
            }
        }

        val searchClient = NetworkFactory.stripRetryInterceptor(audioClientProvider()).newBuilder()
            .connectTimeout(3000, TimeUnit.MILLISECONDS)
            .readTimeout(4000, TimeUnit.MILLISECONDS)
            .callTimeout(4500, TimeUnit.MILLISECONDS)
            .build()

        return try {
            searchClient.awaitCancellableUse(reqBuilder.build()) { resp ->
                if (!resp.isSuccessful) return@awaitCancellableUse emptyList()
                val raw = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(raw)
                val out = mutableListOf<AudioCandidate>()
                collectInnerTubeCandidates(root, out)
                out
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PlaybackDiagnosticsLog.logError("SEARCH_ERR", t, client = "web_remix")
            emptyList()
        }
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
