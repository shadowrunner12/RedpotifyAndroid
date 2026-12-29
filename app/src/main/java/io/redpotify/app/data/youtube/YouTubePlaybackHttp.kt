package io.redpotify.app.data.youtube

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import io.redpotify.app.core.network.IpFamily
import io.redpotify.app.core.network.NetDiag
import io.redpotify.app.core.network.NetworkFactory
import io.redpotify.app.core.network.RedpotifyDns
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class AudioStreamOption(
    val url: String,
    val bitrateKbps: Int,
    val mimeType: String,
    val isOriginal: Boolean = true,
    val dashManifestXml: String? = null,
    val userAgent: String? = null
)

data class MediaProbeResult(
    val ok: Boolean,
    val httpCode: Int? = null,
    val timedOut: Boolean = false,
    val bytesRead: Int = 0,
    val urlIpFamily: IpFamily = IpFamily.UNKNOWN,
    val connectedFamily: IpFamily = IpFamily.UNKNOWN,
    val durationMs: Long = 0L,
    val detail: String = "",
    val throwable: Throwable? = null
) {
    val httpLabel: String
        get() = when {
            timedOut -> "TIMEOUT"
            httpCode != null -> httpCode.toString()
            else -> "-"
        }
}

/**
 * Port of RedTube's battle-tested YouTubePlaybackHttp for Media3 + OkHttp:
 * - Appends `&rn=<counter>` request number to `/videoplayback`.
 * - Converts `Range: bytes=start-end` header to `&range=start-end` query param for DASH, normalizing 200 -> 206.
 * - Sends `POST` with `{0x78, 0}` on web clients with automatic `GET` fallback on 400/403/405.
 * - Aligns User-Agent, Origin, Referer, Sec-Fetch-*, and TE: trailers with the InnerTube client
 *   from either query params (`?c=IOS`) or path params (`/c/IOS/`).
 * - Matches socket IPv4/IPv6 family to `ip=` encoded in stream/HLS URLs to prevent IP-mismatch 403s.
 * - Validates full HLS chains (master -> variant -> chunk) with ~10s VPN-friendly timeout and
 *   reports real `TIMEOUT` instead of synthetic `HTTP 408`.
 * - Fails fast on HTTP 403/404/410/415/451 instead of silently retrying in STATE_BUFFERING.
 */
object YouTubePlaybackHttp {

    private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
    private val POST_BODY = byteArrayOf(0x78, 0x00)
    private val requestNumber = AtomicLong(0L)
    private val NON_RETRYABLE_HTTP_CODES = setOf(403, 404, 410, 415, 451)

