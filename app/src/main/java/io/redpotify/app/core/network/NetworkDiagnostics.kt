package io.redpotify.app.core.network

import io.redpotify.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant

data class ServiceProbeResult(
    val service: String,
    val url: String,
    val ok: Boolean,
    val httpCode: Int?,
    val latencyMs: Long,
    val resolvedDns: String,
    val detail: String
)

data class DiagnosticReport(
    val timestampIso: String,
    val appVersion: String,
    val extractorVersion: String,
    val dnsFamilyMode: String,
    val proxySummary: String,
    val vpnActive: Boolean,
    val probes: List<ServiceProbeResult>
) {
    /** Generates a clean, shareable plain-text report with zero secrets, cookies, or credentials. */
    fun toShareableText(): String = buildString {
        appendLine("Redpotify Network Diagnostics")
        appendLine("Time: $timestampIso")
        appendLine("App: v$appVersion | Extractor: $extractorVersion")
        appendLine("DNS Mode: $dnsFamilyMode | VPN: ${if (vpnActive) "Active" else "Inactive"}")
        appendLine("Proxy: $proxySummary")
        appendLine("---")
        probes.forEach { p ->
            val icon = if (p.ok) "PASS" else "FAIL"
            val code = p.httpCode?.let { "HTTP $it" } ?: "ERR"
            appendLine("[$icon] ${p.service} ($code, ${p.latencyMs}ms)")
            appendLine("  DNS: ${p.resolvedDns}")
            appendLine("  Info: ${NetworkDiagnostics.redactSecrets(p.detail)}")
        }
    }
}

class NetworkDiagnostics(
    private val networkFactory: NetworkFactory,
    private val networkMonitor: NetworkMonitor? = null
) {
    suspend fun runAll(): DiagnosticReport = withContext(Dispatchers.IO) {
        val spotifyClient = networkFactory.spotifyClient()
        val audioClient = networkFactory.audioClient()
        val cfg = networkFactory.getConfig()
        val proxySummary = when (cfg.mode) {
            io.redpotify.app.domain.model.ProxyMode.DIRECT -> "Direct (No Proxy)"
            io.redpotify.app.domain.model.ProxyMode.SYSTEM -> "System / VPN"
            io.redpotify.app.domain.model.ProxyMode.MANUAL -> buildString {
                append("Manual ${cfg.protocol.name} ${cfg.host}:${cfg.port}")
                if (cfg.username.isNotBlank()) append(" (auth configured)")
                if (cfg.splitRouting) {
                    if (cfg.audioProxyDirect) {
                        append(" | Audio: Direct")
                    } else if (cfg.audioProxyHost.isNotBlank()) {
                        append(" | Audio: ${cfg.audioProxyProtocol.name} ${cfg.audioProxyHost}:${cfg.audioProxyPort}")
                    }
                }
            }
        }

        val probes = coroutineScope {
            listOf(
                async { probe("Spotify Auth", "https://open.spotify.com/api/server-time", spotifyClient) },
                async { probe("Spotify Pathfinder", "https://api-partner.spotify.com/", spotifyClient) },
                async { probe("YouTube Music", "https://music.youtube.com/generate_204", audioClient) },
                async { probe("YouTube Web", "https://www.youtube.com/generate_204", audioClient) },
                async { probe("LRCLIB Lyrics", "https://lrclib.net/api/search?q=test", spotifyClient) },
                async { probe("SponsorBlock", "https://sponsor.ajay.app/api/status", audioClient) },
                async { probe("GitHub Releases", "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest", spotifyClient) }
            ).awaitAll()
        }

        DiagnosticReport(
            timestampIso = Instant.now().toString(),
            appVersion = BuildConfig.VERSION_NAME,
            extractorVersion = BuildConfig.EXTRACTOR_VERSION,
            dnsFamilyMode = networkFactory.dns.mode.label,
            proxySummary = redactSecrets(proxySummary),
            vpnActive = networkMonitor?.readCurrentStatus()?.isVpnActive ?: false,
            probes = probes
        )
    }

    private fun probe(service: String, url: String, client: OkHttpClient): ServiceProbeResult {
        val start = System.currentTimeMillis()
        val host = runCatching { okhttp3.HttpUrl.run { url.toHttpUrl().host } }.getOrDefault("")
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) Redpotify/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                val elapsed = System.currentTimeMillis() - start
                val ok = resp.code in 200..499 && resp.code != 403 && resp.code != 429
                // Pathfinder root / returns 404 or 405 which still proves TLS + reachability
                val reachable = if (service == "Spotify Pathfinder") resp.code < 500 else ok
                ServiceProbeResult(
                    service = service,
                    url = url,
                    ok = reachable,
                    httpCode = resp.code,
                    latencyMs = elapsed,
                    resolvedDns = NetDiag.resolvedFor(host.lowercase()),
                    detail = if (reachable) "Reachable" else "HTTP ${resp.code} ${resp.message}"
                )
            }
        } catch (e: Exception) {
            val elapsed = System.currentTimeMillis() - start
            ServiceProbeResult(
                service = service,
                url = url,
                ok = false,
                httpCode = null,
                latencyMs = elapsed,
                resolvedDns = NetDiag.resolvedFor(host.lowercase()),
                detail = redactSecrets("${e.javaClass.simpleName}: ${e.message.orEmpty()}")
            )
        }
    }

    companion object {
        private val SECRET_PATTERNS = listOf(
            Regex("""sp_dc=[^;\s]+""", RegexOption.IGNORE_CASE),
            Regex("""Bearer\s+[A-Za-z0-9._\-]+""", RegexOption.IGNORE_CASE),
            Regex("""github_pat_[A-Za-z0-9_]+"""),
            Regex("""ghp_[A-Za-z0-9]+"""),
            Regex("""//[^/\s:@]+:[^/\s@]+@""")
        )

        fun redactSecrets(raw: String): String {
            var out = raw
            for (pattern in SECRET_PATTERNS) {
                out = pattern.replace(out, "[REDACTED]")
            }
            return out
        }
    }
}
