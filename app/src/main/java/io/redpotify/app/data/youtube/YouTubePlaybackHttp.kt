package io.redpotify.app.data.youtube

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import io.redpotify.app.core.network.NetDiag
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.IOException
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class AudioStreamOption(
    val url: String,
    val bitrateKbps: Int,
    val mimeType: String,
    val isOriginal: Boolean = true,
    val dashManifestXml: String? = null,
    val userAgent: String? = null
)

/**
 * Port of RedTube's battle-tested YouTubePlaybackHttp for Media3 + OkHttp:
 * - Appends `&rn=<counter>` request number to `/videoplayback`.
 * - Converts `Range: bytes=start-end` header to `&range=start-end` query param for DASH, normalizing 200 -> 206.
 * - Sends `POST` with `{0x78, 0}` on web clients with automatic `GET` fallback on 400/403/405.
 * - Aligns User-Agent, Origin, Referer, Sec-Fetch-*, and TE: trailers with the InnerTube client (`c=` param).
 */
object YouTubePlaybackHttp {

    private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
    private val POST_BODY = byteArrayOf(0x78, 0x00)
    private val requestNumber = AtomicLong(0L)

    private val streamUserAgents: MutableMap<String, String> =
        Collections.synchronizedMap(object : LinkedHashMap<String, String>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > 256
        })

    fun registerStreamUserAgent(url: String, userAgent: String?) {
        if (url.isBlank() || userAgent.isNullOrBlank()) return
        streamUserAgents[streamKey(url)] = userAgent
    }

    private fun streamKey(url: String): String =
        url.substringBefore("&range=").substringBefore("&rn=")

    fun resolveUserAgent(rawUrl: String, explicitUa: String? = null): String {
        if (!explicitUa.isNullOrBlank()) return explicitUa
        streamUserAgents[streamKey(rawUrl)]?.let { return it }
        if (runCatching { YoutubeParsingHelper.isVisionOsStreamingUrl(rawUrl) }.getOrDefault(false)) {
            return runCatching { YoutubeParsingHelper.getVisionOsUserAgent(null) }
                .getOrDefault("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15")
        }
        return when (rawUrl.toHttpUrlOrNull()?.queryParameter("c")) {
            "VISIONOS" -> runCatching { YoutubeParsingHelper.getVisionOsUserAgent(null) }
                .getOrDefault("Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15")
            "TVHTML5" -> "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
            "TVHTML5_SIMPLY_EMBEDDED_PLAYER" ->
                "Mozilla/5.0 (PlayStation; PlayStation 4/12.02) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.4 Safari/605.1.15"
            "TVHTML5_SIMPLY" ->
                "Mozilla/5.0 (PS4; Leanback Shell) Gecko/20100101 Firefox/65.0 LeanbackShell/01.00.01.75 Sony PS4/ (PS4, , no, CH)"
            "ANDROID_VR" -> "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            "ANDROID" -> "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"
            "IOS" -> "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
            else -> OkHttpDownloader.USER_AGENT
        }
    }

    fun buildClient(
        base: OkHttpClient,
        rangeParameterEnabled: Boolean,
        rnParameterEnabled: Boolean
    ): OkHttpClient {
        return base.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                val host = req.url.host.lowercase()
                if (!host.endsWith("googlevideo.com")) {
                    return@addInterceptor chain.proceed(req)
                }

                val isVideoPlayback = req.url.encodedPath.startsWith("/videoplayback")
                var targetUrl = req.url.toString()

                if (isVideoPlayback && rnParameterEnabled && !targetUrl.contains("&rn=") && !targetUrl.contains("?rn=")) {
                    val sep = if (targetUrl.contains("?")) "&" else "?"
                    targetUrl += "${sep}rn=${requestNumber.getAndIncrement()}"
                }

                val rangeHeader = req.header("Range")
                var removeRangeHeader = false
                if (isVideoPlayback && rangeParameterEnabled && rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                    val rangeSpec = rangeHeader.removePrefix("bytes=").trim()
                    if (rangeSpec.isNotEmpty() && !targetUrl.contains("&range=")) {
                        val parts = rangeSpec.split("-", limit = 2)
                        val start = parts.getOrNull(0).orEmpty()
                        val end = parts.getOrNull(1).orEmpty()
                        if (start.isNotEmpty() && !(start == "0" && end.isEmpty())) {
                            val sep = if (targetUrl.contains("?")) "&" else "?"
                            targetUrl += if (end.isNotEmpty()) "${sep}range=$start-$end" else "${sep}range=$start-"
                            removeRangeHeader = true
                        }
                    }
                }

                val ua = resolveUserAgent(req.url.toString())
                val clientParam = req.url.queryParameter("c")
                val isWebUrl = runCatching { YoutubeParsingHelper.isWebStreamingUrl(targetUrl) }.getOrDefault(false) ||
                    clientParam in setOf(
                        "WEB", "MWEB", "TVHTML5", "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                        "TVHTML5_SIMPLY", "WEB_EMBEDDED_PLAYER", "WEB_REMIX"
                    )

                fun buildAttempt(usePost: Boolean): Request {
                    val b = req.newBuilder()
                        .url(targetUrl)
                        .header("User-Agent", ua)
                    if (removeRangeHeader) b.removeHeader("Range")
                    if (isWebUrl) {
                        b.header("TE", "trailers")
                        b.header("Origin", YOUTUBE_ORIGIN)
                        b.header("Referer", YOUTUBE_ORIGIN)
                        b.header("Sec-Fetch-Dest", "empty")
                        b.header("Sec-Fetch-Mode", "cors")
                        b.header("Sec-Fetch-Site", "cross-site")
                    }
                    if (usePost && rangeParameterEnabled && isVideoPlayback && req.method == "GET") {
                        b.method("POST", POST_BODY.toRequestBody(null))
                    }
                    return b.build()
                }

                val tryPostFirst = rangeParameterEnabled && isVideoPlayback && req.method == "GET" && isWebUrl
                var response = try {
                    chain.proceed(buildAttempt(usePost = tryPostFirst))
                } catch (e: IOException) {
                    if (isVideoPlayback) {
                        NetDiag.lastFailure = "${e.javaClass.simpleName} ${e.message?.take(50).orEmpty()} dns=${NetDiag.resolvedFor(host)}"
                    }
                    throw e
                }
                if (tryPostFirst && response.code in setOf(400, 403, 405)) {
                    response.close()
                    response = chain.proceed(buildAttempt(usePost = false))
                }
                if (isVideoPlayback && !response.isSuccessful) {
                    NetDiag.lastFailure = "HTTP ${response.code} c=$clientParam dns=${NetDiag.resolvedFor(host)}"
                }
                if (removeRangeHeader && response.code == 200) {
                    return@addInterceptor response.newBuilder()
                        .code(206)
                        .message("Partial Content")
                        .build()
                }
                response
            }
            .build()
    }

    /**
     * Probes a candidate stream URL with a short timeout using a clean Range request,
     * verifying HTTP 2xx, non-UMP/non-HTML Content-Type, and at least 1 readable media byte.
     */
    fun probeStream(base: OkHttpClient, url: String, userAgent: String): Int {
        registerStreamUserAgent(url, userAgent)
        val probeClient = buildClient(base, rangeParameterEnabled = false, rnParameterEnabled = false)
            .newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-1023")
            .build()
        return probeClient.newCall(req).execute().use { resp ->
            if (resp.code !in 200..299) return@use resp.code
            val ct = resp.header("Content-Type")?.lowercase().orEmpty()
            if (ct.contains("vnd.yt-ump") || ct.startsWith("text/html") || ct.startsWith("text/plain")) {
                return@use 415
            }
            val hasBytes = runCatching { resp.body?.source()?.request(1) == true }.getOrDefault(false)
            if (hasBytes) resp.code else 403
        }
    }

    @OptIn(UnstableApi::class)
    fun createAudioMediaSource(
        option: AudioStreamOption,
        mediaItem: MediaItem,
        dashDataSourceFactory: DataSource.Factory,
        progressiveDataSourceFactory: DataSource.Factory
    ): MediaSource {
        option.userAgent?.let { registerStreamUserAgent(option.url, it) }
        val manifestXml = option.dashManifestXml
        if (!manifestXml.isNullOrBlank()) {
            val parsed = runCatching {
                DashManifestParser().parse(Uri.parse(option.url), manifestXml.byteInputStream())
            }.getOrNull()
            if (parsed != null) {
                return DashMediaSource.Factory(dashDataSourceFactory)
                    .createMediaSource(parsed, mediaItem)
            }
        }
        return ProgressiveMediaSource.Factory(progressiveDataSourceFactory)
            .createMediaSource(mediaItem)
    }

    @OptIn(UnstableApi::class)
    fun createHlsMediaSource(
        mediaItem: MediaItem,
        hlsDataSourceFactory: DataSource.Factory
    ): MediaSource = HlsMediaSource.Factory(hlsDataSourceFactory).createMediaSource(mediaItem)
}
