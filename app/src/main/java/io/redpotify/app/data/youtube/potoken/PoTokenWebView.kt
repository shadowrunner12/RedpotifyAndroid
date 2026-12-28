package io.redpotify.app.data.youtube.potoken

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.annotation.MainThread
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import io.redpotify.app.core.diagnostics.PlaybackDiagnosticsLog
import io.redpotify.app.core.network.NetworkFactory
import io.redpotify.app.data.youtube.awaitCancellableUse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Hidden WebView BotGuard PO Token generator ported from NewPipe's `PoTokenWebView` (GPL-3.0),
 * adapted to Kotlin Coroutines and Redpotify's `NetworkFactory` OkHttpClient (so BotGuard
 * `/api/jnn/v1/Create` and `/api/jnn/v1/GenerateIT` calls respect VPN/DoH/proxy settings).
 */
@SuppressLint("SetJavaScriptEnabled")
class PoTokenWebView private constructor(
    private val appContext: Context,
    private val clientProvider: () -> OkHttpClient,
    private val initDeferred: CompletableDeferred<PoTokenWebView>
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val webView = WebView(appContext)
    private val pendingTokens = mutableListOf<Pair<String, CompletableDeferred<String>>>()

    @Volatile
    private var expirationEpochMs: Long = 0L

    @Volatile
    private var closed = false

    init {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            runCatching { WebSettingsCompat.setSafeBrowsingEnabled(settings, false) }
        }
        settings.userAgentString = BOTGUARD_USER_AGENT
        settings.blockNetworkLoads = true // All network calls go through OkHttp / NetworkFactory

        webView.addJavascriptInterface(this, JS_INTERFACE)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.message().contains("Uncaught")) {
                    val fmt = "\"${m.message()}\", source: ${m.sourceId()} (${m.lineNumber()})"
                    val ex = BadWebViewException(fmt)
                    PlaybackDiagnosticsLog.log("POT_WV_ERR", "Broken WebView JS: $fmt")
                    failInitAndClose(ex)
                    popAllTokenDeferreds().forEach { (_, d) -> d.completeExceptionally(ex) }
                }
                return super.onConsoleMessage(m)
            }
        }
    }

    private fun startInit() {
        bgScope.launch {
            try {
                val html = appContext.assets.open("po_token.html").bufferedReader().use { it.readText() }
                runOnMain {
                    if (closed) return@runOnMain
                    webView.loadDataWithBaseURL(
                        "https://www.youtube.com",
                        html.replaceFirst(
                            "</script>",
                            "\n$JS_INTERFACE.downloadAndRunBotguard()</script>"
                        ),
                        "text/html",
                        "utf-8",
                        null
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failInitAndClose(PoTokenException("Failed to load po_token.html", t))
            }
        }
    }

    @JavascriptInterface
    fun downloadAndRunBotguard() {
        makeBotguardRequest(
            url = "https://www.youtube.com/api/jnn/v1/Create",
            data = "[ \"$REQUEST_KEY\" ]"
        ) { responseBody ->
            try {
                val parsedChallenge = PoTokenJsUtil.parseChallengeData(responseBody)
                runOnMain {
                    if (closed) return@runOnMain
                    webView.evaluateJavascript(
                        """try {
                            data = $parsedChallenge
                            runBotGuard(data).then(function (result) {
                                this.webPoSignalOutput = result.webPoSignalOutput
                                $JS_INTERFACE.onRunBotguardResult(result.botguardResponse)
                            }, function (error) {
                                $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                            })
                        } catch (error) {
                            $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                        }""",
                        null
                    )
                }
            } catch (t: Throwable) {
                failInitAndClose(PoTokenException("Failed to parse BotGuard challenge", t))
            }
        }
    }

    @JavascriptInterface
    fun onJsInitializationError(error: String) {
        PlaybackDiagnosticsLog.log("POT_INIT_ERR", error.take(180))
        failInitAndClose(PoTokenException("BotGuard JS init error: $error"))
    }

    @JavascriptInterface
    fun onRunBotguardResult(botguardResponse: String) {
        makeBotguardRequest(
            url = "https://www.youtube.com/api/jnn/v1/GenerateIT",
            data = "[ \"$REQUEST_KEY\", \"$botguardResponse\" ]"
        ) { responseBody ->
            try {
                val (integrityTokenU8, ttlSec) = PoTokenJsUtil.parseIntegrityTokenData(responseBody)
                val safeTtlSec = (ttlSec - 600L).coerceAtLeast(300L)
                expirationEpochMs = System.currentTimeMillis() + safeTtlSec * 1000L
                runOnMain {
                    if (closed) return@runOnMain
                    webView.evaluateJavascript("this.integrityToken = $integrityTokenU8") {
                        PlaybackDiagnosticsLog.log("POT_INIT_OK", "BotGuard ready (ttl=${ttlSec}s)")
                        initDeferred.complete(this)
                    }
                }
            } catch (t: Throwable) {
                failInitAndClose(PoTokenException("Failed to parse GenerateIT response", t))
            }
        }
    }

    suspend fun generatePoToken(identifier: String, timeoutMs: Long = 5_000L): String {
        if (closed) throw PoTokenException("PoTokenWebView is closed")
        val deferred = CompletableDeferred<String>()
        val key = "${identifier}_${System.nanoTime()}"
        synchronized(pendingTokens) {
            pendingTokens.add(key to deferred)
        }
        val u8Identifier = PoTokenJsUtil.stringToU8(identifier)
        val escapedKey = key.replace("\\", "\\\\").replace("\"", "\\\"")
        runOnMain {
            if (closed) {
                deferred.completeExceptionally(PoTokenException("PoTokenWebView closed before mint"))
                return@runOnMain
            }
            webView.evaluateJavascript(
                """try {
                    var reqKey = "$escapedKey";
                    var u8Identifier = $u8Identifier;
                    var poTokenU8 = obtainPoToken(webPoSignalOutput, integrityToken, u8Identifier);
                    var poTokenU8String = "";
                    for (var i = 0; i < poTokenU8.length; i++) {
                        if (i != 0) poTokenU8String += ",";
                        poTokenU8String += poTokenU8[i];
                    }
                    $JS_INTERFACE.onObtainPoTokenResult(reqKey, poTokenU8String);
                } catch (error) {
                    $JS_INTERFACE.onObtainPoTokenError(reqKey, error + "\n" + error.stack);
                }""",
                null
            )
        }
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (t: Throwable) {
            popTokenDeferred(key)
            throw t
        }
    }

    @JavascriptInterface
    fun onObtainPoTokenError(key: String, error: String) {
        PlaybackDiagnosticsLog.log("POT_MINT_ERR", error.take(160))
        popTokenDeferred(key)?.completeExceptionally(PoTokenException(error))
    }

    @JavascriptInterface
    fun onObtainPoTokenResult(key: String, poTokenU8: String) {
        val token = try {
            PoTokenJsUtil.u8ToBase64(poTokenU8)
        } catch (t: Throwable) {
            popTokenDeferred(key)?.completeExceptionally(t)
            return
        }
        popTokenDeferred(key)?.complete(token)
    }

    fun isExpired(): Boolean = closed || System.currentTimeMillis() >= expirationEpochMs

    private fun popTokenDeferred(key: String): CompletableDeferred<String>? =
        synchronized(pendingTokens) {
            val idx = pendingTokens.indexOfFirst { it.first == key }
            if (idx >= 0) pendingTokens.removeAt(idx).second else null
        }

    private fun popAllTokenDeferreds(): List<Pair<String, CompletableDeferred<String>>> =
        synchronized(pendingTokens) {
            val copy = pendingTokens.toList()
            pendingTokens.clear()
            copy
        }

    private fun makeBotguardRequest(url: String, data: String, onSuccess: (String) -> Unit) {
        bgScope.launch {
            try {
                val client = NetworkFactory.stripRetryInterceptor(clientProvider())
                    .newBuilder()
                    .connectTimeout(4, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .callTimeout(6, TimeUnit.SECONDS)
                    .build()
                val req = Request.Builder()
                    .url(url)
                    .post(data.toRequestBody(PROTOBUF_JSON))
                    .header("User-Agent", BOTGUARD_USER_AGENT)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json+protobuf")
                    .header("x-goog-api-key", GOOGLE_API_KEY)
                    .header("x-user-agent", "grpc-web-javascript/0.1")
                    .build()
                val result = client.awaitCancellableUse(req) { resp ->
                    if (resp.code != 200) {
                        throw PoTokenException("BotGuard HTTP ${resp.code} at ${url.substringAfterLast('/')}")
                    }
                    resp.body?.string().orEmpty()
                }
                onSuccess(result)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                PlaybackDiagnosticsLog.logError("POT_NET_ERR", t)
                failInitAndClose(t)
            }
        }
    }

    private fun failInitAndClose(error: Throwable) {
        runOnMain {
            close()
            if (!initDeferred.isCompleted) {
                initDeferred.completeExceptionally(error)
            }
        }
    }

    @MainThread
    fun close() {
        if (closed) return
        closed = true
        bgScope.cancel()
        runCatching {
            webView.clearHistory()
            webView.loadUrl("about:blank")
            webView.onPause()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    fun closeAsync() {
        runOnMain { close() }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val BOTGUARD_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3"
        private const val JS_INTERFACE = "PoTokenWebView"
        private val PROTOBUF_JSON = "application/json+protobuf".toMediaType()

        suspend fun create(
            context: Context,
            clientProvider: () -> OkHttpClient,
            timeoutMs: Long = 10_000L
        ): PoTokenWebView {
            val appCtx = context.applicationContext
            val deferred = CompletableDeferred<PoTokenWebView>()
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                try {
                    val instance = PoTokenWebView(appCtx, clientProvider, deferred)
                    instance.startInit()
                } catch (t: Throwable) {
                    deferred.completeExceptionally(BadWebViewException("WebView creation failed: ${t.message}"))
                }
            }
            return withTimeout(timeoutMs) { deferred.await() }
        }
    }
}
