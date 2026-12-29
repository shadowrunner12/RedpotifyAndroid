package io.redpotify.app.data.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Abstract JavaScript execution bridge for `yt-dlp/ejs` (`yt.solver.lib.min.js` + `yt.solver.core.min.js`).
 * Production uses [WebViewEjsEngine]; unit tests can inject a deterministic JVM implementation.
 */
interface EjsJsEngine {
    fun hasCachedPreprocessed(cacheKey: String): Boolean
    suspend fun executeJob(payloadJson: String, timeoutMs: Long = 15_000L): String
    fun clearCache()
}

/**
 * Runs the maintained `yt-dlp/ejs` (v0.9.0) AST solver inside a single reusable, network-isolated
 * hidden Chromium WebView:
 * - Zero external network access: `shouldInterceptRequest` serves only `https://ejs.local/` from
 *   bundled APK assets and in-memory job payloads; every other host receives HTTP 403.
 * - Preprocessed player JS is retained in V8 memory (`window._ejsPreprocCache[cacheKey]`) so
 *   subsequent solves send only a ~150-byte JSON challenge batch without re-transferring `base.js`.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebViewEjsEngine(
    context: Context
) : EjsJsEngine {

    companion object {
        private const val LOCAL_HOST = "ejs.local"
        private const val RUNNER_URL = "https://$LOCAL_HOST/watch?v=yt-dlp-wins"
        private const val JS_BRIDGE = "EjsBridge"
        private const val INIT_TIMEOUT_MS = 8_000L
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mutex = Mutex()

    private val pendingPayloads = ConcurrentHashMap<String, ByteArray>()
    private val pendingResults = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val warmPreprocKeys = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var readyDeferred: CompletableDeferred<Unit>? = null

    override fun hasCachedPreprocessed(cacheKey: String): Boolean =
        webView != null && warmPreprocKeys.contains(cacheKey)

    override suspend fun executeJob(payloadJson: String, timeoutMs: Long): String = mutex.withLock {
        ensureInitialized()
        val jobId = UUID.randomUUID().toString().replace("-", "")
        val deferred = CompletableDeferred<String>()
        pendingPayloads[jobId] = payloadJson.toByteArray(Charsets.UTF_8)
        pendingResults[jobId] = deferred

        runOnMain {
            val wv = webView
            if (wv == null) {
                pendingPayloads.remove(jobId)
                pendingResults.remove(jobId)
                deferred.completeExceptionally(IllegalStateException("EJS WebView destroyed before job dispatch"))
                return@runOnMain
            }
            wv.evaluateJavascript("window.runEjsJob('$jobId');", null)
        }

        return@withLock try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (t: Throwable) {
            pendingPayloads.remove(jobId)
            pendingResults.remove(jobId)
            throw t
        }
    }

    internal fun markPreprocessedWarm(cacheKey: String) {
        if (cacheKey.isNotBlank() && webView != null) {
            warmPreprocKeys.add(cacheKey)
        }
    }

    internal fun evictWarmKey(cacheKey: String) {
        warmPreprocKeys.remove(cacheKey)
    }

    override fun clearCache() {
        warmPreprocKeys.clear()
        runOnMain {
            runCatching { webView?.evaluateJavascript("window.clearEjsCache && window.clearEjsCache();", null) }
        }
    }

    private suspend fun ensureInitialized() {
        val current = readyDeferred
        if (webView != null && current != null && current.isCompleted && !current.isCancelled) {
            if (runCatching { current.await() }.isSuccess) return
        }

        val ready = CompletableDeferred<Unit>()
        readyDeferred = ready
        warmPreprocKeys.clear()

        runOnMain {
            try {
                destroyWebViewOnMain()
                val wv = WebView(appContext)
                val s = wv.settings
                s.javaScriptEnabled = true
                s.domStorageEnabled = false
                s.allowFileAccess = false
                s.allowContentAccess = false
                s.cacheMode = WebSettings.LOAD_NO_CACHE
                if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
                    runCatching { WebSettingsCompat.setSafeBrowsingEnabled(s, false) }
                }

                wv.addJavascriptInterface(this, JS_BRIDGE)
                wv.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                        if (m.message().contains("Uncaught", ignoreCase = true)) {
                            PlaybackDiagnosticsLog.log(
                                "EJS_WV_ERR",
                                "Console: ${m.message().take(180)} (${m.sourceId()}:${m.lineNumber()})"
                            )
                        }
                        return super.onConsoleMessage(m)
                    }
                }
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean = true

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse {
                        val uri = request?.url ?: return forbiddenResponse()
                        if (!uri.host.equals(LOCAL_HOST, ignoreCase = true)) {
                            return forbiddenResponse()
                        }
                        val path = uri.path.orEmpty()
                        return when {
                            path == "/runner.html" || path == "/watch" -> assetResponse("ejs/ejs_runner.html", "text/html")
                            path == "/yt.solver.lib.min.js" -> assetResponse("ejs/yt.solver.lib.min.js", "application/javascript")
                            path == "/yt.solver.core.min.js" -> assetResponse("ejs/yt.solver.core.min.js", "application/javascript")
                            path.startsWith("/payload/") -> {
                                val id = path.removePrefix("/payload/")
                                val bytes = pendingPayloads.remove(id)
                                if (bytes != null) {
                                    WebResourceResponse(
                                        "application/json",
                                        "utf-8",
                                        200,
                                        "OK",
                                        mapOf("Cache-Control" to "no-store"),
                                        ByteArrayInputStream(bytes)
                                    )
                                } else {
                                    WebResourceResponse(
                                        "text/plain",
                                        "utf-8",
                                        404,
                                        "Not Found",
                                        mapOf("Cache-Control" to "no-store"),
                                        ByteArrayInputStream(ByteArray(0))
                                    )
                                }
                            }
                            else -> forbiddenResponse()
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        PlaybackDiagnosticsLog.log("EJS_WV_GONE", "EJS WebView renderer exited; resetting")
                        val ex = IllegalStateException("EJS WebView render process gone")
                        ready.completeExceptionally(ex)
                        failAllPending(ex)
                        destroyWebViewOnMain()
                        return true
                    }
                }

                webView = wv
                wv.loadUrl(RUNNER_URL)
            } catch (t: Throwable) {
                ready.completeExceptionally(t)
            }
        }

        withTimeout(INIT_TIMEOUT_MS) { ready.await() }
    }

    @JavascriptInterface
    fun onReady() {
        readyDeferred?.complete(Unit)
    }

    @JavascriptInterface
    fun onResult(jobId: String, jsonResult: String) {
        pendingResults.remove(jobId)?.complete(jsonResult)
    }

    @JavascriptInterface
    fun onError(jobId: String, errorMsg: String) {
        pendingResults.remove(jobId)?.completeExceptionally(
            IllegalStateException("yt-dlp/ejs error: ${errorMsg.take(300)}")
        )
    }

    private fun assetResponse(assetPath: String, mime: String): WebResourceResponse = try {
        val stream = appContext.assets.open(assetPath)
        WebResourceResponse(
            mime,
            "utf-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            stream
        )
    } catch (t: Throwable) {
        PlaybackDiagnosticsLog.logError("EJS_ASSET_ERR", t)
        forbiddenResponse()
    }

    private fun forbiddenResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        403,
        "Forbidden",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(ByteArray(0))
    )

    private fun failAllPending(ex: Throwable) {
        warmPreprocKeys.clear()
        pendingPayloads.clear()
        val keys = pendingResults.keys.toList()
        for (k in keys) {
            pendingResults.remove(k)?.completeExceptionally(ex)
        }
    }

    private fun destroyWebViewOnMain() {
        warmPreprocKeys.clear()
        val old = webView
        webView = null
        if (old != null) {
            runCatching {
                old.stopLoading()
                old.removeJavascriptInterface(JS_BRIDGE)
                old.destroy()
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
