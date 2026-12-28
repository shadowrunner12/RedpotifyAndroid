package io.redpotify.app.data.youtube

import io.redpotify.app.core.security.YouTubeSession
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Suspends until the OkHttp call AND [block] (including reading the response body) complete.
 * Cancels the underlying socket immediately if the calling coroutine is cancelled or hits
 * `withTimeoutOrNull`, aborting both stalled header reads and stalled body reads.
 */
suspend fun <T> OkHttpClient.awaitCancellableUse(
    request: okhttp3.Request,
    block: (okhttp3.Response) -> T
): T = suspendCancellableCoroutine { cont ->
    val call = newCall(request)
    cont.invokeOnCancellation {
        runCatching { call.cancel() }
    }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) {
                cont.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: okhttp3.Response) {
            response.use { resp ->
                try {
                    val value = block(resp)
                    if (cont.isActive) {
                        cont.resume(value)
                    }
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resumeWithException(t)
                    }
                }
            }
        }
    })
}

/**
 * Suspends until the OkHttp call headers arrive, and cancels the underlying socket immediately
 * if the calling coroutine is cancelled or hits `withTimeoutOrNull`.
 */
suspend fun OkHttpClient.awaitCancellable(request: okhttp3.Request): okhttp3.Response =
    suspendCancellableCoroutine { cont ->
        val call = newCall(request)
        cont.invokeOnCancellation {
            runCatching { call.cancel() }
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: okhttp3.Response) {
                if (cont.isActive) {
                    cont.resume(response) { _, value, _ ->
                        runCatching { value.close() }
                    }
                } else {
                    runCatching { response.close() }
                }
            }
        })
    }

/**
 * Clean OkHttp-backed NewPipeExtractor Downloader ported from RedTube:
 * - Uses `clientProvider()` dynamically so proxy / DNS family changes take effect immediately.
 * - Preserves NewPipeExtractor's native mobile client headers (`VISIONOS`, `ANDROID`, `IOS`, `TVHTML5`)
 *   untouched so YouTube never rejects them with invalid client errors.
 * - On YouTube Web hosts (`www.youtube.com`, `m.youtube.com`, `music.youtube.com`), attaches the user's
 *   encrypted YouTube session cookies + `SAPISIDHASH` Authorization for WEB client requests so VPN IPs
 *   bypass "Sign in to confirm you're not a bot".
 * - Tracks active blocking calls so `cancelActiveCalls()` interrupts stuck `StreamInfo.getInfo()`.
 * - Never leaks YouTube cookies to non-YouTube hosts.
 */
class OkHttpDownloader(
    private val clientProvider: () -> OkHttpClient,
    private val ytSessionProvider: () -> YouTubeSession? = { null }
) : Downloader() {

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        private const val YOUTUBE_CONSENT_COOKIE = "SOCS=CAI"
        private val WEB_CLIENT_NAMES = setOf("1", "2", "67")
        private val activeCalls = ConcurrentHashMap.newKeySet<Call>()

        fun cancelActiveCalls() {
            val snapshot = activeCalls.toList()
            for (call in snapshot) {
                runCatching { call.cancel() }
                activeCalls.remove(call)
            }
        }

        internal fun isYouTubeWebHost(url: String): Boolean {
            val host = url.toHttpUrlOrNull()?.host?.lowercase() ?: return false
            return host == "youtube.com" ||
                host == "www.youtube.com" ||
                host == "m.youtube.com" ||
                host == "music.youtube.com"
        }
    }

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()
        val requestBody = dataToSend?.toRequestBody(null)

        val requestBuilder = okhttp3.Request.Builder()
            .method(httpMethod, requestBody)
            .url(url)
            .header("User-Agent", USER_AGENT)

        var hasCookie = false
        var hasAcceptLanguage = false
        var ytClientName: String? = null
        for ((headerName, headerValueList) in headers) {
            if (headerName.equals("Cookie", ignoreCase = true)) hasCookie = true
            if (headerName.equals("Accept-Language", ignoreCase = true)) hasAcceptLanguage = true
            if (headerName.equals("X-YouTube-Client-Name", ignoreCase = true)) {
                ytClientName = headerValueList.firstOrNull()
            }
            if (headerValueList.size > 1) {
                requestBuilder.removeHeader(headerName)
                for (value in headerValueList) {
                    requestBuilder.addHeader(headerName, value)
                }
            } else if (headerValueList.size == 1) {
                requestBuilder.header(headerName, headerValueList[0])
            }
        }

        if (!hasAcceptLanguage) {
            requestBuilder.header("Accept-Language", "en-US,en;q=0.9")
        }

        val bodyPreview = if (dataToSend != null && url.contains("/youtubei/")) {
            runCatching { String(dataToSend, Charsets.UTF_8) }.getOrDefault("")
        } else {
            ""
        }
        val isNonWebBody = bodyPreview.contains("\"VISIONOS\"") ||
            bodyPreview.contains("\"ANDROID") ||
            bodyPreview.contains("\"IOS\"") ||
            bodyPreview.contains("\"TVHTML5")
        val isWebClientRequest = !isNonWebBody && (
            ytClientName in WEB_CLIENT_NAMES ||
                (ytClientName == null && !url.contains("/youtubei/")) ||
                (ytClientName == null && (
                    bodyPreview.contains("\"WEB\"") ||
                        bodyPreview.contains("\"MWEB\"") ||
                        bodyPreview.contains("\"WEB_REMIX\"")
                    ))
            )

        if (isYouTubeWebHost(url) && isWebClientRequest) {
            val activeSession = ytSessionProvider()
            if (activeSession != null && activeSession.cookieHeader.isNotBlank()) {
                val cookie = if (activeSession.cookieHeader.contains("SOCS=")) {
                    activeSession.cookieHeader
                } else {
                    "${activeSession.cookieHeader}; $YOUTUBE_CONSENT_COOKIE"
                }
                requestBuilder.header("Cookie", cookie)
                if (activeSession.sapisid.isNotBlank() && url.contains("/youtubei/")) {
                    requestBuilder.header(
                        "Authorization",
                        YouTubeAuthHelper.buildFullAuthHeader(activeSession.cookieHeader, activeSession.sapisid)
                    )
                    requestBuilder.header("Origin", YouTubeAuthHelper.YOUTUBE_ORIGIN)
                    requestBuilder.header("X-Origin", YouTubeAuthHelper.YOUTUBE_ORIGIN)
                    requestBuilder.header("X-Goog-AuthUser", "0")
                }
            } else if (!hasCookie) {
                requestBuilder.header("Cookie", YOUTUBE_CONSENT_COOKIE)
            }
        }

        val boundedClient = clientProvider().newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
        val call = boundedClient.newCall(requestBuilder.build())
        activeCalls.add(call)
        try {
            call.execute().use { response ->
                if (response.code == 429) {
                    throw ReCaptchaException("reCaptcha Challenge requested", url)
                }
                val bodyString = response.body?.string()
                val latestUrl = response.request.url.toString()
                return Response(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    bodyString,
                    latestUrl
                )
            }
        } finally {
            activeCalls.remove(call)
        }
    }
}
