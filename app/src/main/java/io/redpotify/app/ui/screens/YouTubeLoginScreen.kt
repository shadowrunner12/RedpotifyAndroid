package io.redpotify.app.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProxyConfig as WebProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.core.security.YouTubeSession
import io.redpotify.app.data.youtube.YouTubeAuthHelper
import io.redpotify.app.domain.model.ProxyMode
import io.redpotify.app.domain.model.ProxyProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val YOUTUBE_SIGNIN_URL =
    "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true&continue=https%3A%2F%2Fm.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Dm%26hl%3Den%26next%3Dhttps%253A%252F%252Fm.youtube.com%252F&hl=en"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YouTubeLoginScreen(
    container: AppContainer,
    onSignedIn: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var useManualCookies by remember { mutableStateOf(false) }
    var rawCookiesInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var webLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var capturedOnce by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val hadSavedSession = remember { container.youtubeSessionStore.isSignedIn }
    val initialWebCookies = remember {
        runCatching {
            val cm = CookieManager.getInstance()
            buildMergedCookies(
                cm.getCookie("https://www.youtube.com").orEmpty(),
                cm.getCookie("https://m.youtube.com").orEmpty()
            )
        }.getOrDefault("")
    }

    // Apply manual proxy to WebView if configured
    LaunchedEffect(Unit) {
        val cfg = container.networkFactory.getConfig()
        val host = if (cfg.splitRouting && !cfg.audioProxyDirect && cfg.audioProxyHost.isNotBlank()) cfg.audioProxyHost else cfg.host
        val port = if (cfg.splitRouting && !cfg.audioProxyDirect && cfg.audioProxyHost.isNotBlank()) cfg.audioProxyPort else cfg.port
        if (cfg.mode == ProxyMode.MANUAL && host.isNotBlank() && port in 1..65535 &&
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        ) {
            val scheme = if (cfg.protocol == ProxyProtocol.SOCKS5) "socks5" else "http"
            runCatching {
                val proxyCfg = WebProxyConfig.Builder()
                    .addProxyRule("$scheme://$host:$port")
                    .build()
                ProxyController.getInstance().setProxyOverride(proxyCfg, { it.run() }, {})
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                runCatching { ProxyController.getInstance().clearProxyOverride({ it.run() }, {}) }
            }
        }
    }

    fun persistYouTubeCookies(cookieHeader: String, sapisid: String) {
        if (busy) return
        scope.launch {
            busy = true
            errorMsg = null
            val profile = if (sapisid.isNotBlank()) {
                container.audioExtractor.fetchYouTubeAccountProfile(cookieHeader, sapisid)
            } else {
                null
            }
            container.youtubeSessionStore.saveSession(
                YouTubeSession(
                    cookieHeader = cookieHeader,
                    sapisid = sapisid,
                    accountName = profile?.name,
                    accountHandle = profile?.handle
                )
            )
            container.audioExtractor.clearStreamCache()
            container.audioExtractor.resetClientMemory()
            // Stop the login WebView and clear its cookie jar so it cannot continue rotating
            // or invalidating the captured YouTube session in the background.
            runCatching {
                webViewRef?.apply {
                    stopLoading()
                    loadUrl("about:blank")
                    onPause()
                    destroy()
                }
                webViewRef = null
                val cm = CookieManager.getInstance()
                cm.removeAllCookies { cm.flush() }
            }
            busy = false
            onSignedIn()
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        }.onSuccess { text ->
            rawCookiesInput = text
            val parsed = YouTubeAuthHelper.parseCookieInput(text)
            parsed
                .onSuccess { persistYouTubeCookies(it.cookieHeader, it.sapisid) }
                .onFailure { errorMsg = it.message ?: "Invalid cookies.txt file" }
        }.onFailure { err ->
            errorMsg = err.message ?: "Could not read selected file"
        }
    }

    fun tryCaptureFromWebView(force: Boolean = false): Boolean {
        val cm = CookieManager.getInstance()
        cm.flush()
        val mCookies = cm.getCookie("https://m.youtube.com").orEmpty()
        val wwwCookies = cm.getCookie("https://www.youtube.com").orEmpty()
        val musicCookies = cm.getCookie("https://music.youtube.com").orEmpty()
        val combined = buildMergedCookies(buildMergedCookies(wwwCookies, mCookies), musicCookies)
        val sapisid = YouTubeAuthHelper.extractSapisid(combined)
        val hasSid = combined.contains("SID=") || combined.contains("LOGIN_INFO=") || combined.contains("__Secure-3PSID=")
        if (!sapisid.isNullOrBlank() && hasSid) {
            // Avoid immediately re-capturing the exact same rejected cookies when user opens Sign-In to re-login
            if (!force && hadSavedSession && combined == initialWebCookies) {
                return false
            }
            capturedOnce = true
            persistYouTubeCookies(combined, sapisid)
            return true
        }
        return false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.youtube_signin_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (!useManualCookies) {
                        androidx.compose.material3.TextButton(
                            enabled = !busy,
                            onClick = {
                                val cm = CookieManager.getInstance()
                                cm.removeAllCookies {
                                    cm.flush()
                                    capturedOnce = false
                                    errorMsg = null
                                    webViewRef?.loadUrl(YOUTUBE_SIGNIN_URL)
                                }
                            }
                        ) {
                            Text("Clear")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !useManualCookies,
                    onClick = {
                        useManualCookies = false
                        errorMsg = null
                    },
                    leadingIcon = { Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.webview_login)) }
                )
                FilterChip(
                    selected = useManualCookies,
                    onClick = {
                        useManualCookies = true
                        errorMsg = null
                    },
                    leadingIcon = { Icon(Icons.Rounded.Cookie, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.paste_cookies_manual)) }
                )
            }

            if (busy || (!useManualCookies && webLoading)) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            errorMsg?.let { err ->
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            if (useManualCookies) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Text("Encrypted YouTube Cookies", style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                "Fixes YouTube's \"Sign in to confirm you're not a bot\" error on VPN IPs. " +
                                    "Import your Netscape `cookies.txt` file directly (e.g. from Get cookies.txt LOCALLY) or paste cookies below. " +
                                    "Stored locally with Android Keystore AES-256-GCM encryption.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = { filePicker.launch(arrayOf("text/plain", "text/*", "application/json", "*/*")) },
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Import cookies.txt File")
                    }

                    OutlinedTextField(
                        value = rawCookiesInput,
                        onValueChange = { rawCookiesInput = it },
                        label = { Text("YouTube Cookies (Netscape cookies.txt / header / JSON)") },
                        placeholder = { Text("# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t...") },
                        minLines = 5,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Button(
                        enabled = !busy && rawCookiesInput.isNotBlank(),
                        onClick = {
                            val parsed = YouTubeAuthHelper.parseCookieInput(rawCookiesInput)
                            parsed
                                .onSuccess { persistYouTubeCookies(it.cookieHeader, it.sapisid) }
                                .onFailure { errorMsg = it.message ?: "Invalid cookies" }
                        },
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text("Save YouTube Cookies")
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    YouTubeHardenedWebView(
                        onWebViewCreated = { webViewRef = it },
                        onPageLoadingChanged = { webLoading = it },
                        onCheckCookies = {
                            if (!capturedOnce) tryCaptureFromWebView()
                        }
                    )
                }
            }
        }
    }
}

private fun buildMergedCookies(primary: String, secondary: String): String {
    val map = LinkedHashMap<String, String>()
    for (raw in listOf(secondary, primary)) {
        for (part in raw.split(";")) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val k = trimmed.substring(0, eq).trim()
                val v = trimmed.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
            }
        }
    }
    return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubeHardenedWebView(
    onWebViewCreated: (WebView) -> Unit,
    onPageLoadingChanged: (Boolean) -> Unit,
    onCheckCookies: () -> Unit
) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                onWebViewCreated(this)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                // Remove "; wv" token so Google Sign-In allows WebView authentication
                settings.userAgentString = settings.userAgentString
                    .replace("; wv)", ")")
                    .replace("Version/4.0 ", "")

                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(this, true)

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val url = request?.url?.toString().orEmpty()
                        return !(url.startsWith("https://") || url.startsWith("http://"))
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        onPageLoadingChanged(true)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        onPageLoadingChanged(false)
                        if (url != null && url.contains("youtube.com", ignoreCase = true)) {
                            onCheckCookies()
                        }
                    }
                }
                loadUrl(YOUTUBE_SIGNIN_URL)
            }
        }
    )
}
