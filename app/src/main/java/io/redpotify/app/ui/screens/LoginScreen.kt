package io.redpotify.app.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProxyConfig as WebProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import io.redpotify.app.AppContainer
import io.redpotify.app.R
import io.redpotify.app.domain.model.ProxyMode
import io.redpotify.app.domain.model.ProxyProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SPOTIFY_LOGIN_URL =
    "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
private const val DESKTOP_CHROME_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    container: AppContainer,
    onSignedIn: () -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var useManualPaste by remember { mutableStateOf(false) }
    var spDcInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var capturedOnce by remember { mutableStateOf(false) }

    // Apply manual proxy to WebView if configured and supported by AndroidX WebKit
    LaunchedEffect(Unit) {
        val cfg = container.networkFactory.getConfig()
        if (cfg.mode == ProxyMode.MANUAL && cfg.host.isNotBlank() && cfg.port in 1..65535 &&
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        ) {
            val scheme = if (cfg.protocol == ProxyProtocol.SOCKS5) "socks5" else "http"
            runCatching {
                val proxyCfg = WebProxyConfig.Builder()
                    .addProxyRule("$scheme://${cfg.host}:${cfg.port}")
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

    fun submitCookie(raw: String) {
        if (busy) return
        scope.launch {
            busy = true
            errorMsg = null
            container.repository.signInWithSpDc(raw)
                .onSuccess { onSignedIn() }
                .onFailure {
                    capturedOnce = false
                    errorMsg = it.message ?: "Sign-in failed"
                }
            busy = false
        }
    }

    // Periodically inspect isolated WebView CookieManager for HttpOnly sp_dc cookie
    LaunchedEffect(useManualPaste, capturedOnce) {
        if (!useManualPaste && !capturedOnce) {
            while (!capturedOnce) {
                delay(1500L)
                val spDc = extractSpDcFromCookieManager()
                if (spDc != null && !busy) {
                    capturedOnce = true
                    submitCookie(spDc)
                    break
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sign_in)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !useManualPaste,
                    onClick = { useManualPaste = false },
                    leadingIcon = { Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    label = { Text("Web Login") }
                )
                FilterChip(
                    selected = useManualPaste,
                    onClick = { useManualPaste = true },
                    leadingIcon = { Icon(Icons.Rounded.Cookie, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    label = { Text("Paste sp_dc") }
                )
            }

            errorMsg?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            if (busy) {
                Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Verifying Spotify session…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            if (useManualPaste) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Image(painterResource(R.drawable.ic_redpotify_logo), contentDescription = null, modifier = Modifier.size(32.dp))
                            Text("Fallback: Paste sp_dc Cookie", style = MaterialTheme.typography.titleMedium)
                        }
                        Text(
                            "Open open.spotify.com in a desktop browser, sign in, copy the value of the 'sp_dc' cookie from DevTools → Application → Cookies, and paste it below. Stored encrypted with Android Keystore.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = spDcInput,
                            onValueChange = { spDcInput = it },
                            label = { Text("sp_dc cookie") },
                            placeholder = { Text("AQB...") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { submitCookie(spDcInput) },
                            enabled = !busy && spDcInput.trim().length >= 16,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.sign_in))
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    IsolatedSpotifyWebView(
                        onCookieFound = { cookie ->
                            if (!capturedOnce && !busy) {
                                capturedOnce = true
                                submitCookie(cookie)
                            }
                        }
                    )
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun IsolatedSpotifyWebView(
    onCookieFound: (String) -> Unit
) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            WebView(ctx).apply {
                cm.setAcceptThirdPartyCookies(this, true)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = DESKTOP_CHROME_UA
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        return false
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        extractSpDcFromCookieManager()?.let(onCookieFound)
                    }
                }
                loadUrl(SPOTIFY_LOGIN_URL)
            }
        },
        onRelease = { webView ->
            webView.stopLoading()
            webView.destroy()
        }
    )
}

private fun extractSpDcFromCookieManager(): String? {
    val cm = runCatching { CookieManager.getInstance() }.getOrNull() ?: return null
    for (url in listOf("https://open.spotify.com/", "https://accounts.spotify.com/")) {
        val raw = runCatching { cm.getCookie(url) }.getOrNull() ?: continue
        val spDc = raw.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("sp_dc=") }
            ?.removePrefix("sp_dc=")
            ?.trim()
        if (!spDc.isNullOrBlank() && spDc.length >= 16) {
            return spDc
        }
    }
    return null
}