    private val streamUserAgents: MutableMap<String, String> =
        Collections.synchronizedMap(object : LinkedHashMap<String, String>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > 256
        })

    private val streamCookieHeaders: MutableMap<String, String> =
        Collections.synchronizedMap(object : LinkedHashMap<String, String>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > 256
        })

    fun registerStreamCookies(url: String, cookieHeader: String?) {
        if (url.isBlank() || cookieHeader.isNullOrBlank()) return
        streamCookieHeaders[streamKey(url)] = cookieHeader
    }

    internal fun resolveStreamCookies(rawUrl: String): String? =
        streamCookieHeaders[streamKey(rawUrl)]

    fun extractPathParam(url: HttpUrl, key: String): String? {
        val segs = url.pathSegments
        for (i in 0 until segs.size - 1) {
            if (segs[i].equals(key, ignoreCase = true) && segs[i + 1].isNotBlank()) {
                return segs[i + 1]
            }
        }
        return null
    }

    fun extractClientParam(url: HttpUrl): String? =
        url.queryParameter("c")?.takeIf { it.isNotBlank() }
            ?: extractPathParam(url, "c")

    fun extractIpParam(url: HttpUrl): String? =
        url.queryParameter("ip")?.takeIf { it.isNotBlank() }
            ?: extractPathParam(url, "ip")

    fun extractUrlIpFamily(rawUrl: String): IpFamily {
        val parsed = rawUrl.toHttpUrlOrNull() ?: return IpFamily.UNKNOWN
        return NetDiag.detectIpFamily(extractIpParam(parsed))
    }

    /** Pins [url]'s host in [RedpotifyDns] to match the IP family encoded in `ip=` of [url]. */
    fun pinHostFamilyFromUrl(base: OkHttpClient, url: String): IpFamily {
        val parsed = url.toHttpUrlOrNull() ?: return IpFamily.UNKNOWN
        val family = NetDiag.detectIpFamily(extractIpParam(parsed))
        if (family != IpFamily.UNKNOWN) {
            NetworkFactory.unwrapRedpotifyDns(base.dns)?.pinHostFamily(parsed.host, family)
        }
        return family
    }

    private fun detectKnownClientUserAgent(rawUrl: String): String? {
        if (runCatching { YoutubeParsingHelper.isVisionOsStreamingUrl(rawUrl) }.getOrDefault(false)) {
            return runCatching { YoutubeParsingHelper.getVisionOsUserAgent(null) }
                .getOrDefault("Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15")
        }
        val parsed = rawUrl.toHttpUrlOrNull() ?: return null
        return when (extractClientParam(parsed)?.uppercase()) {
            "VISIONOS" -> "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
            "TVHTML5" -> "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
            "TVHTML5_SIMPLY_EMBEDDED_PLAYER" ->
                "Mozilla/5.0 (PlayStation; PlayStation 4/12.02) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.4 Safari/605.1.15"
            "TVHTML5_SIMPLY" ->
                "Mozilla/5.0 (PS4; Leanback Shell) Gecko/20100101 Firefox/65.0 LeanbackShell/01.00.01.75 Sony PS4/ (PS4, , no, CH)"
            "MWEB" -> "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1,gzip(gfe)"
            "ANDROID_VR" -> "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            "ANDROID" -> "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"
            "IOS" -> "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
            else -> null
        }
    }

    fun registerStreamUserAgent(url: String, userAgent: String?) {
        if (url.isBlank() || userAgent.isNullOrBlank()) return
        if (userAgent == OkHttpDownloader.USER_AGENT && detectKnownClientUserAgent(url) != null) {
            return
        }
        streamUserAgents[streamKey(url)] = userAgent
    }

    private fun streamKey(url: String): String =
        url.substringBefore("&range=").substringBefore("&rn=")

    fun resolveUserAgent(rawUrl: String, explicitUa: String? = null): String {
        if (!explicitUa.isNullOrBlank()) {
            if (explicitUa != OkHttpDownloader.USER_AGENT || detectKnownClientUserAgent(rawUrl) == null) {
                return explicitUa
            }
        }
        streamUserAgents[streamKey(rawUrl)]?.let { cached ->
            if (cached != OkHttpDownloader.USER_AGENT || detectKnownClientUserAgent(rawUrl) == null) {
                return cached
            }
        }
        return detectKnownClientUserAgent(rawUrl) ?: OkHttpDownloader.USER_AGENT
    }

    fun buildClient(
        base: OkHttpClient,
        rangeParameterEnabled: Boolean,
        rnParameterEnabled: Boolean
    ): OkHttpClient {
        val redpotifyDns = NetworkFactory.unwrapRedpotifyDns(base.dns)
        return base.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                val host = req.url.host.lowercase()
                val isVideoPlayback = req.url.encodedPath.startsWith("/videoplayback")
                if (!host.endsWith("googlevideo.com") && !isVideoPlayback) {
                    return@addInterceptor chain.proceed(req)
                }

                // Match media socket IP family to `ip=` encoded in the googlevideo URL
                val urlIp = extractIpParam(req.url)
                val urlIpFamily = NetDiag.detectIpFamily(urlIp)
                if (urlIpFamily != IpFamily.UNKNOWN) {
                    redpotifyDns?.pinHostFamily(host, urlIpFamily)
                }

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
                val streamCookie = resolveStreamCookies(req.url.toString())
                val clientParam = extractClientParam(req.url)?.uppercase()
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
                    if (!streamCookie.isNullOrBlank()) {
                        b.header("Cookie", streamCookie)
                    }
                    if (isWebUrl || !streamCookie.isNullOrBlank()) {
                        b.header("Origin", YOUTUBE_ORIGIN)
                        b.header("Referer", "$YOUTUBE_ORIGIN/")
                    }
                    if (isWebUrl) {
                        b.header("TE", "trailers")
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
                        val connFam = NetDiag.connectedFamilyFor(host)
                        val detail = "${e.javaClass.simpleName} ${e.message?.take(50).orEmpty()} urlIp=${urlIp ?: "?"} conn=${connFam.label} dns=${NetDiag.resolvedFor(host)}"
                        NetDiag.lastFailure = detail
                        PlaybackDiagnosticsLog.log("HTTP_ERR", detail, client = clientParam)
                    }
                    throw e
                }
                if (tryPostFirst && response.code in setOf(400, 403, 405)) {
                    response.close()
                    response = chain.proceed(buildAttempt(usePost = false))
                }
                if (isVideoPlayback && !response.isSuccessful) {
                    val connFam = NetDiag.connectedFamilyFor(host)
                    val detail = "HTTP ${response.code} c=${clientParam ?: "null"} urlIp=${urlIp ?: "?"} conn=${connFam.label} dns=${NetDiag.resolvedFor(host)}"
                    NetDiag.lastFailure = detail
                    PlaybackDiagnosticsLog.log("VIDEO_HTTP", detail, client = clientParam, httpCode = response.code)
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

    private fun buildProbeClient(
        base: OkHttpClient,
        rangeAndRn: Boolean,
        targetUrlFamily: IpFamily = IpFamily.UNKNOWN,
        connectedRef: AtomicReference<IpFamily>? = null,
        callTimeoutMs: Long = 5_000L
    ): OkHttpClient {
        val noRetry = NetworkFactory.stripRetryInterceptor(base)
        val familyBound = if (targetUrlFamily != IpFamily.UNKNOWN) {
            NetworkFactory.withIpFamily(noRetry, targetUrlFamily)
        } else {
            noRetry
        }
        val b = buildClient(familyBound, rangeParameterEnabled = rangeAndRn, rnParameterEnabled = rangeAndRn)
            .newBuilder()
            .connectTimeout(3500, TimeUnit.MILLISECONDS)
            .readTimeout(4000, TimeUnit.MILLISECONDS)
            .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
        if (connectedRef != null) {
            b.eventListener(object : EventListener() {
                override fun connectEnd(
                    call: Call,
                    inetSocketAddress: InetSocketAddress,
                    proxy: Proxy,
                    protocol: Protocol?
                ) {
                    val fam = NetDiag.addressToFamily(inetSocketAddress.address)
                    if (fam != IpFamily.UNKNOWN) {
                        connectedRef.set(fam)
                        NetDiag.noteConnected(call.request().url.host, inetSocketAddress.address)
                    }
                }
            })
        }
        return b.build()
    }

    private fun evaluateProbeResponse(resp: okhttp3.Response): Pair<Int, Int> {
        if (resp.code !in 200..299) return resp.code to 0
        val ct = resp.header("Content-Type")?.lowercase().orEmpty()
        if (ct.contains("vnd.yt-ump") || ct.startsWith("text/html") || ct.startsWith("text/plain")) {
            return 415 to 0
        }
        val readCount = runCatching {
            val src = resp.body?.source() ?: return@runCatching 0
            val buf = ByteArray(1024)
            src.read(buf, 0, buf.size).coerceAtLeast(0)
        }.getOrDefault(0)
        return if (readCount <= 0) (502 to 0) else (resp.code to readCount)
    }

    /**
     * Exact port of RedTube's probeStream:
     * 1. Clean GET with `Range: bytes=0-1023` (returns 415 on UMP/HTML/text, 502 on empty body).
     * 2. If not 2xx/415/502, falls back to `&range=0-1023` + `&rn=` + `POST {0x78, 0}` for DASH/web clients.
     */
    fun probeStream(base: OkHttpClient, url: String, userAgent: String): Int {
        registerStreamUserAgent(url, userAgent)
        val urlFamily = pinHostFamilyFromUrl(base, url)
        val probeClient = buildProbeClient(base, rangeAndRn = false, targetUrlFamily = urlFamily)
        val req = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-1023")
            .build()
        val (firstCode, _) = probeClient.newCall(req).execute().use { evaluateProbeResponse(it) }
        if (firstCode in 200..299 || firstCode == 415 || firstCode == 502) return firstCode

        val dashProbeClient = buildProbeClient(base, rangeAndRn = true, targetUrlFamily = urlFamily)
        val dashReq = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-1023")
            .build()
        return dashProbeClient.newCall(dashReq).execute().use { evaluateProbeResponse(it).first }
    }

    suspend fun probeStreamDetailedCancellable(
        base: OkHttpClient,
        url: String,
        userAgent: String,
        cookieHeader: String? = null
    ): MediaProbeResult {
        val startMs = System.currentTimeMillis()
        registerStreamUserAgent(url, userAgent)
        if (!cookieHeader.isNullOrBlank()) {
            registerStreamCookies(url, cookieHeader)
        }
        val urlFamily = pinHostFamilyFromUrl(base, url)
        val host = url.toHttpUrlOrNull()?.host.orEmpty()
        val connRef = AtomicReference(IpFamily.UNKNOWN)

        fun resolvedConnFamily(): IpFamily =
            connRef.get().takeIf { it != IpFamily.UNKNOWN } ?: NetDiag.connectedFamilyFor(host)

        return try {
            val probeClient = buildProbeClient(
                base = base,
                rangeAndRn = false,
                targetUrlFamily = urlFamily,
                connectedRef = connRef
            )
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-1023")
                .build()
            val (firstCode, firstBytes) = probeClient.awaitCancellableUse(req) { evaluateProbeResponse(it) }
            if (firstCode in 200..299 || firstCode == 415 || firstCode == 502) {
                return MediaProbeResult(
                    ok = firstCode in 200..299,
                    httpCode = firstCode,
                    bytesRead = firstBytes,
                    urlIpFamily = urlFamily,
                    connectedFamily = resolvedConnFamily(),
                    durationMs = System.currentTimeMillis() - startMs,
                    detail = if (firstCode in 200..299) "direct ok" else "direct HTTP $firstCode"
                )
            }

            val dashProbeClient = buildProbeClient(
                base = base,
                rangeAndRn = true,
                targetUrlFamily = urlFamily,
                connectedRef = connRef
            )
            val dashReq = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-1023")
                .build()
            val (secondCode, secondBytes) = dashProbeClient.awaitCancellableUse(dashReq) { evaluateProbeResponse(it) }
            MediaProbeResult(
                ok = secondCode in 200..299,
                httpCode = secondCode,
                bytesRead = secondBytes,
                urlIpFamily = urlFamily,
                connectedFamily = resolvedConnFamily(),
                durationMs = System.currentTimeMillis() - startMs,
                detail = if (secondCode in 200..299) "dash probe ok" else "dash probe HTTP $secondCode"
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ste: SocketTimeoutException) {
            MediaProbeResult(
                ok = false,
                httpCode = null,
                timedOut = true,
                urlIpFamily = urlFamily,
                connectedFamily = resolvedConnFamily(),
                durationMs = System.currentTimeMillis() - startMs,
                detail = "TIMEOUT (${ste.message ?: "socket timeout"})",
                throwable = ste
            )
        } catch (t: Throwable) {
            val timedOut = t.message?.contains("timeout", ignoreCase = true) == true
            MediaProbeResult(
                ok = false,
                httpCode = null,
                timedOut = timedOut,
                urlIpFamily = urlFamily,
                connectedFamily = resolvedConnFamily(),
                durationMs = System.currentTimeMillis() - startMs,
                detail = "${t.javaClass.simpleName}: ${t.message.orEmpty().take(100)}",
                throwable = t
            )
        }
    }

    suspend fun probeStreamCancellable(
        base: OkHttpClient,
        url: String,
        userAgent: String,
        cookieHeader: String? = null
    ): Int {
        val res = probeStreamDetailedCancellable(base, url, userAgent, cookieHeader)
        return res.httpCode ?: 0
    }

    /**
     * Full HLS chain probe (`master.m3u8 -> variant.m3u8 -> first media segment bytes`).
     * - Matches socket IP family to `ip=` in the manifest & segment URLs.
     * - Uses VPN-friendly ~10s timeout budget (connect 4s, read 6s, per-call 8s).
     * - Sends identical cookies, User-Agent, Origin/Referer, and X-Goog-Visitor-Id and registers
     *   them for ExoPlayer.
     */
    suspend fun probeHlsChainDetailedCancellable(
        base: OkHttpClient,
        hlsUrl: String,
        userAgent: String,
        isGapis: Boolean,
        cookieHeader: String? = null,
        visitorData: String? = null
    ): MediaProbeResult {
        val startMs = System.currentTimeMillis()
        registerStreamUserAgent(hlsUrl, userAgent)
        if (!cookieHeader.isNullOrBlank()) {
            registerStreamCookies(hlsUrl, cookieHeader)
        }
        val manifestFamily = pinHostFamilyFromUrl(base, hlsUrl)
        val connRef = AtomicReference(IpFamily.UNKNOWN)
        var lastUrlFamily = manifestFamily
        var lastHost = hlsUrl.toHttpUrlOrNull()?.host.orEmpty()

        fun resolvedConnFamily(): IpFamily =
            connRef.get().takeIf { it != IpFamily.UNKNOWN } ?: NetDiag.connectedFamilyFor(lastHost)

        fun buildHlsClient(targetFamily: IpFamily): OkHttpClient {
            val noRetry = NetworkFactory.stripRetryInterceptor(base)
            val familyBound = if (targetFamily != IpFamily.UNKNOWN) {
                NetworkFactory.withIpFamily(noRetry, targetFamily)
            } else {
                noRetry
            }
            return familyBound.newBuilder()
                .connectTimeout(4000, TimeUnit.MILLISECONDS)
                .readTimeout(6000, TimeUnit.MILLISECONDS)
                .callTimeout(8500, TimeUnit.MILLISECONDS)
                .eventListener(object : EventListener() {
                    override fun connectEnd(
                        call: Call,
                        inetSocketAddress: InetSocketAddress,
                        proxy: Proxy,
                        protocol: Protocol?
                    ) {
                        val fam = NetDiag.addressToFamily(inetSocketAddress.address)
                        if (fam != IpFamily.UNKNOWN) {
                            connRef.set(fam)
                            NetDiag.noteConnected(call.request().url.host, inetSocketAddress.address)
                        }
                    }
                })
                .build()
        }

        fun buildHlsRequest(url: String): Request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .apply {
                if (!isGapis || !cookieHeader.isNullOrBlank()) {
                    header("Origin", YOUTUBE_ORIGIN)
                    header("Referer", "$YOUTUBE_ORIGIN/")
                }
                if (!cookieHeader.isNullOrBlank()) {
                    header("Cookie", cookieHeader)
                }
                if (!visitorData.isNullOrBlank()) {
                    header("X-Goog-Visitor-Id", visitorData)
                }
            }
            .build()

        suspend fun fetchText(step: String, url: String): Pair<String?, Int?> {
            val fam = pinHostFamilyFromUrl(base, url).takeIf { it != IpFamily.UNKNOWN } ?: manifestFamily
            if (fam != IpFamily.UNKNOWN) lastUrlFamily = fam
            lastHost = url.toHttpUrlOrNull()?.host.orEmpty()
            val hlsClient = buildHlsClient(fam)
            return hlsClient.awaitCancellableUse(buildHlsRequest(url)) { resp ->
                if (!resp.isSuccessful) {
                    PlaybackDiagnosticsLog.log("HLS_PROBE", "$step HTTP ${resp.code}", httpCode = resp.code)
                    return@awaitCancellableUse (null to resp.code)
                }
                (resp.body?.string() to resp.code)
            }
        }

        return try {
            val (master, masterCode) = fetchText("master", hlsUrl)
            if (master == null) {
                return MediaProbeResult(
                    ok = false,
                    httpCode = masterCode,
                    urlIpFamily = lastUrlFamily,
                    connectedFamily = resolvedConnFamily(),
                    durationMs = System.currentTimeMillis() - startMs,
                    detail = "HLS master HTTP ${masterCode ?: "-"}"
                )
            }
            val variantUrl = master.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
                ?: return MediaProbeResult(
                    ok = false,
                    httpCode = masterCode,
                    urlIpFamily = lastUrlFamily,
                    connectedFamily = resolvedConnFamily(),
                    durationMs = System.currentTimeMillis() - startMs,
                    detail = "HLS master had no variant URL"
                )
            registerStreamUserAgent(variantUrl, userAgent)
            if (!cookieHeader.isNullOrBlank()) registerStreamCookies(variantUrl, cookieHeader)

            val (variantText, variantCode) = fetchText("variant", variantUrl)
            if (variantText == null) {
                return MediaProbeResult(
                    ok = false,
                    httpCode = variantCode,
                    urlIpFamily = lastUrlFamily,
                    connectedFamily = resolvedConnFamily(),
                    durationMs = System.currentTimeMillis() - startMs,
                    detail = "HLS variant HTTP ${variantCode ?: "-"}"
                )
            }
            val chunkUrl = variantText.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
                ?: return MediaProbeResult(
                    ok = false,
                    httpCode = variantCode,
                    urlIpFamily = lastUrlFamily,
                    connectedFamily = resolvedConnFamily(),
                    durationMs = System.currentTimeMillis() - startMs,
                    detail = "HLS variant had no segment URL"
                )
            registerStreamUserAgent(chunkUrl, userAgent)
            if (!cookieHeader.isNullOrBlank()) registerStreamCookies(chunkUrl, cookieHeader)

            val chunkFamily = pinHostFamilyFromUrl(base, chunkUrl).takeIf { it != IpFamily.UNKNOWN } ?: lastUrlFamily
            if (chunkFamily != IpFamily.UNKNOWN) lastUrlFamily = chunkFamily
            lastHost = chunkUrl.toHttpUrlOrNull()?.host.orEmpty()
            val chunkClient = buildHlsClient(chunkFamily)

            chunkClient.awaitCancellableUse(buildHlsRequest(chunkUrl)) { resp ->
                val host = resp.request.url.host.lowercase()
                val connFam = resolvedConnFamily()
                if (!resp.isSuccessful) {
                    val rawIp = extractIpParam(resp.request.url) ?: "?"
                    NetDiag.lastFailure = "HTTP ${resp.code} c=${extractClientParam(resp.request.url) ?: "null"} urlIp=$rawIp conn=${connFam.label} dns=${NetDiag.resolvedFor(host)}"
                    PlaybackDiagnosticsLog.log(
                        "HLS_CHUNK",
                        "Chunk HTTP ${resp.code} urlIp=${lastUrlFamily.label} conn=${connFam.label}",
                        httpCode = resp.code,
                        durationMs = System.currentTimeMillis() - startMs
                    )
                    return@awaitCancellableUse MediaProbeResult(
                        ok = false,
                        httpCode = resp.code,
                        urlIpFamily = lastUrlFamily,
                        connectedFamily = connFam,
                        durationMs = System.currentTimeMillis() - startMs,
                        detail = "HLS chunk HTTP ${resp.code}"
                    )
                }
                val ct = resp.header("Content-Type")?.lowercase().orEmpty()
                if (ct.startsWith("text/html") || ct.startsWith("text/plain")) {
                    return@awaitCancellableUse MediaProbeResult(
                        ok = false,
                        httpCode = 415,
                        urlIpFamily = lastUrlFamily,
                        connectedFamily = connFam,
                        durationMs = System.currentTimeMillis() - startMs,
                        detail = "HLS chunk invalid Content-Type ($ct)"
                    )
                }
                val readBytes = runCatching {
                    val src = resp.body?.source() ?: return@runCatching 0
                    val buf = ByteArray(1024)
                    src.read(buf, 0, buf.size).coerceAtLeast(0)
                }.getOrDefault(0)
                MediaProbeResult(
                    ok = readBytes > 0,
                    httpCode = resp.code,
                    bytesRead = readBytes,
                    urlIpFamily = lastUrlFamily,
                    connectedFamily = connFam,
                    durationMs = System.currentTimeMillis() - startMs,
                    detail = if (readBytes > 0) "HLS chunk ok (${readBytes}B)" else "HLS chunk empty body"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ste: SocketTimeoutException) {
            MediaProbeResult(
                ok = false,
                httpCode = null,
                timedOut = true,
                urlIpFamily = lastUrlFamily,
                connectedFamily = resolvedConnFamily(),
                durationMs = System.currentTimeMillis() - startMs,
                detail = "HLS TIMEOUT (${ste.message ?: "socket timeout"})",
                throwable = ste
            )
        } catch (t: Throwable) {
            val timedOut = t.message?.contains("timeout", ignoreCase = true) == true
            MediaProbeResult(
                ok = false,
                httpCode = null,
                timedOut = timedOut,
                urlIpFamily = lastUrlFamily,
                connectedFamily = resolvedConnFamily(),
                durationMs = System.currentTimeMillis() - startMs,
                detail = "${t.javaClass.simpleName}: ${t.message.orEmpty().take(100)}",
                throwable = t
            )
        }
    }

    suspend fun probeHlsChainCancellable(
        base: OkHttpClient,
        hlsUrl: String,
        userAgent: String,
        isGapis: Boolean,
        cookieHeader: String? = null,
        visitorData: String? = null
    ): Boolean = probeHlsChainDetailedCancellable(
        base = base,
        hlsUrl = hlsUrl,
        userAgent = userAgent,
        isGapis = isGapis,
        cookieHeader = cookieHeader,
        visitorData = visitorData
    ).ok

    internal fun isNonRetryableHttpCode(code: Int): Boolean = code in NON_RETRYABLE_HTTP_CODES

    @OptIn(UnstableApi::class)
    internal fun resolveRetryDelayMs(error: Throwable?, fallback: () -> Long): Long {
        val httpEx = generateSequence(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
        if (httpEx != null && isNonRetryableHttpCode(httpEx.responseCode)) {
            return C.TIME_UNSET
        }
        return fallback()
    }

    /**
     * Fails fast on non-retryable HTTP statuses (403, 404, 410, 415, 451) so ExoPlayer invokes
     * `onPlayerError` immediately instead of stalling in `STATE_BUFFERING` retrying a dead URL.
     */
    @OptIn(UnstableApi::class)
    fun fastFailLoadErrorPolicy(): LoadErrorHandlingPolicy =
        object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                resolveRetryDelayMs(loadErrorInfo.exception) {
                    super.getRetryDelayMsFor(loadErrorInfo)
                }
        }

    @OptIn(UnstableApi::class)
    fun createAudioMediaSource(
        option: AudioStreamOption,
        mediaItem: MediaItem,
        dashDataSourceFactory: DataSource.Factory,
        progressiveDataSourceFactory: DataSource.Factory,
        forceProgressive: Boolean = false
    ): MediaSource {
        option.userAgent?.let { registerStreamUserAgent(option.url, it) }
        val policy = fastFailLoadErrorPolicy()
        val manifestXml = if (forceProgressive) null else option.dashManifestXml
        if (!manifestXml.isNullOrBlank()) {
            val parsed = runCatching {
                DashManifestParser().parse(Uri.parse(option.url), manifestXml.byteInputStream())
            }.getOrNull()
            if (parsed != null) {
                return DashMediaSource.Factory(dashDataSourceFactory)
                    .setLoadErrorHandlingPolicy(policy)
                    .createMediaSource(parsed, mediaItem)
            }
        }
        return ProgressiveMediaSource.Factory(progressiveDataSourceFactory)
            .setLoadErrorHandlingPolicy(policy)
            .createMediaSource(mediaItem)
    }

    @OptIn(UnstableApi::class)
    fun createHlsMediaSource(
        mediaItem: MediaItem,
        hlsDataSourceFactory: DataSource.Factory
    ): MediaSource = HlsMediaSource.Factory(hlsDataSourceFactory)
        .setLoadErrorHandlingPolicy(fastFailLoadErrorPolicy())
        .createMediaSource(mediaItem)
}
